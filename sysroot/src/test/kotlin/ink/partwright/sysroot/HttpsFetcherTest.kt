package ink.partwright.sysroot

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class HttpsFetcherTest {
    private val from = "https://github.com/o/r/releases/download/v1/a.tar.gz"
    private val cdn = setOf("release-assets.githubusercontent.com")

    @Test
    fun `a redirect to a named host is followed`() {
        val to = "https://release-assets.githubusercontent.com/x?sig=abc"
        assertEquals(to, redirectTarget(from, to, cdn))
    }

    @Test
    fun `a redirect to any other host is refused without its signed query`() {
        val e = assertFailsWith<IOException> { redirectTarget(from, "https://evil.example/x?sig=abc", cdn) }
        assertFalse("sig=abc" in e.message.orEmpty())
        val cdnUrl = "https://release-assets.githubusercontent.com/x"
        assertFailsWith<IOException> { redirectTarget(from, cdnUrl, emptySet()) }
    }

    @Test
    fun `a redirect to plain http is refused even to a named host`() {
        assertFailsWith<IOException> { redirectTarget(from, "http://release-assets.githubusercontent.com/x", cdn) }
    }
}
