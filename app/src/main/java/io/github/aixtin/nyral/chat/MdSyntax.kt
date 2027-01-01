package io.github.aixtin.nyral.chat
import java.util.ArrayList
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.MainActivity

/** Markdown 语法预判与历史渲染路径(MainActivity 扩展): 列表/表格语法、自研链回退、长文分片 —— 自 MainActivity 的 Markdown/状态解析区拆出 */
/** 轻量预判 Markdown 表格语法(竖线表): 首行含 |, 次行为分隔行(|---|), 允许行间空行 */
internal fun containsTableSyntax(md: String): Boolean {
    val lines = md.split('\n')
    var lastRow = -1
    for (i in lines.indices) {
        val t = lines[i].trim()
        if (t.isEmpty()) continue
        val isSepRow = t.startsWith("|") && t.count { it == '|' } >= 2 &&
            t.filter { it != '|' && it != '-' && it != ':' && it != ' ' }.isEmpty()
        if (isSepRow && lastRow >= 0) {
            val prev = lines[lastRow].trim()
            if (prev.startsWith("|") && prev.count { it == '|' } >= 2) return true
        }
        lastRow = i
    }
    return false
}

/** 段落内是否含表格行序列: >=2 个表格行(| 开头且含 >=2 竖线, 忽略空行)即视为表格内容 */
internal fun paraHasTableRows(para: String): Boolean {
    var rows = 0
    for (ln in para.split('\n')) {
        val t = ln.trim()
        if (t.isEmpty()) continue
        if (t.startsWith("|") && t.count { it == '|' } >= 2) rows++
        if (rows >= 2) return true
    }
    return false
}

/** 长正文分片(阶段2 content 分片): 优先按段落边界切块, 每块不超过 SPLIT_CONTENT_LEN;
 *  单段落超长(无空行长文/大段代码)按字符硬切, 与流式 appendContent 自动封段阈值一致。
 *  表格不可拆(2026-10-18): 含表格语法的超长段落整体保留为一段(允许超阈值)——
 *  按字符硬切会把表格从中间断开, 下半段丢失表头/分隔行后不再被识别为表格, 渲染为空白 */
internal fun splitLongContent(raw: String): List<String> {
    if (raw.length <= SPLIT_CONTENT_LEN) return listOf(raw)
    val out = ArrayList<String>()
    val sb = StringBuilder()
    for (para in raw.split("\n\n")) {
        if (sb.length + para.length + 2 > SPLIT_CONTENT_LEN && sb.isNotEmpty()) {
            out.add(sb.toString().trim())
            sb.setLength(0)
        }
        if (para.length > SPLIT_CONTENT_LEN) {
            // 单段落超长: 先清空缓冲, 再按字符硬切
            if (sb.isNotEmpty()) { out.add(sb.toString().trim()); sb.setLength(0) }
            if (containsTableSyntax(para) || paraHasTableRows(para)) {
                // 含表格: 整段不切, 单独成段(宁超阈值不拆表格)
                out.add(para.trim())
            } else {
                var rest = para
                while (rest.length > SPLIT_CONTENT_LEN) {
                    out.add(rest.take(SPLIT_CONTENT_LEN))
                    rest = rest.drop(SPLIT_CONTENT_LEN)
                }
                sb.append(rest)
            }
        } else {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(para)
        }
    }
    if (sb.isNotBlank()) out.add(sb.toString().trim())
    return out
}
