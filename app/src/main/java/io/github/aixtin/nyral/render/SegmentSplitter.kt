package io.github.aixtin.nyral.render

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.Node
import org.commonmark.parser.Parser
import io.github.aixtin.nyral.memory.add

/**
 * 用 commonmark 的 sourceSpans 把原文切成 文本段 / 表格段,
 * 再叠两层行级标记(2026-12-27): 围栏块 nyral-web 切作品卡段,
 * $$...$$ 切公式段。标记先行分区, 其余文本照旧走表格切分,
 * 增量 diff 的基础不变: 同一段内容不变, stableKey 就不变。
 */
internal object SegmentSplitter {

    private val WEB_FENCE = Regex("""^\s*```nyral-(?:web|image|file|video|audio|media|pdf|doc)\s+(\S+)(?:\s+(\S+))?\s*$""")
    private val FENCE_END = Regex("""^\s*```\s*$""")

    fun split(parser: Parser, text: String): List<MarkdownSegment> {
        if (text.isBlank()) return emptyList()
        val lines = text.split("\n")
        val result = ArrayList<MarkdownSegment>()
        val buf = StringBuilder()
        fun flushText() {
            if (buf.isNotEmpty()) {
                result.addAll(splitDocument(parser.parse(buf.toString()), buf.toString()))
                buf.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val web = WEB_FENCE.matchEntire(line)
            when {
                web != null -> {
                    flushText()
                    val target = normalizeWebTarget(web.groupValues[1])
                    val height = parseHeight(web.groupValues[2])
                    // 找闭合围栏; 流式未闭合先占位(pending), 收尾闭合才生成截图占位
                    var j = i + 1
                    while (j < lines.size && !FENCE_END.matches(lines[j])) j++
                    val closed = j < lines.size
                    if (target != null) result.add(
                        MarkdownSegment.Web(target.first, height, pending = !closed, external = target.second))
                    else result.add(MarkdownSegment.Text(line))
                    i = if (closed) j + 1 else lines.size
                }
                line.trim().startsWith("$$") -> {
                    // $$...$$ 单行或多行块; 未闭合(流式中)当普通文本, 闭合才成公式段
                    val trimmed = line.trim()
                    val single = trimmed.length > 4 && trimmed.endsWith("$$")
                    if (single) {
                        flushText()
                        result.add(MarkdownSegment.Math(trimmed.removePrefix("$$").removeSuffix("$$").trim()))
                        i++
                    } else {
                        var j = i + 1
                        while (j < lines.size && !lines[j].contains("$$")) j++
                        if (j < lines.size) {
                            flushText()
                            val body = buildString {
                                append(trimmed.removePrefix("$$"))
                                for (k in i + 1 until j) { append('\n'); append(lines[k]) }
                                append('\n'); append(lines[j].substringBefore("$$"))
                            }.trim()
                            result.add(MarkdownSegment.Math(body))
                            i = j + 1
                        } else {
                            // 流式未闭合: 公式占位段(原文), 闭合后同一位置换渲染图, 不反复重排
                            flushText()
                            val body = buildString {
                                append(trimmed.removePrefix("$$"))
                                for (k in i + 1 until lines.size) { append('\n'); append(lines[k]) }
                            }.trim()
                            result.add(MarkdownSegment.Math(body, pending = true))
                            i = lines.size
                        }
                    }
                }
                line.contains("$$") && line.indexOf("$$") != line.lastIndexOf("$$") -> {
                    // $$...$$ 挤在文字同一行也认(她常这么写, 只认行首会漏成原文):
                    // 前后文字照常成文本段, 中间切公式段
                    val a = line.indexOf("$$"); val b = line.lastIndexOf("$$")
                    val body = line.substring(a + 2, b).trim()
                    if (body.isNotEmpty()) {
                        val pre = line.substring(0, a)
                        if (pre.isNotBlank()) { if (buf.isNotEmpty()) buf.append('\n'); buf.append(pre) }
                        flushText()
                        result.add(MarkdownSegment.Math(body))
                        val post = line.substring(b + 2)
                        if (post.isNotBlank()) buf.append(post)
                        i++
                    } else {
                        if (buf.isNotEmpty()) buf.append('\n'); buf.append(line); i++
                    }
                }
                isBareLatexLine(line) -> {
                    // 裸 LaTeX 一行(没带 $$): 她嘴上说渲染实际贴原文就是这种,
                    // 保守认: 以 \\命令 开头、无中文、带 { } 才当独立公式
                    flushText()
                    result.add(MarkdownSegment.Math(line.trim()))
                    i++
                }
                else -> {
                    if (buf.isNotEmpty()) buf.append('\n'); buf.append(line); i++
                }
            }
        }
        flushText()
        return result
    }

    private val BARE_LATEX = Regex("""^\\(int|sum|prod|frac|sqrt|lim|oint|bigcup|bigcap)(?![a-zA-Z]).*""")
    internal fun isBareLatexLine(line: String): Boolean {
        val t = line.trim()
        return BARE_LATEX.matches(t) && t.contains('{') &&
            t.none { it.code in 0x4E00..0x9FFF }
    }

    /** 卡片目标归一: 本地作品走 normalizeWebPath, 外部网页走 normalizeExternalUrl。
     *  返回 (目标, 是否外部); 都不认返回 null, 该行按普通文本走不装死。 */
    internal fun normalizeWebTarget(raw: String): Pair<String, Boolean>? =
        normalizeExternalUrl(raw)?.let { it to true }
            ?: normalizeWebPath(raw)?.let { it to false }

    /** 外部网页卡(2026-12-27 浏览器内嵌气泡): 只认 http/https 完整网址。
     *  为什么这么严: javascript:/intent:/file: 借气泡执行等于绕开浏览器
     *  那套门禁与接管; 网址里带账号密码(user:pass@)会把凭证写进聊天
     *  历史明文, 一律拒绝; 无域名点的内网裸名也不认, 防她误把本地
     *  服务塞进气泡(真要看让使用者自己开浏览器)。 */
    internal fun normalizeExternalUrl(raw: String): String? {
        val t = raw.trim().trim('`', '"', '\'')
        val lower = t.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return null
        if (t.length > 2048 || t.any { it.isWhitespace() || it.code < 0x20 }) return null
        val authority = t.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@')) return null
        val host = authority.substringBefore(':')
        if (!host.contains('.') || host.startsWith(".") || host.endsWith(".") || host.contains("..")) return null
        if (host.equals("works.local", true) || host.equals("workdir.local", true)) return null
        return t
    }

    /** 只认工作目录内的作品/图片/视频/文档/音频(2026-12-27 统一暗号通道,
     *  旧产物登记通道已删): 裸文件名补 works/, 带子目录的相对路径按工作
     *  目录相对路径认(下载/x.png 这类), 穿越/外链拒绝(null)。
     *  2027-01-01 真机: 她借本机生图接口出图后用终端落盘再丢暗号卡,
     *  卡片成了一条空白——落盘位置/写法与旧口径(只认 works/ 相对路径)
     *  对不上。工作目录内的绝对
     *  路径(file:// 前缀同理)归一成相对路径认下来; 工作目录外的绝对
     *  路径仍拒绝——本地卡只展示她造/生成的东西, 外部网页走上面那条。 */
    internal fun normalizeWebPath(raw: String): String? {
        var p = raw.trim().trim('`', '"', '\'')
        if (p.startsWith("file://")) p = p.removePrefix("file://")
        if (p.contains("://") || p.contains("\\") || p.contains("..")) return null
        if (p.startsWith("/")) {
            val marker = listOf("/Download/Nyral_work/", "/Download/Nyral_work_dbg/")
                .firstOrNull { it in p } ?: return null
            p = p.substringAfter(marker)
        }
        val ext = p.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("html", "htm", "png", "jpg", "jpeg", "webp", "gif", "mp4", "webm", "mov") &&
            ext !in DocCard.ALL_EXTS) return null
        if ('/' !in p) p = "works/$p"
        val segs = p.split('/')
        if (segs.size > 5 || segs.any { it.isEmpty() || it.startsWith(".") }) return null
        return p
    }

    // 气泡内只是锁住的缩小预览(2026-12-27 atin: 原档太大), 默认 180,
    // 全屏展开才玩, 预览不需要大。旧写法 240/360/480 映射到新档不报错。
    private fun parseHeight(raw: String): Int = when (raw.lowercase()) {
        "s", "120", "240" -> 120
        "l", "480" -> 240
        else -> 180
    }

    private fun splitDocument(document: Node, fullText: String): List<MarkdownSegment> {
        val lineToTable = HashMap<Int, TableBlock>()
        val tableLineRange = HashMap<TableBlock, Pair<Int, Int>>()
        var child = document.firstChild
        while (child != null) {
            if (child is TableBlock) {
                val spans = child.sourceSpans
                if (spans.isNotEmpty()) {
                    val start = spans.minOf { it.lineIndex }
                    val end = spans.maxOf { it.lineIndex }
                    tableLineRange[child] = start to end
                    for (i in start..end) lineToTable[i] = child
                }
            }
            child = child.next
        }

        val lines = fullText.split("\n")
        val result = ArrayList<MarkdownSegment>()
        var i = 0
        while (i < lines.size) {
            val table = lineToTable[i]
            if (table != null) {
                val range = tableLineRange[table]!!
                val src = lines.subList(range.first, range.second + 1).joinToString("\n")
                while (i <= range.second) i++
                result.add(MarkdownSegment.Table(table, src))
            } else {
                val sb = StringBuilder()
                while (i < lines.size && lineToTable[i] == null) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[i])
                    i++
                }
                result.add(MarkdownSegment.Text(sb.toString()))
            }
        }
        return result
    }
}
