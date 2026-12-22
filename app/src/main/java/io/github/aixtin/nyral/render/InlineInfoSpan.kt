package io.github.aixtin.nyral.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Spannable
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.URLSpan
import io.github.aixtin.nyral.AttLinkSpan
import io.github.aixtin.nyral.RoundedCodeSpan
import io.github.aixtin.nyral.lineSegmentX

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
                if (s >= e || alreadyStyled(sp, s, e)) continue
                sp.setSpan(InfoChipSpan(bgColor, textColor, radiusPx), s, e, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** 已带代码/链接/底色/产物卡的区段不叠加。行内代码已不是 ReplacementSpan
     *  (2026-12-22 可断行改造), 需单独判 RoundedCodeSpan, 避免双层底色。 */
    private fun alreadyStyled(sp: Spannable, s: Int, e: Int): Boolean =
        sp.getSpans(s, e, BackgroundColorSpan::class.java).isNotEmpty() ||
            sp.getSpans(s, e, ReplacementSpan::class.java).isNotEmpty() ||
            sp.getSpans(s, e, RoundedCodeSpan::class.java).isNotEmpty() ||
            sp.getSpans(s, e, InfoChipSpan::class.java).isNotEmpty() ||
            sp.getSpans(s, e, URLSpan::class.java).isNotEmpty() ||
            sp.getSpans(s, e, AttLinkSpan::class.java).isNotEmpty()
}

/**
 * 行内信息 chip: 等宽字 + 圆角浅底。
 * 高度按字号取(上探 0.92em / 下探 0.26em), 不跟着字体 metrics 撑满整行;
 * 左右各扩 0.18em, 避免底块贴着字边。
 *
 * 2026-12-22 改为 MetricAffectingSpan + LineBackgroundSpan(原 ReplacementSpan):
 * ReplacementSpan 整块不可断行, 长路径/长链接超行宽被裁。改后文字正常断行,
 * 底色按每行片段画; 文本一字不改, 复制原文与表格横滑测宽不受影响。
 */
internal class InfoChipSpan(
    private val bgColor: Int,
    private val textColor: Int,
    private val radiusPx: Float
) : MetricAffectingSpan(), LineBackgroundSpan {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun updateMeasureState(p: TextPaint) = applyStyle(p, false)
    override fun updateDrawState(ds: TextPaint) = applyStyle(ds, true)

    private fun applyStyle(p: TextPaint, draw: Boolean) {
        val style = p.typeface?.style ?: Typeface.NORMAL
        p.typeface = Typeface.create(Typeface.MONOSPACE, style)
        if (draw) p.color = textColor
    }

    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int,
        baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, lnum: Int
    ) {
        // left/right 是整行范围而非本 span 范围, 直接画会涂满整行、多个小高亮连成一条。
        val (segLeft, segRight) = lineSegmentX(paint, left, text, start, end) ?: return
        val size = paint.textSize
        val padH = size * 0.18f
        bgPaint.color = bgColor
        canvas.drawRoundRect(
            segLeft - padH, baseline - size * 0.92f,
            segRight + padH, baseline + size * 0.26f,
            radiusPx, radiusPx, bgPaint
        )
    }
}
