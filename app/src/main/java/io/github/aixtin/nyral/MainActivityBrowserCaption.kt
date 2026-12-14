package io.github.aixtin.nyral

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 浏览器字幕条(2026-12-05 新增)
 *
 * 问题: 浏览器打开时聊天层浮在网页之上、气泡半透明, 既挡网页又看不清; 状态带左侧空白无内容。
 * 方案: 浏览器窗口底缘上收 CAPTION_H_DP, 让出一条独立字幕条, 单行流式跟随 AI 最新输出;
 *       点击展开浮层看本轮完整正文, 关掉后布局不变。
 * 字段为可空类型: 构建在扩展函数里完成, lateinit 字段无法在类外赋值。
 */

/** 字幕条高度(dp): adjustBrowserWindow 据此为它让出高度 */
internal const val CAPTION_H_DP = 40

/** 正文缓冲上限: 只留尾部, 字幕与浮层共用 */
private const val CAPTION_BUF_MAX = 4000

/** 单行最多字符数, 超出保留尾部(最新内容在末尾) */
private const val CAPTION_LINE_MAX = 60

/** 浮层最大高度占屏比 */
private const val CAPTION_PANEL_MAX_RATIO = 0.55f

private const val CAPTION_TEXT_SP = 12f
private const val CAPTION_ARROW_SP = 11f
private const val CAPTION_RADIUS_DP = 12
private const val CAPTION_PANEL_RADIUS_DP = 16
private const val CAPTION_PANEL_TEXT_SP = 13f
private const val MASK_COLOR = 0x33000000
private const val CAPTION_ELEVATION_DP = 6
private const val CAPTION_MIN_W_DP = 200
private const val CAPTION_MIN_H_DP = 120
private const val CAPTION_ANIM_MS = 160L

/** 构建字幕条本体: 依赖 root 已存在, 在 setupBrowserLayerAndCallbacks 内调用 */
internal fun MainActivity.buildBrowserCaptionUi() {
    val cap = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(Ui.SP3), 0, dp(Ui.SP2), 0)
        background = GradientDrawable().apply {
            setColor(Ui.SURFACE)
            cornerRadius = dp(CAPTION_RADIUS_DP).toFloat()
            setStroke(dp(1), Ui.STROKE)
        }
        elevation = dp(CAPTION_ELEVATION_DP).toFloat()
        visibility = View.GONE
        setOnClickListener { toggleCaptionPanel() }
    }
    captionDot = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Ui.SUB)
        }
        layoutParams = LinearLayout.LayoutParams(dp(Ui.SP1), dp(Ui.SP1)).apply { rightMargin = dp(Ui.SP2) }
    }
    cap.addView(captionDot)
    captionText = TextView(this).apply {
        textSize = CAPTION_TEXT_SP
        setTextColor(Ui.TEXT)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    cap.addView(captionText)
    captionArrow = TextView(this).apply {
        text = "\u2304"   // 2026-12-13: 与全局箭头统一, 细雪佛龙替代实心三角
        textSize = CAPTION_ARROW_SP
        setTextColor(Ui.SUB)
        gravity = Gravity.CENTER
        setPadding(dp(Ui.SP2), 0, dp(Ui.SP1), 0)
    }
    cap.addView(captionArrow)
    browserCaption = cap
}

/** 展开浮层(遮罩 + 卡片): 加在 root 最上层, 由 toggleCaptionPanel 定位 */
internal fun MainActivity.buildCaptionPanelUi() {
    val mask = View(this).apply {
        setBackgroundColor(MASK_COLOR)
        visibility = View.GONE
        setOnClickListener { hideCaptionPanel() }
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            cornerRadius = dp(CAPTION_PANEL_RADIUS_DP).toFloat()
            setStroke(dp(1), Ui.STROKE)
        }
        elevation = dp(CAPTION_ELEVATION_DP).toFloat()
        visibility = View.GONE
    }
    val sv = ScrollView(this)
    val body = TextView(this).apply {
        textSize = CAPTION_PANEL_TEXT_SP
        setTextColor(Ui.TEXT)
        setLineSpacing(dp(Ui.SP1).toFloat(), 1f)
        setTextIsSelectable(true)
    }
    sv.addView(body, ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    panel.addView(sv, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    captionMask = mask
    captionPanel = panel
    captionPanelText = body
}

/** 定位字幕条: 底缘恒锚定输入栏上缘(capTop = 输入栏顶缘 - 字幕条高度, 内含 8dp 间隙)。
 *  空间充裕时与旧"窗口底缘+gap"锚法逐像素等价; 矮窗格(横屏分屏)下浏览器窗口被 120dp
 *  最小高度撑过间隙时, 字幕条浮在窗口底缘之上, 不再叠压输入行/锁/骷髅按钮。 */
internal fun MainActivity.placeBrowserCaption(capTop: Int) {
    val cap = browserCaption ?: return
    val lp = (cap.layoutParams as? FrameLayout.LayoutParams)
        ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(CAPTION_H_DP))
    lp.topMargin = capTop
    lp.height = dp(CAPTION_H_DP)
    lp.leftMargin = dp(Ui.SP4)
    lp.rightMargin = dp(Ui.SP4)
    cap.layoutParams = lp
    // 展开面板跟随字幕条: 键盘弹出/收起时字幕条位移, 面板同步贴到新位置(否则停在顶起位置不掉下来)
    if (captionPanel?.visibility == View.VISIBLE) {
        val newBottom = (root.height - capTop + dp(Ui.SP2)).coerceAtLeast(dp(Ui.SP2))
        val plp = captionPanel?.layoutParams as? FrameLayout.LayoutParams
        if (plp == null || plp.bottomMargin != newBottom) {
            layoutCaptionPanel(capTop)
        }
    }
}

/** 浏览器开关时切换字幕条: 关闭即收起浮层并清空缓冲 */
internal fun MainActivity.setCaptionActive(active: Boolean) {
    captionActive = active
    browserCaption?.visibility = if (active) View.VISIBLE else View.GONE
    if (!active) {
        hideCaptionPanel()
        captionBuf.setLength(0)
        captionText?.text = ""
        // 圆点同步回灰: 缓冲已清空, 不重置会让重开后的空字幕条残留上一次的点亮态
        (captionDot?.background as? GradientDrawable)?.setColor(Ui.SUB)
    }
}

/** 浏览器开关时的状态带切换: 左半动作短句 + 字幕条显隐 */
internal fun MainActivity.applyBrowserBarMode(float: Boolean) {
    browserActionText?.visibility = if (float) View.VISIBLE else View.GONE
    statusSpacer?.visibility = if (float) View.GONE else View.VISIBLE
    setCaptionActive(float)
}

/** 流式增量入口: 非激活态直接丢弃, 不攒无用缓冲 */
internal fun MainActivity.pushBrowserCaption(delta: String) {
    if (!captionActive || delta.isEmpty()) return
    runOnUiThread {
        captionBuf.append(delta)
        if (captionBuf.length > CAPTION_BUF_MAX) {
            captionBuf.delete(0, captionBuf.length - CAPTION_BUF_MAX)
        }
        renderCaptionLine()
    }
}

/** 单行渲染: 取最后一个非空行, 超长保留尾部(最新文字在后) */
internal fun MainActivity.renderCaptionLine() {
    val tv = captionText ?: return
    val last = captionBuf.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
    tv.text = when {
        last.isEmpty() -> ""
        last.length > CAPTION_LINE_MAX -> "…" + last.takeLast(CAPTION_LINE_MAX)
        else -> last
    }
    (captionDot?.background as? GradientDrawable)?.setColor(if (last.isEmpty()) Ui.SUB else Ui.PRIMARY)
}

/** 展开浮层: 底部对齐字幕条上缘, 高度按内容自适应, 上限半屏 */
internal fun MainActivity.toggleCaptionPanel() {
    val panel = captionPanel ?: return
    when {
        panel.visibility == View.VISIBLE -> hideCaptionPanel()
        captionBuf.isNotEmpty() -> showCaptionPanel()
    }
}

/** 依字幕条当前位置定位展开面板: 内容自适应高度, 上限半屏, 键盘顶起时不越过字幕条上方空间。
 *  capTopOverride: 字幕条新顶缘(布局未落地时传计算值, 键盘弹出/收起的跟随重定位用) */
private fun MainActivity.layoutCaptionPanel(capTopOverride: Int? = null) {
    val panel = captionPanel ?: return
    val capTop = capTopOverride ?: browserCaption?.top ?: return
    val w = (root.width - dp(Ui.SP4) * 2).coerceAtLeast(dp(CAPTION_MIN_W_DP))
    val maxH = (root.height * CAPTION_PANEL_MAX_RATIO).toInt()
        .coerceAtMost((capTop - dp(Ui.SP3)).coerceAtLeast(dp(CAPTION_MIN_H_DP)))
    panel.measure(
        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
    val h = panel.measuredHeight.coerceIn(dp(CAPTION_MIN_H_DP), maxH)
    val lp = (panel.layoutParams as? FrameLayout.LayoutParams)
        ?: FrameLayout.LayoutParams(w, h)
    lp.width = w
    lp.height = h
    lp.gravity = Gravity.BOTTOM
    lp.leftMargin = dp(Ui.SP4)
    lp.rightMargin = dp(Ui.SP4)
    lp.bottomMargin = (root.height - capTop + dp(Ui.SP2)).coerceAtLeast(dp(Ui.SP2))
    panel.layoutParams = lp
}

private fun MainActivity.showCaptionPanel() {
    val panel = captionPanel ?: return
    val tv = captionPanelText ?: return
    tv.text = captionBuf.toString().trim()
    captionMask?.visibility = View.VISIBLE
    layoutCaptionPanel()
    panel.visibility = View.VISIBLE
    panel.alpha = 0f
    panel.translationY = dp(Ui.SP2).toFloat()
    panel.animate().alpha(1f).translationY(0f).setDuration(CAPTION_ANIM_MS).start()
}

internal fun MainActivity.hideCaptionPanel() {
    captionPanel?.visibility = View.GONE
    captionMask?.visibility = View.GONE
}
