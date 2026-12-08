package io.github.aixtin.nyral

import android.text.Spannable
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * 墨迹淡入(2026-12-06): 打字机每次推进后, 最新若干字从半透明"渗"到实色。
 * 只改 span 的绘制 alpha, 不重建文本、不触发布局, 因此不产生任何重排/抖动。
 */
internal const val INK_CHARS = 12
internal const val INK_FROM_ALPHA = 0.28f
private const val A_MAX = 255
private const val RGB_MASK = 0x00FFFFFF
private const val SHIFT = 24

/** 把容器里所有 TextView 的最后 [chars] 个字染成带 alpha 的颜色; alpha=1 时清掉 span 还原 */
internal fun applyInkAlpha(v: View, chars: Int, alpha: Float) {
    when (v) {
        is TextView -> {
            // 表格新格(竞品取证 2026-12-08): 首次上屏整格渐实, 不只染末尾 INK_CHARS; 落定后摘牌
            val whole = v.getTag(R.id.tag_cell_new) == true
            if (whole && alpha >= 1f) v.setTag(R.id.tag_cell_new, null)
            paintInk(v, if (whole) Int.MAX_VALUE else chars, alpha)
        }
        is ViewGroup -> for (i in 0 until v.childCount) applyInkAlpha(v.getChildAt(i), chars, alpha)
        else -> Unit
    }
}

/** 只染给定视图(本帧新字落点), 不递归整棵视图树(2026-12-08 频闪修复) */
internal fun applyInkAlpha(views: List<View>, chars: Int, alpha: Float) {
    for (v in views) applyInkAlpha(v, chars, alpha)
}

private fun paintInk(tv: TextView, chars: Int, alpha: Float) {
    val sp = tv.text as? Spannable
    if (sp != null && sp.isNotEmpty()) {
        val len = sp.length
        val from = (len - chars).coerceAtLeast(0)
        // 先清掉上一帧的墨迹 span(避免叠加)
        sp.getSpans(0, len, ForegroundColorSpan::class.java)
            .filter { it is InkSpan }
            .forEach { sp.removeSpan(it) }
        if (alpha < 1f) {
            val base = tv.currentTextColor
            val a = (alpha.coerceIn(0f, 1f) * A_MAX).toInt()
            sp.setSpan(InkSpan((base and RGB_MASK) or (a shl SHIFT)), from, len,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            tv.invalidate()
        }
    }
}

private class InkSpan(color: Int) : ForegroundColorSpan(color)
