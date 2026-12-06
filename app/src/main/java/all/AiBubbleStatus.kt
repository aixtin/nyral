package io.github.aixtin.nyral

import android.util.Log
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextSwitcher
import android.widget.TextView
/** 确保状态行存在并停在 bubbleBox 末尾(跟随最新活动): [💭/🔧 片段轮播] + [计数跳动] */
internal fun AiBubbleHolder.ensureStatusRow() {
    if (statusCol != null) {
        // 已存在: 整行(含 chatWrap 外层)移到末尾, 新一轮思考/工具时状态行跟随最新输出位置
        statusWrap?.let { w ->
            (w.parent as? ViewGroup)?.let { p ->
                p.removeView(w)
                bubbleBox?.addView(w)
            }
        }
        statusSealed = false
        statusCounter?.visibility = View.VISIBLE
        statusArrow?.visibility = View.GONE   // 新事件开始: 收起轻量版摘要箭头
        return
    }
    val c = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            // D31: 状态列顶边距 3dp——首行字心≈头像中心20dp(3+shell0+padding8=11dp);
            // 静态恢复列(fillAiRich)同步 3dp, 消除收尾重建跳动
            topMargin = host.dp(6)
        }
    }
    val shell = makeStatusShell(host).apply {
        val sw = TextSwitcher(host).apply {
            setFactory {
                TextView(host).apply {
                    // 2026-10-30 第三批: 折叠条降到 13sp(正文 15sp), 字阶与正文再拉开一级
                    textSize = Ui.FS_SM
                    setTextColor(THINK_TEXT)
                    maxLines = 1
                    // 宽度封顶(行整体不超 chatMaxW 且给右侧计数预留空间):
                    // LinearLayout 无 maxWidth, 移到内部 TextView; 若片段撑满 chatMaxW,
                    // 横向布局会把 wrap 计数 TextView 压成 AT_MOST 窄条导致"已思考N字"竖排(09-25)
                    maxWidth = host.chatMaxW() - host.dp(96)
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
            }
            inAnimation = AlphaAnimation(0f, 1f).apply { duration = (180L * TypewriterCenter.slowMul()).toLong() }
            outAnimation = AlphaAnimation(1f, 0f).apply { duration = (180L * TypewriterCenter.slowMul()).toLong() }
            // 固定最小宽: 片段文本长短变化时行宽稳定不抖
            minimumWidth = host.dp(64)   // 只兜住短片段("💭 …"量级), 避免 140dp 撑出大片右侧留白
        }
        val counter = TextView(host).apply {
            textSize = Ui.FS_CAP
            setTextColor(THINK_TEXT)
            maxLines = 1   // 兜底: 即使被压缩也不竖排(正常态有 sw maxWidth 预留, 不会触发截断)
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(sw, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(counter, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = host.dp(Ui.SP2)
        })
        val arrow = TextView(host).apply {
            text = "›"
            textSize = Ui.FS_SM
            setTextColor(THINK_TEXT)
            visibility = View.GONE
        }
        addView(arrow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = host.dp(Ui.SP1)
        })
        // 交互行不启用 textIsSelectable, 保证首次点击即展开
        setOnClickListener { toggleStatusExpand() }
    }
    c.addView(shell)
    // 挂载前先填充首帧内容(setCurrentText 无动画): 避免空壳先上屏、内容随后淡入(慢放下呈"空气泡先出现")
    statusCol = c
    statusSwitcher = shell.getChildAt(0) as? TextSwitcher
    statusCounter = shell.getChildAt(1) as? TextView
    statusArrow = shell.getChildAt(2) as? TextView
    lastSnippet = null
    lastThinkChars = 0
    currentSnippet()?.let { statusSwitcher?.setCurrentText(it); lastSnippet = it }
    updateStatusCounter()
    statusWrap = addChatBubble(c)
}

/** 当前应展示的片段: 活跃思考 tail / 最新工具(无结果=参数, 有结果=结果) */
internal fun AiBubbleHolder.currentSnippet(): String? {
    activeThinking?.let { b ->
        if (!b.collapsed) {
            return snippet(tailThinking(b).replace("\n", " ").trim())
        }
    }
    toolBlocks.lastOrNull()?.let { tb ->
        val r = tb.result?.trim().orEmpty()
        return if (r.isEmpty()) "${tb.name} · ${snippet(tb.arg)}"
        else "${tb.name} → ${snippet(r)}"
    }
    thinkingBlocks.lastOrNull()?.let {
        return thinkingSummaryLine(host, it.text.toString())   // 轻量版形态: 结束后显示首行摘要
    }
    return null
}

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

/** 片段轮播(快速刷新形态): 每 1s 取最新片段, 与当前不同才切换(淡入淡出) */
internal fun AiBubbleHolder.driveCarousel() {
    if (statusSealed) return
    cancelCarousel()
    val r = Runnable {
        carouselRunnable = null
        if (statusSealed) return@Runnable
        showSnippet()
        updateStatusCounter()   // 等待时长实时刷新(思考/工具态)
        driveCarousel()
    }
    carouselRunnable = r
    uiHandler.postDelayed(r, (STATUS_CAROUSEL_MS * TypewriterCenter.slowMul()).toLong())
}

internal fun AiBubbleHolder.cancelCarousel() {
    carouselRunnable?.let { uiHandler.removeCallbacks(it) }
    carouselRunnable = null
}

internal fun AiBubbleHolder.showSnippet() {
    if (statusSealed) return
    val s = currentSnippet() ?: return
    if (s == lastSnippet) return   // 内容没变不重切, 动画不空转
    lastSnippet = s
    statusSwitcher?.setText(s)
}

/** 状态行计数实时跳动: 思考态=当前段字数 / 工具态=累计工具数 */
internal fun AiBubbleHolder.updateStatusCounter() {
    if (statusSealed) return
    val tv = statusCounter ?: return
    val b = activeThinking
    val t = if (b != null && !b.collapsed) host.getString(R.string.count_chars, b.count)
    else if (toolBlocks.isNotEmpty()) host.getString(R.string.count_tools, toolBlocks.size)
    else null   // 轻量版形态: 思考结束后计数隐藏, 字数由摘要行"（N字）"承载
    if (t != null) {
        val wait = if (waitStage.isNotEmpty() && waitStartMs > 0) {
            val sec = (System.currentTimeMillis() - waitStartMs) / 1000
            " · ${waitStage} ${sec}s"
        } else ""
        tv.text = t + wait
        tv.visibility = View.VISIBLE
    } else tv.visibility = View.GONE
}

/** 状态行展开/收起动画时长(ms): 跟随全局慢放倍数, 慢放时时间线展开同步变慢(09-24) */
internal fun AiBubbleHolder.statusToggleAnimMs(): Long =
    (220L * TypewriterCenter.slowMul()).toLong().coerceAtLeast(1L)

/** 状态行点击: 原地展开/收起脉络时间线(竖线+圆点+思考/工具块, 非弹窗) */
internal fun AiBubbleHolder.toggleStatusExpand() {
    Log.d("SlowDbg", "statusToggle expand=" + statusExpanded + " slowMul=" + TypewriterCenter.slowMul() + " dur=" + statusToggleAnimMs())
    // 2026-11-29 用户拍板: 撤掉 200 字分流, 统一原地展开——抽屉限高 200dp 内部滚动,
    // 长思考直接在抽屉里滚, 不再弹底部面板(观感如被截断)
    val col = statusCol ?: return
    host.markUserTakeover()   // 展开/收起视同用户接管, 防自动滚动追底(09-24)
    statusToggleAnim?.cancel()
    val colH0 = col.height
    val colBaseY = IntArray(2).also { col.getLocationInWindow(it) }[1]
    statusExpanded = !statusExpanded
    statusArrow?.animate()?.rotation(if (statusExpanded) 90f else 0f)?.setDuration(200)?.start()
    if (statusExpanded) {
        if (timelineView == null) {
            val pairs = statusEvents()
            timelineView = buildThinkingDrawer(host, pairs.map { it.first }) { i, tv ->
                // 建立 block->时间线块映射, 流式追加实时刷新(只 setText 不重建)
                when (val src = pairs.getOrNull(i)?.second) {
                    is AiBubbleHolder.ThinkingBlock -> src.tlView = tv
                    is AiBubbleHolder.ToolBlock -> src.tlView = tv
                }
            }
        }
        val tl = timelineView ?: return
        // 预测量 wrap 高度(尚未 addView, 用 col 宽度约束)
        tl.measure(
            View.MeasureSpec.makeMeasureSpec(col.width - col.paddingLeft - col.paddingRight, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val targetH = tl.measuredHeight.coerceAtLeast(1)
            .coerceAtMost(host.dp(200))   // 轻量版: 抽屉限高 200dp, 超出内部滚动
        val lp = tl.layoutParams
        col.addView(tl, 1)
        lp.height = 0
        tl.alpha = 0f
        val anim = ValueAnimator.ofInt(0, targetH).apply {
            duration = statusToggleAnimMs()
            interpolator = DecelerateInterpolator()
            addUpdateListener { v ->
                lp.height = v.animatedValue as Int
                tl.alpha = v.animatedFraction.coerceIn(0f, 1f)
                col.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    tl.alpha = 1f
                    statusToggleAnim = null
                    host.compensateStatusToggle(col, colH0, colBaseY)
                }
                override fun onAnimationCancel(a: Animator) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    tl.alpha = 1f
                    statusToggleAnim = null
                }
            })
        }
        statusToggleAnim = anim
        anim.start()
    } else {
        val tl = timelineView
        if (tl != null && tl.parent === col) {
            val startH = tl.height.coerceAtLeast(1)
            val anim = ValueAnimator.ofInt(startH, 0).apply {
                duration = statusToggleAnimMs()
                interpolator = AccelerateInterpolator()
                addUpdateListener { v ->
                    tl.layoutParams.height = v.animatedValue as Int
                    tl.alpha = (1f - v.animatedFraction).coerceIn(0f, 1f)
                    col.requestLayout()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        col.removeView(tl)
                        statusToggleAnim = null
                        host.compensateStatusToggle(col, colH0, colBaseY)
                    }
                    override fun onAnimationCancel(a: Animator) {
                        statusToggleAnim = null
                    }
                })
            }
            statusToggleAnim = anim
            anim.start()
        } else {
            host.compensateStatusToggle(col, colH0, colBaseY)
        }
    }
    col.requestLayout()
}

/** 流式事件 -> 时间线展示数据(思考/工具; 正文段已有独立气泡, 不进时间线), 附源 block 引用 */
internal fun AiBubbleHolder.statusEvents(): List<Pair<StatusEvent, Any?>> = timelineEvents.mapNotNull { e ->
    when (e) {
        is AiBubbleHolder.ThinkingBlock -> StatusEvent("think", e.text.toString(), "", "", "") to e
        is AiBubbleHolder.ToolBlock -> StatusEvent("tool", "", e.name, e.arg, e.result ?: "") to e
        else -> null
    }
}

/** 展开状态下流式刷新: 思考全文/工具结果实时更新到时间线块(只 setText 不重建, 无变化跳过防重排) */
internal fun AiBubbleHolder.refreshExpandedTimeline() {
    // 内联呈现(2026-12-01): 展开态改由 tlView 非空标记(单事件抽屉), statusExpanded 恒为 false
    if (!statusExpanded && thinkingBlocks.all { it.tlView == null } && toolBlocks.all { it.tlView == null }) return
    // 2026-11-30 ANR 修复: 展开态此前每帧(16ms)全量 setText 未截断思考全文,
    // DynamicLayout 全量重排随时长线性上涨, 弱机直接打爆主线程; 现截断 + 200ms 节流
    val nowNs = System.nanoTime()
    if (nowNs - lastTlRefreshNs < 200_000_000L) return
    lastTlRefreshNs = nowNs
    for (e in timelineEvents) {
        when (e) {
            is AiBubbleHolder.ThinkingBlock -> e.tlView?.let {
                val t = safeTimelineText(host, e.text.toString())
                if (it.text.toString() != t) it.text = t
            }
            is AiBubbleHolder.ToolBlock -> e.tlView?.let {
                val t = safeTimelineText(host, e.expandedText(host))
                if (it.text.toString() != t) it.text = t
            }
            else -> {}
        }
    }
}

/** 工具调用开始: 内联工具行实时展示工具名, 工具块进脉络时间线 */
internal fun AiBubbleHolder.showTool(name: String, arg: String) {
    clearToolPending()   // 参数生成完毕, 进入真实工具阶段
    sealCurrentContent()   // 工具调用同样先冻结当前正文段, 与恢复时间线一致
    removeStatus()
    // 原地换装(2026-12-02): 记下三点行槽位, 工具行原位顶替, 消除删行+插行的切换跳变
    val slot = loadingRow?.let { lr -> (lr.parent as? ViewGroup)?.let { p -> p to p.indexOfChild(lr) } }
    stopLoading()
    statusSealed = false
    waitStage = host.getString(R.string.stage_tool)
    waitStartMs = System.currentTimeMillis()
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

/** 工具结果回填: 展开态刷新时间线块, 内联工具卡状态切到「成功 · 耗时」绿色 */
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
