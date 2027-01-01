package io.github.aixtin.nyral.tools
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.web.download

/**
 * 终端 payload 原样通道(2026-12-26)。
 *
 * 为什么要这条通道: 旧解析把整行按空格分词、剥掉全部引号、再按 ; && 切串联。
 * heredoc 的 'EOF' 引号被剥后 shell 对正文做 $ 展开, \" 与 \$ 就被吃掉;
 * 正文里的 ; && 被当串联切碎; content= 后带空格的正文只剩第一个词。
 * 她写文件连踩三次, 根源都在这一层, 不是她写法的问题。
 *
 * 规矩只有一条: payload 参数(script/code/content/prompt/query/text)放最后,
 * 它后面整段原样传给工具, 终端不分词、不剥引号、不切串联、不展开 \n;
 * 其它参数(env/timeout_ms/name/subdir 等)写在 payload 前面。
 * 裸写也认: sh_run 后面整段就是脚本, workdir write 文件名 后面整段就是正文。
 */

/** 原样解析结果: 前置参数 + payload 键名与正文(正文未做任何加工) */
internal data class TermRawPayload(
    val params: Map<String, String>,
    val payloadKey: String,
    val payload: String,
)

/** payload 工具配置: 别名->规范键、是否认裸正文、需要的 action、裸文件名参数 */
private data class PayloadCfg(
    val aliases: Map<String, String>,
    val bare: Boolean,
    val action: String? = null,
    val bareNameKey: String? = null,
    val trailingKeys: Set<String> = emptySet(),
)

private val PAYLOAD_CFGS: Map<String, PayloadCfg> = mapOf(
    "sh_run" to PayloadCfg(
        mapOf("script" to "script", "command" to "script", "cmd" to "script"), bare = true,
        trailingKeys = setOf("env", "setup", "timeout_ms"),
    ),
    "ssh_run" to PayloadCfg(
        mapOf("command" to "command", "script" to "command", "cmd" to "command", "privateKey" to "privateKey", "proxyPrivateKey" to "proxyPrivateKey"), bare = true,
        trailingKeys = setOf("timeout_ms"),
    ),
    "js_run" to PayloadCfg(mapOf("code" to "code"), bare = true, trailingKeys = setOf("timeout_ms", "timeoutMs")),
    "workdir" to PayloadCfg(mapOf("content" to "content"), bare = true, action = "write", bareNameKey = "name"),
    "file" to PayloadCfg(mapOf("content" to "content"), bare = false, action = "write"),
    "gen_image" to PayloadCfg(
        mapOf("prompt" to "prompt"), bare = true,
        trailingKeys = setOf("size", "n", "style", "model", "provider"),
    ),
    "memory_search" to PayloadCfg(mapOf("query" to "query"), bare = true),
    "write_clipboard" to PayloadCfg(mapOf("text" to "text"), bare = true),
    "ask_user" to PayloadCfg(mapOf("question" to "question"), bare = true, trailingKeys = setOf("options", "allow_custom")),
)

/** 串联切分时认前置参数用的兜底键表; 执行时还会并上工具 schema 里的键 */
internal fun termBuiltinKeys(tool: String): Set<String> = when (tool) {
    "sh_run" -> setOf("env", "timeout_ms", "setup", "background", "lease_minutes", "long_compute", "continue_slow", "termux_opened", "background_list", "background_stop", "bg_patrol")
    "ssh_run" -> setOf("action", "conn", "grep", "grep_ctx", "lines", "timeout_ms")
    "js_run" -> setOf("timeout_ms", "timeoutMs")
    "workdir" -> setOf("action", "name", "subdir")
    "file" -> setOf("action", "conn", "path", "append")
    "gen_image" -> setOf("size", "n", "style", "model", "provider", "negative", "seed", "quality", "format", "count")
    "ask_user" -> setOf("options", "allow_custom")
    else -> emptySet()
}

private val KEY_EQ = Regex("^([A-Za-z_][A-Za-z0-9_]*)=")
private val ACTION_TOOLS = setOf("workdir", "file", "ssh_run")

/**
 * 解析一条命令的 payload。不是 payload 工具、action 不对、或没有正文时返回 null,
 * 调用方走原来的分词路径。segment 是整段原文(含工具名), 正文从原文里切, 不经分词。
 */
internal fun parseRawPayload(tool: String, segment: String, knownKeys: Set<String>): TermRawPayload? {
    val cfg = PAYLOAD_CFGS[tool] ?: return null
    val s = segment.trimStart()
    if (!s.startsWith(tool)) return null
    var pos = tool.length
    if (pos < s.length && s[pos] !in " \t\n") return null
    val params = linkedMapOf<String, String>()
    var bareNameUsed = false
    while (true) {
        pos = skipInlineSpaces(s, pos)
        if (pos >= s.length) return null // 只有参数没有正文, 走原路径报错/查后台等
        val keyMatch = KEY_EQ.find(s.substring(pos))
        if (keyMatch != null) {
            val key = keyMatch.groupValues[1]
            val canonical = cfg.aliases[key]
            if (canonical != null) {
                val raw = s.substring(pos + key.length + 1)
                return finishPayload(cfg, params, canonical, raw)
            }
            if (key in knownKeys || key in termBuiltinKeys(tool)) {
                val (tok, end) = readTermToken(s, pos) ?: return null
                params[key] = tok.substringAfter('=', "")
                pos = end
                continue
            }
            // 不认识的 key= 开头: 对裸正文工具这就是正文开头(如脚本第一行 VAR=1),
            // 对不认裸正文的工具放弃原样通道, 走原路径
            if (!cfg.bare) return null
            return finishPayload(cfg, params, cfg.aliases.values.first(), s.substring(pos))
        }
        // 裸词: action / 裸文件名 / 裸正文
        val (tok, end) = readTermToken(s, pos) ?: return null
        when {
            tool in ACTION_TOOLS && "action" !in params && tok in ACTION_WORDS -> {
                params["action"] = tok; pos = end
            }
            cfg.bareNameKey != null && cfg.bareNameKey !in params && !bareNameUsed &&
                (cfg.action == null || params["action"] == cfg.action) -> {
                params[cfg.bareNameKey] = tok; bareNameUsed = true; pos = end
                // 文件名后若紧跟 content= 交给下一轮; 否则剩余整段就是正文
                val restPos = skipInlineSpaces(s, pos)
                if (restPos < s.length && KEY_EQ.find(s.substring(restPos))?.groupValues?.get(1) !in cfg.aliases) {
                    return finishPayload(cfg, params, cfg.aliases.values.first(), s.substring(restPos))
                }
            }
            cfg.bare -> return finishPayload(cfg, params, cfg.aliases.values.first(), s.substring(pos))
            else -> return null
        }
        if (cfg.action != null && params["action"] != null && params["action"] != cfg.action) return null
    }
}

private val ACTION_WORDS = setOf(
    "list", "read", "write", "grep", "head", "stats", "info", "upload", "download", "ls", "exec", "add_config",
)

/** 收尾: action 校验、剥一层外包引号、捞尾随参数 */
private fun finishPayload(
    cfg: PayloadCfg,
    params: MutableMap<String, String>,
    key: String,
    raw: String,
): TermRawPayload? {
    if (cfg.action != null && params["action"] != cfg.action) return null
    var payload = stripOuterQuotes(raw.trimStart(' ', '\t'))
    if (payload.isBlank()) return null
    if (cfg.trailingKeys.isNotEmpty()) payload = extractTrailingParams(payload, cfg.trailingKeys, params)
    if (payload.isBlank()) return null
    return TermRawPayload(params.toMap(), key, payload)
}

/**
 * 剥一层外包引号: script="ls -la" / content='...' 这种整段套引号的旧写法。
 * 只在首尾同引号且中间没有未转义的同引号时剥; heredoc 正文首字不是引号, 不受影响。
 * 双引号外包时顺手还原 \" 与 \\, 那是套引号时被迫加的转义。
 */
private fun stripOuterQuotes(p: String): String {
    val t = p.trim()
    if (t.length < 2) return p
    val q = t.first()
    if ((q != '"' && q != '\'') || t.last() != q) return p
    val inner = t.substring(1, t.length - 1)
    var i = 0
    while (i < inner.length) {
        val ch = inner[i]
        if (q == '"' && ch == '\\') { i += 2; continue }
        if (ch == q) return p // 中间还有同引号, 不是外包, 原样保留
        i++
    }
    if (q == '\'') return inner
    return inner.replace("\\\"", "\"").replace("\\\\", "\\")
}

/**
 * 捞尾随参数: script=... env=termux 这种把参数写在正文后面的旧习惯。
 * 只捞白名单键、简单值(无空格), 且正文捞完不能为空; content 不捞, 正文结尾像参数也是正文。
 */
private fun extractTrailingParams(
    payload: String,
    allowed: Set<String>,
    params: MutableMap<String, String>,
): String {
    var cur = payload
    while (true) {
        val t = cur.trimEnd()
        val m = Regex("(?:^|\\s)([A-Za-z_][A-Za-z0-9_]*)=([^\\s]+)$").find(t) ?: return cur
        val key = m.groupValues[1]
        if (key !in allowed || key in params) return cur
        val head = t.substring(0, m.range.first).trimEnd()
        if (head.isEmpty()) return cur
        params[key] = m.groupValues[2]
        cur = head
    }
}

private fun skipInlineSpaces(s: String, from: Int): Int {
    var i = from
    while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
    return i
}

/**
 * 读一个 shell 式词: 引号分组、反斜杠转义(单引号内不转义), 返回词值与结束位置。
 * 与 parseTermCmd 同一套语义, 供前置参数和普通命令共用。
 */
internal fun readTermToken(s: String, from: Int): Pair<String, Int>? {
    var i = from
    while (i < s.length && s[i] in " \t\n") i++
    if (i >= s.length) return null
    val sb = StringBuilder()
    var quote: Char? = null
    var started = false
    while (i < s.length) {
        val ch = s[i]
        when {
            quote == '\'' -> if (ch == '\'') quote = null else sb.append(ch)
            ch == '\\' && i + 1 < s.length -> {
                val next = s[i + 1]
                if (quote == '"' && next !in "\"\\$`") sb.append('\\') else { sb.append(next); i++ }
                started = true
            }
            quote != null -> if (ch == quote) quote = null else sb.append(ch)
            ch == '"' || ch == '\'' -> { quote = ch; started = true }
            ch == ' ' || ch == '\t' || ch == '\n' -> return sb.toString() to i
            else -> { sb.append(ch); started = true }
        }
        i++
    }
    return if (started || sb.isNotEmpty()) sb.toString() to i else null
}

/**
 * 切串联命令: && 前条成功才跑后条, ; 不管成败都跑。
 * payload 段整段吞到行尾不再切(正文里的 ; && 是正文, 不是串联);
 * 引号、转义、heredoc 正文里的分隔符也不切。
 */
internal fun splitTermChain(line: String): List<Pair<String, Boolean>> {
    val out = mutableListOf<Pair<String, Boolean>>()
    var start = 0
    var needOk = false
    while (start < line.length) {
        while (start < line.length && line[start] in " \t\n;") start++
        if (start >= line.length) break
        val segStart = start
        val tool = line.substring(segStart).takeWhile { it !in " \t\n" }
        if (tool in PAYLOAD_CFGS &&
            parseRawPayload(tool, line.substring(segStart), termBuiltinKeys(tool)) != null
        ) {
            out.add(line.substring(segStart).trim() to needOk)
            break
        }
        val (segEnd, sepLen, sepNeedOk) = scanSegmentEnd(line, segStart)
        val seg = line.substring(segStart, segEnd).trim()
        if (seg.isNotEmpty()) out.add(seg to needOk)
        if (sepLen == 0) break
        needOk = sepNeedOk
        start = segEnd + sepLen
    }
    return out
}

/** 从 segStart 扫到顶层 && 或 ; 返回 (段尾, 分隔符长度, 是否需前条成功); 无分隔符时长度 0 */
private fun scanSegmentEnd(line: String, segStart: Int): Triple<Int, Int, Boolean> {
    var i = segStart
    var quote: Char? = null
    val heredocs = ArrayDeque<String>()
    while (i < line.length) {
        val ch = line[i]
        when {
            quote == '\'' -> if (ch == '\'') quote = null
            ch == '\\' && quote != '\'' -> i++ // 转义的下一个字符不参与判定
            quote != null -> if (ch == quote) quote = null
            ch == '"' || ch == '\'' -> quote = ch
            ch == '<' && line.getOrNull(i + 1) == '<' && line.getOrNull(i + 2) != '<' -> {
                heredocWordAt(line, i)?.let { heredocs.addLast(it) }
                i++
            }
            ch == '\n' && heredocs.isNotEmpty() -> {
                // heredoc 正文整段跳过: 正文里的 ; && 引号都不是终端语法
                i = skipHeredocBodies(line, i + 1, heredocs)
                continue
            }
            ch == '&' && line.getOrNull(i + 1) == '&' -> return Triple(i, 2, true)
            ch == ';' -> return Triple(i, 1, false)
        }
        i++
    }
    return Triple(line.length, 0, false)
}

/** << 后面的结束词(可带 - 与引号); 后文找不到结束行时不算 heredoc, 免得误吞 */
private fun heredocWordAt(line: String, at: Int): String? {
    var i = at + 2
    if (line.getOrNull(i) == '-') i++
    while (line.getOrNull(i) == ' ' || line.getOrNull(i) == '\t') i++
    val q = line.getOrNull(i)
    if (q == '\'' || q == '"') i++
    val wordStart = i
    while (i < line.length && (line[i].isLetterOrDigit() || line[i] == '_')) i++
    if (i == wordStart) return null
    val word = line.substring(wordStart, i)
    // 结束行必须真实存在, 否则只是移位/比较之类的 <<, 不按 heredoc 处理
    val exists = line.substring(i).lineSequence().drop(1).any { it.trim() == word }
    return if (exists) word else null
}

/** 跳过队列里每个 heredoc 的正文与结束行, 返回结束行之后的位置 */
private fun skipHeredocBodies(line: String, from: Int, heredocs: ArrayDeque<String>): Int {
    var i = from
    while (heredocs.isNotEmpty()) {
        val word = heredocs.removeFirst()
        while (i < line.length) {
            val lineEnd = line.indexOf('\n', i).let { if (it < 0) line.length else it }
            val text = line.substring(i, lineEnd)
            i = if (lineEnd < line.length) lineEnd + 1 else lineEnd
            if (text.trim() == word) break
        }
    }
    return i
}
