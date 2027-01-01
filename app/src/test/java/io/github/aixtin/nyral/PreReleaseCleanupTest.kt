package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import android.app.Application
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.DownloadWatch
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.LocalEngine.toolRegistry
import io.github.aixtin.nyral.tools.BgProcs
import io.github.aixtin.nyral.tools.TermuxSetup
import io.github.aixtin.nyral.tools.TermuxShell
import io.github.aixtin.nyral.tools.ToolExecutor

/**
 * 发版前清理钉住的几条线: 静默预授权不看门禁档位、剪贴板没成也不能丢步骤、
 * 后台识别连脚本文件一起看、杀进程组用实测组号、schema 跟合法调用形态对得上。
 * 真机才验得了的(现装续走、巡逻真杀)不在这儿装样子, 只测纯判定。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], qualifiers = "zh")
class PreReleaseCleanupTest {
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun silentPreauthIsItsOwnGate() {
        val none = emptySet<String>()
        // 没勾的危险工具一律拒: 这条判定根本不收档位参数, 放行档和确认票据都绕不过
        assertTrue(ToolExecutor.silentDenied("sh_run", "sh_run", """{"script":"id"}""", none))
        assertTrue(ToolExecutor.silentDenied("browser:click", "browser", "{}", none))
        assertTrue(ToolExecutor.silentDenied("ssh_run:add_config", "ssh_run", "{}", none))
        // 勾了就放行, 复合键和裸名都认
        assertFalse(ToolExecutor.silentDenied("sh_run", "sh_run", "{}", setOf("sh_run")))
        assertFalse(ToolExecutor.silentDenied("browser:click", "browser", "{}", setOf("browser:click")))
        // 非危险工具不归这道闸管
        assertFalse(ToolExecutor.silentDenied("memory_search", "memory_search", "x", none))
        assertFalse(ToolExecutor.silentDenied("browser:scan", "browser", "{}", none))
        // 能证明只读的 ssh 查询是唯一例外, 写操作和拼接写法照样要授权
        assertFalse(ToolExecutor.silentDenied("ssh_run", "ssh_run", "vps:ls -la /tmp", none))
        assertTrue(ToolExecutor.silentDenied("ssh_run", "ssh_run", "vps:rm -rf /tmp/x", none))
        assertTrue(ToolExecutor.silentDenied("ssh_run", "ssh_run", "vps:cat a > b", none))
    }

    @Test fun clipboardFailureKeepsThePasteStep() {
        for (copied in listOf(true, false)) {
            val cold = TermuxShell.coldMessage("十秒没动静。", copied = copied, suDenied = false)
            val list = TermuxShell.setupChecklist(true, true, copied)
            for (m in listOf(cold, list)) {
                assertTrue(m.contains(TermuxShell.SETUP_LINE))
                assertTrue(m.contains("粘贴进去回车"))
                assertTrue(m.contains("NYRAL_SETUP_DONE"))
                assertTrue(m.contains("划掉"))
            }
        }
        // 没写成就不许模型跟使用者说已经复制好了
        val failed = TermuxShell.coldMessage("x。", copied = false, suDenied = false)
        assertTrue(failed.contains("剪贴板这次没写成"))
        assertFalse(failed.contains("我已经放进剪贴板了"))
    }

    @Test fun backgroundDetectionReadsScriptFilesAndInterpreters() {
        assertTrue(BgProcs.looksBackgrounding("nohup python3 x.py &"))
        assertTrue(BgProcs.looksBackgrounding("import os\nos.fork()"))
        assertTrue(BgProcs.looksBackgrounding("subprocess.Popen(['x'], start_new_session=True)"))
        assertTrue(BgProcs.looksBackgrounding("spawn('x', [], {detached: true})"))
        assertFalse(BgProcs.looksBackgrounding("python3 -c 'print(1)' && ls"))
        // 读不到内容的脚本也先排扫描: 命令行干净不代表文件里干净
        assertTrue(BgProcs.mayLeaveBackground("sh /data/data/com.termux/files/home/x.sh", true))
        assertFalse(BgProcs.mayLeaveBackground("ls -la && pwd", true))
    }

    @Test fun killUsesMeasuredProcessGroup() {
        // 逃逸者未必是组长: 组号和 pid 不一样时按组号杀, 验证也连组一起验
        val s = BgProcs.killScript(pid = 1234, pgrp = 1200)
        assertTrue(s.contains("kill -TERM -1200"))
        assertTrue(s.contains("kill -KILL -1200"))
        assertTrue(s.contains("kill -0 -1200"))
        assertFalse(s.contains("-1234"))
        // 组号不可信就只杀 pid, 不能把不相干的一组端了
        val lone = BgProcs.killScript(pid = 1234, pgrp = 1)
        assertFalse(lone.contains(" -1;") || lone.contains("kill -TERM -"))
        assertTrue(lone.contains("kill -KILL 1234"))
    }

    @Test fun confirmNoteStatesTheRealLease() {
        assertEquals("", BgProcs.confirmNote(ctx, "", 0, false, true))
        val n = BgProcs.confirmNote(ctx, "静态文件服务", 0, false, termux = true)
        assertTrue(n.contains("静态文件服务")); assertTrue(n.contains("120 分钟"))
        assertTrue(n.contains(".nyral_bg")); assertTrue(n.contains("不是跑完就走"))
        // 超上限按实际生效的数写, 不能把模型报的数抄给使用者
        val capped = BgProcs.confirmNote(ctx, "长计算", 5000, true, termux = false)
        assertTrue(capped.contains("720 分钟")); assertTrue(capped.contains("上限"))
        assertTrue(capped.contains("两小时"))
    }

    @Test fun lastSlowSourceReportsInsteadOfWaitingForever() {
        // 最后一个源细水长流: 判定是 REPORT, 现装现在跟 SWITCH 一样停下来
        assertEquals(DownloadWatch.Verdict.REPORT,
            DownloadWatch.judge(120_000, 20_000.0, 100_000_000, null, hasAlternative = false))
        assertEquals(DownloadWatch.Verdict.SWITCH,
            DownloadWatch.judge(120_000, 20_000.0, 100_000_000, null, hasAlternative = true))
        // 使用者明确说慢也接着下, 看门狗闭嘴
        assertEquals(DownloadWatch.Verdict.KEEP,
            DownloadWatch.judge(120_000, 20_000.0, 100_000_000, null, false, patient = true))
    }

    @Test fun pendingInstallOnlyMatchesTheSameTermux() {
        assertTrue(TermuxSetup.pendingMatches(1000L, 1000L))
        assertFalse(TermuxSetup.pendingMatches(1000L, 2000L)) // 卸了重装, 旧账作废
        assertTrue(TermuxSetup.pendingMatches(0L, 2000L))     // 装完当场查不到包信息时记的
    }

    @Test fun schemasMatchLegalCallShapes() {
        val byName = LocalEngine.toolRegistry.associateBy { it.name }
        val sh = byName.getValue("sh_run").schema
        // setup / background_list / background_stop 都不带脚本, script 不能必填
        val required = sh.optJSONArray("required")
        assertTrue(required == null || (0 until required.length()).none { required.optString(it) == "script" })
        val shProps = sh.getJSONObject("properties")
        for (k in listOf("script", "env", "setup", "background", "background_list",
            "background_stop", "lease_minutes", "long_compute", "continue_slow", "termux_opened"))
            assertTrue("sh_run schema 缺 $k", shProps.has(k))

        val timer = byName.getValue("timer_task_create").schema
        val tReq = timer.getJSONArray("required")
        val reqs = (0 until tReq.length()).map { tReq.optString(it) }.toSet()
        assertEquals(setOf("name", "goal"), reqs) // at/cron 二选一, 谁都不能单写必填
        val props = timer.getJSONObject("properties")
        for (k in listOf("name", "goal", "at", "cron", "allow_tools"))
            assertTrue("timer schema 缺 $k", props.has(k))
        val item = props.getJSONObject("allow_tools").getJSONObject("items")
        assertTrue(item.getJSONObject("properties").has("key"))
        assertTrue(item.getJSONObject("properties").has("reason"))
        // key 的可选值就是授权目录本身, 目录改了 schema 跟着改
        val enums = item.getJSONObject("properties").getJSONObject("key").getJSONArray("enum")
        assertEquals(SecurityConfig.ALLOW_CATALOG.keys.toSet(),
            (0 until enums.length()).map { enums.optString(it) }.toSet())
    }
}
