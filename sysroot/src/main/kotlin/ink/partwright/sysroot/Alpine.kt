package ink.partwright.sysroot

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

/** One package as Alpine's signed index lists it; [controlSha1] vouches for the package's control segment. */
data class IndexEntry(
    val name: String,
    val version: String,
    val size: Long,
    val controlSha1: ByteArray
)

/**
 * Alpine's v2 trust chain (docs/packages.md): an RSA signature over the index, the index's SHA-1 of each
 * package's control segment, and the control segment's SHA-256 of the data segment.
 */
class AlpineTrust(private val keys: Map<String, PublicKey>) {
    /** The entries of a verified `APKINDEX.tar.gz`, by package name. */
    fun index(bytes: ByteArray): Map<String, IndexEntry> {
        val members = gzipMembers(bytes)
        if (members.size < 2) throw VerificationException("index is not signed")
        checkSignature(members[0], bytes, members[1].first until bytes.size)
        val text = tarEntries(gunzip(bytes, members[1]))["APKINDEX"] ?: throw VerificationException("no APKINDEX")
        return parseIndex(String(text)).associateBy { it.name }
    }

    /** The data segment's range in a package that matches [entry], or a [VerificationException]. */
    fun dataSegment(entry: IndexEntry, apk: ByteArray): IntRange {
        val members = gzipMembers(apk)
        if (members.size != APK_SEGMENTS) throw VerificationException("${entry.name}: ${members.size} segments")
        val (_, control, data) = members
        if (!digest(SHA1, apk, control).contentEquals(entry.controlSha1)) {
            throw VerificationException("${entry.name}: control segment does not match the index")
        }
        val info =
            tarEntries(gunzip(apk, control))[PKGINFO] ?: throw VerificationException("${entry.name}: no .PKGINFO")
        val fields = String(info).lines().mapNotNull { it.split(" = ", limit = 2).takeIf { p -> p.size == 2 } }
        val get = { key: String -> fields.firstOrNull { it[0] == key }?.get(1) }
        if (get("pkgname") != entry.name || get("pkgver") != entry.version) {
            throw VerificationException("${entry.name}: .PKGINFO names ${get("pkgname")} ${get("pkgver")}")
        }
        val dataHash = get("datahash") ?: throw VerificationException("${entry.name}: no datahash")
        if (hex(digest(SHA256, apk, data)) != dataHash) throw VerificationException("${entry.name}: data hash")
        return data
    }

    private fun checkSignature(member: IntRange, bytes: ByteArray, signed: IntRange) {
        val (name, signature) =
            tarEntries(gunzip(bytes, member)).entries.firstOrNull { it.key.startsWith(SIGN_PREFIX) }
                ?: throw VerificationException("index has no signature")
        val (algorithm, keyName) =
            when {
                name.startsWith("$SIGN_PREFIX$RSA256") -> "SHA256withRSA" to name.removePrefix("$SIGN_PREFIX$RSA256")
                else -> "SHA1withRSA" to name.removePrefix("$SIGN_PREFIX$RSA")
            }
        val key = keys[keyName] ?: throw VerificationException("index signed by unknown key $keyName")
        val verifier = Signature.getInstance(algorithm).apply { initVerify(key) }
        verifier.update(bytes, signed.first, signed.last - signed.first + 1)
        if (!verifier.verify(signature)) throw VerificationException("index signature does not verify")
    }

    companion object {
        /** Keys as committed beside the lock: PEM `PUBLIC KEY`, named as Alpine names them. */
        fun fromPem(pems: Map<String, String>): AlpineTrust = AlpineTrust(
            pems.mapValues { (_, pem) ->
                val der =
                    Base64.getMimeDecoder().decode(
                        pem.lines().filterNot { it.startsWith("-----") }.joinToString("")
                    )
                KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
            }
        )
    }
}

internal fun parseIndex(text: String): List<IndexEntry> = text.split("\n\n").mapNotNull { record ->
    val f = record.lines().filter { it.length > 2 && it[1] == ':' }.associate { it[0] to it.substring(2) }
    val checksum = f['C']?.takeIf { it.startsWith("Q1") } ?: return@mapNotNull null
    IndexEntry(
        name = f['P'] ?: return@mapNotNull null,
        version = f['V'] ?: return@mapNotNull null,
        size = f['S']?.toLongOrNull() ?: 0,
        controlSha1 = Base64.getDecoder().decode(checksum.removePrefix("Q1"))
    )
}

/** Byte ranges of the concatenated gzip members in [data]; an apk is three, an index two. */
internal fun gzipMembers(data: ByteArray): List<IntRange> {
    val members = mutableListOf<IntRange>()
    var start = 0
    while (start < data.size) {
        val isGzip =
            data.size - start > GZIP_HEADER &&
                data[start] == GZIP_MAGIC_1 && data[start + 1] == GZIP_MAGIC_2 && data[start + 2] == DEFLATE
        if (!isGzip) throw VerificationException("not gzip at byte $start")
        val end = memberEnd(data, start)
        members += start until end
        start = end
    }
    return members
}

private fun memberEnd(data: ByteArray, start: Int): Int {
    val flags = data[start + GZIP_FLAGS].toInt()
    var p = start + GZIP_HEADER
    if (flags and FEXTRA != 0) {
        p += 2 + (data[p].toInt() and BYTE or ((data[p + 1].toInt() and BYTE) shl Byte.SIZE_BITS))
    }
    if (flags and FNAME != 0) p = data.indexOfZero(p) + 1
    if (flags and FCOMMENT != 0) p = data.indexOfZero(p) + 1
    if (flags and FHCRC != 0) p += 2
    val inflater = Inflater(true)
    try {
        inflater.setInput(data, p, data.size - p)
        val sink = ByteArray(SINK)
        while (!inflater.finished()) {
            if (inflater.inflate(sink) == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                throw VerificationException("truncated gzip member at byte $start")
            }
        }
        return data.size - inflater.remaining + GZIP_TRAILER
    } finally {
        inflater.end()
    }
}

private fun ByteArray.indexOfZero(from: Int): Int = (from until size).first { this[it] == 0.toByte() }

internal fun gunzip(data: ByteArray, member: IntRange): InputStream =
    GZIPInputStream(ByteArrayInputStream(data, member.first, member.last - member.first + 1))

/** Small tar segments (signature, control, index) as name to bytes; an apk cuts their end blocks. */
private fun tarEntries(input: InputStream): Map<String, ByteArray> = TarArchiveInputStream(input).use { tar ->
    generateSequence { nextOrNull(tar) }.associate { it.name to tar.readBytes() }
}

// A cut end block reads as the end.
private fun nextOrNull(tar: TarArchiveInputStream) = try {
    tar.nextEntry
} catch (_: IOException) {
    null
}

private fun digest(algorithm: String, data: ByteArray, range: IntRange): ByteArray =
    MessageDigest.getInstance(algorithm).apply {
        update(data, range.first, range.last - range.first + 1)
    }.digest()

internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

private const val APK_SEGMENTS = 3
private const val PKGINFO = ".PKGINFO"
private const val SIGN_PREFIX = ".SIGN."
private const val RSA = "RSA."
private const val RSA256 = "RSA256."
private const val SHA1 = "SHA-1"
private const val SHA256 = "SHA-256"
private const val GZIP_MAGIC_1 = 0x1f.toByte()
private const val GZIP_MAGIC_2 = 0x8b.toByte()
private const val DEFLATE = 8.toByte()
private const val GZIP_FLAGS = 3
private const val GZIP_HEADER = 10
private const val GZIP_TRAILER = 8
private const val FHCRC = 2
private const val FEXTRA = 4
private const val FNAME = 8
private const val FCOMMENT = 16
private const val BYTE = 0xff
private const val SINK = 1 shl 16

/** Alpine's signing keys for aarch64, as Alpine names them, shipped in this library's resources. */
object AlpineKeys {
    fun trust(): AlpineTrust = AlpineTrust.fromPem(
        resource("keys/index").lines().filter(String::isNotBlank).associateWith { resource("keys/$it") }
    )

    private fun resource(name: String): String = checkNotNull(
        AlpineKeys::class.java.getResourceAsStream(name)
    ) { "missing resource $name" }.use { String(it.readBytes()) }
}
