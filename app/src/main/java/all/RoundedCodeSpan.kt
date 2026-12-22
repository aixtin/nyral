package io.github.aixtin.nyral

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan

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
        // 注意: left/right 是整行范围, 不是本 span 的范围。直接拿来画会把整行涂满,
        // 同行多个小高亮还会连成一整条。必须先算本 span 在这一行片段的实际横向位置。
        val (segLeft, segRight) = lineSegmentX(paint, left, text, start, end) ?: return
        // top/bottom 是整行边界, 会包含正文行距; 灰底只包字体自身并留少量上下内边距。
        // 左右各扩 padH 补回原 chip 的横向内边距(底色在文字下层, 不遮字)。
        val m = paint.fontMetricsInt
        bgPaint.color = bgColor
        canvas.drawRoundRect(
            RectF(
                segLeft - padH,
                baseline + m.ascent - padV,
                segRight + padH,
                baseline + m.descent + padV
            ),
            radiusPx.toFloat(), radiusPx.toFloat(), bgPaint
        )
    }
}

/**
 * 算本 span 在当前行 [lineStart, lineEnd) 内片段的横向像素范围。
 *
 * LineBackgroundSpan.drawBackground 给的 left/right 是整行边界, 片段位置要自己算:
 * 从行首量到片段首、再量片段本身。量宽时按 span 边界切段, 逐段套上覆盖该段的
 * MetricAffectingSpan(等宽/加粗/字号等)再 measure, ReplacementSpan 按 getSize 计,
 * 这样同行前面有别的 chip/加粗时偏移也不会算错。文本内容不改, 复制不受影响。
 */
internal fun Any.lineSegmentX(
    paint: Paint,
    lineLeft: Int,
    text: CharSequence,
    lineStart: Int,
    lineEnd: Int
): Pair<Float, Float>? {
    val spanned = text as? Spanned
    val segStart = spanned?.let { maxOf(lineStart, it.getSpanStart(this)) } ?: lineEnd
    val segEnd = spanned?.let { minOf(lineEnd, it.getSpanEnd(this)) } ?: lineStart
    return if (spanned == null || segEnd <= segStart) {
        null
    } else {
        val segLeft = lineLeft + measureStyled(paint, spanned, lineStart, segStart)
        segLeft to segLeft + measureStyled(paint, spanned, segStart, segEnd)
    }
}

private fun measureStyled(paint: Paint, text: Spanned, from: Int, to: Int): Float {
    if (to <= from) return 0f
    val metricSpans = text.getSpans(from, to, MetricAffectingSpan::class.java)
    // 按所有相关 span 的边界切段, 保证每段内生效的样式集合恒定
    val cuts = sortedSetOf(from, to)
    for (s in metricSpans) {
        cuts.add(text.getSpanStart(s).coerceIn(from, to))
        cuts.add(text.getSpanEnd(s).coerceIn(from, to))
    }
    var width = 0f
    val points = cuts.toList()
    for (i in 0 until points.size - 1) {
        width += measureChunk(paint, text, points[i], points[i + 1], metricSpans)
    }
    return width
}

private fun measureChunk(
    paint: Paint,
    text: Spanned,
    from: Int,
    to: Int,
    metricSpans: Array<MetricAffectingSpan>
): Float {
    val covering = metricSpans.filter { text.getSpanStart(it) <= from && text.getSpanEnd(it) >= to }
    val replacement = covering.filterIsInstance<ReplacementSpan>().firstOrNull()
    return when {
        to <= from -> 0f
        replacement != null -> replacement.getSize(paint, text, from, to, null).toFloat()
        else -> TextPaint(paint).also { p ->
            for (s in covering) s.updateMeasureState(p)
        }.measureText(text, from, to)
    }
}
