package io.github.aixtin.nyral.works

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.ReplacementSpan
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.chat.AttLinkSpan
import io.github.aixtin.nyral.chat.MdSpannable
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.render.TextSegmentView

/** 产物图标相对文字字体范围居中, 不使用会被整行行距带偏的 ImageSpan.ALIGN_CENTER。 */
private class ArtifactIconSpan(private val icon: Drawable) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        icon.bounds.width()

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val fm = paint.fontMetricsInt
        val textCenter = y + (fm.ascent + fm.descent) / 2f
        canvas.save()
        canvas.translate(x, textCenter - icon.bounds.height() / 2f)
        icon.draw(canvas)
        canvas.restore()
    }
}

/** 产物卡描边(2026-11-02): "📦 产物 · x"标签区间的圆角边框+底色, LineBackgroundSpan 在文字下层绘制。
 *  渲染换血第四批: 自 MdSpannable 迁出为独立共享件, 旧 span 渲染器与新渲染核心(TextSegmentView)共用 */
class ArtifactCardBorderSpan(val indentPx: Int = 0) : LineBackgroundSpan {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * Resources.getSystem().displayMetrics.density
        color = Ui.STROKE
    }

    override fun drawBackground(canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int,
                                bottom: Int, text: CharSequence, start: Int, end: Int, lnum: Int) {
        val d = Resources.getSystem().displayMetrics.density
        // 使用 Layout 走真实 Span 测量, 把替换后的图标宽度算进去, 不再直接量原始 emoji 文本
        val w = Layout.getDesiredWidth(text, start, end, TextPaint(paint))
        if (w <= 0f) return
        // 文字因整卡缩进右移 indentPx: 框跟随文字, 两侧各留 6dp 内边距, 完全包住图标和文字
        val x0 = left + indentPx
        // 外框高度只跟随字体自身, 上下各留 4dp; top/bottom 含正文行距, 会把卡撑成高瘦框
        val fm = paint.fontMetricsInt
        val rect = RectF(
            x0 - 6 * d,
            baseline + fm.ascent - 4 * d,
            x0 + w + 6 * d,
            baseline + fm.descent + 4 * d
        )
        // 仅描边无底色(2026-11-02 使用者要求)
        canvas.drawRoundRect(rect, 13 * d, 13 * d, stroke)
    }
}

/** 给富文本中"📦 产物"开头的附件标签区间挂描边(附件/图片卡不加, 仅产物卡) */
fun attachArtifactCardBorders(sp: Spannable) {
    for (s in sp.getSpans(0, sp.length, AttLinkSpan::class.java)) {
        val st = sp.getSpanStart(s)
        val en = sp.getSpanEnd(s)
        if (st >= 0 && en > st && sp.substring(st, en).startsWith("\uD83D\uDCE6 产物")) {
            val indentPx = (10f * Resources.getSystem().displayMetrics.density).toInt()
            sp.setSpan(ArtifactCardBorderSpan(indentPx), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // 2026-11-02: 整卡右移 10dp, 避免左侧框线被气泡边缘裁切
            sp.setSpan(android.text.style.LeadingMarginSpan.Standard(indentPx), st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // 2026-11-02: 标签首的 emoji 用 Lucide package 矢量图标替换显示(display-only, 原文不动)
            MdSpannable.artifactIconFactory?.invoke()?.let { d ->
                sp.setSpan(ArtifactIconSpan(d), st, st + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}

/** 产物卡描边呼吸空间(2026-11-30): 描边矩形向文字两侧各扩 6dp、上下各扩 4dp。
 *  D2 行式改版后正文 TextView 无水平内边距, 且 wrap_content 下 layout 宽度==文字宽度,
 *  绘制裁剪区水平止于 layout 宽度, 描边右侧 6dp 外扩必被裁平(右缘竖线消失、圆角切平);
 *  加 paddingRight 只会把裁剪区同步收窄, 无效。改用 minimumWidth 把视图撑到
 *  「缩进+标签宽+右外扩+余量」, 裁剪区随视图变宽, 描边完整落在国内。
 *  上下外扩在 Layout 裁剪的纵向余量内, 仍按需补上下内边距。无卡不动。 */
fun applyArtifactCardPadding(tv: TextView, content: CharSequence? = tv.text) {
    val sp = content as? Spanned ?: return
    val card = sp.getSpans(0, sp.length, AttLinkSpan::class.java).firstOrNull {
        val st0 = sp.getSpanStart(it); val en0 = sp.getSpanEnd(it)
        st0 >= 0 && en0 > st0 && sp.substring(st0, en0).startsWith("\uD83D\uDCE6 产物")
    } ?: return
    val st = sp.getSpanStart(card)
    val en = sp.getSpanEnd(card)
    val d = tv.resources.displayMetrics.density
    tv.setPadding(
        tv.paddingLeft,
        maxOf(tv.paddingTop, if (st == 0) (4f * d).toInt() else 0),
        tv.paddingRight,
        maxOf(tv.paddingBottom, if (en == sp.length) (4f * d).toInt() else 0)
    )
    // 水平方向: 依赖 border span 的缩进与标签实测宽, 外扩 6dp 再留 2dp 余量
    val border = sp.getSpans(0, sp.length, ArtifactCardBorderSpan::class.java).firstOrNull()
    val indent = border?.indentPx ?: (10f * d).toInt()
    val labelW = Layout.getDesiredWidth(sp, st, en, tv.paint)
    val need = indent + labelW + 6f * d + 2f * d + tv.paddingRight
    tv.minimumWidth = maxOf(tv.minimumWidth, kotlin.math.ceil(need.toDouble()).toInt())
}

/** 渲染器宿主(第四批): MainActivity 建好 markwon 后注入, 供无 Activity 上下文的
 *  渲染入口(产物查看器等)取用; 未注入时调用方自行降级 */
object RenderHost {
    @Volatile var markwon: io.noties.markwon.Markwon? = null
    @Volatile var renderLock: Any = Any()
}
