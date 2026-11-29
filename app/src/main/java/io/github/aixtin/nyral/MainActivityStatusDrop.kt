package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.cancel
import android.widget.FrameLayout
import android.widget.ScrollView
internal fun MainActivity.toggleStatusDrop(summary: View, events: List<StatusEvent>) {
    markUserTakeover()   // 展开/收起视同用户接管, 防自动滚动追底(09-24)
    if (statusDropPanel != null && statusDropAnchor === summary) {
        dismissStatusDrop(true)
        return
    }
    // 已有面板先移除(换锚点)
    dismissStatusDrop(false)
    val token = ++statusDropToken   // 本代展开动画标识: 取代一切旧动画回调
    val host = this
    val tl = buildStatusTimeline(host, events)
    val panel = ScrollView(host).apply {
        isFillViewport = true   // 内容宽铺满面板
        setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
        background = rounded(dp(12), floatBubbleColor(THINK_BG))
        elevation = dp(8).toFloat()
        isClickable = true   // 拦截点击不穿透到底层
    }
    panel.addView(tl, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    // 定位: summary 窗口坐标 -> chatArea 内坐标(锚点正下方, 窗帘向下垂)
    val sLoc = IntArray(2); summary.getLocationInWindow(sLoc)
    val cLoc = IntArray(2); chatArea.getLocationInWindow(cLoc)
    val left = sLoc[0] - cLoc[0]
    val gap = dp(8)   // 面板与气泡间距(09-27 用户反馈: 顶部边框贴太近)
    val top = sLoc[1] - cLoc[1] + summary.height + gap
    // 目标高度: 内容全高 clamp 到聊天区可视下边界(dp(12) 留白), 超高时面板内 ScrollView 可滚动
    // 宽度解耦(2026-10-20): 展开面板不固定跟随 summary 宽; 先按内容自然宽测量,
    // 再 clamp 到 [max(summary宽,120dp), 各模式最大宽 chatMaxW] 之间, 宽度随内容自适应
    panel.measure(
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    val naturalW = panel.measuredWidth.coerceAtLeast(dp(120))
    val rightLimit = (chatArea.width - dp(12) - left).coerceAtLeast(dp(120))
    val wMaxLimit = minOf(chatMaxW(), rightLimit)
    val wMin = summary.width.coerceAtLeast(dp(120)).coerceAtMost(wMaxLimit)   // 下限不超上限, 防区间反序
    val wMax = naturalW.coerceIn(wMin, wMaxLimit)
    // 最终宽度重测高度(宽度 clamp 后文本换行变化, 高度需按最终宽重算)
    panel.measure(
        View.MeasureSpec.makeMeasureSpec(wMax, View.MeasureSpec.AT_MOST),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    val contentH = panel.measuredHeight.coerceAtLeast(1)
    val availBottom = cLoc[1] + chatArea.height - dp(12)
    val maxH = (availBottom - (sLoc[1] + summary.height + gap)).coerceAtLeast(dp(80))
    val targetH = contentH.coerceAtMost(maxH)
    val lp = FrameLayout.LayoutParams(wMax, 0).apply {
        gravity = Gravity.TOP or Gravity.START
        leftMargin = left
        topMargin = top
    }
    chatArea.addView(panel, lp)
    statusDropPanel = panel
    statusDropAnchor = summary
    val dur = (220L * TypewriterCenter.slowMul()).toLong().coerceAtLeast(1L)
    statusDropAnim = ValueAnimator.ofInt(0, targetH).apply {
        duration = dur
        interpolator = DecelerateInterpolator()
        addUpdateListener { va ->
            if (token != statusDropToken) { va.cancel(); return@addUpdateListener }   // 旧代帧: 自停, 不碰新状态
            lp.height = va.animatedValue as Int
            panel.requestLayout()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (token != statusDropToken) return   // 已被新代取代: 状态归新代管
                lp.height = targetH   // 保持 clamp 后高度, 防 ScrollView wrap 回内容全高超屏
                statusDropAnim = null
            }
        })
        start()
    }
}

internal fun MainActivity.dismissStatusDrop(animate: Boolean) {
    val panel = statusDropPanel ?: return
    val lp = panel.layoutParams as? FrameLayout.LayoutParams ?: return
    val token = ++statusDropToken   // 本代操作: 旧动画回调(token 不匹配)全部失效, 防连点竞态
    val startH = lp.height
    statusDropAnim?.cancel()
    statusDropAnim = null
    if (!animate || startH <= 0) {
        removeDropPanel(panel)
        return
    }
    val dur = (180L * TypewriterCenter.slowMul()).toLong().coerceAtLeast(1L)
    statusDropAnim = ValueAnimator.ofInt(startH, 0).apply {
        duration = dur
        interpolator = DecelerateInterpolator()
        addUpdateListener { va ->
            if (token != statusDropToken) { va.cancel(); return@addUpdateListener }   // 旧代帧: 自停
            lp.height = va.animatedValue as Int
            panel.requestLayout()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (token != statusDropToken) return   // 已被新代取代: 不碰状态
                removeDropPanel(panel)
            }
        })
        start()
    }
}

/** 幂等移除下拉面板(09-25 连点竞态修复): 仅当仍在 chatArea 才移除, 同步清状态引用 */
internal fun MainActivity.removeDropPanel(panel: View) {
    if (panel.parent === chatArea) chatArea.removeView(panel)
    if (statusDropPanel === panel) {
        statusDropPanel = null
        statusDropAnchor = null
    }
    statusDropAnim = null
}
