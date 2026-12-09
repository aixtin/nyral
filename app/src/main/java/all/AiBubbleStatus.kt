package io.github.aixtin.nyral

import android.view.ViewGroup

/** 轻量版思考摘要: 首行有效文字(去 MD 前缀)截断 22 字 + 全文字数, 形如 "用户坚持…（128字）" */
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
        is AiBubbleHolder.ToolBlock -> StatusEvent("tool", "", e.name, e.arg, e.result ?: "") to e
        else -> null
    }
}

/** 工具调用开始: 内联工具行实时展示工具名, 工具块进脉络时间线 */
internal fun AiBubbleHolder.showTool(name: String, arg: String) {
    clearToolPending()   // 参数生成完毕, 进入真实工具阶段
    sealCurrentContent()   // 工具调用同样先冻结当前正文段, 与恢复时间线一致
    // 原地换装(2026-12-02): 记下三点行槽位, 工具行原位顶替, 消除删行+插行的切换跳变
    val slot = loadingRow?.let { lr -> (lr.parent as? ViewGroup)?.let { p -> p to p.indexOfChild(lr) } }
    stopLoading()
    val b = AiBubbleHolder.ToolBlock(name, arg)
    b.startMs = System.currentTimeMillis()   // 工具卡耗时计算起点
    toolBlocks.add(b)
    timelineEvents.add(b)
    if (ModeConfig.actionTrack()) {
        appendTrackEvent(b)   // 行动轨道: 实时补工具珠子
    } else {
        ensureToolRow(b, slot)   // 内联工具行; slot 非空时原位顶替三点行
    }
    host.chatRec.post { host.alignTurnToViewport() }
}

/** 工具结果回填: 内联工具卡状态切到「成功 · 耗时」绿色 */
internal fun AiBubbleHolder.setToolResult(name: String, result: String) {
    val b = toolBlocks.lastOrNull() ?: return
    b.result = result
    b.tlView?.let { it.text = safeTimelineText(host, b.expandedText(host)) }
    if (ModeConfig.actionTrack()) {
        // 行动轨道: 标题加完成标记(右侧 badge-check 图标), 详情含结果(展开可见)
        b.titleView?.let { tv ->
            val s = b.name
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
