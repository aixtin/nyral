package io.github.aixtin.nyral

import android.app.AlertDialog
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextSwitcher
import android.widget.TextView

// ===================== 过程区(2026-12-06 从 AiBubbleInline 拆出) =====================
// 双槽恒定高度: 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史),
// 过程区高度永不变化, 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要高度动画.

// ==== 12-05: 过程区双槽(高度恒定, 全程不变) ====
// 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史), 过程区高度永不变化,
// 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要任何高度动画.

private const val PROGRESS_SUM_DP = 26
private const val PROGRESS_ACTION_DP = 56
private const val PROGRESS_SUM_SIZE_SP = 12f
private const val PROGRESS_HISTORY_SIZE_SP = 13f
private const val PROGRESS_HISTORY_PAD_DP = 16
private const val PROGRESS_HISTORY_PAD_V = 12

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
            ViewGroup.LayoutParams.MATCH_PARENT, host.dp(PROGRESS_ACTION_DP))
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
}

/** 摘要文案: 已思考字数 · 工具数 (由数据 reduce, 不做增量累加) */
internal fun AiBubbleHolder.refreshProgressSummary() {
    val tv = progressSummary ?: return
    val chars = thinkingBlocks.sumOf { it.count }
    val base = runCatching {
        statusSummaryText(host, chars, toolBlocks.size)
    }.getOrDefault("")
    val text = if (base.isBlank()) "" else "$base  \u25BE"
    if (tv.text.toString() != text) {
        tv.text = text
        tv.alpha = ACT_FLASH_ALPHA
        tv.animate().alpha(1f).setDuration(ACT_IN_MS).start()
    }
}

/** 点摘要: 弹出已完成过程的全文(纯文本列表, 不改 item 布局) */
internal fun AiBubbleHolder.showProgressHistory() {
    val items = progressHistory.map { rowPlainText(it) }.filter { it.isNotBlank() }
    if (items.isEmpty()) return
    val tv = TextView(host).apply {
        text = items.joinToString("\n\n")
        textSize = PROGRESS_HISTORY_SIZE_SP
        setPadding(
            host.dp(PROGRESS_HISTORY_PAD_DP), host.dp(PROGRESS_HISTORY_PAD_V),
            host.dp(PROGRESS_HISTORY_PAD_DP), host.dp(PROGRESS_HISTORY_PAD_V),
        )
        setTextColor(io.github.aixtin.nyral.Ui.TEXT)
    }
    val sv = ScrollView(host).apply { addView(tv) }
    AlertDialog.Builder(host)
        .setTitle(host.getString(R.string.progress_expand))
        .setView(sv)
        .setPositiveButton(android.R.string.ok, null)
        .show()
}

/** 递归取一行里的全部文本(思考行/工具行都是纯文本行) */
private fun rowPlainText(v: View): String = when (v) {
    is TextSwitcher -> (v.currentView as? TextView)?.text?.toString().orEmpty()
    is TextView -> v.text?.toString().orEmpty()
    is ViewGroup -> (0 until v.childCount)
        .map { rowPlainText(v.getChildAt(it)) }
        .filter { it.isNotBlank() }
        .joinToString(" ")
    else -> ""
}

/** 收尾: 过程区收敛成只剩摘要(动作行全部归档), 避免残留旧行与点击失效 */
internal fun AiBubbleHolder.freezeProgress() {
    val slot = progressAction ?: return
    while (slot.childCount > 0) {
        val v = slot.getChildAt(0)
        slot.removeView(v)
        progressHistory.add(v)
    }
    slot.visibility = View.GONE
    progressSummary?.let { tv ->
        tv.setOnClickListener { it.tapFeel(); showProgressHistory() }
        tv.isClickable = true
    }
    refreshProgressSummary()
    android.util.Log.i("NyralFold", "freeze hist=${progressHistory.size} sum=${progressSummary?.text}")
}
