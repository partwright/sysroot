package ink.partwright.sysroot

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLongArray
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

data class LockedPackage(val repo: String, val name: String)

/**
 * Each group's dependency closure by package name, as `scripts/lock.py` writes it; versions come
 * from the live index. A group is what an app offers as one install, such as "python" or "git".
 */
class PackageLock(val branch: String, val groups: Map<String, List<LockedPackage>>) {
    companion object {
        /** Every lock names this group; the installer brings it along to patch the others. */
        const val PATCHELF = "patchelf"

        fun parse(text: String): PackageLock {
            val lines = text.lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
            val branch = lines.first { it.startsWith("branch ") }.removePrefix("branch ")
            val groups =
                lines.filterNot { it.startsWith("branch ") }.map { it.split(' ') }.groupBy(
                    { (group) -> group },
                    { (_, repo, name) -> LockedPackage(repo, name) }
                )
            require(PATCHELF in groups) { "the lock has no $PATCHELF group: rerun scripts/lock.py" }
            return PackageLock(branch, groups)
        }
    }
}

/** Why an installed group cannot run. */
enum class PackageFault { MISSING_PACKAGE, MISSING_FILE, NOT_PATCHED }

/** One fault found in [group]; [path] is the package or file it was found at. */
data class PackageProblem(val group: String, val fault: PackageFault, val path: String)

/** Bytes on disk under one label: a group, [PackageInstaller.SHARED] or [PackageInstaller.OTHER]. */
data class PackageUsage(val label: String, val bytes: Long)

/**
 * Installs package groups into the [sysroot] from Alpine's mirror. Every package is checked against
 * the signed index before a byte of it lands; programs then get our loader as their interpreter.
 * [records] holds what landed, one file per package and group (docs/packages.md).
 */
class PackageInstaller(
    private val sysroot: Sysroot,
    private val lock: PackageLock,
    private val trust: AlpineTrust,
    private val fetcher: Fetcher,
    private val records: File = File(sysroot.root, "var/lib/sysroot"),
    private val patchInterpreters: (List<File>) -> Unit = { patchelf(sysroot, it) },
    private val mirror: String = MIRROR,
    private val downloads: Int = PARALLEL_DOWNLOADS
) {
    private val root = sysroot.root

    fun installed(): Set<String> = lock.groups.keys.filter { File(records, "tools/$it").exists() }.toSet()

    /** Installs [groups], and brings every package they need to the index's current revision. */
    fun install(
        groups: Set<String>,
        force: Boolean = false,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }
    ) {
        val unknown = groups - lock.groups.keys
        require(unknown.isEmpty()) { "the lock has no group ${unknown.joinToString()}" }
        val wanted = (groups + PackageLock.PATCHELF).flatMap { lock.groups[it].orEmpty() }.distinctBy { it.name }
        val index =
            wanted.map { it.repo }.distinct().associateWith { repo -> trust.index(fetcher.fetch(url(repo, INDEX))) }
        val stale =
            wanted.map { p ->
                val entry =
                    index.getValue(p.repo)[p.name]
                        ?: throw VerificationException("Alpine ${lock.branch} has no ${p.name}; rerun lock.py")
                p to entry
            }.filter { (_, entry) -> force || recordedVersion(entry.name) != stamp(entry) }
        val total = stale.sumOf { it.second.size }
        val received = AtomicLongArray(stale.size)
        val landed = mutableListOf<Pair<IndexEntry, List<String>>>()
        val cache = File(root, "var/cache").apply { mkdirs() }
        val parts = stale.map { (_, entry) -> File(cache, "${entry.name}.apk") }
        try {
            onProgress(0, total)
            // Downloads overlap; verifying and unpacking stay in order, since packages share paths.
            inParallel(stale.indices.toList(), downloads) { i ->
                val (p, entry) = stale[i]
                fetcher.download(url(p.repo, "${entry.name}-${entry.version}.apk"), parts[i]) {
                    // Blocking reads ignore the interrupt a sibling's failure sends; this does not.
                    if (Thread.interrupted()) throw InterruptedException()
                    received.set(i, it)
                    onProgress((0 until received.length()).sumOf(received::get), total)
                }
            }
            stale.forEachIndexed { i, (_, entry) ->
                // Lets a caller cancel by throwing between packages too, not only inside a download.
                onProgress(total, total)
                val apk = parts[i].readBytes()
                val data = trust.dataSegment(entry, apk)
                forget(entry.name)
                landed += entry to extract(apk, data)
            }
        } finally {
            parts.forEach(File::delete)
        }
        fixUp(landed.flatMap { (_, files) -> files.map { File(root, it) } })
        // Only now: a record is what spares a package the next run's download and patching.
        landed.forEach { (entry, files) -> record(entry, files) }
        groups.forEach { File(records, "tools/$it").apply { parentFile.mkdirs() }.writeText(lock.branch) }
        sysroot.linkSh()
    }

    /**
     * Bytes per installed group, counting only packages no other group shares; shared libraries and
     * the rest of the sysroot, such as npm's global packages, are lines of their own.
     */
    fun usage(): List<PackageUsage> {
        val groups = installed()
        val owners = mutableMapOf<String, MutableSet<String>>()
        groups.forEach { g -> lock.groups[g].orEmpty().forEach { owners.getOrPut(it.name) { mutableSetOf() } += g } }
        val bytes = owners.keys.associateWith { packageBytes(root, File(records, "packages/$it")) }
        val rows =
            groups.map { g ->
                PackageUsage(g, owners.filterValues { it == setOf(g) }.keys.sumOf { bytes.getValue(it) })
            } + PackageUsage(SHARED, owners.filterValues { it.size > 1 }.keys.sumOf { bytes.getValue(it) })
        return rows + PackageUsage(OTHER, diskUsage(root) - rows.sumOf { it.bytes })
    }

    /** What keeps installed groups from running, one finding each; read-only, off the main thread. */
    fun problems(): List<PackageProblem> = (installed() - PackageLock.PATCHELF).mapNotNull {
        problem(it, lock, records, root, sysroot.loader.path)
    }

    /** Removes [group] and every package no remaining group needs. */
    fun remove(group: String) {
        File(records, "tools/$group").delete()
        val left = installed() - PackageLock.PATCHELF
        val needed =
            (left + if (left.isEmpty()) emptyList() else listOf(PackageLock.PATCHELF))
                .flatMap { lock.groups[it].orEmpty() }.map { it.name }.toSet()
        lock.groups[group].orEmpty().map { it.name }.filterNot { it in needed }.forEach(::forget)
        if (left.isEmpty()) File(records, "tools/${PackageLock.PATCHELF}").delete()
        sysroot.linkSh()
    }

    private fun extract(apk: ByteArray, data: IntRange): List<String> {
        val files = mutableListOf<String>()
        TarArchiveInputStream(gunzip(apk, data)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val rel = safeRelative(entry.name)
                if (place(tar, entry, File(root, rel))) files += rel
            }
        }
        return files
    }

    /** Writes one archive entry; true when it is a file the package owns, not a directory. */
    private fun place(tar: TarArchiveInputStream, entry: TarArchiveEntry, target: File): Boolean {
        if (entry.isDirectory) return target.mkdirs().let { false }
        target.parentFile.mkdirs()
        Files.deleteIfExists(target.toPath())
        when {
            // An absolute target means the Alpine root, which is ours.
            entry.isSymbolicLink -> {
                val link = entry.linkName.let { if (it.startsWith("/")) File(root, it).path else it }
                Files.createSymbolicLink(target.toPath(), Paths.get(link))
            }
            // A copy keeps no mode of its own: binutils' ar, as and ld are hard links, 0755 in the entry.
            entry.isLink -> File(root, safeRelative(entry.linkName)).copyTo(target)
            entry.isFile -> target.outputStream().use { tar.copyTo(it) }
            else -> return false
        }
        if (!entry.isSymbolicLink && entry.mode and ANY_EXECUTE != 0) target.setExecutable(true, false)
        return true
    }

    /** Scripts name `/usr/bin/...` and programs `/lib/ld-musl...`; neither exists on Android. */
    private fun fixUp(files: List<File>) {
        val programs = mutableListOf<File>()
        for (file in files) {
            if (Files.isSymbolicLink(file.toPath()) || !file.isFile) continue
            when (kind(file)) {
                FileKind.SCRIPT -> fixShebang(file)
                FileKind.PROGRAM -> if (file != File(root, PATCHELF_BIN)) programs += file
                FileKind.OTHER -> Unit
            }
        }
        programs.chunked(PATCH_BATCH).forEach(patchInterpreters)
    }

    private fun fixShebang(file: File) {
        val text = file.readBytes()
        val eol = text.indexOf('\n'.code.toByte()).takeIf { it > 0 } ?: return
        val line = String(text, 0, eol)
        val interpreter = line.removePrefix("#!").trim().substringBefore(' ')
        val replacement =
            when {
                interpreter == "/usr/bin/env" -> "/system/bin/env"
                interpreter.startsWith("/") && File(root, interpreter).exists() -> File(root, interpreter).path
                else -> return
            }
        val fixed = line.replaceFirst(interpreter, replacement).toByteArray()
        file.writeBytes(fixed + text.copyOfRange(eol, text.size))
    }

    private fun recordedVersion(name: String): String? {
        val record = File(records, "packages/$name")
        return if (record.exists()) record.useLines { it.firstOrNull() } else null
    }

    private fun record(entry: IndexEntry, files: List<String>) {
        val record = File(records, "packages/${entry.name}").apply { parentFile.mkdirs() }
        record.writeText((listOf(stamp(entry)) + files).joinToString("\n"))
    }

    private fun forget(name: String) {
        val record = File(records, "packages/$name").takeIf { it.exists() } ?: return
        record.readLines().drop(1).reversed().forEach { File(root, it).delete() }
        record.delete()
    }

    private fun url(repo: String, file: String) = "$mirror/${lock.branch}/$repo/$ARCH/$file"

    companion object {
        const val MIRROR = "https://dl-cdn.alpinelinux.org/alpine"
        const val PATCHELF_BIN = "usr/bin/patchelf"
        const val SHARED = "shared libraries"
        const val OTHER = "everything else, npm globals included"
        private const val ARCH = "aarch64"
        private const val INDEX = "APKINDEX.tar.gz"
        private const val ANY_EXECUTE = 0b001_001_001
        private const val PATCH_BATCH = 200

        /** Packages downloading at once: the mirror's CDN gives each connection its own rate. */
        private const val PARALLEL_DOWNLOADS = 4
    }
}

/**
 * Runs [body] on each item, [threads] at a time. The first failure interrupts the rest and is
 * rethrown once they have ended, so none writes after the caller cleans up; [body] checks the flag.
 */
internal fun <T> inParallel(items: List<T>, threads: Int, body: (T) -> Unit) {
    if (items.isEmpty()) return
    val pool = Executors.newFixedThreadPool(minOf(threads, items.size))
    val futures = items.map { item -> pool.submit { body(item) } }
    try {
        futures.forEach { f ->
            try {
                f.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    } finally {
        pool.shutdownNow()
        pool.awaitTermination(STOP_WAIT_S, TimeUnit.SECONDS)
    }
}

private const val STOP_WAIT_S = 30L

/** A path inside the archive, or a [VerificationException] for one that would escape the root. */
fun safeRelative(name: String): String {
    val parts = name.trimEnd('/').split('/').filter { it.isNotEmpty() && it != "." }
    if (name.startsWith("/") || parts.any { it == ".." } || parts.isEmpty()) {
        throw VerificationException("unsafe path in package: $name")
    }
    return parts.joinToString("/")
}

/**
 * Runs patchelf through the loader, since patchelf itself is never patched. Each program then names
 * our loader, so the kernel starts it by itself (docs/packages.md).
 */
fun patchelf(sysroot: Sysroot, programs: List<File>) {
    val loader = sysroot.loader.path
    val patchelf = File(sysroot.root, PackageInstaller.PATCHELF_BIN).path
    val command = listOf(loader, patchelf, "--set-interpreter", loader)
    val process =
        ProcessBuilder(command + programs.map { it.path }).redirectErrorStream(true).apply {
            environment().clear()
            environment()["PATH"] = "/system/bin"
        }.start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { "patchelf failed: ${output.take(OUTPUT_TAIL)}" }
}

/** A change to how we patch programs reinstalls every package, as a new Alpine revision does. */
private fun stamp(entry: IndexEntry) = "${entry.version}+p$PATCH_REVISION"

/** Bytes of a package's regular files, from its record; links and missing files count nothing. */
private fun packageBytes(root: File, record: File): Long {
    if (!record.exists()) return 0
    return record.readLines().drop(1).sumOf { path ->
        val file = File(root, path).toPath()
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.size(file) else 0L
    }
}

private const val PATCH_REVISION = 5
private const val OUTPUT_TAIL = 2000
