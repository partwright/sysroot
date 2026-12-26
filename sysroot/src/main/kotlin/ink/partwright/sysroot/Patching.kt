package ink.partwright.sysroot

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Gives our loader to each program directly in the sysroot's `patchFolders` that names musl's stock
 * one, which Android lacks: a static program's exec of it bypasses our musl (docs/android.md). Call
 * it after [Sysroot.prepare], before a session. Returns what failed, by file; nothing happens before
 * patchelf is installed.
 */
fun Sysroot.patchPrograms(patchInterpreters: (List<File>) -> Unit = { patchelf(this, it) }): Map<File, String> =
    synchronized(this) {
        if (!File(root, PackageInstaller.PATCHELF_BIN).exists()) return emptyMap()
        val programs = patchFolders().distinct().flatMap { it.listFiles().orEmpty().sortedBy(File::getName) }
        programs.mapNotNull { file ->
            try {
                if (namesStockLoader(file)) patch(file, patchInterpreters)
                null
            } catch (e: IOException) {
                file to e.toString()
            } catch (e: IllegalStateException) {
                file to e.toString()
            }
        }.toMap()
    }

private fun namesStockLoader(file: File): Boolean =
    !Files.isSymbolicLink(file.toPath()) && file.isFile && file.canExecute() && interpreter(file) == STOCK_LOADER

// A copy, renamed into place: the program may be running, and patchelf writes over its file.
private fun patch(file: File, patchInterpreters: (List<File>) -> Unit) {
    val part = File(file.parentFile, ".${file.name}.part")
    try {
        Files.copy(
            file.toPath(),
            part.toPath(),
            StandardCopyOption.COPY_ATTRIBUTES,
            StandardCopyOption.REPLACE_EXISTING
        )
        patchInterpreters(listOf(part))
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    } finally {
        part.delete()
    }
}

/** What every musl program for arm64 names until it is patched. */
private const val STOCK_LOADER = "/lib/ld-musl-aarch64.so.1"
