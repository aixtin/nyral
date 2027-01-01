package io.github.aixtin.nyral

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.tasks.TimerScheduler

/** 每日 HH:mm 续期的自然日语义：跨 DST 仍守本地钟点，不累加固定 24 小时。 */
class TimerSchedulerDailyTest {
    private val zoneId = ZoneId.of("America/New_York")
    private val timeZone: TimeZone = TimeZone.getTimeZone(zoneId)

    private fun at(localDateTime: String): Long =
        LocalDateTime.parse(localDateTime).atZone(zoneId).toInstant().toEpochMilli()

    @Test
    fun springForwardKeepsWallClockAndUses23HourDay() {
        val anchor = at("2026-03-07T09:00")
        val next = TimerScheduler.nextDailyRunAt("每天 09:00", anchor, anchor, timeZone)

        assertEquals(at("2026-03-08T09:00"), next)
        assertEquals(23L * 60L * 60L * 1000L, next!! - anchor)
    }

    @Test
    fun fallBackKeepsWallClockAndUses25HourDay() {
        val anchor = at("2026-10-31T09:00")
        val next = TimerScheduler.nextDailyRunAt("每天 09:00", anchor, anchor, timeZone)

        assertEquals(at("2026-11-01T09:00"), next)
        assertEquals(25L * 60L * 60L * 1000L, next!! - anchor)
    }

    @Test
    fun missedDaysAdvanceByCalendarUntilAfterNow() {
        val anchor = at("2026-03-06T09:00")
        val now = at("2026-03-08T10:00")

        assertEquals(
            at("2026-03-09T09:00"),
            TimerScheduler.nextDailyRunAt("每天 09:00", anchor, now, timeZone)
        )
    }

    @Test
    fun springGapDoesNotMoveFollowingDays() {
        val anchor = at("2026-03-06T02:30")
        val now = at("2026-03-08T04:00")

        assertEquals(
            at("2026-03-09T02:30"),
            TimerScheduler.nextDailyRunAt("每天 02:30", anchor, now, timeZone)
        )
    }

    @Test
    fun invalidExpressionSafelyReturnsNull() {
        assertNull(TimerScheduler.nextDailyRunAt("无效表达式", at("2026-03-07T09:00"), 0L, timeZone))
    }
}
