package io.github.aixtin.nyral

import android.content.Context
import android.text.Spanned
import android.text.SpannedString
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * ===== 方案 B 气泡块容器 (2026-10-01) =====
 * 气泡正文从单一 TextView 升级为块容器 LinearLayout:
 *   Bubble -> LinearLayout{ TextView(文本块), MdTableView(表格块), ... }
 *  - 文本块: 复用原 Spannable 渲染(行内样式全保留), 一个块一个 TextView;
 *  - 表格块: 独立 MdTableView(TableLayout + onDraw 边框 + 内部横滑)。
 *  - 渲染路径收敛一条: MdToBlocks.render(md) 产出有序块列表, bindBlocks 逐块挂载。
 *  - 内存泄漏防护: bindBlocks 前 removeAllViews 清空旧子块(RecyclerView 复用安全)。
 *  - 性能基准: bindBlocks 计时 + 块数量上报 Log.i(PerfB), 供性能基准测试采样。
 */
internal class MdBlocksView(context: Context) : LinearLayout(context) {

    companion object {
        /** 单个文本子块最大字符数: 超出按段落边界切碎(弱机防 ANR, 详见 addTextChunks) */
        private const val TEXT_CHUNK_CHARS = 1500
    }

    private var textColor = 0xFFFFFFFF.toInt()
    private var borderColor = 0
    private var headerBg = 0
    private var availW = 0
    private var maxW = 0
    private var pendingBlocks: List<MdRenderBlock>? = null

    init {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
    }

    /** 注入渲染上下文: 必须在 bindBlocks 前调用(宽/色来自气泡) */
    fun setRenderContext(maxWidth: Int, availWidth: Int, textColor: Int, border: Int, headerBg: Int) {
        maxW = maxWidth
        availW = availWidth
        this.textColor = textColor
        this.borderColor = border
        this.headerBg = headerBg
    }

    /**
     * 2026-10-02 表格气泡宽度修复: 父链给 AT_MOST(全屏可用宽) 时按渲染上下文 maxW 封顶,
     * 与正文气泡 chatMaxW() 同宽(聊天模式=屏宽-120dp); 内容不足 maxW 时仍贴合内容宽。
     * (本环境 android.jar 的 View 层无 setMaxWidth, 只能 override onMeasure 限制测量 spec)
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var wSpec = widthMeasureSpec
        if (maxW > 0) {
            val mode = android.view.View.MeasureSpec.getMode(widthMeasureSpec)
            val size = android.view.View.MeasureSpec.getSize(widthMeasureSpec)
            if (mode == android.view.View.MeasureSpec.AT_MOST || mode == android.view.View.MeasureSpec.UNSPECIFIED) {
                if (size > maxW || mode == android.view.View.MeasureSpec.UNSPECIFIED) {
                    wSpec = android.view.View.MeasureSpec.makeMeasureSpec(maxW, android.view.View.MeasureSpec.AT_MOST)
                }
            }
        }
        super.onMeasure(wSpec, heightMeasureSpec)
    }

    /** 渲染块列表(幂等): 每次绑定前清空旧子块, 避免池化复用残留 */
    fun bindBlocks(blocks: List<MdRenderBlock>?) {
        removeAllViews()
        val t0 = System.nanoTime()
        appendBlocks(blocks)
        val dtUs = (System.nanoTime() - t0) / 1000
        android.util.Log.i("PerfB", "bindBlocks blocks=${blocks?.size ?: 0} dtUs=$dtUs availW=$availW maxW=$maxW")
    }

    /**
     * 增量追加块(块级增量上屏 2026-10-31): 不清空既有子块, 已在屏的块永不重排。
     * 流式期每切出一块就 append 一次, 高度只增不改, 从根上消除"换块重排"造成的闪跳。
     * topMarginPx: 该批块的上间距(仅原文确有段落间隔时由调用方给, 否则 0)。
     */
    fun appendBlocks(blocks: List<MdRenderBlock>?, topMarginPx: Int = 0) {
        val list = blocks ?: return
        if (list.isEmpty()) return
        for (b in list) {
            val v = when (b) {
                is MdRenderBlock.TextBlock -> makeTextBlock(immutableSlice(b.spanned, 0, b.spanned.length))
                is MdRenderBlock.TableBlock -> makeTableBlock(b.table)
            }
            if (topMarginPx > 0) {
                (v.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin += topMarginPx }
            }
            addView(v)
        }
    }

    /**
     * 2026-10-27 弱机防 ANR: 超长文本块按段落边界切碎成多个 TextView(单块上限 TEXT_CHUNK_CHARS)。
     * 单个 TextView 的 LineBreaker 重排成本随文本长度增长, 弱机上 2 万字密集中文单块重排
     * 实测可超 ANR 阈值(努比亚 NX741J 崩溃日志 4s~74s); 切碎后单视图布局成本封顶。
     * 切点优先取窗口内最近的换行(段落/行边界视觉无缝), 无换行(如 PDF 提取的整段无换行文本)
     * 才硬切——硬切点会多一个断行, 可接受。
     */
    private fun addTextChunks(spanned: CharSequence) {
        var s = 0
        val n = spanned.length
        while (s < n) {
            var e = minOf(s + TEXT_CHUNK_CHARS, n)
            if (e < n) {
                val nl = spanned.lastIndexOf('\n', e - 1)
                if (nl >= s + TEXT_CHUNK_CHARS / 2) e = nl + 1
            }
            addView(makeTextBlock(immutableSlice(spanned, s, e)))
            s = e
        }
    }

    /** 切出 [s,e) 并转不可变: Editable(SpannableStringBuilder)会让 TextView 走 DynamicLayout
     *  (为编辑场景设计, 布局更重); 只读成品转 SpannedString 走 StaticLayout, 弱机显著更省 */
    private fun immutableSlice(cs: CharSequence, s: Int, e: Int): CharSequence {
        val sub = cs.subSequence(s, e)
        return if (sub is Spanned) SpannedString(sub) else sub.toString()
    }

    private fun makeTextBlock(spanned: CharSequence): TextView {
        return TextView(context).apply {
            text = spanned
            textSize = 15f
            setTextColor(textColor)
            setLineSpacing(dp(3f).toFloat(), 1.45f)
            includeFontPadding = false
            // 内外边距由块容器统一提供(与原气泡 TextView 一致), 文本块自身不再叠加 padding
            setPadding(0, 0, 0, 0)
            applyArtifactCardPadding(this, spanned)   // 产物卡描边越界 6dp, 无水平内边距会被右缘裁切
            maxWidth = maxW
            // 2026-10-02: 不再启用系统文本选择(长按统一交给块容器弹原文本复制框, 与用户侧一致)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun makeTableBlock(table: MdTableData): MdTableView {
        return MdTableView(context).apply {
            bindTable(
                table,
                availW,
                resources.displayMetrics.density,
                resources.displayMetrics.scaledDensity,
                borderColor,
                headerBg,
                textColor,
                textColor   // 表头文字与正文同色(INPUT_BG 浅底不适合白字)
            )
            // 宽度改为内容贴合(WRAP_CONTENT): 窄表按内容宽渲染, 气泡内表格左右留白对称,
            // 不再被 availW 撑满导致窄表右侧大片空白; 宽表由父链 AT_MOST 约束为可用宽,
            // 超出部分仍走内部横滑(方案B保留横滑能力, 右半段不被裁)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                // 表格块底部留 8dp 间距: 连续输出多个表格时, 上一表格外框底线与下一表格
                // 外框顶线不再紧贴重叠成一条, 视觉上表格间有明确间隔
                bottomMargin = dp(8f)
            }
        }
    }

    // ===== 活尾巴(2026-11-06): chunked 流式期间, 容器末尾常驻未定尾部文本行 =====
    private var liveTail: TextView? = null

    /** text 为空即撤除; 否则置于容器末尾并刷新内容(高度增长由外层同帧锚底统一处理)。
     *  与 appendBlocks 配合: 新块切出后先 append 再调本方法, 尾巴始终垫底。 */
    fun updateLiveTail(text: CharSequence?) {
        if (text.isNullOrEmpty()) {
            liveTail?.let { removeView(it) }
            liveTail = null
            return
        }
        val tv = liveTail ?: TextView(context).apply {
            textSize = 15f
            setTextColor(textColor)
            setLineSpacing(dp(3f).toFloat(), 1.45f)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            liveTail = this
        }
        if (tv.text?.toString() != text.toString()) tv.text = text
        // D26: 逐字上屏每帧调用, 已是末位时不重挂(避免逐帧 remove/add 触发全容器重排)
        if (indexOfChild(tv) != childCount - 1) {
            if (tv.parent === this) removeView(tv)
            addView(tv)
        }
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
