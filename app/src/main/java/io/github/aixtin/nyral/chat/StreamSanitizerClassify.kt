package io.github.aixtin.nyral.chat
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.memory.all

/** StreamSanitizer 判定组: 标签分类与泄漏块完整性判定(扩展函数)。 */

internal enum class Cls { NEED_MORE, PLAIN, SHELL }

/**
 * 判定 buf 开头的 '<' 是什么。
 * 只有"确定是已知工具壳"才吞; 判定不出的一律按正文放行 —— 流的场景里误吞正文的代价
 * 远高于漏一个标签, 而漏掉的已知壳会在滞后窗口耗尽前被后面的 chunk 补上证据。
 */
internal fun StreamSanitizer.classify(final: Boolean): Cls {
    if (buf.length < 2) return if (final) Cls.PLAIN else Cls.NEED_MORE
    // DSML 家族: 开闭都要认(<｜｜DSML｜｜… 与 </｜｜DSML｜｜…), 且闭合标签的第 2 字符是 '/',
    // 必须先于普通标签分支判定, 否则 </｜｜DSML｜｜invoke> 会被当成未知标签放行上屏。
    val dsmlArmed = buf[0] == '<' && (
        buf[1] == '｜' || buf[1] == '|' ||
            (buf[1] == '/' && buf.length >= 3 && (buf[2] == '｜' || buf[2] == '|'))
        )
    if (dsmlArmed) {
        val head = buf.substring(0, minOf(buf.length, 16)).replace('｜', '|')
        if (head.startsWith("<||DSML") || head.startsWith("</||DSML")) return Cls.SHELL
        if (head.length < 9 && !final) return Cls.NEED_MORE
        return Cls.PLAIN
    }
    val c1 = buf[1]
    // 方括号壳([tool_call] ... [/tool_call]): deepseek 系偶发用 Markdown 风格包裹工具调用,
    // 旧的尖括号状态机对它完全无感(实测 round#7 直接上屏)。这里只认"方括号内就是壳名",
    // 不做"未知方括号一律吞", 避免误吞正文里的 [1] 这类引用标记。
    if (buf[0] == '[') {
        val close = buf.indexOf(']')
        if (close < 0) {
            // 真机实测: 工具调用解析成功后引擎会提前收流, 残余的 "[/tool_call]" 只到了 "[/",
            // 收尾时 final=true 把它当正文吐了两个字符上屏。只要已积累的内容是已知壳名的
            // 前缀, 就必须按壳吞掉, 不能因为它没写完就当正文。
            val partial = buf.substring(1).trim().lowercase().removePrefix("/")
            if (isShellPrefix(partial)) return Cls.SHELL
            return if (final || buf.length > StreamSanitizer.LAG_HARD) Cls.PLAIN else Cls.NEED_MORE
        }
        val nm = buf.substring(1, close).trim().lowercase().removePrefix("/")
        return if (isShell(nm)) Cls.SHELL else Cls.PLAIN
    }
    if (c1 == '/') {
        val name = readTagName(2)
            ?: return if (!final) Cls.NEED_MORE
            else if (isShellPrefix(buf.substring(2).lowercase())) Cls.SHELL else Cls.PLAIN
        if (isShell(name)) return Cls.SHELL
        // 批次D-1 补: 不在正文白名单里的闭合标签(如 </web_search>)一律按壳吞。否则块在 JSON
        // 平衡处提前结算后, 闭合壳会成为孤立标签漏上屏(真机存量数据实测形态)。
        if (name.isNotEmpty() && name !in StreamSanitizer.BODY_TAGS) return Cls.SHELL
        return Cls.PLAIN
    }
    if (!c1.isLetter()) return Cls.PLAIN
    val name = readTagName(1)
        ?: return if (!final) Cls.NEED_MORE
        else if (isShellPrefix(buf.substring(1).lowercase())) Cls.SHELL else Cls.PLAIN
    if (isShell(name)) return Cls.SHELL
    // 批次D-1 补: 自定义工具名壳(如 <web_search>{...}</web_search>)不在已知名单里,
    // 但正文 HTML 标签后面不会紧跟 JSON 对象, 据此兜底判壳, 否则 scrubText 会把
    // "<function=web_search>..." 这类内联形态原样放进历史气泡。
    if (name !in StreamSanitizer.BODY_TAGS && looksLikeJsonTag()) return Cls.SHELL
    return Cls.PLAIN
}

/** 未知标签名后面紧跟 JSON 对象/数组时, 判定为工具壳而非正文标签 */
private fun StreamSanitizer.looksLikeJsonTag(): Boolean {
    val gt = buf.indexOf('>')
    if (gt < 0) return false
    var i = gt + 1
    while (i < buf.length && (buf[i] == ' ' || buf[i] == '\n' || buf[i] == '\r' || buf[i] == '\t')) i++
    return i < buf.length && (buf[i] == '{' || buf[i] == '[')
}

/** 输入耗尽时, 已积累的部分是否某个已知壳名的前缀(含空串=只有一个起始括号) */
private fun StreamSanitizer.isShellPrefix(p: String): Boolean {
    if (p.isEmpty()) return true
    if (StreamSanitizer.SHELL_TAGS.any { it.startsWith(p) }) return true
    return extraShellSet.isNotEmpty() && extraShellSet.any { it.startsWith(p) }
}

/** 是否按泄漏壳处理: 已知壳标签 ∪ 本轮工具名 */
private fun StreamSanitizer.isShell(name: String): Boolean =
    name in StreamSanitizer.SHELL_TAGS || (extraShellSet.isNotEmpty() && name in extraShellSet)

/**
 * 读标签名; 名字还没结束(没有空格 / '/' / '>')且长度未超过 24 时返回 null 表示"证据不足"。
 * 24 是标签名的实际上限, 超过还没结束说明根本不是标签, 交给调用方按正文处理。
 */
private fun StreamSanitizer.readTagName(from: Int): String? {
    val sb = StringBuilder()
    var i = from
    while (i < buf.length) {
        val c = buf[i]
        if (c == ' ' || c == '\t' || c == '/' || c == '>' || c == '\n' || c == '\r' || c == '=') {
            return if (sb.isEmpty()) "" else sb.toString().lowercase()
        }
        if (c == '<') return if (sb.isEmpty()) "" else null
        sb.append(c)
        if (sb.length > 24) return null
        i++
    }
    // 输入耗尽: 名字可能还没收完, 交回调用方决定(未 final 则等更多 chunk)
    return null
}

/** 泄漏块是否已"自然完整"(可以结算) */
internal fun StreamSanitizer.blockLooksComplete(s: CharSequence): Boolean {
    val str = s.toString()
    if (StreamSanitizer.CLOSE_SHELL_RE.containsMatchIn(str)) return true
    if (str.contains('[')) {
        for (t in StreamSanitizer.BRACKET_CLOSE) if (str.contains(t, ignoreCase = true)) return true
    }
    if (str.contains("DSML", ignoreCase = true)) {
        // DSML: 优先认最外层 tool_calls 闭合, 没有再退到 invoke 闭合(部分模型不给外层)
        if (Regex("<\\s*/[^<>]{0,24}tool_calls\\s*>", RegexOption.IGNORE_CASE).containsMatchIn(str)) return true
        if (Regex("<\\s*/[^<>]{0,24}invoke\\s*>", RegexOption.IGNORE_CASE).containsMatchIn(str)) return true
        return false
    }
    // 无闭合壳: 退化为"所有开标签都成对 + 出现换行/JSON 平衡"
    val opens = StreamSanitizer.OPEN_TAG_RE.findAll(str).map { it.groupValues[1].lowercase() }
        .filter { it !in StreamSanitizer.BODY_TAGS }
        .toList()
    if (opens.isNotEmpty()) {
        val selfClosed = StreamSanitizer.SELF_CLOSE_TAG_RE.findAll(str).map { it.groupValues[1].lowercase() }.toSet()
        val allClosed = opens.all { tag ->
            tag in selfClosed || Regex("<\\s*/\\s*${Regex.escape(tag)}\\s*>", RegexOption.IGNORE_CASE).containsMatchIn(str)
        }
        if (allClosed && (str.contains('\n') || str.contains('}') || str.contains('>'))) return true
    }
    // JSON 平衡兜底: 第一个 '{' 已闭合, 且它就是这个块的全部内容(后面只剩空白/换行)。
    // 后面紧跟 </tool_call> 时**不算**完整, 否则闭合标签会被漏到正文, 等于把老 bug 从
    // "漏标签"改造成"漏闭合标签", 仍然是泄漏。
    val json = extractBalancedJson(str)
    if (json != null) {
        val after = str.substring(str.indexOf(json) + json.length)
        // 紧随其后的若还是闭合壳([/tool_call] / </tool_call>), 说明块没结束, 不能结算,
        // 否则闭合标签会被漏到正文
        val at = after.trimStart()
        val trailingClose = at.startsWith("[/") || at.startsWith("</")
        if (!trailingClose && (after.isBlank() || after.startsWith("\n"))) return true
    }
    return false
}
