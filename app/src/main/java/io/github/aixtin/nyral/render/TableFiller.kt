package io.github.aixtin.nyral.render

import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.noties.markwon.Markwon
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R

/**
 * 表格填充/更新：行、单元格全部复用，只重渲染文本真正变化的 cell。
 * 全文只 split 一次行，避免每个 cell 切一遍的分配热点。
 *
 * 超过 MAX_TABLE_ROWS / MAX_TABLE_COLS 的部分不建 View，用一行提示代替，
 * 避免超大表格把主线程 measure/layout 拖到 ANR。
 */
internal object TableFiller {

    internal const val MAX_TABLE_ROWS = 100
    internal const val MAX_TABLE_COLS = 10

    fun fill(
        context: Context,
        markwon: Markwon,
        renderLock: Any,
        hsv: HorizontalScrollView,
        block: TableBlock,
        fullText: String,
        changed: MutableCollection<View>? = null,
        streaming: Boolean = false,
    ) {
        val table = hsv.getChildAt(0) as? TableLayout ?: return
        val lines = fullText.split("\n")
        val shape = TableScanner.scan(block, MAX_TABLE_ROWS, MAX_TABLE_COLS)
        // 12-09 流式表格抖动治理: 末行在"表格行/段落"两种解析间翻转曾致列宽回缩
        // (真机取证: 413 次重排 12 次回缩, 最大 -32px)。首版"跳过未落行"消了回缩
        // 但行整行弹入(单步最宽 +981px, 二次取证), 撤销; 改列宽冻结见文末 post 块。

        var rowIndex = 0
        var dataRendered = 0
        var section = block.firstChild
        while (section != null) {
            val isHead = section is TableHead
            if (!isHead && dataRendered >= MAX_TABLE_ROWS) break
            var row = section.firstChild
            while (row != null) {
                if (!isHead && dataRendered >= MAX_TABLE_ROWS) break
                val tr = (table.getChildAt(rowIndex) as? TableRow)
                    ?: TableRow(context).also { table.addView(it) }
                var cellIndex = 0
                var cell = row.firstChild
                while (cell != null && cellIndex < shape.colsToRender) {
                    if (cell is TableCell) {
                        val src = TableCellSource.of(cell, lines).ifBlank { " " }
                        val tv = (tr.getChildAt(cellIndex) as? TextView)
                            ?: TableSegmentView.newCell(context).also {
                                tr.addView(it)
                                it.setTag(io.github.aixtin.nyral.R.id.tag_cell_new, true)   // 新格整格渐实
                            }
                        // 12-09 流式瞬态治理: 流式帧结尾的未闭合强调星号与半截代理项
                        // 会按字面渲染, 瞬态宽度被列宽冻结留住不回缩 (真机取证:
                        // c0 差 22px = 两个星号宽, c1 差 33px 与半截 emoji 帧吻合)。
                        // 只改渲染文本; tag 带流式标记, 收尾后强制重渲一次。
                        val display = if (streaming) streamingDisplayText(src) else src
                        val tagVal = if (streaming) "\u0001$src" else src
                        if (tv.tag != tagVal) {
                            synchronized(renderLock) { markwon.setMarkdown(tv, CjkEmphasisFix.fix(display)) }
                            // 与正文段同口径清理行内代码(灰字/首尾空格), 防表格与正文两线漂移
                            (tv.text as? android.text.Spannable)?.let { InlineCodeCleanup.cleanInlineCode(it) }
                            tv.tag = tagVal
                            changed?.add(tv)
                        }
                        cellIndex++
                    }
                    cell = cell.next
                }
                // 内容收缩时清掉多余的 cell
                while (tr.childCount > cellIndex) tr.removeViewAt(tr.childCount - 1)
                rowIndex++
                if (!isHead) dataRendered++
                row = row.next
            }
            section = section.next
        }

        // 超限提示行：固定在最后一行，流式增长时原地更新文案
        if (shape.truncated) {
            val tr = (table.getChildAt(rowIndex) as? TableRow)
                ?: TableRow(context).also { table.addView(it) }
            val tv = (tr.getChildAt(0) as? TextView)
                ?: TableSegmentView.newHintCell(context).also { tr.addView(it) }
            while (tr.childCount > 1) tr.removeViewAt(tr.childCount - 1)
            val hint = truncationHint(shape)
            val hintTag = "HINT:$hint"
            if (tv.tag != hintTag) {
                tv.text = hint
                tv.tag = hintTag
                // 可能复用到原来的数据 cell，统一重置成灰色小字样式
                tv.background = null
                tv.setTextColor(Ui.SUB)
                tv.textSize = 12f
            }
            rowIndex++
        }

        // 内容收缩时清掉多余的行
        while (table.childCount > rowIndex) table.removeViewAt(table.childCount - 1)
        // 12-09 列宽冻结(抖动根因修复): 布局后实测各列最大宽度存 table.tag, 下一帧起
        // 为每格设 minWidth —— 末行解析翻转时列宽不再回缩, 生长保持逐字渐进且单调。
        // 终态列宽 = 全量内容最大值, 与自然布局一致; 表格视图重建时 tag 丢失, 重算一次
        table.post {
            var arr = table.tag as? IntArray
            val dataRows = table.childCount - (if (shape.truncated) 1 else 0)
            var maxW = IntArray(8)
            var argW = IntArray(8) { -1 }
            var argT = arrayOfNulls<String>(8)
            for (r in 0 until dataRows) {
                val tr = table.getChildAt(r) as? TableRow ?: continue
                for (c in 0 until tr.childCount) {
                    val w = (tr.getChildAt(c) as? View)?.width ?: continue
                    if (c >= maxW.size) {
                        maxW += IntArray(c + 1 - maxW.size)
                        argW += IntArray(c + 1 - argW.size) { -1 }
                        argT += arrayOfNulls(c + 1 - argT.size)
                    }
                    val floor = arr?.get(c) ?: 0
                    if (w > maxW[c] && w > floor) {
                        maxW[c] = w
                        argW[c] = r
                        argT[c] = (tr.getChildAt(c) as? TextView)?.text?.toString()?.replace("\n", "⏎")?.take(80)
                    }
                }
            }
            for (r in 0 until dataRows) {
                val tr = table.getChildAt(r) as? TableRow ?: continue
                for (c in 0 until tr.childCount) {
                    val w = (tr.getChildAt(c) as? View)?.width ?: continue
                    if (arr == null) arr = IntArray(maxOf(c + 1, 8))
                    else if (c >= arr.size) arr = arr.copyOf(c + 1)
                    if (w > arr[c]) arr[c] = w
                }
            }
            val frozen = arr ?: return@post
            for (r in 0 until dataRows) {
                val tr = table.getChildAt(r) as? TableRow ?: continue
                for (c in 0 until tr.childCount) {
                    if (c < frozen.size) (tr.getChildAt(c) as? TextView)?.minWidth = frozen[c]
                }
            }
            table.tag = frozen
        }
    }

    // 结尾孤立代理项(emoji 前半)与未闭合强调星号不参与流式渲染。
    // 星号按 run 计奇偶: 整串 run 数为奇数时末 run 是未闭合 opener, 剥掉;
    // 闭合的 **x** / *x* run 数为偶数, 不受影响。CjkEmphasisFix 照常后置。
    private fun streamingDisplayText(src: String): String {
        var s = src
        if (s.isNotEmpty() && Character.isHighSurrogate(s[s.length - 1])) {
            s = s.substring(0, s.length - 1)
        }
        // 栈式匹配强调配对(简化 commonmark 规则, 含长度消耗), 未闭合/残余的星号 run 逐个剥掉
        var guard = 0
        var changed = true
        while (changed && guard < 8) {
            guard++
            changed = false
            val openers = ArrayList<IntArray>() // [start, end, remaining]
            var lastRun = intArrayOf(-1, -1)    // 最后一个 run 的 start,end
            var lastMatched = false
            var i = 0
            while (i < s.length) {
                if (s[i] == '*') {
                    var j = i
                    while (j < s.length && s[j] == '*') j++
                    val start = i
                    var rem = j - i
                    lastRun[0] = start; lastRun[1] = j; lastMatched = false
                    val canClose = start > 0 && !s[start - 1].isWhitespace()
                    val canOpen = j < s.length && !s[j].isWhitespace()
                    if (canClose) {
                        while (rem > 0 && openers.isNotEmpty()) {
                            val top = openers[openers.size - 1]
                            val take = if (rem >= 2 && top[2] >= 2) 2 else 1
                            rem -= take
                            top[2] -= take
                            if (top[2] == 0) {
                                openers.removeAt(openers.size - 1)
                                if (rem == 0) lastMatched = true
                            }
                        }
                    }
                    if (rem > 0 && canOpen) {
                        openers.add(intArrayOf(start, j, rem))
                        lastMatched = rem == j - i
                    }
                    i = j
                } else i++
            }
            if (openers.isNotEmpty()) {
                val top = openers[openers.size - 1]
                s = s.substring(0, top[0]) + s.substring(top[1])
                changed = true
            } else if (lastRun[0] >= 0 && !lastMatched) {
                s = s.substring(0, lastRun[0]) + s.substring(lastRun[1])
                changed = true
            }
        }
        return s
    }

    private fun truncationHint(shape: TableShape): String = when {
        shape.dataRows > shape.dataRowsToRender && shape.maxCols > shape.colsToRender ->
            "… 表格过大，仅显示前 ${shape.dataRowsToRender} 行数据 × ${shape.colsToRender} 列" +
                "（原表 ${shape.dataRows} 行 × ${shape.maxCols} 列）"
        shape.dataRows > shape.dataRowsToRender ->
            "… 仅显示前 ${shape.dataRowsToRender} 行数据（共 ${shape.dataRows} 行）"
        else -> "… 仅显示前 ${shape.colsToRender} 列（共 ${shape.maxCols} 列）"
    }
}
