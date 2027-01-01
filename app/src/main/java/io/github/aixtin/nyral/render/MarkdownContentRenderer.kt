package io.github.aixtin.nyral.render

import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.TextView
import io.noties.markwon.Markwon
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.MainActivity

/**
 * [ContentRenderer] 实现：普通段落走 TextView + Markwon，表格走自绘可横滑容器。
 * 分段解析与 View 构造分离，主体只接触不透明的 [RenderSegment]。
 *
 * 母体适配：Markwon 实例由宿主注入（复用 MainActivity.markwon，att:// 卡、
 * 代码块、引用样式自动保留）；渲染串行化锁同由宿主注入。
 */
class MarkdownContentRenderer(
    private val markwon: Markwon,
    private val renderLock: Any,
    private val maxWidthPx: () -> Int,
) : ContentRenderer {

    /** 最近一次 updateSegmentView 真正变化的视图(墨迹淡入目标, 2026-12-08) */
    val lastTouched = ArrayList<View>()

    private val parser: Parser by lazy {
        Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .extensions(listOf(TablesExtension.create()))
            .build()
    }

    override fun segments(text: String): List<RenderSegment> =
        SegmentSplitter.split(parser, text).map {
            RenderSegment(stableKey = it.stableKey, payload = it)
        }

    override fun renderSegment(
        context: Context,
        segment: RenderSegment,
        fullText: String,
        streaming: Boolean,
    ): View = when (val seg = segment.payload) {
        is MarkdownSegment.Text -> TextSegmentView.create(context, markwon, renderLock, seg.text.trim('\n'), maxWidthPx(), streaming)
        is MarkdownSegment.Table -> TableSegmentView.create(context, markwon, renderLock, seg.block, fullText, streaming)
        is MarkdownSegment.Web -> WebCardView.create(context, seg)
        is MarkdownSegment.Math -> MathSegmentView.create(context, seg)
        else -> throw IllegalArgumentException("未知分段类型: ${seg.javaClass.name}")
    }

    override fun updateSegmentView(
        context: Context,
        view: View,
        segment: RenderSegment,
        fullText: String,
        streaming: Boolean,
    ): Boolean {
        lastTouched.clear()
        return when (val seg = segment.payload) {
            is MarkdownSegment.Text -> {
                if (view !is TextView) return false
                TextSegmentView.update(view, markwon, renderLock, seg.text.trim('\n'), streaming)
                lastTouched.add(view)
                true
            }
            is MarkdownSegment.Table -> {
                if (view.tag !== TableSegmentView.MARK) return false
                TableFiller.fill(context, markwon, renderLock, view as HorizontalScrollView, seg.block, fullText, changed = lastTouched, streaming = streaming)
                true
            }
            is MarkdownSegment.Web -> WebCardView.update(view, seg)
            is MarkdownSegment.Math -> MathSegmentView.update(view, seg)
            else -> false
        }
    }

    override fun isHeavySegment(segment: RenderSegment): Boolean =
        segment.payload is MarkdownSegment.Table || segment.payload is MarkdownSegment.Web || segment.payload is MarkdownSegment.Math
}
