package io.github.aixtin.nyral

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.style.ReplacementSpan

/**
 * 行内代码圆角底色 span(D3 2026-11-29 Discord 浅色质感):
 * 替代直角 BackgroundColorSpan, 等宽字体 + 浅灰小圆角底。
 * 流式(MdSpannable)与收尾(markwon)两路共用。
 */
class RoundedCodeSpan(
    val bgColor: Int,
    val radiusPx: Int
) : ReplacementSpan() {

    private val padH = (radiusPx * 1.5f).toInt().coerceAtLeast(4)
    private val padV = (radiusPx * 0.5f).toInt().coerceAtLeast(2)

    private fun mono(paint: Paint): Paint = Paint(paint).apply { typeface = Typeface.MONOSPACE }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val p = mono(paint)
        val w = (p.measureText(text, start, end) + padH * 2).toInt()
        if (fm != null) {
            // 只保证行高能容纳行内码, 不缩小同一行其它文字的字体范围
            val m = p.fontMetricsInt
            fm.ascent = minOf(fm.ascent, m.ascent - padV)
            fm.descent = maxOf(fm.descent, m.descent + padV)
            fm.top = minOf(fm.top, fm.ascent)
            fm.bottom = maxOf(fm.bottom, fm.descent)
            fm.leading = 0
        }
        return w
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val p = mono(paint)
        val w = p.measureText(text, start, end) + padH * 2
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        // top/bottom 是整行边界, 会包含正文行距; 灰底只包字体自身并留少量上下内边距
        val m = p.fontMetricsInt
        canvas.drawRoundRect(
            RectF(
                x,
                (y + m.ascent - padV).toFloat(),
                x + w,
                (y + m.descent + padV).toFloat()
            ),
            radiusPx.toFloat(), radiusPx.toFloat(), bg)
        canvas.drawText(text, start, end, x + padH, y.toFloat(), p)
    }
}
