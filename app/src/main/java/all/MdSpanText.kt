package io.github.aixtin.nyral

import org.commonmark.node.Code
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.ext.gfm.tables.TableCell

/** MdToSpans 的遍历与文本收集辅助（实现层，object 内留薄壳）。 */

internal fun mdSpanWalkChildren(node: Node, sb: StringBuilder, spans: MutableList<MdSpan>) {
    var c = node.firstChild
    while (c != null) { MdToSpans.walk(c, sb, spans, blockStart = false, listPrefix = null); c = c.next }
}

/** 任务列表标记检测: 段落文本以 [x] / [X] / [ ] + 空格开头则返回对应 checkbox 字符 */
internal fun mdSpanTaskBoxMarker(p: Paragraph): Char? {
    val t = StringBuilder()
    var c: Node? = p.firstChild
    while (c != null) { if (c is Text) t.append(c.literal); c = c.next }
    val s = t.toString()
    return when {
        s.startsWith("[x] ") || s.startsWith("[X] ") -> '\u2611'
        s.startsWith("[ ] ") -> '\u2610'
        else -> null
    }
}

/** 遍历子节点但跳过前 skipChars 个字符(用于任务列表吃掉 [x] 前缀), 其余同 walkChildren */
internal fun mdSpanWalkChildrenSkip(node: Node, sb: StringBuilder, spans: MutableList<MdSpan>, skipChars: Int) {
    var c: Node? = node.firstChild
    var remain = skipChars
    while (c != null) {
        if (c is Text) {
            val lit = c.literal
            if (remain > 0) {
                if (lit.length <= remain) {
                    remain -= lit.length
                } else {
                    sb.append(lit.substring(remain))
                    remain = 0
                }
            } else {
                sb.append(lit)
            }
        } else {
            MdToSpans.walk(c, sb, spans, blockStart = false, listPrefix = null)
        }
        c = c.next
    }
}

/** HTML 块降级: 剥离标签与注释, 保留纯文本(避免整块消失) */
internal fun mdSpanStripHtmlTags(html: String): String {
    val noComments = html.replace(Regex("""(?s)<!--.*?-->"""), "")
    val noTags = noComments.replace(Regex("""<[^>]*>"""), "")
    return noTags.replace(Regex("""(?m)^[ \t]+$"""), "").trim()
}

/** TableCell.Alignment -> RoundedTableRowSpan.ALIGN_* */
internal fun mdSpanAlignmentCode(a: TableCell.Alignment?): Int = when (a) {
    TableCell.Alignment.CENTER -> 1
    TableCell.Alignment.RIGHT -> 2
    else -> 0
}

/** 收集 cell 内全部文本(含 Code/Emphasis/Link 等内联子节点), 供表格行 span 复用 markwon 视觉 */
internal fun mdSpanCollectCellText(cell: TableCell): String {
    val t = StringBuilder()
    mdSpanDigText(cell.firstChild, t)
    return t.toString()
}

/** 递归下钻取纯文本: 认 Code/软硬换行, 其余节点继续下钻(修表格含行内代码整格空白) */
internal fun mdSpanDigText(n: Node?, t: StringBuilder) {
    var x = n
    while (x != null) {
        when (x) {
            is Text -> t.append(x.literal)
            is Code -> t.append(x.literal)
            is SoftLineBreak, is HardLineBreak -> t.append(' ')
            else -> mdSpanDigText(x.firstChild, t)
        }
        x = x.next
    }
}
