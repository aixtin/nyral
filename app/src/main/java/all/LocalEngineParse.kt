package io.github.aixtin.nyral


import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
/** 判断 4xx 响应是否疑似"不支持 tools" */
internal fun LocalEngine.looksLikeToolsUnsupported(err: String): Boolean {
    val e = err.lowercase()
    // 且会切换文本协议放大 DSML 泄漏, 必须排除(2026-09-18 实测默认厂商该报错含 "invalid"+400 曾被误判)
    if (e.contains("tool_call_id")) return false
    return e.contains("tool") && (e.contains("not support") || e.contains("unsupported") ||
        e.contains("does not support") || e.contains("unknown parameter") || e.contains("extra parameter") ||
        e.contains("invalid") || e.contains("unknown field") || e.contains("additional properties") ||
        e.contains("400"))
}


@Suppress("SameParameterValue")
internal fun LocalEngine.processRow(
    row: String,
    mode: Int,
    cb: LocalEngine.Callback,
    setMode: (Int) -> Unit,
    answerGate: () -> String?,
    restartOut: MutableList<String>,
    sink: (String) -> Unit
): Pair<String, String>? {
    when {
        row.startsWith("TOOL:") || row.startsWith("TOOL：") -> {
            if (mode == MODE_THINKING) cb.onThinkingEnd()
            setMode(MODE_NONE)
            return parseToolSpec(row.substring(5))
        }
        mode == MODE_NONE -> {
            when {
                row.startsWith("思考:") || row.startsWith("思考：") -> {
                    if (ApiConfig.thinkingEffortOf(ApiConfig.providerId()) == ApiConfig.THINK_OFF) {
                        setMode(MODE_NONE)
                        return null
                    }
                    setMode(MODE_THINKING)
                    cb.onThinkingStart()
                    val body = row.substring(3).trim()
                    val ti = body.indexOf("TOOL:")
                    if (ti >= 0) {
                        val pre = body.substring(0, ti).trim()
                        if (pre.isNotEmpty()) cb.onThinkingDelta(pre)
                        cb.onThinkingEnd()
                        return parseToolSpec(body.substring(ti + 5))
                    }
                    if (body.isNotEmpty()) cb.onThinkingDelta(body)
                }
                row.startsWith("答案:") || row.startsWith("答案：") -> {
                    val gate = answerGate()
                    if (gate != null) {
                        restartOut.add(gate)
                        setMode(MODE_CONTENT)
                        return null
                    }
                    setMode(MODE_CONTENT)
                    val t = row.substring(3).trim()
                    if (t.isNotEmpty()) sink(t + "\n")
                }
                else -> {
                    setMode(MODE_CONTENT)
                    sink(row + "\n")
                }
            }
        }
        mode == MODE_THINKING -> {
            when {
                row.startsWith("答案:") || row.startsWith("答案：") -> {
                    val gate = answerGate()
                    if (gate != null) {
                        restartOut.add(gate)
                        cb.onThinkingEnd()
                        setMode(MODE_CONTENT)
                        return null
                    }
                    setMode(MODE_CONTENT)
                    cb.onThinkingEnd()
                    val t = row.substring(3).trim()
                    if (t.isNotEmpty()) sink(t + "\n")
                }
                else -> {
                    val ti = row.indexOf("TOOL:")
                    if (ti > 0) {
                        val pre = row.substring(0, ti)
                        if (pre.isNotBlank()) cb.onThinkingDelta(pre)
                        cb.onThinkingEnd()
                        return parseToolSpec(row.substring(ti + 5))
                    }
                    val idx = row.indexOf("答案:")
                    if (idx > 0) {
                        val pre = row.substring(0, idx)
                        if (pre.isNotBlank()) cb.onThinkingDelta(pre)
                        setMode(MODE_CONTENT)
                        cb.onThinkingEnd()
                        val t = row.substring(idx + 3).trim()
                        if (t.isNotEmpty()) sink(t + "\n")
                    } else {
                        cb.onThinkingDelta(row)
                    }
                }
            }
        }
        else -> { // CONTENT
            sink(row + "\n")
        }
    }
    return null
}

/** 解析 TOOL: 后的规格: name|arg / name arg / name{json} / name:arg 全兼容 */
internal fun LocalEngine.parseToolSpec(spec: String): Pair<String, String> {
    val t = spec.trim()
    val name = t.substringBefore("|").substringBefore(" ").substringBefore("{").trim()
    var arg = t.substringAfter("|", "").trim()
    if (arg.isEmpty()) {
        val rest = t.removePrefix(name).trim()
        if (rest.isNotEmpty()) arg = rest.removePrefix("|").trim()
    }
    return normalizeToolName(name) to arg
}

/** 解析 XML 工具调用: 兼容四形态
 *  A) <tool_call><tool_name>x</tool_name><param>...</param></tool_call> (标准/单行/跨行/属性)
 *  B) <tool_call>x<arg_key>k</arg_key><arg_value>v</arg_value>...</tool_call> (deepseek-flash 平铺泄漏变体, 2026-11-01)
 *  C) <tool_call><tool_name>x</tool_name><arg_key>k</arg_key><arg_value>v</arg_value></tool_call> (混合)
 *  D) <工具名>{"arg":"val"}</工具名> (JSON 包裹泄漏, 如 <memory_search>{"query":".."}</memory_search>; 过滤元标签)
 */
internal fun LocalEngine.parseXmlToolCall(xml: String): Pair<String, String>? {
    val name = Regex("<tool_name>\\s*([^<]+?)\\s*</tool_name>").find(xml)?.groupValues?.get(1)?.trim()
    if (name != null) {
        val arg = Regex("<param>([\\s\\S]*?)</param>").find(xml)?.groupValues?.get(1)?.trim()
        if (arg != null) return normalizeToolName(name) to arg
        // 标准名 + arg_key 参数(混合形态 C)
        val parsed = parseArgKeyArgs(xml)
        if (parsed != null) return normalizeToolName(name) to parsed
        return normalizeToolName(name) to ""
    }
    // 变体 B: 工具名裸写在 <tool_call> 后(可能带 <tool_name> 包裹)
    val naked = Regex("<tool_call>\\s*(?:<tool_name>\\s*)?([^<]+?)(?:\\s*</tool_name>)?\\s*(?=<arg_key|</tool_call>)").find(xml)?.groupValues?.get(1)?.trim()
    if (naked != null) {
        val nm = normalizeToolName(naked)
        if (nm.isEmpty()) return null
        val parsed = parseArgKeyArgs(xml)
        return nm to (parsed ?: "")
    }
    // 变体 E: <function_call name="工具名">参数或裸名</function_call>(OpenAI/Anthropic 风格壳, 2026-11-09)
    Regex("<(?:function_call|tool_use|invoke)\\s+name=\"([^\"]+)\"\\s*>([\\s\\S]*?)</(?:function_call|tool_use|invoke)>")
        .find(xml)?.let { m ->
            val nm = normalizeToolName(m.groupValues[1])
            val body = m.groupValues[2].trim()
            if (nm.isNotEmpty()) {
                val arg = when {
                    body.isEmpty() -> ""
                    body.startsWith("{") -> body
                    else -> JSONObject().put("name", body).toString()
                }
                return nm to arg
            }
        }
    // 否则模型会一直重复写这个空壳(实测三轮逐级退化)
    Regex("<tool_detail>\\s*([^<]+?)\\s*</tool_detail>").find(xml)?.let { m ->
        val body = m.groupValues[1].trim()
        if (body.isNotEmpty()) {
            val arg = if (body.startsWith("{")) body else JSONObject().put("name", body).toString()
            return TOOL_DETAIL to arg
        }
    }
    // 变体 D: <工具名>{"arg":"val"}</工具名> 逐标签扫描, 跳过元标签, 取第一个有效工具
    val metaTags = setOf("tool_call", "tool_name", "tool_detail", "tool_param", "param", "arg_key", "arg_value", "calls")
    val jsonTags = Regex("<([a-z][a-z0-9_]*)>\\s*(\\{[\\s\\S]*?\\})\\s*</\\1>").findAll(xml).toList()
    for (m in jsonTags) {
        val tag = m.groupValues[1].trim()
        if (tag in metaTags) continue
        val nm = normalizeToolName(tag)
        if (nm.isEmpty()) continue
        return nm to m.groupValues[2].trim()
    }
    return null
}


/**
 * 出口兜底净化(2026-11-09): 入口拦截按模式有多条路径, 实测仍有单行漏网
 * (如孤立 </tool_call> 绕过缓冲直接进 accumulated, 落库后污染下一轮上下文,
 * 导致模型自我模仿逐级退化)。落库前对最终正文按同一白名单逐行剔除, 幂等无害。
 */
internal fun LocalEngine.scrubXmlLeak(s: String): String {
    if (s.isEmpty() || !s.contains('<')) return s
    val sb = StringBuilder()
    var inFence = false
    for (line in s.split("\n")) {
        val f = line.trimStart()
        if (f.startsWith("```") && Regex("```").findAll(f).count() == 1) inFence = !inFence
        if (!inFence && isXmlLeakRow(line)) {
            android.util.Log.w("Nyral", "落库前剔除泄漏行: " + line.trim().take(80))
            continue
        }
        sb.append(line).append('\n')
    }
    return sb.toString().trimEnd('\n')
}

/**
 * 行是否疑似 XML 泄漏(工具调用以泄漏文本进入 content 通道)。
 * 2026-11-09: 由「黑名单枚举」改为「白名单制」——deepseek-flash 的泄漏形态每轮都在换
 * (实测新增 </tool_call> 孤立闭合、<function_call name=..> 带属性壳、<tool_detail>裸工具名),
 * 枚举式判定注定持续漏判, 故只放行已知正文标签, 其余一律进泄漏缓冲。
 */
internal fun LocalEngine.isXmlLeakRow(row: String): Boolean {
    val r = row.trimStart()
    if (!r.startsWith("<")) return false
    // Markdown 自动链接(如 <https://x.com>)不是标签, 直接放行
    if (Regex("^</?(?:https?|ftp|mailto):").containsMatchIn(r)) return false
    // 1) 已知调用壳前缀(含 OpenAI/Anthropic 风格变体与孤立闭合标签)
    val shells = arrayOf(
        "<tool_call", "<tool_name", "<tool_calls", "<tool_use", "<tool_result",
        "<function_call", "<function_calls", "<invoke", "<antml",
        "</tool_call", "</tool_name", "</tool_use", "</function_call", "</invoke",
        "<tool_detail", "</tool_detail", "<memory_search"
    )
    for (p in shells) if (r.startsWith(p)) return true
    // 2) 取首个标签名(支持属性/自闭合), 不在正文白名单即视为泄漏嫌疑
    val tag = Regex("^</?([a-z][a-z0-9_]*)(?:\\s+[a-z_]+=\"[^\"]*\")*\\s*/?>").find(r)
        ?.groupValues?.get(1) ?: return false
    return tag !in xmlBodyTags
}

/**
 * 残余/tail 出口兜底(2026-11-19): [isXmlLeakRow] 只覆盖"标签独占一行且落在行首"的形态。
 * 实测 deepseek-flash 会把 `</tool_call>` 作为流末残余(整段无换行)留在 lineBuf,
 * 走 EOF/断链的 tail 分支时既绕过入口拦截、又绕过落库前的 scrubXmlLeak,
 * 最终在气泡里渲染成孤立标签(用户可见的"</tool_call>"裸文本 bug)。
 * 此处按「行内出现工具标签即判泄漏」兜底, 覆盖标签粘在行中/行尾/整段残余的形态。
 */
internal fun LocalEngine.isToolTagResidue(s: String): Boolean {
    if (s.isEmpty() || !s.contains('<')) return false
    return TOOL_TAG_RESIDUE_RE.containsMatchIn(s)
}

/** 缓冲中所有开标签均有对应闭合标签(用于判定泄漏块完整); 支持带属性标签 */
internal fun LocalEngine.xmlTagsClosed(s: String): Boolean {
    val open = Regex("<([a-z][a-z0-9_]*)(?:\\s+[a-z_]+=\"[^\"]*\")*\\s*/?>").findAll(s)
        .map { it.groupValues[1] }.filter { it !in setOf("br", "hr", "img") }.toList()
    if (open.isEmpty()) return false
    return open.all { tag -> Regex("</$tag>").containsMatchIn(s) }
}

/** 解析 <arg_key>k</arg_key><arg_value>v</arg_value> 成对参数为 JSON 字符串; 无配对返回 null */
internal fun LocalEngine.parseArgKeyArgs(xml: String): String? {
    val keys = Regex("<arg_key>([\\s\\S]*?)</arg_key>").findAll(xml).map { it.groupValues[1].trim() }.toList()
    val vals = Regex("<arg_value>([\\s\\S]*?)</arg_value>").findAll(xml).map { it.groupValues[1].trim() }.toList()
    if (keys.isEmpty()) return null
    val args = JSONObject()
    val n = minOf(keys.size, vals.size)
    for (i in 0 until n) {
        val k = keys[i]
        if (k.isEmpty()) continue
        val v = vals[i]
        // 参数值智能定标: 合法 JSON 字面量(对象/数组/数字/布尔)按原类型入参, 其余按字符串
        args.put(k, try {
            when (val parsed = org.json.JSONTokener(v).nextValue()) {
                is JSONObject, is JSONArray, is Int, is Long, is Double, is Boolean -> parsed
                else -> v
            }
        } catch (e: Exception) { v })
    }
    return args.toString()
}



/** 解析 DSML 文本中的工具调用: 返回 (工具名, JSON 参数字符串) 列表; 无有效 invoke 返回空列表 */
internal fun LocalEngine.parseDsmlToolCalls(text: String): List<Pair<String, String>> {
    val calls = mutableListOf<Pair<String, String>>()
    val invokeRe = Regex("<[｜|]{1,2}DSML[｜|]{1,2}\\s*invoke\\s+name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)(?=<[｜|]{1,2}DSML[｜|]{1,2}\\s*invoke|</[｜|]{1,2}DSML|$)")
    val paramRe = Regex("<[｜|]{1,2}DSML[｜|]{1,2}\\s*parameter\\s+name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</[｜|]{1,2}DSML")
    for (m in invokeRe.findAll(text)) {
        val name = normalizeToolName(m.groupValues[1].trim())
        if (name.isEmpty()) continue
        val args = JSONObject()
        for (p in paramRe.findAll(m.groupValues[2])) {
            val key = p.groupValues[1].trim()
            val v = p.groupValues[2].trim()
            if (key.isEmpty()) continue
            // 参数值智能定标: 合法 JSON 字面量(对象/数组/数字/布尔)按原类型入参, 其余按字符串
            args.put(key, try {
                when (val parsed = org.json.JSONTokener(v).nextValue()) {
                    is JSONObject, is JSONArray, is Int, is Long, is Double, is Boolean -> parsed
                    else -> v
                }
            } catch (e: Exception) { v })
        }
        calls.add(name to args.toString())
    }
    return calls
}

/** 剥除文本中的 DSML 泄漏块(含未闭合半截): 防止会话历史脏数据回流上下文引发模型模仿(恶性循环) */
internal fun LocalEngine.stripDsml(s: String): String {
    if (!s.contains("DSML")) return s
    var text = s
    while (true) {
        val startM = DSML_MARK_RE.find(text) ?: break
        val start = startM.range.first
        val end = DSML_CLOSE_RE.find(text.substring(start))?.let { start + it.range.last + 1 } ?: text.length
        text = text.removeRange(start, end)
    }
    return text.trim()
}
