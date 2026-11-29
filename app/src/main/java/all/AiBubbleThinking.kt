package io.github.aixtin.nyral

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
/** 点击思考入口: 打开底部抽屉, 按该事件在时间线中的 index 定位并高亮(target 为空取最新事件) */
internal fun AiBubbleHolder.openTimelineSheet(target: Any?) {
    val pairs = statusEvents()
    if (pairs.isEmpty()) return
    val focus = if (target == null) pairs.size - 1
    else pairs.indexOfFirst { it.second === target }.takeIf { it >= 0 } ?: (pairs.size - 1)
    TimelineSheet(host).show(pairs.map { it.first }, focus.coerceAtLeast(0))
}

/** 思考段开始: 新建思考块(多轮思考按真实顺序进脉络时间线), 状态行切 💭 态启动片段轮播 */
internal fun AiBubbleHolder.showThinking() {
    sealCurrentContent()   // 先冻结当前正文段, 后续正文新起气泡(思考/工具与正文交错时正文拆段)
    removeStatus()
    stopLoading()
    waitStage = "思考"
    waitStartMs = System.currentTimeMillis()
    statusSealed = false
    var b = activeThinking
    if (b == null || b.collapsed) {
        b = AiBubbleHolder.ThinkingBlock()
        thinkingBlocks.add(b)
        timelineEvents.add(b)
        activeThinking = b
    } else {
        // 同段内续写: 追加分隔
        b.text.append("\n\n")
    }
    if (ModeConfig.actionTrack()) {
        appendTrackEvent(b)   // 行动轨道: 实时补思考珠子
    } else {
        ensureStatusRow()
        showSnippet()   // 思考事件即时上屏, 不等轮播周期
        driveCarousel()
    }
    scheduleRefresh()
    host.onStatusGrown()   // 状态行出现/移动: 通知主层锚底跟随(09-24)
}

internal fun AiBubbleHolder.appendThinking(text: String) {
    activeThinking?.let { b ->
        b.text.append(text)
        // 增量维护尾段起点: 段落分隔只可能出现在新增文本内(跨界 \n\n 单独处理)
        val prevLen = b.text.length - text.length
        val nl2 = text.lastIndexOf("\n\n")
        if (nl2 >= 0) {
            b.tailStart = prevLen + nl2 + 2
        } else if (prevLen > 0 && straddleNewline(b, prevLen, text)) {
            b.tailStart = prevLen + 1
        }
        updateThinkingViews(b)
    }
    scheduleRefresh()
    host.onStatusGrown()   // 思考内容增长: 通知主层锚底跟随(09-24)
}

/** 跨 delta 换行对: 旧文以 \n 结尾且新文以 \n 开头, 合成一次段落分隔 */
internal fun AiBubbleHolder.straddleNewline(b: AiBubbleHolder.ThinkingBlock, prevLen: Int, text: String): Boolean =
    text.isNotEmpty() && text[0] == '\n' && b.text[prevLen - 1] == '\n'

/** 思考视图刷新分流(2026-11-06): 单轨折叠流/行动轨道各自独立小函数, 控制复杂度 */
internal fun AiBubbleHolder.updateThinkingViews(b: AiBubbleHolder.ThinkingBlock) {
    if (ModeConfig.actionTrack()) updateTrackThinkingViews(b)
}

/** 行动轨道: 标题行摘要同节奏刷新, 时间线详情块仅在可见时刷新(收起态零开销) */
internal fun AiBubbleHolder.updateTrackThinkingViews(b: AiBubbleHolder.ThinkingBlock) {
    updateThinkingTitle(b, System.nanoTime()) { title ->
        b.titleView?.let { tv -> if (tv.text.toString() != title) tv.text = title }
    }
    b.tlView?.let { tlv ->
        if (tlv.visibility == View.VISIBLE && tlv.text.length != b.text.length) tlv.text = b.text.toString()
    }
}

/** 思考摘要更新策略: 句末即时切, 其余 600ms 节流——胶囊文字不再逐字闪 */
internal fun AiBubbleHolder.updateThinkingTitle(b: AiBubbleHolder.ThinkingBlock, nowNs: Long, apply: (String) -> Unit) {
    val tail = tailThinking(b).replace("\n", " ").trim()
    val last = tail.lastOrNull() ?: return
    if (last !in "。！？；!?;" && nowNs - lastTitleNs <= THINK_TITLE_THROTTLE_NS) return
    lastTitleNs = nowNs
    apply(snippet(tail))
}

/** 思考段结束: 封段等待下一事件(正文/工具/新思考), 状态行保持轮播 */
internal fun AiBubbleHolder.collapseThinking() {
    val b = activeThinking ?: return
    if (b.collapsed) return
    b.collapsed = true
    lastThinkChars = b.count   // 记住封段字数: 计数从"N字"过渡到"已思考N字", 不瞬间断尾
    activeThinking = null
    // 状态行形态下状态行本身即"生成中"指示, 不再另起三点加载行
}

// ===================== 行动轨道(方案A 原型) =====================

/** 确保行动轨道容器存在并停在 bubbleBox 末尾(跟随最新活动) */
internal fun AiBubbleHolder.ensureTrackRow() {
    if (trackCol != null) {
        // 已存在: 整条移到末尾, 新一轮思考/工具时轨道跟随最新输出位置
        trackWrap?.let { w ->
            (w.parent as? ViewGroup)?.let { p ->
                p.removeView(w)
                bubbleBox?.addView(w)
            }
        }
        return
    }
    val col = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    trackCol = col
    trackWrap = addChatBubble(col)
}

/** 行动轨道: 追加一行事件(思考💭/工具🔧), 复用 spine/bead 语言(竖线穿内容行+珠子悬于行间空隙);
 *  标题行默认展示(尾部摘要/工具名), 点击标题或珠子展开/收起详情块 */
internal fun AiBubbleHolder.appendTrackEvent(b: Any) {
    ensureTrackRow()
    val col = trackCol ?: return
    var thinkB: AiBubbleHolder.ThinkingBlock? = null
    var toolB: AiBubbleHolder.ToolBlock? = null
    val titleText: String
    val detailText: String
    when (b) {
        is AiBubbleHolder.ThinkingBlock -> {
            thinkB = b
            titleText = snippet(tailThinking(b).replace("\n", " ").trim())
            detailText = b.text.toString()
        }
        is AiBubbleHolder.ToolBlock -> {
            toolB = b
            titleText = b.name
            detailText = b.expandedText()
        }
        else -> return
    }
    val iconH = host.dp(18)
    val row = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        clipChildren = false   // 中间珠子负边距上移出界可见
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // 左列 spine: 珠子行顶, 竖线从珠子底边下方留白处起(跟随珠子, 线不穿珠)
    val spine = FrameLayout(host)
    spine.clipChildren = false   // 中间珠子负边距上移出界可见
    val lineColor = (THINK_TEXT and 0x00FFFFFF) or (0x55 shl 24)
    val beadGap = host.dp(4)   // 珠子下方留白: 线不贴珠子(给表情留一段)
    val beadTop = 0   // 珠子行顶: 行顶=上一行底, 中间珠子自然嵌在行间空隙(无负边距, 不被裁剪)
    // 竖线: 从珠子底边下方留白处起(跟随珠子); 本行为当前末行, 下端留白 4dp(不再被视作末行时再增大)
    spine.addView(View(host).apply { setBackgroundColor(lineColor) },
        FrameLayout.LayoutParams(host.dp(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = beadTop + iconH + beadGap
            bottomMargin = beadGap
        })
    val bead = ImageView(host).apply {
        val ic = if (b is AiBubbleHolder.ThinkingBlock) Ui.lucideBrain(host, THINK_TEXT, 15)
        else Ui.lucideWrench(host, THINK_TEXT, 15)
        setImageDrawable(ic)
        contentDescription = if (b is AiBubbleHolder.ThinkingBlock) "思考" else "工具"
    }
    spine.addView(bead, FrameLayout.LayoutParams(iconH, iconH).apply {
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        topMargin = beadTop
    })
    // 右列 body: 标题行 + 详情块(默认收起, 点击展开)
    val bodyCol = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = host.dp(Ui.SP1)
            topMargin = if (col.childCount == 0) host.dp(Ui.SP3) else host.dp(Ui.SP5)   // 首行内容在珠子下10dp; 中间行内容在珠子下20dp(珠子18+2留白)
            bottomMargin = 0   // 行间空隙由下一行 body topMargin 承担, 此处不留行底空隙
        }
    }
    val title = TextView(host).apply {
        text = titleText
        textSize = 13f
        setTextColor(THINK_TEXT)
        maxWidth = host.chatMaxW()
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(host.dp(Ui.SP1), host.dp(2), host.dp(Ui.SP1), host.dp(2))
    }
    val detail = TextView(host).apply {
        textSize = 12f
        setTextColor(THINK_TEXT)
        maxWidth = host.chatMaxW()
        setPadding(host.dp(Ui.SP3), host.dp(Ui.SP2), host.dp(Ui.SP3), host.dp(Ui.SP2))
        background = rounded(host.dp(10), floatBubbleColor(THINK_BG))
        elevation = host.dp(2).toFloat()   // 状态块阴影(2dp 次级)
        text = detailText
        visibility = View.GONE
        setTextIsSelectable(true)
    }
    val toggle: () -> Unit = {
        detail.visibility = if (detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        host.onStatusGrown()   // 展开/收起高度变化: 通知主层锚底跟随
    }
    title.setOnClickListener { toggle() }
    bead.setOnClickListener { toggle() }
    bodyCol.addView(title)
    bodyCol.addView(detail)
    row.addView(spine, LinearLayout.LayoutParams(host.dp(20), ViewGroup.LayoutParams.MATCH_PARENT))
    row.addView(bodyCol, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    // 行间空隙由 body topMargin 承担, 行底不再留空隙(无需旧末行恢复)
    col.addView(row)
    ensureTrackEnd(col)   // 追加事件后把 route 结尾标记重挂到轨道最末
    // 末行(route 前最后事件行)紧贴 route 收尾: 去掉行间空隙, 底部不留多余空白行
    val evtCnt = col.childCount
    if (evtCnt >= 3) {
        val lastLp = (col.getChildAt(evtCnt - 2) as? LinearLayout)
            ?.getChildAt(1)?.layoutParams as? LinearLayout.LayoutParams
        lastLp?.bottomMargin = 0
    }
    if (thinkB != null) { thinkB.titleView = title; thinkB.tlView = detail }
    if (toolB != null) { toolB.titleView = title; toolB.tlView = detail }
}

/** 行动轨道末尾: route 结尾标记(流程终点), 与珠子同列对齐(行顶), 每次追加事件后重挂到最末 */
internal fun AiBubbleHolder.ensureTrackEnd(col: LinearLayout) {
    trackEndRow?.let { col.removeView(it) }
    val iconH = host.dp(18)
    val end = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 0   // route 紧贴末行收尾, 底部不留空白行
        }
    }
    val left = FrameLayout(host)
    end.addView(left, LinearLayout.LayoutParams(host.dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
    val ic = ImageView(host).apply {
        setImageDrawable(Ui.lucideRoute(host, THINK_TEXT, 16))
        contentDescription = "完成"
    }
    left.addView(ic, FrameLayout.LayoutParams(iconH, iconH).apply {
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
    })
    col.addView(end)
    trackEndRow = end
}

// ===================== 单行状态行(09-24 重构) =====================
