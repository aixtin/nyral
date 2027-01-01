@file:Suppress("InvalidPackageDeclaration") // all/ 目录沿用 io.github.aixtin.nyral 包名，与同目录既有文件一致

package io.github.aixtin.nyral.tools

import org.json.JSONArray
import io.github.aixtin.nyral.chat.StreamSanitizer
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all

/**
 * 批次 D-2 请求侧工具白名单。
 *
 * 下发的 tools 数组同时承担两个职责:
 * 1) 告诉模型"本轮只能调用这些工具";
 * 2) 作为 StreamSanitizer 识别泄漏壳的名字白名单(extraShell)的唯一来源。
 * 两者同源, 避免正文里出现"恰好同名但本轮并未下发"的普通文字被误吞。
 */
fun issuedToolNamesOf(tools: JSONArray?): Set<String> {
    if (tools == null || tools.length() == 0) return emptySet()
    val out = LinkedHashSet<String>()
    for (i in 0 until tools.length()) {
        val fn = tools.optJSONObject(i)?.optJSONObject("function") ?: continue
        val name = fn.optString("name", "").trim()
        if (name.isNotEmpty()) out.add(name)
    }
    return out
}
