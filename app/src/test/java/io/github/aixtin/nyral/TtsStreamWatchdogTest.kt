package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.touch
import io.github.aixtin.nyral.memory.add

/** 流式朗读看门狗的纯逻辑测试：活动会续命、超过阈值只判死一次、停止后不再回调 */
class TtsStreamWatchdogTest {

    private companion object {
        const val DEAD_AFTER = 75_000L
        const val SERVER_PING_MS = 25_000L
        const val PING_ROUNDS = 40
        const val TOUCH_JUST_IN_TIME = DEAD_AFTER - 1
        const val MUCH_LATER = 10 * DEAD_AFTER
    }

    private class Harness {
        var now = 0L
        val dead = mutableListOf<Long>()
        val watchdog = TtsStreamWatchdog(
            deadAfterMs = DEAD_AFTER,
            now = { now },
            onDead = { dead.add(it) },
        )
    }

    @Test
    fun `connection stays alive while frames keep arriving`() {
        val h = Harness()
        repeat(PING_ROUNDS) { i ->
            h.now = i * SERVER_PING_MS
            h.watchdog.touch()
            h.watchdog.check()
        }
        assertTrue(h.dead.isEmpty())
    }

    @Test
    fun `silent connection is reported dead exactly at threshold`() {
        val h = Harness()
        h.now = DEAD_AFTER - 1
        h.watchdog.check()
        assertTrue(h.dead.isEmpty())
        h.now = DEAD_AFTER
        h.watchdog.check()
        assertEquals(listOf(DEAD_AFTER), h.dead)
    }

    @Test
    fun `death is reported only once`() {
        val h = Harness()
        h.now = DEAD_AFTER
        h.watchdog.check()
        h.now = MUCH_LATER
        h.watchdog.check()
        assertEquals(listOf(DEAD_AFTER), h.dead)
    }

    @Test
    fun `activity during a period restarts the idle timer`() {
        val h = Harness()
        h.now = TOUCH_JUST_IN_TIME
        h.watchdog.check()
        h.watchdog.touch()
        h.now = 2 * TOUCH_JUST_IN_TIME
        h.watchdog.check()
        assertTrue(h.dead.isEmpty())
        h.now = TOUCH_JUST_IN_TIME + DEAD_AFTER
        h.watchdog.check()
        assertEquals(listOf(DEAD_AFTER), h.dead)
    }

    @Test
    fun `stopped watchdog never reports death`() {
        val h = Harness()
        h.watchdog.stop()
        h.now = MUCH_LATER
        h.watchdog.check()
        assertTrue(h.dead.isEmpty())
    }
}
