package io.github.aixtin.nyral

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import io.github.aixtin.nyral.debug.ObsEvent
import io.github.aixtin.nyral.settings.Agreements
import io.github.aixtin.nyral.tasks.TimerReconciler
import io.github.aixtin.nyral.tools.BgProcs
import io.github.aixtin.nyral.tools.ScriptRefs
import io.github.aixtin.nyral.tools.TermuxShell

/**
 * 发版前清理第二段钉住的两条线: 对账事件发不出具体日期时刻, 安全决策那一屏
 * 在英文界面下不剩中文。前者以前是真洞——一次性提醒的时间描述原样进上报字段,
 * 槽位、任务名和运行结果也都在; 后者是英文使用者在最要紧的一屏读不懂自己批什么。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class PrivacyAndConfirmTextTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun inLocale(tag: String): Context {
        val conf = Configuration(app.resources.configuration)
        conf.setLocale(Locale.forLanguageTag(tag))
        return app.createConfigurationContext(conf)
    }

    @Test fun scheduleKindKeepsTheCategoryAndDropsTheMoment() {
        assertEquals("once", TimerReconciler.scheduleKind("一次 2027-01-01 11:00"))
        assertEquals("daily", TimerReconciler.scheduleKind("每天 09:00"))
        assertEquals("invalid", TimerReconciler.scheduleKind("随便写的东西"))
        // 类别里不能带出任何数字, 否则又能拼回日期
        for (k in listOf("一次 2027-01-01 11:00", "每天 09:00"))
            assertFalse(TimerReconciler.scheduleKind(k).any { it.isDigit() })
    }

    @Test fun durationBucketsAreTooWideToReverse() {
        assertEquals("lt15m", TimerReconciler.durationBucket(60_000))
        assertEquals("lt1h", TimerReconciler.durationBucket(30 * 60_000))
        assertEquals("lt6h", TimerReconciler.durationBucket(3 * 3600_000))
        assertEquals("lt1d", TimerReconciler.durationBucket(20 * 3600_000))
        assertEquals("lt7d", TimerReconciler.durationBucket(3L * 24 * 3600_000))
        assertEquals("ge7d", TimerReconciler.durationBucket(30L * 24 * 3600_000))
        assertEquals("none", TimerReconciler.durationBucket(-1))
    }

    @Test fun oldQueuedEventsLoseTheirSensitiveFieldsBeforeSending() {
        // 升级那一刻队列里没发完的旧事件: 字段形态照旧版本写
        val old = """{"v":1,"kind":"timer_missed","why":"alarm_absent","ts":1,"k":{"task":"7","task_name":"去医院复查","cron":"一次 2027-01-01 11:00","slot":"01-01 11:00","lag_s":"3600","last_slot":"12-31 11:00","gap_h":"24","run_result":"提醒我带病历","run_start":"01-01 11:00","run_end":"01-01 11:02","stuck_s":"60","lane":"never_claimed"}}"""
        val out = ObsEvent.scrubLine(old)
        for (gone in listOf("去医院", "2027", "11:00", "病历", "cron", "slot", "lag_s", "run_result"))
            assertFalse("还留着 $gone: $out", out.contains(gone))
        // 诊断要的结论还在
        assertTrue(out.contains("timer_missed")); assertTrue(out.contains("never_claimed"))
        assertEquals("不是 JSON 的行原样留着", "不是 JSON 的行原样留着",
            ObsEvent.scrubLine("不是 JSON 的行原样留着"))
    }

    @Test fun confirmScreenSpeaksEnglish() {
        val en = inLocale("en")
        val texts = listOf(
            BgProcs.confirmNote(en, "static server", 5000, true, termux = true),
            BgProcs.confirmNote(en, "job", 0, false, termux = false),
            BgProcs.escalationWarning(en),
            TermuxShell.packageDefaultsNote(en, listOf("pkg install python")),
            ScriptRefs.displaySection(en, listOf(
                ScriptRefs.Ref("/data/data/com.termux/files/home/x.sh", null, ScriptRefs.Why.PRIVATE),
                ScriptRefs.Ref("/tmp/long.sh", "x".repeat(9000), clipped = true))),
            en.getString(R.string.sec_head_setup_resume),
            en.getString(R.string.sec_head_root_shell),
            en.getString(R.string.sec_task_footer),
            en.getString(R.string.sec_mcp_del, "srv", "http://x", 3),
        )
        for (t in texts) {
            assertTrue(t.isNotBlank())
            assertFalse("英文确认框里还有中文: $t", t.any { it in '一'..'鿿' })
        }
        // 变量顺序: 租约按上限写, 原报数只出现在括号里
        assertTrue(texts[0].contains("720 minutes")); assertTrue(texts[0].contains("5000"))
        assertTrue(texts[0].contains("static server"))
    }

    @Test fun confirmScreenStillSpeaksChinese() {
        val zh = inLocale("zh")
        val n = BgProcs.confirmNote(zh, "静态文件服务", 0, false, termux = true)
        assertTrue(n.contains("静态文件服务")); assertTrue(n.contains("120 分钟"))
        assertTrue(zh.getString(R.string.sec_head_setup_resume).contains("不会重装"))
        assertEquals(4, Agreements.POLICY_VERSION)
        // 升级合订本两份都在, 一次同意
        val both = Agreements.upgradeText(zh)
        assertTrue(both.contains("隐私政策")); assertTrue(both.contains("免责声明"))
        assertTrue(both.contains("RUN_COMMAND")); assertTrue(both.contains("Termux"))
    }
}
