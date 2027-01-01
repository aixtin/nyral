package io.github.aixtin.nyral.chat

import org.json.JSONObject

/** StreamSanitizer 泄漏块解析组: 离线职责, 不参与上屏判定(扩展函数)。 */

/** 返回 (工具名, JSON 参数) 或 null; 解析不出名字视为失败 */
internal fun StreamSanitizer.parseBlock(raw: String): Pair<String, String>? {
    var name = ""
    var args: String? = null
    val s = raw.trim()

    StreamSanitizer.TOOL_NAME_TAG_RE.find(s)?.let { name = it.groupValues[1].trim() }
    if (name.isEmpty()) {
        StreamSanitizer.INVOKE_NAME_RE.find(s)?.let { name = it.groupValues[1].trim() }
    }
    if (name.isEmpty()) {
        StreamSanitizer.FUNC_EQ_NAME_RE.find(s)?.let { name = it.groupValues[1].trim() }
    }
    if (name.isEmpty()) {
        StreamSanitizer.FUNC_ATTR_NAME_RE.find(s)?.let { name = it.groupValues[1].trim() }
    }
    if (name.isEmpty()) {
        StreamSanitizer.FUNC_TAG_NAME_RE.find(s)?.let { name = it.groupValues[1].trim() }
    }
    // 参数形态: <parameter=name>v</parameter> / <parameter name="x">v</parameter>(MiMo/Qwen XML)
    if (args == null && s.contains("parameter", ignoreCase = true)) {
        val merged = StreamSanitizer.EQ_PARAM_RE.findAll(s).toList() + StreamSanitizer.ATTR_PARAM_RE.findAll(s).toList()
        if (merged.isNotEmpty()) {
            val o = JSONObject()
            for (m in merged) {
                val k = m.groupValues[1].trim()
                if (k.isNotEmpty() && !o.has(k)) o.put(k, coerce(m.groupValues[2].trim()))
            }
            if (o.length() > 0) args = o.toString()
        }
    }

    val json = extractBalancedJson(s)
    if (json != null) {
        runCatching {
            val o = JSONObject(json)
            if (name.isEmpty()) {
                name = o.optString("name", "").ifBlank { o.optString("tool", "") }
            }
            args = when {
                o.has("arguments") -> o.get("arguments").toString()
                o.has("args") -> o.get("args").toString()
                o.has("name") && o.length() > 1 -> {
                    val copy = JSONObject(json)
                    copy.remove("name")
                    copy.toString()
                }
                else -> json
            }
        }
    }

    if (args == null) {
        val keys = StreamSanitizer.ARG_KEY_RE.findAll(s).map { it.groupValues[1].trim() }.toList()
        val vals = StreamSanitizer.ARG_VALUE_RE.findAll(s).map { it.groupValues[1].trim() }.toList()
        if (keys.isNotEmpty()) {
            val o = JSONObject()
            for (i in 0 until minOf(keys.size, vals.size)) {
                if (keys[i].isEmpty()) continue
                o.put(keys[i], coerce(vals[i]))
            }
            args = o.toString()
        }
    }

    if (args == null && s.contains("parameter", ignoreCase = true)) {
        val pairs = StreamSanitizer.DSML_PARAM_RE.findAll(s).toList()
        if (pairs.isNotEmpty()) {
            val o = JSONObject()
            for (m in pairs) o.put(m.groupValues[1].trim(), coerce(m.groupValues[2].trim()))
            args = o.toString()
            if (name.isEmpty()) {
                Regex("invoke\\b[^>]*\\bname\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                    .find(s)?.let { name = it.groupValues[1].trim() }
            }
        }
    }

    // 最后兜底: 标签名本身可能就是工具名(<memory_search>{...}</memory_search> 这类)
    if (name.isBlank()) {
        StreamSanitizer.OPEN_TAG_RE.findAll(s)
            .map { it.groupValues[1].lowercase() }
            .firstOrNull { it !in StreamSanitizer.GENERIC_SHELL && it !in StreamSanitizer.BODY_TAGS }
            ?.let { name = it }
    }

    if (name.isBlank()) return null
    return name.trim() to (args ?: "{}")
}

/** 标量按 JSON 语义归一, 对象/数组保持字符串 */
private fun StreamSanitizer.coerce(v: String): Any {
    // 批次 C(2026-11-19): 裸文本直接原样返回。
    // 之前无脑丢给 JSONTokener: 它读到空格就停, 把 "echo c_ok" 截成 "echo",
    // 导致完整块的参数被吃掉后半截, 工具真按截断参数执行(实测 mock 注入复现)。
    val t = v.trim()
    if (t.isEmpty()) return ""
    val c = t[0]
    val looksJson = c == '{' || c == '[' || c == '"' || c == '-' || c.isDigit() ||
        t == "true" || t == "false" || t == "null"
    if (!looksJson) return v
    return runCatching {
        when (val parsed = org.json.JSONTokener(t).nextValue()) {
        is JSONObject, is org.json.JSONArray, is Int, is Long, is Double, is Boolean -> parsed
            is String -> if (parsed == "null") JSONObject.NULL else parsed
            else -> v
        }
    }.getOrElse { v }
}

/** 取第一个平衡的 {...}(跳过字符串内的大括号) */
internal fun StreamSanitizer.extractBalancedJson(s: String): String? {
    val start = s.indexOf('{')
    if (start < 0) return null
    var depth = 0
    var inStr = false
    var esc = false
    for (i in start until s.length) {
        val c = s[i]
        if (inStr) {
            when {
                esc -> esc = false
                c == '\\' -> esc = true
                c == '"' -> inStr = false
            }
            continue
        }
        when (c) {
            '"' -> inStr = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return s.substring(start, i + 1)
            }
        }
    }
    return null
}
