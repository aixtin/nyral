package io.github.aixtin.nyral

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.tasks.TimerScheduler

/** 一次性提醒(2026-12-21)的纯逻辑: 入参归一化、槽位归属、早投递栅栏。 */
class TimerSchedulerOnceTest {
    private val zoneId = ZoneId.of("Asia/Shanghai")
    private val timeZone: TimeZone = TimeZone.getTimeZone(zoneId)

    private fun at(localDateTime: String): Long =
        LocalDateTime.parse(localDateTime).atZone(zoneId).toInstant().toEpochMilli()

    @Test
    fun modelCanPassPlainDateTime() {
        assertEquals("一次 2027-01-01 11:00", TimerScheduler.normalizeTrigger("2027-01-01 11:00"))
        assertEquals("一次 2027-01-01 11:00", TimerScheduler.normalizeTrigger("一次 2027-1-1 11:00"))
        assertEquals("一次 2027-01-01 11:00", TimerScheduler.normalizeTrigger("2027-01-01T11:00"))
        assertEquals("一次 2027-01-01 11:00:30", TimerScheduler.normalizeTrigger("2027/01/01 11:00:30"))
    }

    @Test
    fun dailyStillNormalizesAsBefore() {
        assertEquals("每天 09:00", TimerScheduler.normalizeTrigger("每天 09:00"))
        assertEquals("每天 09:00", TimerScheduler.normalizeTrigger("9:00"))
        assertFalse(TimerScheduler.isOnce("每天 09:00"))
    }

    @Test
    fun invalidInputIsRejectedNotGuessed() {
        assertNull(TimerScheduler.normalizeTrigger("2027-02-30 11:00"))   // 日期不存在
        assertNull(TimerScheduler.normalizeTrigger("2027-01-01 25:00"))
        assertNull(TimerScheduler.normalizeTrigger("下周五上午"))
        assertNull(TimerScheduler.normalizeTrigger(""))
        assertNull(TimerScheduler.normalizeTrigger("每天 25:00"))
    }

    @Test
    fun onceAtUsesLocalWallClock() {
        assertEquals(at("2027-01-01T11:00"), TimerScheduler.onceAt("一次 2027-01-01 11:00", timeZone))
        assertNull(TimerScheduler.onceAt("每天 09:00", timeZone))
        assertTrue(TimerScheduler.isOnce("一次 2027-01-01 11:00"))
    }

    @Test
    fun futureOnceHasNoDueSlotYet() {
        // 补跑和对账靠这个跳过还没到点的提醒, 不能把它当漏跑
        val now = at("2026-12-21T03:30")
        val cron = "一次 2027-01-01 11:00"
        // latestDueSlot 用系统时区, 测试机时区不定时只验相对关系
        val slot = TimerScheduler.onceAt(cron)!!
        assertEquals(0L, TimerScheduler.latestDueSlot(cron, slot - 60_000L))
        assertTrue(TimerScheduler.isEarlyDelivery(cron, slot - 60_000L))
        assertTrue(now < slot)
    }

    @Test
    fun dueOnceSlotIsItselfEvenLongAfter() {
        // 关机错过三天, 醒来补跑认领的还是原定那个槽位, 去重和"迟到多久"才对得上
        val cron = "一次 2027-01-01 11:00"
        val slot = TimerScheduler.onceAt(cron)!!
        assertEquals(slot, TimerScheduler.latestDueSlot(cron, slot))
        assertEquals(slot, TimerScheduler.latestDueSlot(cron, slot + 3L * 24 * 3600 * 1000))
        assertFalse(TimerScheduler.isEarlyDelivery(cron, slot))
    }

    @Test
    fun earlySlackMatchesDailyGate() {
        val cron = "一次 2027-01-01 11:00"
        val slot = TimerScheduler.onceAt(cron)!!
        assertFalse(TimerScheduler.isEarlyDelivery(cron, slot - TimerScheduler.EARLY_SLACK_MS))
        assertEquals(slot, TimerScheduler.latestDueSlot(cron, slot - TimerScheduler.EARLY_SLACK_MS))
    }

    @Test
    fun oncePartsRoundTrip() {
        val v = TimerScheduler.onceParts("一次 2027-01-01 11:00")!!
        assertEquals(listOf(2027, 1, 1, 11, 0, 0), v.toList())
        assertNull(TimerScheduler.onceParts("一次 2027-02-30 11:00"))
    }
}
