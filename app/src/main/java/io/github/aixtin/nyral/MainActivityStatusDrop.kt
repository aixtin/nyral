package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.cancel
import android.widget.FrameLayout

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
