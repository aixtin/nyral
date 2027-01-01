package io.github.aixtin.nyral.chat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.INK_CHARS
import io.github.aixtin.nyral.INK_FROM_ALPHA
import io.github.aixtin.nyral.applyInkAlpha

/** 收尾: 纯文本模式一次性上屏; 富文本段已统一段式容器(segFinal), 此处仅兜底 */
internal fun AiBubbleHolder.finishTypeRender(b: AiBubbleHolder.ContentBlock) {
    stopInkFade(b)
    if (b.typeFinishedRender) return
    b.typeFinishedRender = true
    b.typeActive = false
    b.view?.let { tv ->
        val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim()
        // 空气泡兜底(09-25): 整段剥离协议前缀后为空, 摘除视图不保留空壳
        if (stripped.isEmpty() && b.text.isNotBlank()) {
            (tv.parent as? ViewGroup)?.removeView(tv)
            return
        }
        // 第四批: 富文本段统一段式容器收尾(与流式/历史同视觉)
        ensureSegContainer(b)?.let { segFinal(b) }
        // 输出完成渐亮: 暗色态段在此亮起
        if (b.dimmed) brightenBlock(b, tv)
    }
}

/** 结束墨迹动画并清除临时颜色，收尾后不得留下任何 InkSpan。 */
internal fun AiBubbleHolder.stopInkFade(b: AiBubbleHolder.ContentBlock) {
    val anim = b.inkAnim ?: return
    b.inkAnim = null
    anim.cancel()
}

/** 给本轮真实渲染的新字放墨；单实例播完，不在每个 delta 上从头重启。 */
internal fun AiBubbleHolder.startInkFade(b: AiBubbleHolder.ContentBlock, stepChars: Int) {
    // 段式模式只认领本次 diff 的视图，没有变化目标时绝不回退递归整棵容器。
    val targets: List<View> = b.segApplier?.touchedViews()?.toList() ?: listOfNotNull(b.view)
    if (!TypewriterCenter.sysAnimationsEnabled()) return   // 减动效: 新字立即实色, 不放墨
    if (targets.isEmpty() || b.inkAnim?.isRunning == true) return
    b.inkAnim?.cancel()
    val chars = minOf(stepChars, INK_CHARS)
    val anim = ValueAnimator.ofFloat(INK_FROM_ALPHA, 1f).apply {
        duration = INK_MS
        interpolator = DecelerateInterpolator(1.5f)   // ease-out: 起笔快收笔缓
        addUpdateListener { va -> applyInkAlpha(targets, chars, va.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private fun clearInk() = applyInkAlpha(targets, chars, 1f)

            override fun onAnimationEnd(a: Animator) {
                clearInk()
                if (b.inkAnim === a) b.inkAnim = null
            }

            override fun onAnimationCancel(a: Animator) {
                clearInk()
                if (b.inkAnim === a) b.inkAnim = null
            }
        })
    }
    b.inkAnim = anim
    anim.start()
}

private const val INK_MS = 140L   // 220→140: 对齐竞品取证的 120-150ms 区间
