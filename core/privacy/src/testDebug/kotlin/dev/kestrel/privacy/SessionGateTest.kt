package dev.kestrel.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The guard of an evaluation session's storage (main spec 22.9.1; review I1 of plan 8C's Task 12). */
class SessionGateTest {
    // A use in flight when the close starts runs to its end before the close returns, and no use starts after it, so
    // that nothing touches the file or a key while the close deletes them.
    @Test
    fun aCloseWaitsForTheUseInFlightAndRefusesEveryLaterUse() {
        val gate = SessionGate()
        val inside = CountDownLatch(1)
        val finish = CountDownLatch(1)
        var used = false
        val round = thread {
            gate.using {
                inside.countDown()
                finish.await(DEADLINE, TimeUnit.SECONDS)
                used = true
            }
        }
        assertTrue(inside.await(DEADLINE, TimeUnit.SECONDS))
        var usedWhenClosed = false
        val closer = thread {
            gate.close()
            usedWhenClosed = used
        }
        waitUntil { gate.closed }

        assertTrue(closer.isAlive)
        assertThrows(IllegalStateException::class.java) { gate.using { } }
        finish.countDown()
        round.join(DEADLINE * 1000)
        closer.join(DEADLINE * 1000)

        assertFalse(closer.isAlive)
        assertTrue(usedWhenClosed)
        assertThrows(IllegalStateException::class.java) { gate.ensureOpen() }
    }

    // A use that fails still leaves the gate, so that a close never waits for it.
    @Test
    fun aFailedUseLeavesTheGate() {
        val gate = SessionGate()

        assertThrows(IllegalArgumentException::class.java) { gate.using { throw IllegalArgumentException("failed") } }
        val closer = thread { gate.close() }
        closer.join(DEADLINE * 1000)

        assertFalse(closer.isAlive)
        assertTrue(gate.closed)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(DEADLINE)
        while (!condition()) {
            check(System.nanoTime() < end) { "The condition did not hold in time" }
            Thread.yield()
        }
    }

    private companion object {
        const val DEADLINE = 10L
    }
}
