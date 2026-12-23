package ink.partwright.sysroot

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Bytes from the network; the caller verifies them, so a fetcher only moves them. */
interface Fetcher {
    fun fetch(url: String): ByteArray

    /** Writes [url] to [to], continuing a partial file when the server allows; [onProgress] gets bytes so far. */
    fun download(url: String, to: File, onProgress: (Long) -> Unit)
}

/** A download that failed a check: a signature, a hash, a path that would leave the root. */
class VerificationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * HTTPS only, redirects only to [redirectHosts]: each caller names its exact hosts.
 */
class HttpsFetcher(
    private val redirectHosts: Set<String> = emptySet(),
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000
) : Fetcher {
    override fun fetch(url: String): ByteArray = open(url).inputStream.use { it.readBytes() }

    /** The first [bytes] of [url], by a range request: a file's header without the file. */
    fun head(url: String, bytes: Int): ByteArray = open(url, until = bytes - 1L).inputStream.use { input ->
        // A server that ignores the range sends the whole file: stop at [bytes] all the same.
        val out = ByteArray(bytes)
        var have = 0
        while (have < bytes) {
            val n = input.read(out, have, bytes - have)
            if (n < 0) break
            have += n
        }
        out.copyOf(have)
    }

    /** Continues a partial [to]: Android stops a job at 10 minutes, and the caller verifies the whole file. */
    override fun download(url: String, to: File, onProgress: (Long) -> Unit) {
        val have = to.length()
        val connection = open(url, from = have)
        val resumed = connection.responseCode == HttpURLConnection.HTTP_PARTIAL
        connection.inputStream.use { input ->
            FileOutputStream(to, resumed).use { output ->
                var total = if (resumed) have else 0L
                input.chunks { buffer, n ->
                    output.write(buffer, 0, n)
                    total += n
                    onProgress(total)
                }
            }
        }
    }

    private fun open(url: String, hops: Int = 0, from: Long = 0, until: Long? = null): HttpURLConnection {
        val parsed = URI(url).toURL()
        require(parsed.protocol == "https") { "refusing ${parsed.protocol}" }
        val connection =
            (parsed.openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                if (from > 0 || until != null) setRequestProperty("Range", "bytes=$from-${until ?: ""}")
            }
        val code = connection.responseCode
        if (code in REDIRECTS) {
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (hops >= MAX_REDIRECTS) throw IOException("$url: more than $MAX_REDIRECTS redirects")
            return open(redirectTarget(url, location, redirectHosts), hops + 1, from, until)
        }
        // The partial is already whole or the file changed; the plain request replaces it.
        if (code == RANGE_NOT_SATISFIABLE) {
            connection.disconnect()
            return open(url, hops, 0, until)
        }
        if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
            throw IOException(
                "${url.substringBefore('?')}: HTTP $code"
            )
        }
        return connection
    }
}

/** Where a redirect from [url] may go: HTTPS to one of [hosts]; the error names the host only. */
internal fun redirectTarget(url: String, location: String?, hosts: Set<String>): String {
    val target = location?.let { URI(url).resolve(it) } ?: throw IOException("$url: redirect without a Location")
    // The target's query is often a signed grant, so it stays out of the message.
    if (target.scheme != "https" || target.host !in hosts) {
        throw IOException("$url: redirect to ${target.scheme}://${target.host}, not allowed")
    }
    return target.toString()
}

private val REDIRECTS = setOf(301, 302, 303, 307, 308)
private const val MAX_REDIRECTS = 3
private const val RANGE_NOT_SATISFIABLE = 416

private const val CHUNK = 1 shl 20

/** Reads [this] to the end in 1 MiB chunks; the 300 MB binaries never sit in memory whole. */
fun java.io.InputStream.chunks(each: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(CHUNK)
    while (true) {
        val n = read(buffer)
        if (n < 0) return
        each(buffer, n)
    }
}
