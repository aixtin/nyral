package io.github.aixtin.nyral.chat
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.lucideBadgeCheck
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.tools.ToolIntent
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.alignTurnToViewport
import io.github.aixtin.nyral.ensureToolRow
import io.github.aixtin.nyral.sealToolRow
import io.github.aixtin.nyral.toolStatusMuted


/** 轻量版思考摘要: 首行有效文字(去 MD 前缀)截断 22 字 + 全文字数, 形如 "使用者坚持…（128字）" */
internal fun thinkingSummaryLine(host: android.content.Context, text: String): String {
    val firstLine = text.lineSequence()
        .map { it.trim().trimStart('#', '>', '-', '*', ' ') }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
    val t = firstLine.ifEmpty { host.getString(R.string.think_summary_fallback) }
    val clipped = if (t.length > 22) t.take(22).trimEnd() + "…" else t
    return "$clipped" + host.getString(R.string.think_summary_chars, text.length)
}

internal fun AiBubbleHolder.snippet(s: String): String =
    if (s.codePointCount(0, s.length) > STATUS_SNIPPET_LEN) {
        val end = s.offsetByCodePoints(0, STATUS_SNIPPET_LEN)
        s.substring(0, end).trimEnd() + "…"
    } else s.ifBlank { "…" }

/** 流式事件 -> 时间线展示数据(思考/工具; 正文段已有独立气泡, 不进时间线), 附源 block 引用 */
internal fun AiBubbleHolder.statusEvents(): List<Pair<StatusEvent, Any?>> = timelineEvents.mapNotNull { e ->
    when (e) {
        is AiBubbleHolder.ThinkingBlock -> StatusEvent("think", e.text.toString(), "", "", "") to e
        is AiBubbleHolder.ToolBlock -> StatusEvent("tool", "", e.name, e.arg, e.result ?: "", title = e.title) to e
        else -> null
    }
}

/** 工具调用开始: 内联工具行实时展示工具名, 工具块进脉络时间线 */
internal fun AiBubbleHolder.showTool(name: String, arg: String) {
    clearToolPending()   // 参数生成完毕, 进入真实工具阶段
    sealCurrentContent()   // 工具调用同样先冻结当前正文段, 与恢复时间线一致
    stopLoading()
    val b = AiBubbleHolder.ToolBlock(name, arg, ToolIntent.displayTitle(name, arg))
    b.startMs = System.currentTimeMillis()   // 工具卡耗时计算起点
    toolBlocks.add(b)
    timelineEvents.add(b)
    if (ModeConfig.actionTrack()) {
        appendTrackEvent(b)   // 行动轨道: 实时补工具珠子
    } else {
        ensureToolRow(b)
    }
    host.chatRec.post { host.alignTurnToViewport() }
}

/**
 * 工具执行中的进度(2026-12-21): 下载速度那一行就刷在工具行现成的状态位上,
 * 不新造视图。内联卡改右侧状态(「运行中」那个位置), 行动轨道没有状态位,
 * 就把进度缀在标题后面; 结果回填时两边都会被「成功 · 耗时」/工具名盖回去,
 * 进度不落库、不进时间线, 它只是让使用者知道这几分钟里真有东西在动。
 */
internal fun AiBubbleHolder.showToolProgress(text: String) {
    val b = toolBlocks.lastOrNull() ?: return
    if (b.result != null) return
    val status = b.statusView
    if (status != null) {
        if (status.text.toString() != text) status.text = text
    } else {
        b.titleView?.let { tv ->
            val s = b.title + " · " + text
            if (tv.text.toString() != s) tv.text = s
        }
    }
}

/**
 * 门禁等待确认(2026-12-28): 等使用者点确认时工具行不能还写「运行中」,
 * 不然人不在界面前会以为卡死。等待切「等你确认」, 决策后恢复「运行中」,
 * 结果回填照旧盖成成功/失败。行动轨道没有状态位, 状态缀在标题后(同进度)。
 */
internal fun AiBubbleHolder.showGateWaiting(waiting: Boolean) {
    val b = toolBlocks.lastOrNull() ?: return
    if (b.result != null) return
    val status = b.statusView
    if (status != null) {
        status.text = host.getString(
            if (waiting) R.string.tool_waiting_confirm else R.string.tool_running)
        status.setTextColor(toolStatusMuted())
    } else {
        b.titleView?.let { tv ->
            tv.text = if (waiting) b.title + " · " + host.getString(R.string.tool_waiting_confirm)
                      else b.title
        }
    }
}

/** 工具结果回填: 内联工具卡状态切到「成功 · 耗时」绿色 */
internal fun AiBubbleHolder.setToolResult(name: String, result: String) {
    val b = toolBlocks.lastOrNull() ?: return
    b.result = result
    b.tlView?.let { it.text = safeTimelineText(host, b.expandedText(host)) }
    if (ModeConfig.actionTrack()) {
        // 行动轨道: 标题加完成标记(右侧 badge-check 图标), 详情含结果(展开可见)
        b.titleView?.let { tv ->
            val s = b.title
            if (tv.text.toString() != s) {
                tv.text = s
                tv.setCompoundDrawablesWithIntrinsicBounds(null, null, Ui.lucideBadgeCheck(host, THINK_TEXT, 14), null)
                tv.compoundDrawablePadding = host.dp(3)
            }
        }
    } else {
        sealToolRow(b)
    }
}
