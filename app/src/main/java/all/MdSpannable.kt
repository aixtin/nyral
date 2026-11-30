package io.github.aixtin.nyral

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.text.TextPaint
import android.view.View
import android.widget.TextView
import android.graphics.drawable.BitmapDrawable
import io.noties.markwon.ext.tables.TableTheme
import org.json.JSONArray

/**
 * MdSpans -> SpannableStringBuilder (D路线第4步).
 * TextView 系渲染载体, 与 Compose AnnotatedString 等价的区间样式映射。
 * 流式(2026-09-22): 文本区间样式映射; 方案B(2026-10-01)表格改走块化 MdBlocksView, 不再构造表格 span
 * 标题按 level 分级倍率对齐 markwon headingTextSizeMultipliers, 代码块整块圆角背景。
 */
/** 附件/产物占位链接 span: 点击走 attLinkOpener 进预览分发; 快照按 att:// url 类型往返(RenderedCodec) */
class AttLinkSpan(val file: String) : ClickableSpan() {
    override fun onClick(widget: View) { MdSpannable.attLinkOpener?.invoke(file) }
    override fun updateDrawState(ds: TextPaint) { ds.isUnderlineText = false; ds.color = MdSpannable.linkColor }
}

/** 产物卡描边(2026-11-02): "📦 产物 · x"标签区间的圆角边框+底色, LineBackgroundSpan 在文字下层绘制 */
class ArtifactCardBorderSpan(val indentPx: Int = 0) : LineBackgroundSpan {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * Resources.getSystem().displayMetrics.density
        color = Ui.STROKE
    }

    override fun drawBackground(canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int,
                                bottom: Int, text: CharSequence, start: Int, end: Int, lnum: Int) {
        val d = Resources.getSystem().displayMetrics.density
        val w = paint.measureText(text, start, end)
        if (w <= 0f) return
        // 文字因整卡缩进右移 indentPx: 框跟随文字, 两侧各留 6dp 内边距, 完全包住图标和文字
        val x0 = left + indentPx
        // 上下对称外扩 4dp(2026-11-30): 原 -5/+3 使文字墨迹中心比卡片中心低约 1.2dp, 目视不居中
        val rect = RectF(x0 - 6 * d, top - 4 * d, x0 + w + 6 * d, bottom + 4 * d)
        // 仅描边无底色(2026-11-02 用户要求)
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
                sp.setSpan(ImageSpan(d, ImageSpan.ALIGN_CENTER), st, st + 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
    val labelW = tv.paint.measureText(sp, st, en)
    val need = indent + labelW + 6f * d + 2f * d + tv.paddingRight
    tv.minimumWidth = maxOf(tv.minimumWidth, kotlin.math.ceil(need.toDouble()).toInt())
}

object MdSpannable {
    // 链接/标题/引用竖线色随主题注入（Ui.applyTheme），暗色主题下不再深蓝/深色不可读
    const val LINK_COLOR = 0xFF1565C0.toInt()     // 链接蓝（浅色兜底）

    // 产物卡图标工厂(2026-11-02): Lucide package 矢量图, 宿主 onCreate 注入; 每次 produce 新实例(含 bounds/着色)
    @Volatile var artifactIconFactory: (() -> Drawable?)? = null
    const val HEADING_COLOR = 0xFF0D47A1.toInt()  // 标题深蓝（浅色兜底）
    @Volatile var linkColor: Int = LINK_COLOR
    @Volatile var headingColor: Int = HEADING_COLOR
    @Volatile var quoteBarColor: Int = HEADING_COLOR
    const val CODE_BG = 0x1437474F                // 代码块底色
    const val INLINE_CODE_BG = 0x2237474F         // 行内代码底色

    /** markwon headingTextSizeMultipliers(1.5,1.35,1.2,1.1,1.05,1.0) 对齐 */
    private val HEADING_SCALE = floatArrayOf(1.5f, 1.35f, 1.2f, 1.1f, 1.05f, 1.0f)

    /** 由 MainActivity markwon 构建后注入, 供表格行 span 复用 markwon 同款主题 */
    @Volatile var tableTheme: TableTheme? = null
    @Volatile var density: Float = 1f
    /** 流式表格可用宽度(px): AiBubbleHolder 渲染前注入 TextView 可用宽, 供表格行首测宽度稳定 */
    @Volatile var tableMaxWidth: Int = 0
    /** 代码块/行内代码底色: MainActivity 注入 Ui.INPUT_BG 与 markwon theme 对齐, 消除收尾突变 */
    @Volatile var codeBlockBg: Int = CODE_BG
    @Volatile var inlineCodeBg: Int = INLINE_CODE_BG

    /** att:// 链接打开回调(2026-11-02 产物通道): 宿主注入, 点击气泡内附件/产物占位进预览 */
    @Volatile var attLinkOpener: ((String) -> Unit)? = null
    /** 知识库图片池渲染(2026-10-19 阶段3): 详情页注入, 按相对路径(kb_images/...)加载本地图 */
    @Volatile var kbImageLoader: ((path: String) -> Bitmap?)? = null
    /** 图片显示最大宽度(px): 渲染前由宿主注入 TextView 可用宽度, 超宽等比缩放 */
    @Volatile var kbImageMaxWidth: Int = 0

    fun toSpannable(md: MdSpans): CharSequence {
        if (md.displayText.isEmpty()) return md.displayText
        val sb = SpannableStringBuilder(md.displayText)
        for (sp in md.spans) {
            val s = sp.start
            val e = sp.end
            if (s < 0 || e > sb.length || s >= e) continue
            when (sp.type) {
                MdSpanType.BOLD ->
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                MdSpanType.ITALIC ->
                    sb.setSpan(StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                MdSpanType.STRIKETHROUGH ->
                    sb.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                MdSpanType.INLINE_CODE -> {
                    sb.setSpan(RoundedCodeSpan(inlineCodeBg, (4f * density).toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.CODE_BLOCK -> {
                    sb.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(RoundedBlockBgSpan(codeBlockBg, density), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.LINK -> {
                    val dest0 = sp.extra ?: ""
                    if (dest0.startsWith("att://")) {
                        // 附件/产物占位: 点击走宿主注入的预览分发(产物进查看页, 其余附件进媒体预览)
                        val file0 = dest0.removePrefix("att://")
                        sb.setSpan(AttLinkSpan(file0), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else {
                        sb.setSpan(URLSpan(dest0), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(ForegroundColorSpan(linkColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                MdSpanType.HEADING -> {
                    val level = sp.extra?.toIntOrNull() ?: 1
                    val scale = HEADING_SCALE.getOrElse(level - 1) { 1.0f }
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(RelativeSizeSpan(scale), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(headingColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.QUOTE -> {
                    // 引用块: 左侧竖线+缩进(系统 QuoteSpan 竖线在流式 TextView 不绘制, 自绘 QuoteBarSpan)
                    sb.setSpan(QuoteBarSpan(quoteBarColor, (4f * density).toInt(), (12f * density).toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(Ui.SUB), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.TABLE_ROW -> { /* 方案B(2026-10-01): 表格已块化, 行 span 残留直接跳过(文本流内不再构造表格) */ }
                MdSpanType.TABLE_BLOCK -> { /* 方案B(2026-10-01): 表格块区间由 MdToBlocks 切出, 文本流内不再设 TableSpan */ }
                MdSpanType.HR -> {
                    // 分割线: 零宽占位由 HrSpan 替换为横线(占满可用宽度, 与表格同机制)
                    sb.setSpan(HrSpan(density), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.LIST_ITEM -> {
                    // 无序列表: 圆点+缩进(前缀已在 parse 层剥离, 嵌套缩进由文本空格承担)
                    // 嵌套列表圆点不跟随修复: 按 indentLevel 右移圆点, 与缩进后的内容对齐
                    val level = sp.extra?.toIntOrNull() ?: 0
                    // 圆点随主题正文色（默认黑在暗色气泡上不可见）
                    sb.setSpan(LevelBulletSpan((12f * density).toInt(), level, Ui.TEXT), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MdSpanType.IMAGE -> {
                    // 知识库图片池: 相对路径 -> 本地 Bitmap -> ImageSpan(等比缩放, 不超可用宽)
                    val path = sp.extra ?: continue
                    val bmp = kbImageLoader?.invoke(path)
                    if (bmp != null && !bmp.isRecycled) {
                        val w = if (kbImageMaxWidth > 0) kbImageMaxWidth else bmp.width
                        val h = (bmp.height * (w.toFloat() / bmp.width)).toInt().coerceAtLeast(1)
                        val scaled = if (w == bmp.width && h == bmp.height) bmp
                            else Bitmap.createScaledBitmap(bmp, w, h, true)
                        val d = BitmapDrawable(scaled).apply { setBounds(0, 0, w, h) }
                        sb.setSpan(ImageSpan(d), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else {
                        // 图片缺失: 灰字占位, 不崩
                        sb.setSpan(ForegroundColorSpan(0xFF999999.toInt()), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
        // 产物卡描边(2026-11-02): "📦 产物"标签区间挂圆角边框背景
        if (sb.contains("\uD83D\uDCE6 产物")) attachArtifactCardBorders(sb)
        return sb
    }

}

/**
 * 无序列表圆点 span (修复嵌套列表圆点不跟随, 2026-10-19):
 * 解析层 MdSpans 的 LIST_ITEM span 把嵌套缩进以空格写入 displayText,
 * 系统 BulletSpan 圆点固定画行首, 导致嵌套项圆点与缩进后的内容错位。
 * 本 span 按 indentLevel 用 paint 实测空格宽度, 将圆点右移到缩进后的正确位置;
 * leading margin 保持与 BulletSpan 一致(2*gap), 折行缩进行为不回归。
 */
class LevelBulletSpan(
    private val gapWidth: Int,
    private val indentLevel: Int,
    private val color: Int = 0xFF000000.toInt(),
    private val bulletRadius: Int = 4
) : LeadingMarginSpan {

    override fun getLeadingMargin(first: Boolean): Int = 2 * gapWidth

    override fun drawLeadingMargin(
        canvas: Canvas, paint: Paint, x: Int, dir: Int,
        top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int,
        first: Boolean, layout: Layout
    ) {
        if (bulletRadius <= 0 || !first) return
        // 缩进偏移: 每级 2 个空格, 用当前 paint 实测宽度(跟随字号/字距)
        val spaceW = if (indentLevel > 0) paint.measureText("  ") * indentLevel else 0f
        val cx = x + dir * (gapWidth + spaceW)
        val cy = baseline + (bottom - top) / 2f - bulletRadius
        val saved = paint.color
        paint.color = color
        canvas.drawCircle(cx, cy, bulletRadius.toFloat(), paint)
        paint.color = saved
    }
}

/* ================= 聊天模式纯文本渲染(2026-11-08 产物可点击修复) ================= */

/**
 * 聊天模式关 MD 时的正文渲染: 纯文本剥离 + 产物/附件链接保持可点击。
 *
 * 根因: 纯文本路径直接 stripMarkdownForChat, att:// 链接被当作普通 Markdown 链接
 *      剥成裸文本, 且 TextView 未挂 LinkMovementMethod —— 卡片看得见、点不动;
 *      Agent 模式 / 聊天模式开 MD 走 markwon(SpanFactory 把 att:// 转 AttLinkSpan)正常。
 *
 * 做法: 先用哨兵占位保住 att 链接 -> 整段过纯文本剥离(不破坏原始换行/段落)
 *      -> 哨兵换回 label 并挂 AttLinkSpan(产物卡补描边), 与 markdown 路径视觉/行为一致。
 * 幂等: 内部先走 stripChatProtocolPrefix, 产物卡标签(📦 产物 · x)与一排一个同源。
 */
internal fun chatPlainSpanned(raw: String): CharSequence {
    if (raw.isEmpty()) return raw
    val src = ModeConfig.stripChatProtocolPrefix(raw)
    if (!src.contains("att://")) return ModeConfig.stripMarkdownForChat(src)
    val attRe = Regex("""\[([^\]\n]+)\]\((att://[^)\n]+)\)""")
    val labels = ArrayList<String>()
    val paths = ArrayList<String>()
    val shielded = attRe.replace(src) { m ->
        labels.add(m.groupValues[1])
        paths.add(m.groupValues[2].removePrefix("att://"))
        "\u0001" + (labels.size - 1) + "\u0001"
    }
    val plain = ModeConfig.stripMarkdownForChat(shielded)
    val out = SpannableStringBuilder(plain)
    val tokens = Regex("\u0001(\\d+)\u0001").findAll(plain).toList()
    // 逆序替换: 前面位置替换时 SpannableStringBuilder 会自动平移已挂 span, 正序会错位
    for (m in tokens.asReversed()) {
        val i = m.groupValues[1].toIntOrNull() ?: continue
        val label = labels.getOrNull(i) ?: continue
        val st = m.range.first
        out.replace(st, m.range.last + 1, label)
        out.setSpan(AttLinkSpan(paths[i]), st, st + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    if (out.contains("\uD83D\uDCE6 产物")) attachArtifactCardBorders(out)
    return out
}

/** 纯文本正文上屏(聊天模式关 MD): 仅在确有附件/产物链接时挂 LinkMovementMethod, 其余纯文本行为不变 */
internal fun TextView.setChatPlainText(raw: String) {
    val sp = chatPlainSpanned(raw)
    text = sp
    val hasLink = sp is Spanned && sp.getSpans(0, sp.length, AttLinkSpan::class.java).isNotEmpty()
    if (hasLink) {
        if (movementMethod !is android.text.method.LinkMovementMethod) {
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
        }
    } else if (movementMethod is android.text.method.LinkMovementMethod) {
        // 池化复用残留: 整段无链接时清掉, 避免点击被 LinkMovementMethod 吞掉
        movementMethod = null
    }
}
