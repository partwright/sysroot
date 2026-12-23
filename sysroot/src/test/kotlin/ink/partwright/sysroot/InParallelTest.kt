package ink.partwright.sysroot

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InParallelTest {
    @Test
    fun `items overlap and each runs once`() {
        val started = CountDownLatch(2)
        val seen = ConcurrentHashMap.newKeySet<Int>()
        inParallel(listOf(1, 2, 3), threads = 2) { i ->
            seen += i
            started.countDown()
            // Two at once or this waits out its timeout and fails the overlap check.
            check(started.await(5, TimeUnit.SECONDS)) { "items ran one at a time" }
        }
        assertEquals(setOf(1, 2, 3), seen)
    }

    @Test
    fun `a failure interrupts the rest and is rethrown after they end`() {
        val sibling = AtomicBoolean(false)
        val running = CountDownLatch(1)
        assertFailsWith<IllegalStateException> {
            inParallel(listOf(0, 1), threads = 2) { i ->
                if (i == 1) {
                    try {
                        running.countDown()
                        Thread.sleep(10_000)
                    } catch (_: InterruptedException) {
                        sibling.set(true)
                    }
                } else {
                    running.await()
                    error("download failed")
                }
            }
        }
        assertTrue(sibling.get())
    }
}
