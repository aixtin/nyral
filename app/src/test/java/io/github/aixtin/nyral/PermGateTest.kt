package io.github.aixtin.nyral

import org.junit.Test
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.gate.PermGate

/** 权限抽屉纯逻辑防回归(2026-12-22): 排版分档、按任务内容算功能项、自开权限识别、目录外路径、错误详情去重 */
class PermGateTest {

    @Test
    fun columnsByCount() {
        check(PermGate.columnsFor(1) == 1)
        check(PermGate.columnsFor(2) == 2)
        check(PermGate.columnsFor(4) == 2)
        check(PermGate.columnsFor(5) == 3)
        check(PermGate.columnsFor(8) == 3)
    }

    @Test
    fun functionalIdsByGoal() {
        check(PermGate.functionalIdsFor("明天早上9点提醒我喝水").isEmpty())
        check("all_files" in PermGate.functionalIdsFor("读取下载目录里的文件"))
        check("termux" in PermGate.functionalIdsFor("用 Python 脚本抓动态"))
        val extreme = PermGate.functionalIdsFor("下载 QQ 到下载目录，抓动态，装好")
        check("all_files" in extreme && "install_unknown" in extreme)
        check("termux" in PermGate.functionalIdsFor("跑一下", listOf("sh_run")))
    }

    @Test
    fun selfGrantDetection() {
        val pkg = "io.github.aixtin.nyral"
        check(PermGate.isSelfGrantCommand("pm grant $pkg android.permission.POST_NOTIFICATIONS", pkg))
        check(PermGate.isSelfGrantCommand("appops set $pkg MANAGE_EXTERNAL_STORAGE allow", pkg))
        check(!PermGate.isSelfGrantCommand("ls /storage/emulated/0/1/", pkg))
        check(!PermGate.isSelfGrantCommand("pm list packages", pkg))
    }

    @Test
    fun outsideStoragePaths() {
        val work = "/storage/emulated/0/Download/Nyral_work/"
        check(PermGate.outsideStoragePaths("ls /storage/emulated/0/1/", work)
            == listOf("/storage/emulated/0/1"))
        check(PermGate.outsideStoragePaths("ls ${work}diary/", work).isEmpty())
        check(PermGate.outsideStoragePaths("echo hi", work).isEmpty())
    }

    @Test
    fun errorDetailDedupeAndEmptyBody() {
        // API 550 空响应体: 补兜底, 不重复
        check(ErrorText.detailText("HTTP 550:", "模型服务暂时不可用（5xx），稍后重试")
            == "HTTP 550:（服务端没有返回内容）")
        // 与主文案相同: 详情为空, 不重复展示
        check(ErrorText.detailText("出错了", "出错了").isEmpty())
        // 重复行只留一份
        check(ErrorText.detailText("HTTP 500: boom\nHTTP 500: boom", "人话") == "HTTP 500: boom")
        check(!ErrorText.hasDetail("", "人话"))
    }
}
