package io.github.aixtin.nyral.model


import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.chat.ToolCallAccumulator
import io.github.aixtin.nyral.gate.CapabilityScope
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.tools.McpClientManager
import io.github.aixtin.nyral.tools.ToolHotStore
@Suppress("ReturnCount") // 三层早退（无降级/未到点/组合不符）比嵌套 if 更直白
internal fun LocalEngine.toolsDegradedNow(cfg: ModelSnapshot): Boolean {
    // 组合看本轮快照: 一轮任务中途切模型, 降级状态也不该跟着跳
    val combo = cfg.combo
    if (toolsUnsupportedCombo != combo) return false
    if (System.currentTimeMillis() - toolsUnsupportedAt >= toolsBackoffMs) {
        // 冷却到期: 放行一次重探; 若仍不支持, markToolsUnsupported() 会重新置位并加倍退避
        toolsUnsupportedCombo = null
        Log.i("Nyral", "tools 降级冷却到期, 重探组合: " + combo)
        return false
    }
    return true
}

/** 记录当前组合不支持 tools, 并推进退避档位 */
internal fun LocalEngine.markToolsUnsupported(cfg: ModelSnapshot) {
    toolsBackoffMs = if (toolsBackoffMs == 0L) TOOLS_BACKOFF_MIN_MS
                    else (toolsBackoffMs * 3).coerceAtMost(TOOLS_BACKOFF_MAX_MS)
    toolsUnsupportedCombo = cfg.combo
    toolsUnsupportedAt = System.currentTimeMillis()
    Log.w("Nyral", "tools 降级置位, 退避 " + (toolsBackoffMs / MS_PER_SEC) + "s: " + toolsUnsupportedCombo)
}

/** 本轮尚未产出任何工具调用（断流/泄漏判定里反复出现的组合条件） */
internal fun LocalEngine.noCalls(toolCalls: Collection<*>, nativeAcc: ToolCallAccumulator): Boolean =
    toolCalls.isEmpty() && nativeAcc.isEmpty()

/** 带 tools 的请求成功: 清零降级状态与退避档位 */
internal fun LocalEngine.clearToolsUnsupported() {
    if (toolsUnsupportedCombo != null || toolsBackoffMs != 0L) {
        Log.i("Nyral", "tools 能力恢复正常, 清零降级状态")
    }
    toolsUnsupportedCombo = null
    toolsBackoffMs = 0L
}



/**
 * 构建 OpenAI 兼容 tools 数组(2026-12-14 砍内置热度分层):
 * 内置 = 全量直发(26 个规模不需要热度分层; 分层激活曾造成"索引见名不知用途"与漏激活两类问题);
 * 能力域过滤保留: 特权工具(security_set)不下发给模型;
 * MCP = 按热度取 MCP_TOP_N + hotLoaded 激活项(原样保留)。
 */
internal fun LocalEngine.buildToolsArray(context: Context, hotLoaded: Set<String>): JSONArray {
    val arr = JSONArray()
    val hot = ToolHotStore.load(context)
    // 能力域过滤(2026-10-30 P3): 特权工具不下发给模型
    // 削藩(2026-12-24): 模型只看见 terminal 一个入口, 旧工具退为终端命令;
    // 注册表保留给 terminal 查说明书/执行, 代码不删, 出大乱子改回这一行
    val visibleRegistry = toolRegistry.filter {
        it.name == "terminal" && CapabilityScope.allows(it.name, it.zone)
    }
    for (spec in visibleRegistry) {
        arr.put(JSONObject()
            .put("type", "function")
            .put("function", JSONObject()
                .put("name", spec.name)
                .put("description", if (spec.name == "gen_image") buildGenImageDesc(context) else spec.desc)
                .put("parameters", spec.schema)))
    }
    // MCP 动态工具: 按热度取前 MCP_TOP_N + hotLoaded 激活项; schema 直接用 server 下发的 JSON Schema
    val mcpSpecs = McpClientManager.specEntries().map { (n, d, p) -> LocalEngine.ToolSpec(n, d, p) }
        .filter { CapabilityScope.allows(it.name) }
    val mcpOrdered = if (hot.isEmpty()) mcpSpecs else mcpSpecs.sortedWith(
        compareByDescending<LocalEngine.ToolSpec> { hot[it.name]?.count ?: 0 }
            .thenByDescending { hot[it.name]?.lastTs ?: 0L }
    )
    val mcpTop = (mcpOrdered.take(MCP_TOP_N) + mcpOrdered.filter { it.name in hotLoaded }).distinctBy { it.name }
    for (spec in mcpTop) {
        val params = try { JSONObject(spec.params) } catch (e: Exception) { JSONObject() }
        arr.put(JSONObject()
            .put("type", "function")
            .put("function", JSONObject()
                .put("name", spec.name)
                .put("description", spec.desc)
                .put("parameters", params)))
    }
    return arr
}

/**
 * 批次 C(2026-11-19): 本轮可能被模型以文本形式泄漏的工具名集合。
 * 供净化器把 <web_search>{..}</web_search> 这类"未知壳 + 工具名"识别成泄漏,
 * 等价于旧实现"不在正文标签白名单就吞"的能力, 但不误吞正文里的自定义 HTML。
 */
internal fun LocalEngine.currentToolNames(hotLoaded: Set<String>): Set<String> {
    val out = HashSet<String>()
    try {
        for (spec in toolRegistry) if (CapabilityScope.allows(spec.name, spec.zone)) out.add(spec.name)
    } catch (_: Throwable) {}
    try {
        for (e in McpClientManager.specEntries()) if (CapabilityScope.allows(e.first)) out.add(e.first)
    } catch (_: Throwable) {}
    out.addAll(hotLoaded)
    return out
}

/** 动态生成 gen_image 描述: 注入本机已启用厂商元信息(不含 Key) */
internal fun LocalEngine.buildGenImageDesc(context: Context): String =
    "AI 生图(多厂商契约驱动): 根据画面描述生成图片, 产物落盘回显。当前可用生图厂商:\n" +
    GenConfig.describeForAI(context) + "\n" +
    "使用者不指定厂商时走 [默认]; 每次调用需使用者确认, 受月度限额保护。"
