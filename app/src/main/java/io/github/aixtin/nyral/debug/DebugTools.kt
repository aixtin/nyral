package io.github.aixtin.nyral.debug

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tools.McpClientManager
import io.github.aixtin.nyral.tools.ToolExecutor

/**
 * /v1/tool: 工具直调端点(2026-12-15)。
 *
 * GET  /v1/tool  列出全部可调工具(内置注册表 + MCP 动态工具), 含 summary/params/schema
 * POST /v1/tool  body {"name":"工具名","args":{...}|"..."} 直调单个工具并返回结果文本
 *
 * 设计意图: 把「外部 Agent 当模型」变成一等能力 —— 调用方自己决定调什么工具、
 * 拿到结果后自行续推, 不必再借 /v1/provider/mock 假扮模型驱动整条对话链路。
 * 安全语义与模型侧完全一致: 危险工具照常弹使用者确认(silent=false),
 * security_set 门禁类参数照常硬拒; 每次调用独立, 不共享 tool_detail 激活状态。
 */
internal fun DebugServer.toolListJson(): JSONObject {
    val arr = JSONArray()
    for (t in LocalEngine.toolRegistry) {
        arr.put(JSONObject()
            .put("name", t.name)
            .put("summary", t.summary)
            .put("params", t.params)
            .put("schema", t.schema))
    }
    // MCP 动态工具(已连接 server 注入的 function), 与模型侧回调列表同源
    for ((name, desc, schema) in McpClientManager.specEntries()) {
        arr.put(JSONObject()
            .put("name", name)
            .put("summary", desc)
            .put("params", "")
            .put("schema", try { JSONObject(schema) } catch (e: Exception) { JSONObject() }))
    }
    return JSONObject().put("count", arr.length()).put("tools", arr)
}

internal fun DebugServer.toolExec(out: OutputStream, body: String) {
    val req = try { JSONObject(body) } catch (e: Exception) { null }
    val name = req?.optString("name", "").orEmpty().trim()
    if (name.isEmpty()) {
        writeJson(out, 400, JSONObject().put("error", "name required"))
        return
    }
    // args 兼容两种形态: JSON 对象直接序列化, 或原始字符串(裸记法文本协议)原样透传
    val args = when {
        req == null || req.isNull("args") -> ""
        else -> req.optJSONObject("args")?.toString() ?: req.optString("args", "")
    }
    val c: Context = app ?: run {
        writeJson(out, 503, JSONObject().put("error", "app context not ready"))
        return
    }
    val result = try {
        ToolExecutor.execute(c, name, args, mutableSetOf())
    } catch (e: Exception) {
        writeJson(out, 500, JSONObject().put("error", e.message ?: e.javaClass.simpleName))
        return
    }
    writeJson(out, 200, JSONObject().put("ok", true).put("name", name).put("result", result))
}
