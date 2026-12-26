package ink.partwright.sysroot

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream

class PackagesTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val root = Files.createTempDirectory("sysroot").toFile()
    private val sysroot = Sysroot(root, File(root, "unused"), { listOf("10.0.0.1") })
    private val patched = mutableListOf<String>()
    private val fetcher = MapFetcher()
    private val lock =
        PackageLock(
            "v9",
            mapOf(
                "git" to listOf(LockedPackage("main", "tool"), LockedPackage("main", "libx")),
                "node" to listOf(LockedPackage("main", "libx")),
                "java" to listOf(LockedPackage("main", "jdk"), LockedPackage("main", "ca"))
            )
        )

    private fun installer(trust: AlpineTrust = AlpineTrust(mapOf("test.rsa.pub" to keys.public))) =
        PackageInstaller(sysroot, lock, trust, fetcher, patchInterpreters = { batch ->
            patched +=
                batch.map {
                    it.relativeTo(root).path
                }
        }, mirror = "https://m")

    private fun publish(tamper: Boolean = false, vararg packages: Pair<String, Map<String, Entry>>) {
        val records =
            packages.map { (name, files) ->
                val apk = apk(name, "1.0-r0", files, tamper)
                fetcher.files["https://m/v9/main/aarch64/$name-1.0-r0.apk"] = apk.bytes
                "C:Q1${Base64.getEncoder().encodeToString(apk.controlSha1)}\nP:$name\nV:1.0-r0\nS:${apk.bytes.size}\n"
            }
        fetcher.files["https://m/v9/main/aarch64/APKINDEX.tar.gz"] = index(records.joinToString("\n"))
    }

    private val toolFiles =
        mapOf(
            "usr/bin/tool" to Entry.File(fakeElf(interpreter = true), executable = true),
            "usr/bin/plain" to Entry.File(fakeElf(interpreter = false), executable = true),
            "usr/bin/script" to Entry.File("#!/usr/bin/env node\nconsole.log(1)\n".toByteArray(), executable = true),
            "usr/bin/own" to Entry.File("#!/usr/bin/tool -x\n".toByteArray(), executable = true),
            "usr/bin/alias" to Entry.Link("/usr/bin/tool"),
            "usr/bin/twin" to Entry.HardLink("usr/bin/tool")
        )
    private val libFiles =
        mapOf("usr/lib/libx.so.1.0" to Entry.File(byteArrayOf(1)), "usr/lib/libx.so.1" to Entry.Link("libx.so.1.0"))

    @Test
    fun `install checks the chain, maps the root and gives programs our loader`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git"))
        assertEquals(setOf("git"), installer().installed())
        assertEquals(listOf("usr/bin/tool", "usr/bin/twin"), patched)
        assertEquals("#!/system/bin/env node", File(root, "usr/bin/script").readLines().first())
        assertEquals("#!${File(root, "usr/bin/tool")} -x", File(root, "usr/bin/own").readLines().first())
        assertEquals(
            File(root, "usr/bin/tool").path,
            Files.readSymbolicLink(File(root, "usr/bin/alias").toPath()).toString()
        )
        assertContentEquals(byteArrayOf(1), File(root, "usr/lib/libx.so.1").readBytes())
        assertTrue(File(root, "usr/bin/tool").canExecute())
        assertTrue(File(root, "usr/bin/twin").canExecute(), "a hard link keeps its entry's mode")
    }

    @Test
    fun `zsh finds its functions in the tree, not in usr`() {
        assertEquals(null, sysroot.environment()["FPATH"])
        listOf("usr/share/zsh/site-functions", "usr/share/zsh/functions/Zle").forEach { File(root, it).mkdirs() }
        assertEquals(
            listOf("usr/share/zsh/site-functions", "usr/share/zsh/functions/Zle").joinToString(":") {
                File(root, it).path
            },
            sysroot.environment()["FPATH"]
        )
    }

    @Test
    fun `a current package is not downloaded again`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git"))
        fetcher.downloads.clear()
        installer().install(setOf("git", "node"))
        assertEquals(emptyList(), fetcher.downloads)
        assertEquals(setOf("git", "node"), installer().installed())
    }

    @Test
    fun `an install cut off before patching is finished by the retry`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        val apk = "https://m/v9/main/aarch64/libx-1.0-r0.apk"
        val published = fetcher.files.getValue(apk)
        fetcher.files.remove(apk)
        assertFails { installer().install(setOf("git")) }
        assertEquals(emptyList(), patched)
        fetcher.files[apk] = published
        installer().install(setOf("git"))
        assertEquals(listOf("usr/bin/tool", "usr/bin/twin"), patched)
        assertEquals("#!/system/bin/env node", File(root, "usr/bin/script").readLines().first())
    }

    @Test
    fun `a forced install downloads current packages again`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git"))
        fetcher.downloads.clear()
        installer().install(setOf("git"), force = true)
        assertEquals(2, fetcher.downloads.size)
    }

    private fun patchedInstaller() = PackageInstaller(
        sysroot,
        lock,
        AlpineTrust(mapOf("test.rsa.pub" to keys.public)),
        fetcher,
        patchInterpreters = { batch -> batch.forEach { it.writeBytes(fakeElf(true, sysroot.loader.path)) } },
        mirror = "https://m"
    )

    @Test
    fun `a tool whose programs name our loader has no problems`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        patchedInstaller().install(setOf("git"))
        assertEquals(emptyList(), patchedInstaller().problems())
    }

    @Test
    fun `a program never patched is a problem`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git"))
        assertEquals(listOf(PackageProblem("git", PackageFault.NOT_PATCHED, "usr/bin/tool")), installer().problems())
    }

    @Test
    fun `a deleted program and a lost record are problems`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        patchedInstaller().install(setOf("git"))
        File(root, "usr/bin/plain").delete()
        assertEquals(listOf(PackageFault.MISSING_FILE), patchedInstaller().problems().map { it.fault })
        File(root, "var/lib/sysroot/packages/tool").delete()
        assertEquals(listOf(PackageFault.MISSING_PACKAGE), patchedInstaller().problems().map { it.fault })
    }

    @Test
    fun `a cancel between packages records nothing`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        var calls = 0
        assertFailsWith<IllegalStateException> {
            patchedInstaller().install(setOf("git")) { _, _ -> check(++calls < 2) }
        }
        assertEquals(emptySet(), patchedInstaller().installed())
        assertFalse(File(root, "var/lib/sysroot/packages/tool").exists())
    }

    @Test
    fun `a data segment that does not match lands nothing`() {
        publish(true, "tool" to toolFiles, "libx" to libFiles)
        assertFailsWith<VerificationException> { installer().install(setOf("git")) }
        assertFalse(File(root, "usr/bin/tool").exists())
        assertEquals(emptySet(), installer().installed())
    }

    @Test
    fun `an index signed by another key is refused`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        val stranger = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        assertFailsWith<VerificationException> {
            installer(AlpineTrust(mapOf("test.rsa.pub" to stranger))).install(setOf("git"))
        }
    }

    @Test
    fun `a path out of the root is refused`() {
        publish(false, "tool" to mapOf("../escape" to Entry.File(byteArrayOf(1))), "libx" to libFiles)
        assertFailsWith<VerificationException> { installer().install(setOf("git")) }
        assertFalse(File(root.parentFile, "escape").exists())
    }

    @Test
    fun `removing a tool keeps what another still needs`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git", "node"))
        installer().remove("git")
        assertFalse(File(root, "usr/bin/tool").exists())
        assertTrue(File(root, "usr/lib/libx.so.1.0").exists())
        installer().remove("node")
        assertFalse(File(root, "usr/lib/libx.so.1.0").exists())
        assertEquals(emptySet(), installer().installed())
    }

    @Test
    fun `usage counts a shared package once, under shared libraries`() {
        publish(false, "tool" to toolFiles, "libx" to libFiles)
        installer().install(setOf("git", "node"))
        val rows = installer().usage().associate { it.label to it.bytes }

        fun onDisk(files: Map<String, Entry>) =
            files.filterValues { it !is Entry.Link }.keys.sumOf { File(root, it).length() }
        assertEquals(onDisk(toolFiles), rows.getValue("git"))
        assertEquals(0L, rows.getValue("node"))
        assertEquals(onDisk(libFiles), rows.getValue(PackageInstaller.SHARED))
    }

    private fun index(text: String): ByteArray {
        val unsigned = gzip(tar(mapOf("APKINDEX" to Entry.File(text.toByteArray())), cut = false))
        val signature = Signature.getInstance("SHA1withRSA").apply { initSign(keys.private) }
        signature.update(unsigned)
        return gzip(tar(mapOf(".SIGN.RSA.test.rsa.pub" to Entry.File(signature.sign())), cut = true)) + unsigned
    }

    private class Apk(val bytes: ByteArray, val controlSha1: ByteArray)

    private fun apk(name: String, version: String, files: Map<String, Entry>, tamper: Boolean): Apk {
        val data = gzip(tar(files, cut = false))
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val info = "pkgname = $name\npkgver = $version\ndatahash = $hash\n"
        val control = gzip(tar(mapOf(".PKGINFO" to Entry.File(info.toByteArray())), cut = true))
        val shipped =
            if (tamper) {
                gzip(
                    tar(files + ("usr/bin/extra" to Entry.File(byteArrayOf(2))), cut = false)
                )
            } else {
                data
            }
        val sign = gzip(tar(mapOf(".SIGN.RSA.test.rsa.pub" to Entry.File(byteArrayOf(0))), cut = true))
        return Apk(sign + control + shipped, MessageDigest.getInstance("SHA-1").digest(control))
    }
}

private sealed interface Entry {
    class File(val bytes: ByteArray, val executable: Boolean = false) : Entry

    class Link(val target: String) : Entry

    class HardLink(val target: String) : Entry
}

/** A tar like apk writes it; [cut] drops the end-of-archive blocks, as apk does for its first segments. */
private fun tar(files: Map<String, Entry>, cut: Boolean): ByteArray {
    val out = ByteArrayOutputStream()
    var end = 0L
    TarArchiveOutputStream(out).use { tar ->
        for ((name, entry) in files) end += put(tar, name, entry)
    }
    return if (cut) out.toByteArray().copyOf(end.toInt()) else out.toByteArray()
}

private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also {
    GZIPOutputStream(it).use { z -> z.write(bytes) }
}.toByteArray()

/** Writes one entry; returns the bytes it takes, header and padded data. */
private fun put(tar: TarArchiveOutputStream, name: String, entry: Entry): Long {
    val header =
        when (entry) {
            is Entry.File ->
                TarArchiveEntry(name).apply {
                    size = entry.bytes.size.toLong()
                    mode = if (entry.executable) "100755".toInt(8) else "100644".toInt(8)
                }
            is Entry.Link -> TarArchiveEntry(name, TarArchiveEntry.LF_SYMLINK).apply { linkName = entry.target }
            is Entry.HardLink ->
                TarArchiveEntry(name, TarArchiveEntry.LF_LINK).apply {
                    linkName = entry.target
                    mode = "100755".toInt(8)
                }
        }
    tar.putArchiveEntry(header)
    if (entry is Entry.File) tar.write(entry.bytes)
    tar.closeArchiveEntry()
    return 512 + (header.size + 511) / 512 * 512
}

/** The 64-byte header and one program header an ELF loader reads first. */
internal fun fakeElf(interpreter: Boolean, named: String = "/lib/ld-musl-aarch64.so.1"): ByteArray =
    ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1))
        putLong(0x20, 64)
        putShort(0x36, 56)
        putShort(0x38, 1)
        putInt(64, if (interpreter) 3 else 1)
        putLong(64 + 8, 120)
        putLong(64 + 32, named.length + 1L)
        position(120)
        put(named.toByteArray())
    }.array()

private class MapFetcher : Fetcher {
    val files = mutableMapOf<String, ByteArray>()

    // The installer downloads on several threads.
    val downloads = CopyOnWriteArrayList<String>()

    override fun fetch(url: String) = files[url] ?: error("404 $url")

    override fun download(url: String, to: File, onProgress: (Long) -> Unit) {
        downloads += url
        to.writeBytes(fetch(url))
    }
}
