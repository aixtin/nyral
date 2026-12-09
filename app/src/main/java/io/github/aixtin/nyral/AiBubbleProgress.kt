package io.github.aixtin.nyral

import android.app.AlertDialog
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ===================== 过程区(2026-12-06 从 AiBubbleInline 拆出) =====================
// 双槽恒定高度: 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史),
// 过程区高度永不变化, 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要高度动画.

// ==== 12-05: 过程区双槽(高度恒定, 全程不变) ====
// 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史), 过程区高度永不变化,
// 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要任何高度动画.

// 摘要槽可见时高度与历史侧 HIST_SUM_ROW_DP 同口径(26dp): 流式/收尾/历史三态间距一致
private const val PROGRESS_SUM_DP = 26
private const val PROGRESS_SUM_SIZE_SP = 12f

/** 建过程区: 首次出现过程行时插到正文之前; 两个子槽高度都锁死 */
internal fun AiBubbleHolder.ensureProgressArea() {
    if (progressBox != null) return
    val box = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    val sum = TextView(host).apply {
        textSize = PROGRESS_SUM_SIZE_SP
        setTextColor(io.github.aixtin.nyral.Ui.SUB)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, host.dp(PROGRESS_SUM_DP))
        setOnClickListener { it.tapFeel(); showProgressHistory() }
    }
    val action = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    box.addView(sum)
    box.addView(action)
    addChatBubble(box)
    progressBox = box
    progressSummary = sum
    progressAction = action
    refreshProgressSummary()
}

/** 把一行放进动作槽: 槽里原有行(已完成)移进历史, 槽高度不变 */
internal fun AiBubbleHolder.intoProgressSlot(row: View) {
    ensureProgressArea()
    val slot = progressAction ?: return
    if (row.parent === slot) return
    while (slot.childCount > 0) {
        val old = slot.getChildAt(0)
        slot.removeView(old)
        closeDrawerOf(old)
        progressHistory.add(old)
    }
    (row.parent as? ViewGroup)?.removeView(row)
    val lp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { gravity = Gravity.CENTER_VERTICAL }
    slot.addView(row, lp)
    row.fadeUpIn(host)
    refreshProgressSummary()
    // 槽高改贴合内容后, 行换装(思考行/工具卡高度不同)会改变过程区高度: 补一次对齐防顶出视口
    host.chatRec.post { host.alignTurnToViewport() }
}

/** 归档行时顺手收掉它展开中的抽屉(抽屉挂在过程区, 行进历史后抽屉会成孤儿) */
private fun AiBubbleHolder.closeDrawerOf(anchor: View) {
    val box = progressBox ?: return
    box.findViewWithTag<View>(anchor)?.let { box.removeView(it) }
}

/** 摘要文案: 已思考字数 · 工具数 (由数据 reduce, 不做增量累加) */
internal fun AiBubbleHolder.refreshProgressSummary() {
    val tv = progressSummary ?: return
    // 12-08: 同一个思考只待一行 —— 动作槽还有行在展示时摘要让位,
    // 槽收敛(收尾归档)后摘要才作为历史入口上屏, 不再与在展行重复报数
    val slotLive = progressAction?.let { it.visibility == View.VISIBLE && it.childCount > 0 } == true
    val chars = thinkingBlocks.sumOf { it.count }
    val base = if (slotLive) "" else runCatching {
        statusSummaryText(host, chars, toolBlocks.size)
    }.getOrDefault("")
    val text = if (base.isBlank()) "" else "$base  \u25BE"
    val vis = if (text.isBlank()) View.GONE else View.VISIBLE
    if (tv.visibility != vis) {
        tv.visibility = vis   // 首段思考期摘要恒空: 槽位归零, 不再白占一行高
        host.chatRec.post { host.alignTurnToViewport() }
    }
    if (tv.text.toString() != text) {
        tv.text = text
        tv.alpha = ACT_FLASH_ALPHA
        tv.animate().alpha(1f).setDuration(ACT_IN_MS).start()
    }
}

/** 点摘要: 弹出已完成过程的全文(数据侧时间线, 与思考行/工具行点击同源同格式) */
internal fun AiBubbleHolder.showProgressHistory() {
    val events = statusEvents().map { it.first }
    if (events.isEmpty()) return
    // 2026-12-07: 系统弹窗换底部只读面板(与门禁/询问共用底座)
    host.showViewerSheet(host.getString(R.string.progress_expand), progressBodyText(host, events))
}

/** 过程面板正文(2026-12-09 统一): 思考=全文(超 12000 字截断防重排), 工具=名称/参数/结果 */
internal fun progressBodyText(host: android.content.Context, events: List<StatusEvent>): String =
    events.mapNotNull { e ->
        when (e.type) {
            "think" -> safeTimelineText(host, e.text)
            "tool" -> buildString {
                append("\uD83D\uDD27 ").append(e.name)
                if (e.arg.isNotBlank()) append(" · ").append(safeTimelineText(host, e.arg, 2000))
                if (e.result.isNotBlank()) append("\n→ ").append(safeTimelineText(host, e.result))
            }
            else -> null
        }
    }.joinToString("\n\n")

/** 收尾: 过程区收敛成只剩摘要(动作行全部归档), 避免残留旧行与点击失效 */
internal fun AiBubbleHolder.freezeProgress() {
    val slot = progressAction ?: return
    while (slot.childCount > 0) {
        val v = slot.getChildAt(0)
        slot.removeView(v)
        closeDrawerOf(v)
        progressHistory.add(v)
    }
    slot.visibility = View.GONE
    progressSummary?.let { tv ->
        tv.setOnClickListener { it.tapFeel(); showProgressHistory() }
        tv.isClickable = true
    }
    refreshProgressSummary()
    // 动作槽 GONE + 摘要槽 26dp 上屏, 过程区高度变化: 补一次对齐, 收尾态与历史重建后同间距
    host.chatRec.post { host.alignTurnToViewport() }
    android.util.Log.i("NyralFold", "freeze hist=${progressHistory.size} sum=${progressSummary?.text}")
}
