@file:Suppress("MagicNumber")

package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * 汉堡面板下沉联动(只服务浏览器页的汉堡面板)。
 *
 * 与左抽屉无关: 抽屉是推挤式(整页右移 + 圆角), 由 DrawerMotion 单状态驱动;
 * 汉堡是下沉式(缩到 0.88 + 下移 24dp + 顶底栏圆角), 两套观感刻意不同, 不要互相借用变量。
 */

/** p∈[0,1] → scale 1→0.88, translationY 0→24dp, 顶底栏圆角 0→16dp */
internal fun MainActivity.setMainSink(p: Float) {
    val pp = p.coerceIn(0f, 1f)
    if (pp == mainSinkP) return
    mainSinkP = pp
    val s = 1f - 0.12f * pp
    main.scaleX = s
    main.scaleY = s
    main.translationY = dp(24) * pp
    main.invalidateOutline()
    // 浏览器窗口挂 root 层(main 之下), 随 main 同步缩放/下沉, 否则抽屉联动时窗口与标题栏错位
    if (browserPageIsInit() && browserPage.open) {
        browserPage.root.scaleX = s
        browserPage.root.scaleY = s
        browserPage.root.translationY = dp(24) * pp
    }
    applyBarCornerSink(pp)
}

/** 顶栏/底栏外侧两角随下沉进度圆角化(毛玻璃背景走它自己的裁剪参数) */
private fun MainActivity.applyBarCornerSink(pp: Float) {
    if (!titleBarBgIsInit()) return
    val r = dp(16).toFloat()
    val all = floatArrayOf(r, r, r, r, r, r, r, r)
    // 输入栏平时底部两角是直角, 下沉时整体圆角化, 收起后恢复
    val rb = if (pp > 0f) r else 0f
    val input = floatArrayOf(r, r, r, r, rb, rb, rb, rb)
    val tb = titleBar.background
    if (tb is BlurBarDrawable) tb.setCornerRadii(all) else titleBarBg.cornerRadii = all
    val ib = inputBar.background
    if (ib is BlurBarDrawable) ib.setCornerRadii(input) else inputBarBg.cornerRadii = input
}

/** 汉堡面板跟手起点: 缓存纹理 + 记录基准深度 */
internal fun MainActivity.hamburgerDragBase() {
    hamburgerSinkAnimator?.cancel()
    // 跟手期间 main 缓存纹理: 缩放下沉不逐帧重绘(防背景闪烁/掉帧)
    main.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    if (!browserPage.hamburgerOpen) hamburgerSinkBase = mainSinkP
}

/** 汉堡联动结束: 释放 main 硬件层 */
internal fun MainActivity.hamburgerDragEnd() {
    main.setLayerType(View.LAYER_TYPE_NONE, null)
}

internal fun MainActivity.animateHamburgerSink(open: Boolean, recordBase: Boolean = true) {
    hamburgerSinkAnimator?.cancel()
    val from = mainSinkP
    if (open && recordBase) hamburgerSinkBase = mainSinkP
    val to = if (open) 1f else hamburgerSinkBase
    var cancelled = false
    hamburgerSinkAnimator = ValueAnimator.ofFloat(from, to).apply {
        duration = 240
        interpolator = DecelerateInterpolator(1.2f)
        addUpdateListener { setMainSink(it.animatedValue as Float) }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(a: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(a: android.animation.Animator) {
                hamburgerSinkAnimator = null
                if (!cancelled && open) {
                    root.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
            }
        })
        start()
    }
}
