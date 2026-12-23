package ink.partwright.sysroot

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal enum class FileKind { PROGRAM, SCRIPT, OTHER }

/** An ELF that names an interpreter, a `#!` script, or anything else. */
internal fun kind(file: File): FileKind {
    val head = file.inputStream().use { it.readNBytes(SHEBANG.size) }
    if (head.startsWith(SHEBANG)) return FileKind.SCRIPT
    return if (interpreter(file) != null) FileKind.PROGRAM else FileKind.OTHER
}

/** The path in an ELF's PT_INTERP; seeks, since patchelf moves the table and node is 100 MB. */
internal fun interpreter(file: File): String? = RandomAccessFile(file, "r").use { elf ->
    val head = ByteArray(ELF_HEADER)
    if (elf.length() < ELF_HEADER) return null
    elf.readFully(head)
    if (!head.startsWith(ELF_MAGIC) || head[ELF_CLASS] != ELF64) return null
    val phoff = le(head, PHOFF, Long.SIZE_BYTES)
    val phentsize = le(head, PHENTSIZE, 2).toInt()
    val table = ByteArray(le(head, PHNUM, 2).toInt() * phentsize)
    if (phoff + table.size > elf.length()) return null
    elf.seek(phoff)
    elf.readFully(table)
    val at = table.indices.step(phentsize.coerceAtLeast(1)).firstOrNull { le(table, it, Int.SIZE_BYTES) == PT_INTERP }
        ?: return null
    val offset = le(table, at + P_OFFSET, Long.SIZE_BYTES)
    val size = le(table, at + P_FILESZ, Long.SIZE_BYTES).toInt()
    if (offset + size > elf.length()) return null
    val path = ByteArray(size)
    elf.seek(offset)
    elf.readFully(path)
    String(path).trimEnd('\u0000')
}

private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size &&
    prefix.indices.all {
        this[it] == prefix[it]
    }

private fun le(b: ByteArray, at: Int, n: Int): Long =
    (0 until n).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and BYTE_MASK) shl (Byte.SIZE_BITS * i)) }

/** Bytes under [file], links not followed; an unreadable corner counts nothing. */
internal fun diskUsage(file: File): Long {
    if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0
    var total = 0L
    Files.walkFileTree(
        file.toPath(),
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(path: Path, e: IOException) = FileVisitResult.CONTINUE
        }
    )
    return total
}

private const val ELF_HEADER = 64
private val ELF_MAGIC = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
private val SHEBANG = "#!".toByteArray()
private const val ELF_CLASS = 4
private const val ELF64 = 2.toByte()
private const val PHOFF = 0x20
private const val PHENTSIZE = 0x36
private const val PHNUM = 0x38
private const val PT_INTERP = 3L
private const val P_OFFSET = 8
private const val P_FILESZ = 32
private const val BYTE_MASK = 0xffL
