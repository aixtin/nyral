package io.github.aixtin.nyral.render

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TableLayout
import android.widget.TextView
import io.github.aixtin.nyral.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.Ui
import io.noties.markwon.Markwon
import org.commonmark.ext.gfm.tables.TableBlock

/**
 * 表格段容器：HorizontalScrollView + 原生 TableLayout。
 * 列宽由内容决定（稳定不抖），整体可横滑；行/单元格复用逻辑在 [TableFiller]。
 */
internal object TableSegmentView {

    /** 标记"这个 View 是表格容器"，供原地更新判定。 */
    val MARK = Any()

    fun create(context: Context, markwon: Markwon, renderLock: Any, block: TableBlock, fullText: String, streaming: Boolean = false): View {
        val hsv = HorizontalScrollView(context).apply {
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                // 12-09 表格段顶距对齐(间距第四刀): 段容器顶 10dp 是按文本段字心调的
                // (字心距行顶 30.5px, D31c), 表格无边框上空隙, 顶边比文本字顶高约 30px,
                // 流式期表格原文以文本段渲染、识别后切表格容器, 上下间距跳变(用户取证
                // 12-09 两图对比)。topMargin 12dp 对齐 alignBodyFirstRow 列首行口径
                topMargin = Dimens.dp(context, 12)
            }
            isHorizontalScrollBarEnabled = true
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            tag = MARK
        }
        val table = TableLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            isStretchAllColumns = false
            // 超宽列整体收缩进容器宽: 配合单元格断行点, 收缩后的长串折行显示,
            // 内容完整可见且不再依赖横向滑动(12-18 溢出修复)
            isShrinkAllColumns = true
        }
        hsv.addView(table)
        // 整行始终保持同一透明度；新字过渡统一交给墨迹 Span，避免两套明暗状态叠加。
        TableFiller.fill(context, markwon, renderLock, hsv, block, fullText, streaming = streaming)
        return hsv
    }

    fun newCell(context: Context): TextView {
        val pad = Dimens.dp(context, 9)
        val padV = Dimens.dp(context, 6)
        return TextView(context).apply {
            setTextColor(BUBBLE_AI_TEXT)
            textSize = 14f
            setPadding(pad, padV, pad, padV)
            background = cellBg(context)
        }
    }

    fun newHintCell(context: Context): TextView {
        val pad = Dimens.dp(context, 9)
        val padV = Dimens.dp(context, 6)
        return TextView(context).apply {
            setTextColor(Ui.SUB)
            textSize = 12f
            setPadding(pad, padV, pad, padV)
        }
    }

    /** 单元格底色：透明 + 0.5dp 描边（颜色随主题走 Ui.STROKE，代码构建替代 res drawable）。 */
    internal fun cellBg(context: Context): GradientDrawable = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        setStroke((0.5f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1), Ui.STROKE)
    }
}
