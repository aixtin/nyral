package io.github.aixtin.nyral.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Spannable
import android.text.style.BackgroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.URLSpan
import io.github.aixtin.nyral.AttLinkSpan

/**
 * 信息型内联高亮(2026-12-13): 包名 / 绝对路径 / URL / 多点版本号 / 文件名 / 带单位数字
 * 一律等宽字体 + 极浅底色, 让"可执行、可核对"的信息从正文灰字里浮出来。
 *
 * 纯渲染层: 模型不需要配合, 也不需要它写 `code`。已经带代码/链接/底色的区段跳过, 不叠加样式。
 */
internal object InlineInfoSpan {

    private val RULES = listOf(
        // URL
        Regex("""https?://[^\s，。；：、）)】"'<>]+"""),
        // 绝对路径(至少两级, 避免把 "12/13" 这类日期当路径)
        Regex("""(?<![\w.])/[A-Za-z0-9_.\-]+(?:/[A-Za-z0-9_.\-]+)+"""),
        // 包名(至少三段)
        Regex("""(?<![\w.])[a-z][a-z0-9_]*(?:\.[a-z0-9_]+){2,}(?![\w.])"""),
        // 文件名
        Regex("""[\w\-.]+\.(?:apk|apks|zip|txt|md|json|csv|png|jpg|jpeg|pdf)"""),
        // 多点版本号 7.4.7.32 / 2.18.4.1(至少三段, 两段的 4.6 交给模型自己加粗)
        Regex("""\d+(?:\.\d+){2,}"""),
        // 带单位数字 154MB / 4.6GB / 320ms
        Regex("""\d+(?:\.\d+)?\s?(?:MB|GB|KB|mAh|mA|ms)\b""")
    )

    /**
     * 在已渲染的 Spannable 上打信息高亮。
     * 底色用自定义 chip span 画: 原来的 BackgroundColorSpan 只能填满字体 ascent~descent,
     * 在 CJK 字体上比字形高出一大截、上下还顶到行框, 看着像贴了块脏灰; chip 按字号自己算高度并圆角收边。
     */
    fun apply(sp: Spannable, bgColor: Int, textColor: Int, radiusPx: Float) {
        for (rule in RULES) {
            for (m in rule.findAll(sp)) {
                val s = m.range.first
                val e = m.range.last + 1
                if (s >= e) continue
                if (sp.getSpans(s, e, BackgroundColorSpan::class.java).isNotEmpty()) continue
                if (sp.getSpans(s, e, ReplacementSpan::class.java).isNotEmpty()) continue
                if (sp.getSpans(s, e, URLSpan::class.java).isNotEmpty()) continue
                // 产物/附件卡本身就是链接组件, 文件名不再叠一层信息灰底
                if (sp.getSpans(s, e, AttLinkSpan::class.java).isNotEmpty()) continue
                sp.setSpan(InfoChipSpan(bgColor, textColor, radiusPx), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}

/**
 * 行内信息 chip: 等宽字 + 圆角浅底。
 * 高度按字号取(上探 0.92em / 下探 0.26em), 不跟着字体 metrics 撑满整行;
 * 左右各留 0.18em, 避免底块贴着字边。
 */
internal class InfoChipSpan(
    private val bgColor: Int,
    private val textColor: Int,
    private val radiusPx: Float
) : ReplacementSpan() {

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val old = paint.typeface
        paint.typeface = Typeface.MONOSPACE
        val w = paint.measureText(text, start, end) + paint.textSize * 0.36f
        paint.typeface = old
        return w.toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val oldTypeface = paint.typeface
        val oldColor = paint.color
        paint.typeface = Typeface.MONOSPACE
        val size = paint.textSize
        val padH = size * 0.18f
        val w = paint.measureText(text, start, end) + padH * 2
        paint.color = bgColor
        canvas.drawRoundRect(x, y - size * 0.92f, x + w, y + size * 0.26f, radiusPx, radiusPx, paint)
        paint.color = textColor
        canvas.drawText(text, start, end, x + padH, y.toFloat(), paint)
        paint.color = oldColor
        paint.typeface = oldTypeface
    }
}
