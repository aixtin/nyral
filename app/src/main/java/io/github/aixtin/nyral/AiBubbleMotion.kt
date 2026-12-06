package io.github.aixtin.nyral

import android.view.View

// ===================== 行级动效(2026-12-06 从 AiBubbleInline 拆出) =====================
// 只动 alpha / translation / scale, 不改任何布局参数, 不触发重测量.

internal const val ACT_IN_MS = 180L
internal const val ACT_PRESS_DOWN_MS = 70L
internal const val ACT_PRESS_UP_MS = 130L
internal const val ACT_PRESS_SCALE = 0.985f
internal const val ACT_FLASH_ALPHA = 0.45f
internal const val ACT_IN_DY_DP = 8

/** 新行进入: 从下方 8dp 淡入(只有 alpha/translation, 不改布局) */
internal fun View.fadeUpIn(host: MainActivity) {
    alpha = 0f
    translationY = host.dp(ACT_IN_DY_DP).toFloat()
    animate().alpha(1f).translationY(0f)
        .setDuration(ACT_IN_MS)
        .setInterpolator(android.view.animation.DecelerateInterpolator())
        .start()
}

/** 点击按压反馈: 轻微内缩再回弹 */
private fun View.tapPress() {
    animate().scaleX(ACT_PRESS_SCALE).scaleY(ACT_PRESS_SCALE)
        .setDuration(ACT_PRESS_DOWN_MS)
        .withEndAction {
            animate().scaleX(1f).scaleY(1f).setDuration(ACT_PRESS_UP_MS).start()
        }.start()
}

/** 点击触感(轻) + 按压动画 */
internal fun View.tapFeel() {
    performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
    tapPress()
}
