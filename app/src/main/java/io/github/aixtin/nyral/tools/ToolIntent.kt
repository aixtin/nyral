package io.github.aixtin.nyral.tools

import org.json.JSONObject
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.web.download

/**
 * 工具步骤人话标题(2026-12-28): 聊天里工具行只显示「工具·终端」,
 * 使用者不知道她在干什么。她调 terminal 时多带 intent 一句话人话,
 * 界面显示这句、展开才看命令原文; 没写时程序按命令头翻译兜底,
 * 翻不出显示命令头。标题是给使用者看的进度, 不是给模型的字段,
 * 执行层不读它; 唯一例外是门禁弹窗要带上, 靠线程上下文从
 * terminal 外层带进内层危险工具的确认(同一线程阻塞执行)。
 */
internal object ToolIntent {
    private const val MAX_CHARS = 40
    private val current = ThreadLocal<String>()

    fun currentTitle(): String = current.get().orEmpty()

    fun <T> withTitle(title: String, block: () -> T): T {
        val prev = current.get()
        current.set(title)
        try {
            return block()
        } finally {
            if (prev == null) current.remove() else current.set(prev)
        }
    }

    /** 压成一行并截断: 防她把标题写成小作文撑爆工具行 */
    fun clip(raw: String): String {
        val one = raw.replace(Regex("\\s+"), " ").trim()
        if (one.codePointCount(0, one.length) <= MAX_CHARS) return one
        return one.substring(0, one.offsetByCodePoints(0, MAX_CHARS)).trimEnd() + "…"
    }

    private fun argJson(arg: String): JSONObject? =
        try { JSONObject(arg.trim()) } catch (e: Exception) { null }

    /** 她自报的意图(参数 intent 字段); 没写返回空 */
    fun fromArg(arg: String): String =
        clip(argJson(arg)?.optString("intent", "").orEmpty())

    /** 显示标题: 历史存的 > 她自报的 > 程序按命令头翻译 */
    fun displayTitle(name: String, arg: String, stored: String = ""): String {
        clip(stored).takeIf { it.isNotBlank() }?.let { return it }
        fromArg(arg).takeIf { it.isNotBlank() }?.let { return it }
        return fallback(name, arg)
    }

    private fun fallback(name: String, arg: String): String {
        val cmd = argJson(arg)?.optString("cmd", "").orEmpty().ifBlank { arg }
        // 串联命令只看第一段的头: 标题说的是这一步先干啥
        val first = cmd.substringBefore("&&").substringBefore(";").trim()
        val tokens = first.split(Regex("\\s+")).filter { it.isNotBlank() }
        val head = if (name == "terminal") tokens.firstOrNull().orEmpty() else name
        val sub = if (name == "terminal") tokens.getOrNull(1).orEmpty()
                  else argJson(arg)?.optString("action", "").orEmpty()
        return when (head) {
            "web" -> when (sub) {
                "search" -> "查资料"; "fetch" -> "看网页"; "download" -> "下载文件"
                else -> "上网查东西"
            }
            "browser" -> when (sub) {
                "open" -> "打开网页"; "scan", "text" -> "看页面内容"
                "click" -> "点页面"; "type" -> "在页面里填内容"
                "shot" -> "截页面图"; "offscreen" -> "查网页"
                "close" -> "关网页"; "takeover" -> "请你接管页面"
                else -> "操作浏览器"
            }
            "workdir", "file" -> when (sub) {
                "list" -> "看文件列表"; "read" -> "读文件"; "write" -> "写文件"
                "grep" -> "搜文件内容"; "head" -> "读文件开头"
                else -> "操作文件"
            }
            "app" -> when (sub) {
                "launch" -> "打开应用"; "scan", "text" -> "看屏幕"
                "click", "tap" -> "点屏幕"; "screenshot" -> "截屏"
                "installed" -> "看已装应用"; else -> "操作手机"
            }
            "pdf_page" -> "读 PDF"
            "attach_read" -> "读附件"
            "gen_image" -> "画图"
            "image_view" -> "看图片"
            "sh_run" -> "运行脚本"
            "ssh_run" -> "远程操作"
            "memory_search" -> "查记忆"
            "ask_user" -> "问你一件事"
            "get_time" -> "看时间"
            "calc" -> "算一下"
            "help" -> "查说明书"
            "history" -> "翻操作记录"
            "log" -> "看日志"
            "timer_task_create" -> "建定时任务"
            "write_clipboard" -> "复制到剪贴板"
            else -> clip(head).ifBlank { name }
        }
    }
}
