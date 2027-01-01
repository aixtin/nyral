package io.github.aixtin.nyral

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.tasks.TimerRunTerminalGate

/** watchdog 与引擎回调的一次性终态门：无论顺序或并发如何，都只能有一个获胜者。 */
class TimerRunTerminalGateTest {

    @Test
    fun watchdogWinnerRejectsLateDoneAndError() {
        val gate = TimerRunTerminalGate()

        assertTrue(gate.tryFinish()) // watchdog
        assertFalse(gate.tryFinish()) // late onDone
        assertFalse(gate.tryFinish()) // late onError
    }

    @Test
    fun callbackWinnerRejectsWatchdogAndDuplicateCallback() {
        val gate = TimerRunTerminalGate()

        assertTrue(gate.tryFinish()) // onDone/onError
        assertFalse(gate.tryFinish()) // watchdog
        assertFalse(gate.tryFinish()) // duplicate terminal callback
    }

    @Test
    fun concurrentCompetitorsHaveExactlyOneWinner() {
        val competitorCount = 16
        val gate = TimerRunTerminalGate()
        val start = CountDownLatch(1)
        val winners = AtomicInteger(0)
        val threads = List(competitorCount) {
            Thread {
                start.await()
                if (gate.tryFinish()) winners.incrementAndGet()
            }.apply { start() }
        }

        start.countDown()
        threads.forEach {
            it.join(5_000L)
            assertFalse(it.isAlive)
        }
        assertEquals(1, winners.get())
    }
}
