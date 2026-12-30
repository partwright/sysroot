package ink.partwright.sysroot

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ZoneFileTest {
    private val now = Instant.parse("2026-12-23T02:26:00Z")

    private fun tz(zone: String) = posixZone(ZoneId.of(zone), now)

    @Test
    fun `a zone with daylight saving carries both offsets and this year's rule`() {
        assertEquals("<+01>-1<+02>,M3.5.0,M10.5.0/3", tz("Europe/Berlin"))
        assertEquals("<-05>5<-04>,M3.2.0,M11.1.0", tz("America/New_York"))
    }

    @Test
    fun `the southern summer starts late in the year`() {
        assertEquals("<+10>-10<+11>,M10.1.0,M4.1.0/3", tz("Australia/Sydney"))
    }

    @Test
    fun `a zone without daylight saving is its offset alone, minutes included`() {
        assertEquals("<+0530>-5:30", tz("Asia/Kolkata"))
        assertEquals("<+00>0", tz("UTC"))
        assertEquals("<-03>3", tz("America/Sao_Paulo"))
    }

    @Test
    fun `the file is one standard offset twice, then the rule`() {
        val block = "TZif2".toByteArray() + ByteArray(15) +
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 4) +
            // 3600 seconds, not daylight, designation 0.
            byteArrayOf(0, 0, 14, 16, 0, 0) + "+01".toByteArray() + 0
        val rule = "\n<+01>-1<+02>,M3.5.0,M10.5.0/3\n".toByteArray()
        assertContentEquals(block + block + rule, zoneFile(ZoneId.of("Europe/Berlin"), now))
    }
}
