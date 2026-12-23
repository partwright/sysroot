package ink.partwright.sysroot

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The first thing keeping [group] from running, from its [records]; reads only. */
internal fun problem(group: String, lock: PackageLock, records: File, root: File, loader: String): PackageProblem? {
    for (p in lock.groups[group].orEmpty()) {
        val record = File(records, "packages/${p.name}")
        if (!record.exists()) return PackageProblem(group, PackageFault.MISSING_PACKAGE, p.name)
        record.readLines().drop(1).firstNotNullOfOrNull { fault(group, root, loader, it) }?.let { return it }
    }
    return null
}

private fun fault(group: String, root: File, loader: String, path: String): PackageProblem? {
    val file = File(root, path)
    if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        // pip and friends rewrite their own trees; only what the loader and PATH reach is ours to vouch for.
        val reached = File(path).parent in LOADED_DIRS
        return if (reached) PackageProblem(group, PackageFault.MISSING_FILE, path) else null
    }
    val program = Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.canExecute()
    if (!program || path == PackageInstaller.PATCHELF_BIN) return null
    val named = interpreter(file) ?: return null
    return if (named == loader) null else PackageProblem(group, PackageFault.NOT_PATCHED, path)
}

private val LOADED_DIRS = setOf("bin", "sbin", "lib", "usr/bin", "usr/sbin", "usr/lib")
