package io.github.aixtin.nyral

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan

/**
 * 行内代码圆角底色 span(D3 2026-11-29 Discord 浅色质感):
 * 替代直角 BackgroundColorSpan, 等宽字体 + 浅灰小圆角底。
 * 流式(MdSpannable)与收尾(markwon)两路共用。
 *
 * 2026-12-22 改为 MetricAffectingSpan + LineBackgroundSpan(原 ReplacementSpan):
 * ReplacementSpan 在排版里是不可分割的整块, 长路径/长链接超过行宽时整块被裁掉
 * 看不全。改后文字本身参与正常断行(斜杠/点处断, 超长段按字断), 底色由
 * LineBackgroundSpan 按每行片段分别画圆角; 文本内容一字不改, 长按复制原文不受影响,
 * 表格单元格在横滑容器里测宽仍取整行期望宽, 横滑行为不变。
 */
class RoundedCodeSpan(
    val bgColor: Int,
    val radiusPx: Int
) : MetricAffectingSpan(), LineBackgroundSpan {

    private val padH = (radiusPx * 1.5f).coerceAtLeast(4f)
    private val padV = (radiusPx * 0.5f).coerceAtLeast(2f)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun updateMeasureState(p: TextPaint) = applyMono(p)
    override fun updateDrawState(ds: TextPaint) = applyMono(ds)

    private fun applyMono(p: TextPaint) {
        val style = p.typeface?.style ?: Typeface.NORMAL
        p.typeface = Typeface.create(Typeface.MONOSPACE, style)
    }

    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int,
        baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, lnum: Int
    ) {
        if (right <= left) return
        // top/bottom 是整行边界, 会包含正文行距; 灰底只包字体自身并留少量上下内边距。
        // 左右各扩 padH 补回原 chip 的横向内边距(底色在文字下层, 不遮字)。
        val m = paint.fontMetricsInt
        bgPaint.color = bgColor
        canvas.drawRoundRect(
            RectF(
                left - padH,
                baseline + m.ascent - padV,
                right + padH,
                baseline + m.descent + padV
            ),
            radiusPx.toFloat(), radiusPx.toFloat(), bgPaint
        )
    }
}
