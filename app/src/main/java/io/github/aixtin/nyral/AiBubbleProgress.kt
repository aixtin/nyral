package io.github.aixtin.nyral

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.StatusEvent
import io.github.aixtin.nyral.chat.addChatBubble
import io.github.aixtin.nyral.chat.safeTimelineText
import io.github.aixtin.nyral.chat.statusEvents
import io.github.aixtin.nyral.chat.statusSummaryText
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.tools.ToolIntent

// ===================== 过程区(2026-12-06 从 AiBubbleInline 拆出) =====================
// 双槽恒定高度: 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史),
// 过程区高度永不变化, 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要高度动画.

// ==== 12-05: 过程区双槽(高度恒定, 全程不变) ====
// 摘要槽 + 动作槽都是常量高; 新动作顶掉旧动作(旧行移入历史), 过程区高度永不变化,
// 因此不会连带触发 item 重测量 —— 不存在高度突跳, 也不需要任何高度动画.

// 摘要槽可见时高度与历史侧 HIST_SUM_ROW_DP 同口径(26dp): 流式/收尾/历史三态间距一致
// 2026-12-13: 试过放大到正文档 15sp 后又收回 —— 15sp 的紫字压在正文上方喧宾夺主, 12sp 反而更克制
private const val PROGRESS_SUM_DP = 26
private const val PROGRESS_SUM_SIZE_SP = 12f

/** 建过程区: 首次出现过程行时插到正文之前; 两个子槽高度都锁死 */
internal fun AiBubbleHolder.ensureProgressArea() {
    if (progressBox != null) return
    val box = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    val sum = TextView(host).apply {
        textSize = PROGRESS_SUM_SIZE_SP
        // 2026-12-13: 摘要改主题色——它是这条回复的"过程信息", 要和正文灰字区分开
        setTextColor(io.github.aixtin.nyral.app.Ui.PRIMARY)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, host.dp(PROGRESS_SUM_DP))
        // 12-15: 摘要小标签改普通点击——它悬在气泡中部, 离屏幕右缘双击区远, 不需要让位;
        // 让位逻辑套在小标签上会把右缘 32dp 热区白白切掉
        setOnClickListener { tapFeel(); showProgressHistory() }
        // 12-15: 左右各加 8dp 触摸热区, 不用精准点在字上
        setPadding(host.dp(8), 0, host.dp(8), 0)
    }
    val action = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // 2026-12-13: 摘要并入消息头行, 与时间同排(时间在前): 21:55  已思考534字 · 1个工具
    // 头行找不到(老行/异常结构)时退回正文上方独立一行, 不丢功能
    val header = (bubbleBox as? ViewGroup)?.findViewWithTag<View>(MSG_HEADER_TAG) as? LinearLayout
    if (header != null) {
        // 头行是 WRAP_CONTENT, 摘要得自己限宽, 否则长文案会把整行顶出屏幕右缘
        // 2026-12-13 修: 原来只扣 80dp, 没算左侧 48dp 头行缩进和 11sp 时间, 整行超宽后箭头被父容器裁掉;
        // 扣 150dp 才能给时间 + 缩进 + 右留白都留足位置
        sum.maxWidth = (host.chatMaxW() - host.dp(150)).coerceAtLeast(host.dp(100))
        header.addView(sum, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = 0   // 12-15: 间距改由自身 padding 提供(8dp), 热区含间距
        })
    } else {
        box.addView(sum)
    }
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
    row.fadeUpIn()
    refreshProgressSummary()
    // 槽高改贴合内容后, 行换装(思考行/工具卡高度不同)会改变过程区高度: 补一次对齐防顶出视口
    host.chatRec.post { host.alignTurnToViewport() }
}

/** 归档行时顺手收掉它展开中的抽屉(抽屉挂在过程区, 行进历史后抽屉会成孤儿) */
private fun AiBubbleHolder.closeDrawerOf(anchor: View) {
    val box = progressBox ?: return
    box.findViewWithTag<View>(anchor)?.let {
        box.removeView(it)
        openInlineDrawers.remove(it)   // 12-15: 同步清登记
    }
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
    // 2026-12-13: 尾部箭头改成绘制的雪佛龙并走 compound drawable —— 字符 › 受字体基线影响总偏下
    val text = base
    if (base.isNotBlank() && tv.compoundDrawablesRelative.getOrNull(2) == null) {
        tv.compoundDrawablePadding = host.dp(3)
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, null, io.github.aixtin.nyral.app.Ui.chevronRight(tv.context, io.github.aixtin.nyral.app.Ui.PRIMARY, 10f), null)
    }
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
                append("\uD83D\uDD27 ").append(ToolIntent.displayTitle(e.name, e.arg, e.title))
                append("\n").append(e.name)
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
        tv.rowClick { tv.tapFeel(); showProgressHistory() }
        tv.isClickable = true
    }
    refreshProgressSummary()
    // 动作槽 GONE + 摘要槽 26dp 上屏, 过程区高度变化: 补一次对齐, 收尾态与历史重建后同间距
    host.chatRec.post { host.alignTurnToViewport() }
    Diag.i("NyralFold", "freeze hist=${progressHistory.size} sum=${progressSummary?.text}")
}
