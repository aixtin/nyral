package io.github.aixtin.nyral

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextSwitcher
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.BUBBLE_AI
import io.github.aixtin.nyral.chat.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.chat.StatusEvent
import io.github.aixtin.nyral.chat.THINK_TEXT
import io.github.aixtin.nyral.chat.THINK_TITLE_THROTTLE_NS
import io.github.aixtin.nyral.chat.TypewriterCenter
import io.github.aixtin.nyral.chat.buildThinkingDrawer
import io.github.aixtin.nyral.chat.floatBubbleColor
import io.github.aixtin.nyral.chat.snippet
import io.github.aixtin.nyral.chat.tailThinking
import io.github.aixtin.nyral.chat.thinkingSummaryLine
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.tools.ToolExecutor

// ===================== 内联呈现(2026-12-01, 青春版同款) =====================

// 12-15: 展开中的内联抽屉全局登记, 供返回键统一收起; 随行回收的悬挂登记在收起时顺手清掉
internal val openInlineDrawers = mutableListOf<View>()

/** 收起所有展开中的内联抽屉: 返回 true 表示至少收起了一个 */
internal fun MainActivity.closeAllInlineDrawers(): Boolean {
    var closed = false
    val iter = openInlineDrawers.iterator()
    while (iter.hasNext()) {
        val d = iter.next()
        if (d.parent == null) { iter.remove(); continue }   // 行已回收, 清悬挂登记
        (d.parent as? ViewGroup)?.removeView(d)
        iter.remove()
        closed = true
    }
    return closed
}
// 整条回复一个头像: 思考行/工具行/正文段按真实顺序竖排在同一列(contentCol),
// 思考行/工具行点击打开底部「查看过程」面板(2026-12-09 统一入口, 不再原地展开抽屉);
// 行样式对齐青春版(2026-12-01 二次调整): 扁平通栏行(无胶囊壳), 文字占满一行,
// 字数右对齐(minWidth 40dp 稳宽), 箭头 12dp 图标(收起指右/展开指下)

/** 行点击(旧右缘双击开浏览器已随抽屉删除, 整行可点) */
internal fun View.rowClick(onClick: () -> Unit) {
    setOnClickListener { onClick() }
}

/** 思考行/工具行共用的卡片外壳: 圆角 + AI 气泡底色(随全局透明度), 内边距 12/9, 上下外距 3dp。
 *  两者调同一个函数, 边框/底色/内边距完全一致, 改一处两边同步(2026-12-13)。 */
internal fun applyInlineCardStyle(host: MainActivity, row: LinearLayout) {
    row.setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9))
    row.background = rounded(host.dp(Ui.R_MD), floatBubbleColor(BUBBLE_AI))
    row.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = host.dp(3)
        bottomMargin = host.dp(3)
    }
}

/** 思考行视图组: 与工具行共用卡片外壳(整行点击) = label(片段/摘要 TextSwitcher, weight=1) + count(N字, 右对齐) + arrow(图标) */
internal fun buildThinkRowViews(host: MainActivity): List<View> {
    val row = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    applyInlineCardStyle(host, row)
    val label = TextSwitcher(host).apply {
        setFactory {
            TextView(host).apply {
                // 13sp 次级字阶(正文 15sp), 与青春版思考栏一致
                textSize = Ui.FS_SM
                setTextColor(THINK_TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
        }
        inAnimation = AlphaAnimation(0f, 1f).apply { duration = (180L * TypewriterCenter.slowMul()).toLong() }
        outAnimation = AlphaAnimation(1f, 0f).apply { duration = (180L * TypewriterCenter.slowMul()).toLong() }
    }
    val count = TextView(host).apply {
        textSize = Ui.FS_CAP
        setTextColor(THINK_TEXT)
        maxLines = 1
        gravity = Gravity.END
        // 固定最小宽: 片段字数变化时计数右缘稳定不抖(青春版同款 40dp)
        minimumWidth = host.dp(40)
    }
    val arrow = ImageView(host).apply {
        setImageResource(R.drawable.ic_chevron_up)
        setColorFilter(THINK_TEXT)
        rotation = 90f   // 收起态指右
        visibility = View.GONE
        contentDescription = host.getString(R.string.cd_expand)
    }
    row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(count, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        marginStart = host.dp(6)
    })
    row.addView(arrow, LinearLayout.LayoutParams(host.dp(12), host.dp(12)).apply {
        marginStart = host.dp(3)
    })
    // 交互行不启用 textIsSelectable, 保证首次点击即展开
    return listOf(row, label, count, arrow)
}

/** 工具行视图组: 青春版同款浅色圆角卡(与 AI 气泡同底色, 内边距 12/9, 上下 3dp 外距),
 *  左「工具 · 名称」(weight=1) + 右状态(运行中灰 / 成功·耗时绿), 无箭头, 整卡点击展开抽屉 */
internal fun buildToolRowViews(host: MainActivity): List<View> {
    val row = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    applyInlineCardStyle(host, row)
    val title = TextView(host).apply {
        textSize = Ui.FS_SM
        setTextColor(BUBBLE_AI_TEXT)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val status = TextView(host).apply {
        textSize = Ui.FS_CAP
        maxLines = 1
    }
    row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(status, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        marginStart = host.dp(8)
    })
    return listOf(row, title, status)
}

/** 工具卡状态色(青春版同款): 成功绿 / 失败红; 运行中灰用思考灰加透明度(随主题) */
internal val TOOL_STATUS_OK = 0xFF2E7D32.toInt()
internal val TOOL_STATUS_FAIL = 0xFFC62828.toInt()

/** 工具失败判定: 母体 ToolExecutor 的错误约定是结果以「错误:」/「参数错误:」开头 */
internal fun toolIsError(result: String?): Boolean {
    val r = result?.trim().orEmpty()
    return r.startsWith("错误") || r.startsWith("参数错误")
}

internal fun toolStatusMuted(): Int = (THINK_TEXT and 0x00FFFFFF) or (0x73 shl 24)

/** 耗时文案(青春版同款): <1s 显示毫秒, 之后一位小数秒 */
internal fun toolDurationText(ms: Long): String =
    if (ms < 1000L) "${ms}ms" else String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)

/** 原地展开/收起轻量抽屉: 抽屉 tag=anchor 行, 同行再点收起, 其他行抽屉互不影响(2026-12-01 起可同时展开多个);
 *  无则构建(单事件)插入 anchor 之后返回 true, 并做一帧滚动校正(抽屉只向下伸展) */
internal fun toggleInlineDrawer(
    host: MainActivity, anchor: View, events: List<StatusEvent>,
    onBody: ((Int, TextView) -> Unit)? = null
): Boolean {
    val anchorParent = anchor.parent as? ViewGroup ?: return false
    // 2026-12-09 修复: 思考行/工具行住在水平动作槽里(12-05 双槽设计), 抽屉不能插进水平槽——
    // 会被横向排到行右侧溢出屏幕不可见, 且槽高被顶成抽屉高、行垂直居中,
    // 头部与行之间留出大段空白(真机取证: 输出中点思考行, 头部下方一片白)。
    // 改插到槽所在的竖直容器(过程区)里槽的下一位; 行直接住在竖直列时维持原行为。
    val col: ViewGroup
    val insertIdx: Int
    if (anchorParent is LinearLayout && anchorParent.orientation == LinearLayout.HORIZONTAL) {
        val box = anchorParent.parent as? ViewGroup ?: return false
        col = box
        insertIdx = box.indexOfChild(anchorParent) + 1
    } else {
        col = anchorParent
        insertIdx = col.indexOfChild(anchor) + 1
    }
    // 2026-12-09 移除接管标记: 0c37a4d 无状态化重写已定「轻按不冻结跟随」,
    // 抽屉开合的高度位移由下方 preDraw 滚动校正钉住, 不再需要接管让位
    val existing = col.findViewWithTag<View>(anchor)
    if (existing != null) {
        col.removeView(existing)
        openInlineDrawers.remove(existing)   // 12-15: 同步清登记
        return false
    }
    val drawer = buildThinkingDrawer(host, events, onBody)
    drawer.tag = anchor
    val before = IntArray(2)
    anchor.getLocationOnScreen(before)
    // 预测量: 用列实际内容宽度 EXACTLY 测高后固定高度添加,
    // 规避 LinearLayout 双阶段测量(临时宽度与最终宽度换行数不同,
    // 父容器按第一遍高度提交, 实际布局超出被裁剪, 底角圆角变方角)
    drawer.measure(
        View.MeasureSpec.makeMeasureSpec(
            (col.width - col.paddingLeft - col.paddingRight).coerceAtLeast(host.dp(120)),
            View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    )
    val targetH = drawer.measuredHeight.coerceAtLeast(1)
        .coerceAtMost(host.dp(200))   // 轻量版: 抽屉限高 200dp, 超出内部滚动
    col.addView(drawer, insertIdx, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, targetH).apply {
        topMargin = host.dp(4)
    })
    openInlineDrawers.add(drawer)   // 12-15: 登记供返回键收起
    // 下一帧校正一次滚动: 锁定摘要行屏幕位置, 抽屉只向下伸展(轻量版同款)
    host.chatRec.viewTreeObserver.addOnPreDrawListener(
        object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                host.chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                val after = IntArray(2)
                anchor.getLocationOnScreen(after)
                val dy = after[1] - before[1]
                if (dy != 0) host.chatRec.scrollBy(0, dy)
                return true
            }
        })
    return true
}

// ==== 流式侧: 内联思考行 ====

/** 确保思考行存在并移到列末尾(跟随最新活动) */
internal fun AiBubbleHolder.ensureThinkRow(b: AiBubbleHolder.ThinkingBlock) {
    val shell = b.rowShell
    if (shell != null) {
        // 已存在: 被顶进历史的话重新上槽(高度不变, 只换内容)
        if (shell.parent == null) intoProgressSlot(shell)
        b.countView?.let { cv -> cv.animate().cancel(); cv.alpha = 1f; cv.visibility = View.VISIBLE }
        b.arrow?.let { ar -> ar.animate().cancel(); ar.alpha = 1f; ar.visibility = View.GONE }
        return
    }
    val views = buildThinkRowViews(host)
    b.rowShell = views[0] as LinearLayout
    b.label = views[1] as TextSwitcher
    b.countView = views[2] as TextView
    b.arrow = views[3] as ImageView
    b.lastSnippet = null
    b.lastSnippetNs = 0L
    b.rowShell?.let { row -> row.rowClick { row.tapFeel(); toggleThinkDrawer(b) } }
    val row = b.rowShell ?: return
    intoProgressSlot(row)   // 12-05: 统一进固定动作槽(高度恒定), 三点行换装退役
    // 挂载前先填充首帧内容(setCurrentText 无动画): 避免空壳先上屏、内容随后淡入
    val s = snippet(tailThinking(b).replace("\n", " ").trim())
    b.label?.setCurrentText(s)
    b.lastSnippet = s
    refreshThinkCount(b)
}

/** 思考行片段刷新: 句末即时切, 其余 600ms 节流(THINK_TITLE_THROTTLE_NS); 计数每次都刷(开销可忽略) */
internal fun AiBubbleHolder.refreshThinkSnippet(b: AiBubbleHolder.ThinkingBlock, force: Boolean = false) {
    refreshThinkCount(b)
    val label = b.label ?: return
    val nowNs = System.nanoTime()
    val tail = tailThinking(b).replace("\n", " ").trim()
    val last = tail.lastOrNull() ?: return
    if (!force && last !in "。！？；!?;" && nowNs - b.lastSnippetNs <= THINK_TITLE_THROTTLE_NS) return
    val s = snippet(tail)
    if (s == b.lastSnippet) return   // 内容没变不重切, 动画不空转
    b.lastSnippetNs = nowNs
    b.lastSnippet = s
    label.setText(s)
}

/** 思考行计数: "N字" */
internal fun AiBubbleHolder.refreshThinkCount(b: AiBubbleHolder.ThinkingBlock) {
    val c = host.getString(R.string.count_chars, b.count)
    b.countView?.let { cv -> if (cv.text.toString() != c) cv.text = c }
}

/** 思考段结束: 行内切换为首行摘要(含N字), 计数隐藏, 箭头出现提示可展开 */
internal fun AiBubbleHolder.sealThinkRow(b: AiBubbleHolder.ThinkingBlock) {
    val label = b.label ?: return
    val s = thinkingSummaryLine(host, b.text.toString())
    b.lastSnippet = s
    label.setText(s)
    // 渐隐折叠(竞品取证 2026-12-08): 计数淡出、箭头淡入, 与摘要交叉淡化同节奏, 不再瞬切
    b.countView?.let { cv ->
        if (TypewriterCenter.sysAnimationsEnabled()) {
            cv.animate().alpha(0f).setDuration(200L).withEndAction { cv.visibility = View.GONE }
        } else {
            cv.visibility = View.GONE
        }
    }
    b.arrow?.let { ar ->
        ar.visibility = View.VISIBLE
        if (TypewriterCenter.sysAnimationsEnabled()) {
            ar.alpha = 0f
            ar.animate().alpha(1f).setDuration(200L).start()
        }
    }
    refreshProgressSummary()   // 12-05: 计数入摘要, 行留在槽里等下一件顶掉
}

/** 思考行点击: 打开底部「查看过程」面板展示当时快照(2026-12-09 统一入口, 不再原地展开抽屉) */
internal fun AiBubbleHolder.toggleThinkDrawer(b: AiBubbleHolder.ThinkingBlock) {
    val events = listOf(StatusEvent("think", b.text.toString(), "", "", ""))
    host.showViewerSheet(host.getString(R.string.progress_expand), progressBodyText(host, events))
}

// ==== 流式侧: 内联工具行 ====

/** 确保工具行存在并移到列末尾(跟随最新活动) */
internal fun AiBubbleHolder.ensureToolRow(b: AiBubbleHolder.ToolBlock) {
    val shell = b.rowShell
    if (shell != null) {
        if (shell.parent == null) intoProgressSlot(shell)
        return
    }
    val views = buildToolRowViews(host)
    b.rowShell = views[0] as LinearLayout
    b.label = views[1] as TextView
    b.statusView = views[2] as TextView
    b.rowShell?.let { row -> row.rowClick { row.tapFeel(); toggleToolDrawer(b) } }
    val row = b.rowShell ?: return
    intoProgressSlot(row)   // 12-05: 统一进固定动作槽(高度恒定), 三点行换装退役
    b.label?.text = b.title
    b.statusView?.text = host.getString(R.string.tool_running)
    b.statusView?.setTextColor(toolStatusMuted())
}

/** 工具结果回填: 状态切到「成功 · 耗时」绿 /「失败 · 耗时」红(青春版同款, 无箭头) */
internal fun AiBubbleHolder.sealToolRow(b: AiBubbleHolder.ToolBlock) {
    val status = b.statusView ?: return
    val ms = if (b.durationMs > 0) b.durationMs
             else System.currentTimeMillis() - b.startMs
    val s = (if (toolIsError(b.result)) host.getString(R.string.tool_status_failed) else host.getString(R.string.tool_status_success)) + toolDurationText(ms.coerceAtLeast(0))
    if (status.text.toString() != s) status.text = s
    status.setTextColor(if (toolIsError(b.result)) TOOL_STATUS_FAIL else TOOL_STATUS_OK)
    refreshProgressSummary()   // 12-05: 这一件的结果入摘要, 行留在槽里等下一件顶掉
}

/** 工具卡点击: 打开底部「查看过程」面板展示参数/结果快照(2026-12-09 统一入口) */
internal fun AiBubbleHolder.toggleToolDrawer(b: AiBubbleHolder.ToolBlock) {
    val events = listOf(StatusEvent("tool", "", b.name, b.arg, b.result ?: "", title = b.title))
    host.showViewerSheet(host.getString(R.string.progress_expand), progressBodyText(host, events))
}
