package io.github.aixtin.nyral.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.ReplacementSpan
import android.widget.TextView
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.memory.update

/**
 * 行内公式垂直居中(2026-12-27 atin 真机挑): 此前 ImageSpan ALIGN_BOTTOM
 * 底对齐, 同排文字里公式整体偏下。改按字体 ascent/descent 中心对齐
 * (与 ArtifactIconSpan 同路子, 不用会被整行行距带偏的 ALIGN_CENTER);
 * 公式图比字体高时上下对称撑开行高, 居中不裁切。
 */
private class CenteredMathSpan(private val d: Drawable) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int,
                         fm: Paint.FontMetricsInt?): Int {
        if (fm != null) {
            val fontH = fm.descent - fm.ascent
            val imgH = d.bounds.height()
            if (imgH > fontH) {
                val extra = imgH - fontH
                fm.ascent -= extra / 2
                fm.descent += extra - extra / 2
                fm.top = minOf(fm.top, fm.ascent)
                fm.bottom = maxOf(fm.bottom, fm.descent)
            }
        }
        return d.bounds.width()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val fm = paint.fontMetricsInt
        val textCenter = y + (fm.ascent + fm.descent) / 2f
        canvas.save()
        canvas.translate(x, textCenter - d.bounds.height() / 2f)
        d.draw(canvas)
        canvas.restore()
    }
}

/**
 * 行内公式(2026-12-27): $...$ 嵌在句子里, KaTeX 渲染成图挂 ImageSpan。
 * 此前只有 $$...$$ 独立段, 她写行内公式全是原文露在气泡里。
 * 原文保留在 span 底下(复制/无障碍拿到的还是公式文本), 图只是盖住渲染。
 * 流式未闭合不匹配先露原文, 闭合后 update 重渲染自然换图;
 * 历史重进走落盘缓存同步挂图, 不闪原文。两条路径同口径。
 */
internal object InlineMath {

    data class Hit(val start: Int, val end: Int, val latex: String)

    private val PATTERN = Regex("""(?<!\\)\$(?!\$)([^$\n]{1,160}?)(?<!\\)\$(?!\$)""")

    /** 纯判定(单测钉死): 认公式不认钱。$5 and $10 这种金额对不许误伤。 */
    internal fun find(text: String): List<Hit> =
        PATTERN.findAll(text).mapNotNull { m ->
            val body = m.groupValues[1]
            if (!looksMath(body)) null
            else Hit(m.range.first, m.range.last + 1, body)
        }.toList()

    private fun looksMath(body: String): Boolean {
        if (body.isEmpty() || body.first() == ' ' || body.last() == ' ') return false
        // 带 LaTeX 记号或等号/不等号的必是公式
        if (body.any { it in "\\^_{}=<>" }) return true
        // 短变量/数字式: $x$ $E=mc2$ 已被上面收; $2x$ $a+b$ 这类
        if (body.length <= 12 && body.all { it.isLetterOrDigit() || it in "+-*/()." }) return true
        return false
    }

    fun apply(tv: TextView) {
        val text = tv.text as? Spannable ?: return
        if (!text.contains('$')) return
        for (hit in find(text.toString())) {
            // 代码里的 $ 不是公式; 已挂图的跳过(流式反复 apply 不重复挂)
            val spans = text.getSpans(hit.start, hit.end, Any::class.java)
            if (spans.any { it is ImageSpan || it is CenteredMathSpan }) continue
            if (spans.any { it.javaClass.name.contains("Code") }) continue
            val bmp = MathSegmentView.cached(tv.context, hit.latex, display = false)
            if (bmp != null) {
                // 长公式超气泡可用宽时等比缩到整行内, 不溢出不裁尾(2026-12-28);
                // tv 未布局(width=0)时按屏宽八成估气泡内宽, 历史/流式同口径
                val avail = if (tv.width > 0) tv.width - tv.paddingLeft - tv.paddingRight
                    else (tv.resources.displayMetrics.widthPixels * 0.82f).toInt()
                val scale = if (avail > 0 && bmp.width > avail) avail.toFloat() / bmp.width else 1f
                val d = BitmapDrawable(tv.resources, bmp).apply {
                    setBounds(0, 0, (bmp.width * scale).toInt().coerceAtLeast(1),
                        (bmp.height * scale).toInt().coerceAtLeast(1))
                }
                text.setSpan(
                    CenteredMathSpan(d),
                    hit.start, hit.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                // 没缓存先露原文, 渲染好回来重扫挂图; 同公式并发已在渲染层去重。
                // 回调时气泡可能已回收给别条消息: 重扫当前文本, 有同公式才挂, 没有就作罢。
                MathSegmentView.renderAsync(tv.context, hit.latex, display = false) { rendered ->
                    if (rendered != null) apply(tv)
                }
            }
        }
    }
}
