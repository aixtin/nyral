package io.github.aixtin.nyral.chat
import java.util.ArrayList
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.MainActivity

/** 状态时间线/工具 JSON 解析(顶层): 历史消息还原 think/tool 事件 —— 自 MainActivity 的 Markdown/状态解析区拆出 */
/** 历史消息 -> 脉络时间线事件(think/tool), 供单行状态行摘要与展开渲染(09-24 新形态);
 *  优先 timeline 交错还原, 旧数据(无 timeline)回退 thinking/tools 扁平还原 */
internal fun statusEventsOf(timelineJson: String, thinking: String, toolsJson: String): List<StatusEvent> {
    val out = ArrayList<StatusEvent>()
    parseTimeline(timelineJson).forEach { arr ->
        // Array 解构只有 component1-5, 第 6 位 ms 用下标取(2026-12-01 耗时落库)
        val type = arr[0]; val text = arr[1]; val name = arr[2]; val arg = arr[3]; val result = arr[4]
        val ms = arr.getOrElse(5) { "0" }.toLongOrNull() ?: 0L
        val title = arr.getOrElse(6) { "" }
        when (type) {
            "think" -> if (text.isNotBlank()) out.add(StatusEvent("think", text, "", "", ""))
            "tool" -> out.add(StatusEvent("tool", "", name, arg, result, ms, title))
        }
    }
    if (out.isEmpty()) {
        if (thinking.isNotBlank()) out.add(StatusEvent("think", thinking, "", "", ""))
        parseTools(toolsJson).forEach { out.add(StatusEvent("tool", "", it[0], it[1], it[2], title = it[3])) }
    }
    return out
}

/** 解析持久化的工具序列 JSON -> [name, arg, result, title] 列表(旧数据无 title 给空, 显示层兜底翻译) */
internal fun parseTools(json: String): List<Array<String>> {
    if (json.isBlank()) return emptyList()
    return try {
        val arr = org.json.JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            arrayOf(
                o.optString("name", ""),
                o.optString("arg", ""),
                o.optString("result", ""),
                o.optString("title", "")
            )
        }
    } catch (e: Exception) { emptyList() }
}

/** 解析交错时间线 JSON -> (type, text, arg, result) 列表; think 用 text, tool 用 name/arg/result, 第 6 位 ms=耗时毫秒(无则 "0") */
internal fun parseTimeline(json: String): List<Array<String>> {
    if (json.isBlank()) return emptyList()
    return try {
        val arr = org.json.JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val type = o.optString("type", "")
            arrayOf(
                type,
                o.optString("text", ""),
                o.optString("name", ""),
                o.optString("arg", ""),
                o.optString("result", ""),
                o.optString("ms", "0"),
                o.optString("title", "")
            )
        }
    } catch (e: Exception) { emptyList() }
}
