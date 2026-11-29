package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.util.Log
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.os.Build
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.cancel
/** 抽屉开合统一动画: 面板位移 + 遮罩深度 + 主界面下沉三路同帧驱动(点击开合/跟手吸附/手势取消共用) */
internal fun MainActivity.animateDrawer(open: Boolean, dur: Long) {
    drawerAnimator?.cancel()
    drawerOpen = open
    val from = mainSinkP
    val to = if (open) 1f else 0f
    if (open) drawerMask.visibility = View.VISIBLE
    var cancelled = false
    drawerAnimator = ValueAnimator.ofFloat(from, to).apply {
        duration = dur
        interpolator = android.view.animation.DecelerateInterpolator(1.3f)
        addUpdateListener {
            val p = it.animatedValue as Float
            drawerPanel.translationX = -DRAWER_WIDTH.toFloat() * (1f - p)
            drawerMask.alpha = p
            setMainSink(p)
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (open) drawerMask.alpha = 1f
                else {
                    drawerMask.alpha = 0f
                    drawerMask.visibility = View.GONE
                }
                drawerAnimator = null
                // 左抽屉展开到位轻震(与汉堡联动同款, 收起不震, 尊重系统触觉开关)
                if (open && !cancelled) {
                    root.performHapticFeedback(
                        if (android.os.Build.VERSION.SDK_INT >= 27)
                            android.view.HapticFeedbackConstants.CLOCK_TICK
                        else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                    )
                }
            }
        })
        start()
    }
}

internal fun MainActivity.cancelDrawerAnim() {
    drawerAnimator?.cancel()
    drawerAnimator = null
}

/** 主界面下沉联动: p∈[0,1] → scale 1→0.88, translationY 0→24dp, 圆角 0→20dp; 跟手与动画共用 */
internal fun MainActivity.setMainSink(p: Float) {
    val pp = p.coerceIn(0f, 1f)
    if (pp == mainSinkP) return
    mainSinkP = pp
    if (pp > 0.05f && pp < 0.95f) android.util.Log.i("NyralSink", "setMainSink p=$pp")
    val s = 1f - 0.12f * pp
    main.scaleX = s
    main.scaleY = s
    main.translationY = dp(24) * pp
    main.invalidateOutline()
    // 浏览器窗口挂 root 层(main 之下): 随 main 同步缩放/下沉, 抽屉联动时窗口与标题栏/输入框保持一致
    // (窗口 top≈titleBar 底、pivot 中心缩放, 视觉偏差仅几像素; 网页内容随窗口一起缩小)
    if (browserPageIsInit() && browserPage.open) {
        browserPage.root.scaleX = s
        browserPage.root.scaleY = s
        browserPage.root.translationY = dp(24) * pp
    }

    // 顶栏/底栏外侧两角随下沉进度 0→16dp 圆角化, 与主界面圆角同相
    if (titleBarBgIsInit()) {
        val r = dp(16).toFloat()
        val rr = floatArrayOf(r, r, r, r, r, r, r, r)
        // 输入栏平时底部两角是直角; 下沉时整体圆角化, 收起后恢复直角
        val rb = if (pp > 0f) r else 0f
        val rrInput = floatArrayOf(r, r, r, r, rb, rb, rb, rb)
        // 毛玻璃透明时背景是 BlurBarDrawable, 圆角走它自己的裁剪参数
        if (titleBar.background is BlurBarDrawable) (titleBar.background as BlurBarDrawable).setCornerRadii(rr)
        else titleBarBg.cornerRadii = rr
        if (inputBar.background is BlurBarDrawable) (inputBar.background as BlurBarDrawable).setCornerRadii(rrInput)
        else inputBarBg.cornerRadii = rrInput
    }
}

/** 汉堡面板展开联动: 主界面随面板一起下沉(与左抽屉同一 setMainSink), 收起恢复展开前深度 */
/** 汉堡面板跟手拖动联动起点: 关->开方向拖动开始时记录基准下沉深度(供收起恢复), 已开时保留展开时记录的 base */
internal fun MainActivity.hamburgerDragBase() {
    hamburgerSinkAnimator?.cancel()
    // 跟手联动期间 main 缓存纹理: 缩放下沉不逐帧重绘(防背景闪烁/掉帧), 吸附动画结束后恢复
    main.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
    if (!browserPage.hamburgerOpen) hamburgerSinkBase = mainSinkP
}

/** 汉堡联动结束: 释放 main 硬件层, 恢复普通绘制 */
internal fun MainActivity.hamburgerDragEnd() {
    main.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
}

internal fun MainActivity.animateHamburgerSink(open: Boolean, recordBase: Boolean = true) {
    android.util.Log.i("NyralSink", "animateHamburgerSink open=$open from=$mainSinkP")
    hamburgerSinkAnimator?.cancel()
    val from = mainSinkP
    if (open && recordBase) hamburgerSinkBase = mainSinkP
    val to = if (open) 1f else hamburgerSinkBase
    var cancelled = false
    hamburgerSinkAnimator = android.animation.ValueAnimator.ofFloat(from, to).apply {
        duration = 240
        interpolator = android.view.animation.DecelerateInterpolator(1.2f)
        addUpdateListener { setMainSink(it.animatedValue as Float) }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(a: android.animation.Animator) {
                hamburgerSinkAnimator = null
                if (!cancelled && open) {
                    // 汉堡展开到位轻震(收起不震, 尊重系统触觉开关)
                    root.performHapticFeedback(
                        if (android.os.Build.VERSION.SDK_INT >= 27)
                            android.view.HapticFeedbackConstants.CLOCK_TICK
                        else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                    )
                }
            }
        })
        start()
    }
}
