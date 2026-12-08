package io.github.aixtin.nyral

import android.util.Log
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
internal fun AiBubbleHolder.scheduleRefresh() {
    if (refreshPending) return
    refreshPending = true
    uiHandler.postDelayed({
        refreshPending = false
        flush()
    }, 16)
}

/** 一次性应用最新文本 + 滚动到底, 每帧最多一次; 正文渲染交给打字机(typeTick), 此处只管状态行(计数/展开块),
 *  片段轮播独立节奏(driveCarousel), 避免双重 setText 互抢导致抽搐 */
internal fun AiBubbleHolder.flush() {
    updateStatusCounter()
    refreshExpandedTimeline()
}

/** 思考块内只显示最后一段: 尾段起点增量维护(appendThinking/showThinking), 不再每 delta 全文倒扫 */
internal fun AiBubbleHolder.tailThinking(b: AiBubbleHolder.ThinkingBlock): String {
    val tail = if (b.tailStart in 1..b.text.length) b.text.substring(b.tailStart) else b.text.toString()
    return tail.trim().ifEmpty { b.text.toString().trim() }
}

internal fun AiBubbleHolder.createStreamingBox(): LinearLayout {
    maxW = host.chatMaxW()
    // 独立气泡容器: 不再包裹大气泡背景, 思考/工具/正文各自成为独立气泡, 按真实顺序竖向排列
    val box = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false   // 气泡阴影不被父容器裁剪
        layoutParams = LinearLayout.LayoutParams(
            // 青春版同款(2026-12-02 宽度修复): Agent 模式列固定满宽, 思考/工具行(MATCH_PARENT)
            // 不再被短思考文本带窄整列(此前 WRAP_CONTENT 列宽=最宽子行, 思考 2 字时正文全列变窄,
            // 正文到达后又弹回); 聊天模式维持 WRAP_CONTENT(内容列已显式 chatMaxW 走廊宽)
            if (ModeConfig.chatMode()) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.START
            topMargin = host.dp(Ui.SP2)
        }
    }
    // 不再直接挂父容器: 气泡盒由 ChatRow.Streaming 持有, 由 ChatAdapter.attachStreaming 挂到 item 容器
    bubbleBox = box
    host.enterBubble(box)
    // D5: 流式行补 Discord 消息头(与静态恢复 fillAiRich 同款同分组规则)——
    // 此前流式期间无名字+时间, 回复完成重建静态行才出现, 视觉上断一层
    host.session.streamingRow?.let { row ->
        if (host.chatGroupStart(row)) {
            box.addView(host.chatMsgHeader("Nyral", System.currentTimeMillis(), false))
        }
    }
    // 内联呈现(2026-12-01): 聊天模式整条回复一个头像——思考行/工具行/正文段竖排在同一列,
    // 列整体包进单个 chatWrap; Agent 模式维持直插 bubbleBox(无头像)
    if (ModeConfig.chatMode()) {
        val col = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            layoutParams = LinearLayout.LayoutParams(
                // 聊天模式守头像走廊: 列宽=chatMaxW(w-120dp), 工具卡/思考行(MATCH_PARENT)与正文
                // (maxWidth 同值)右缘统一停在右侧头像内侧, 与用户气泡右锚点对称(2026-12-01)
                host.chatMaxW(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        contentCol = col
        box.addView(host.chatWrap(col, false))
    }
    // 新一轮等待开始: 清掉上一轮计时(起点归零), 避免秒数从上轮累计
    stopDotsTimer()
    dotsTimer = null
    dotsStartMs = 0L
    return box
}

/** 视图挂载路由(2026-12-01 内联呈现): 聊天模式进单头像列(contentCol), Agent 模式原样直插 bubbleBox */
internal fun AiBubbleHolder.addChatBubble(view: View?): View? {
    if (view == null) return null
    return if (ModeConfig.chatMode()) {
        val col = contentCol
        if (col != null) {
            col.addView(view)
            view
        } else {
            // 列未建(理论不可达): 兜底走旧路径
            val w = host.chatWrap(view, false)
            bubbleBox?.addView(w)
            w
        }
    } else {
        bubbleBox?.addView(view)
        view
    }
}

/** 等待时长文案: <60s 只到秒, 之后 分+补零秒 */
internal fun AiBubbleHolder.elapsedText(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return if (s < 60L) host.getString(R.string.elapsed_sec, s) else host.getString(R.string.elapsed_min, s / 60L, (s % 60L).toString().padStart(2, '0'))
}

/** P2-1(2026-11-07): 工具参数流式生成提示文案; 非空时覆盖三点旁计时文案。
 *  场景: 模型把长文塞进 artifact_save 等写操作参数, 期间既无思考也无正文增量,
 *  用户看到的是"点了没反应"。此处把"正在生成 xxx · N KB"挂在同一行, 不新增视图。 */

/** 三点旁文案: 有生成进度时以进度为主, 计时附后; 否则只显示计时 */
internal fun AiBubbleHolder.dotsText(): String {
    val ms = SystemClock.uptimeMillis() - (if (dotsStartMs == 0L) SystemClock.uptimeMillis() else dotsStartMs)
    val stage = pendingToolLabel ?: return elapsedText(ms)
    return stage + " · " + elapsedText(ms)
}

/** 工具参数流式进度(主线程调用): 参数每增长若干字节刷新一次, 正文已在流式输出时不打扰 */
@Suppress("MagicNumber") // 字节→KB 的换算是展示层固定比例
internal fun AiBubbleHolder.showToolPending(name: String, bytes: Int) {
    // 正文正在流式输出: 用户已看到东西在动, 不再插队提示
    if (contentBlocks.any { !it.done }) return
    val kb = bytes / 1024
    val label = name.ifBlank { host.getString(R.string.tool_params) }
    pendingToolLabel = if (kb >= 1) host.getString(R.string.tool_generating_kb, label, kb) else host.getString(R.string.tool_generating, label)
    if (dotsTimer == null) showLoading()
    val tv = dotsTimer ?: return
    tv.text = dotsText()
    uiHandler.removeCallbacks(dotsTicker)
    if (tv.isAttachedToWindow) uiHandler.postDelayed(dotsTicker, 1000L) else tv.postDelayed(dotsTicker, 1000L)
}

/** 清除生成进度提示(正文开始/工具真正开始/收尾时调用) */
internal fun AiBubbleHolder.clearToolPending() {
    if (pendingToolLabel == null) return
    pendingToolLabel = null
    dotsTimer?.text = dotsText()
}

/** 每秒刷新三点旁计时; 视图已脱离窗口则自动停表, 防脱离后空转 */

/** 启动/续跑计时(同一轮等待沿用原起点, 不因占位行重建而归零);
 *  此时占位行尚未挂载, 首帧必须异步挂起, 否则同步 run 会被 attach 守卫判空 */
internal fun AiBubbleHolder.startDotsTimer() {
    if (dotsStartMs == 0L) dotsStartMs = SystemClock.uptimeMillis()
    uiHandler.removeCallbacks(dotsTicker)
    val tv = dotsTimer ?: return
    tv.text = dotsText()
    tv.removeCallbacks(dotsTicker)
    if (tv.isAttachedToWindow) uiHandler.postDelayed(dotsTicker, 1000L)
    else tv.postDelayed(dotsTicker, 1000L)
}

/** 停表: 仅撤掉刷新回调, 起点保留到本轮真正结束 */
internal fun AiBubbleHolder.stopDotsTimer() {
    uiHandler.removeCallbacks(dotsTicker)
    dotsTimer?.removeCallbacks(dotsTicker)
}

/** 生成等待指示(阶段1 请求/翻记忆期): 三点指示器; 状态行存在时状态行即活动指示, 不再重复 */
internal fun AiBubbleHolder.showLoading() {
    if (loadingRow != null || contentBlocks.isNotEmpty() || statusCol != null) return
    // v8.7 呼吸闪烁降噪: 原三点错相位无限呼吸(900ms 循环 alpha 0.25~1.0)在聊天模式下
    // 与头像气泡相邻, 视觉呈"头像跟气泡呼吸式闪烁"(用户反馈); 改为静态三点保持加载语义,
    // 消息到达后由 stopLoading 移除, 不再循环明暗
    loadingAnim = null
    loadingRow = addChatBubble(makeDotsRow())
    android.util.Log.i("Nyral", "startLoading blocks=" + contentBlocks.size)
}

/** 三点占位行(等待/正文静默共用): 请求期由 showLoading 挂 loadingRow;
 *  正文输出期由 ensureBodyDots 接管为 bodyDots, 收尾原位淡出 */
internal fun AiBubbleHolder.makeDotsRow(): LinearLayout {
    val row = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // 状态行三态恒高(2026-12-09): 行高 26dp 与思考行/摘要槽同高, 连接->思考零跳变;
        // 用 minimumHeight 补齐(骷髅仅 20dp), 不靠 padding 凑——上一版注释改了 padding 没落上, 实际 20dp 造成连接->思考顶起 6dp
        minimumHeight = host.dp(26)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // D6-4: 等待行骷髅(无嘴版)带头, 每 2.4s 眨一次眼(闭眼 160ms)
    row.addView(ImageView(host).apply {
        setImageResource(R.drawable.ic_skull_wait)
        layoutParams = LinearLayout.LayoutParams(host.dp(20), host.dp(20)).apply {
            rightMargin = host.dp(5)
        }
    })
    val blink = object : Runnable {
        var closed = false
        override fun run() {
            val skull = row.getChildAt(0) as? ImageView ?: return
            if (!skull.isAttachedToWindow) { blinkRunnable = null; return }
            closed = !closed
            skull.setImageResource(if (closed) R.drawable.ic_skull_wait_blink else R.drawable.ic_skull_wait)
            uiHandler.postDelayed(this, if (closed) 160L else 2400L)
        }
    }
    blinkRunnable = blink
    uiHandler.postDelayed(blink, 2400L)
    repeat(3) { i ->
        row.addView(View(host).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(THINK_TEXT)
            }
            val lp = LinearLayout.LayoutParams(host.dp(6), host.dp(6))
            if (i > 0) lp.leftMargin = host.dp(Ui.SP1)
            layoutParams = lp
        })
    }
    val tv = TextView(host).apply {
        text = host.getString(R.string.elapsed_zero)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(THINK_TEXT)
        includeFontPadding = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = host.dp(Ui.SP2)
        }
    }
    row.addView(tv)
    dotsTimer = tv
    startDotsTimer()
    return row
}


/** 静默分层: 确保正文三点占位在气泡盒末尾(请求期 loadingRow 直接接管, 避免重建闪烁) */
internal fun AiBubbleHolder.ensureBodyDots() {
    if (bodyDots != null) return
    // 流式渐显(2026-10-29): 已有真实正文视图(活段逐字/封段成品)在屏, 三点占位不再复活
    if (contentBlocks.any { it.view != null }) return
    if (loadingRow != null) {
        bodyDots = loadingRow
        loadingRow = null
        startDotsTimer()
        return
    }
    bodyDots = addChatBubble(makeDotsRow())
    startDotsTimer()
}

internal fun AiBubbleHolder.removeBodyDots() {
    bodyDots?.let { (it.parent as? ViewGroup)?.removeView(it) }
    bodyDots = null
    stopDotsTimer()
    dotsTimer = null
    dotsStartMs = 0L
}

internal fun AiBubbleHolder.startLiveTick() {
    if (liveTicking) return
    liveTicking = true
    uiHandler.postDelayed(liveTick, LIVE_TICK_MS)
}

internal fun AiBubbleHolder.stopLoading() {
    // 内联呈现(2026-12-01): 三点行挂在 contentCol 内, 按实际父容器移除
    loadingRow?.let { (it.parent as? ViewGroup)?.removeView(it) }
    loadingRow = null
    loadingAnim?.cancel()
    loadingAnim = null
    blinkRunnable?.let { uiHandler.removeCallbacks(it) }
    blinkRunnable = null
    stopDotsTimer()
}

// ===================== Agent 单轨折叠流(2026-10-25) =====================
// (2026-11-29 清除: 折叠胶囊+就地展开方案 2026-11-16 停用后已死代码, 整段删除;
//  行动轨道(方案A)已扶正为 Agent 模式默认形态, 历史见 git)

/** Agent 正文全宽无框判定(2026-11-16 从 agentFold 拆出): 思考/工具形态与正文形态解耦,
 *  非聊天模式正文仍全宽直排无气泡 */
internal fun AiBubbleHolder.agentWideBody(): Boolean = !ModeConfig.chatMode()

/** 原地换装(2026-12-02): 三点占位是列首行时, 继任正文视图顶部内容起点锚定 12dp
 *  (D31c 正文首行字心=头像中心的流式口径, 2026-12-09 起与三点行 padding 解耦:
 *  三点行降 26dp 后不再以三点 padding 为锚, 静态恢复首行同口径 fillAiRich.addSegFirst) */
internal fun AiBubbleHolder.alignBodyFirstRow(v: View) {
    val d = bodyDots ?: return
    val p = d.parent as? ViewGroup ?: return
    if (p.indexOfChild(d) != 0) return
    (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
        host.dp(12) - v.paddingTop
}
