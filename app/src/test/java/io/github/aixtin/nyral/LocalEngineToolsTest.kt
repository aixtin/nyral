package io.github.aixtin.nyral

import org.json.JSONArray
import org.junit.Test
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.model.LocalEngine.LEGACY_TOOL_ACTION
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.LocalEngine.StreamResult
import io.github.aixtin.nyral.model.LocalEngine.ToolSpec
import io.github.aixtin.nyral.model.buildAssistantToolMessage
import io.github.aixtin.nyral.model.capOut
import io.github.aixtin.nyral.model.looksLikeToolsUnsupported
import io.github.aixtin.nyral.model.normalizeArgs
import io.github.aixtin.nyral.model.normalizeToolName
import io.github.aixtin.nyral.model.LocalEngine.toolRegistry
import io.github.aixtin.nyral.web.download

/**
 * LocalEngine 高风险纯逻辑区 JVM 测试(工具注册表/参数归一/输出截断/降级判定)。
 * 直接调用真实实现(拆分后为 internal 扩展, 同包可见); 不拷贝复刻; 不触碰 Android API。
 */
class LocalEngineToolsTest {

    // ================= 输出截断 capOut =================

    @Test
    fun capOutKeepsShortOutput() {
        val short = "正常回答"
        check(LocalEngine.capOut(short) == short) { "短输出不应被修改" }
        val boundary = "x".repeat(60000)
        check(LocalEngine.capOut(boundary).length == 60000) { "恰好 60000 字符不应截断" }
    }

    @Test
    fun capOutTruncatesOversize() {
        val r = LocalEngine.capOut("y".repeat(70000))
        check(r.length > 60000) { "截断后应保留 60000 前缀, 实际 ${r.length}" }
        check(r.startsWith("y".repeat(60000))) { "截断后应以原文前 60000 字符开头" }
        check(r.endsWith("[输出过长已截断]")) { "应追加截断提示, 实际尾部: ${r.takeLast(30)}" }
    }

    // ================= 工具名归一 normalizeToolName =================

    @Test
    fun normalizeToolNameTrimsUnderscores() {
        check(LocalEngine.normalizeToolName("_web_search") == "web_search")
        check(LocalEngine.normalizeToolName("web_search_") == "web_search")
        check(LocalEngine.normalizeToolName("___web_search___") == "web_search")
        check(LocalEngine.normalizeToolName("web_search") == "web_search")
    }

    // ================= 参数归一 normalizeArgs =================

    @Test
    fun normalizeArgsExtractsCalcExpr() {
        val r = LocalEngine.normalizeArgs("calc", """{"expr":"17*23"}""")
        check(r == "17*23") { "calc 应抽取 expr 为裸字符串, 实际 $r" }
    }

    @Test
    fun normalizeArgsExtractsMemorySearchQuery() {
        val r = LocalEngine.normalizeArgs("memory_search", """{"query":"表格方案"}""")
        check(r == "表格方案") { "memory_search 应抽取 query, 实际 $r" }
    }

    @Test
    fun normalizeArgsMergesSshConnCmd() {
        val r = LocalEngine.normalizeArgs("ssh_run", """{"conn":"vps","cmd":"ls /"}""")
        check(r == "vps:ls /") { "ssh_run conn+cmd 应合并为 连接名:命令, 实际 $r" }
    }

    @Test
    fun normalizeArgsKeepsBareString() {
        val r = LocalEngine.normalizeArgs("ssh_run", "vps:ls /")
        check(r == "vps:ls /") { "裸字符串应原样透传, 实际 $r" }
    }

    @Test
    fun normalizeArgsFallbackOnBlankExpr() {
        val r = LocalEngine.normalizeArgs("calc", """{"expr":""}""")
        check(r == """{"expr":""}""") { "空 expr 应回退原始 JSON, 实际 $r" }
    }

    // ================= 工具注册表完整性 =================

    private fun registry(): List<LocalEngine.ToolSpec> = LocalEngine.toolRegistry

    private fun schemaOf(name: String) = registry().first { it.name == name }.schema

    @Test
    fun toolRegistryNamesUniqueAndNonBlank() {
        val specs = registry()
        check(specs.isNotEmpty()) { "工具注册表不应为空" }
        val names = specs.map { it.name }
        check(names.size == names.toSet().size) { "工具名重复: ${names.groupBy { it }.filterValues { it.size > 1 }.keys}" }
        check(names.none { it.isBlank() }) { "工具名不应为空" }
    }

    @Test
    fun legacyMappingsPointToExistingToolsAndValidActions() {
        val legacy = LocalEngine.LEGACY_TOOL_ACTION
        val specs = registry().associateBy { it.name }
        check(legacy.isNotEmpty()) { "旧工具映射表不应为空" }
        for ((legacyName, mapping) in legacy) {
            val (tool, action) = mapping
            check(specs.containsKey(tool)) { "旧工具 $legacyName 映射到不存在的工具 $tool" }
            check(legacyName != tool || legacyName == "open_browser") { "旧工具名不应与目标同名: $legacyName" }
            // 若目标工具 schema 定义了 action 枚举, 则映射的 action 必须是合法枚举值
            val schema = schemaOf(tool)
            val props = schema.optJSONObject("properties")
            val actionProp = props?.optJSONObject("action")
            val enum = actionProp?.optJSONArray("enum")
            if (enum != null) {
                val values = (0 until enum.length()).map { enum.getString(it) }
                check(action in values) { "旧工具 $legacyName 的 action=$action 不在 $tool 合法枚举 $values 中" }
            }
        }
    }

    // ================= builtinSchema 合法性 =================

    @Test
    fun builtinSchemaValidForAllRegistryTools() {
        for (spec in registry()) {
            val schema = schemaOf(spec.name)
            check(schema.optString("type") == "object") { "${spec.name} schema type 应为 object, 实际 ${schema.optString("type")}" }
            val props = schema.optJSONObject("properties")
            check(props != null) { "${spec.name} schema 应有 properties" }
            val required = schema.optJSONArray("required")
            if (required != null) {
                for (i in 0 until required.length()) {
                    val k = required.getString(i)
                    check(props.has(k)) { "${spec.name} required 字段 $k 不在 properties 中" }
                }
            }
        }
    }

    @Test
    fun requiredActionsEnumsCoverExecutablePaths() {
        // 保证 executeTool 中 when(action) 的每个分支都有对应枚举值(防模型无法走到分支)
        val expected = mapOf(
            "browser" to listOf("open", "scan", "text", "scroll", "click", "type", "upload", "clear_cache", "save_cookies"),
            "app" to listOf("scan", "click", "text", "back", "home", "launch", "installed", "tap", "screenshot"),
            "workdir" to listOf("list", "read", "write", "grep", "head", "stats"),
            "file" to listOf("list", "read", "info", "write", "upload", "download", "ls"),
            "site_auth" to listOf("list", "set", "del")
        )
        for ((tool, actions) in expected) {
            val schema = schemaOf(tool)
            val actionProp = schema.optJSONObject("properties")?.optJSONObject("action")
            check(actionProp != null) { "$tool 应定义 action 属性" }
            val enumArr = actionProp.optJSONArray("enum") ?: JSONArray()
            val enumValues = (0 until enumArr.length()).map { enumArr.getString(it) }
            check(enumValues.containsAll(actions)) { "$tool action 枚举缺失: ${actions - enumValues.toSet()}" }
        }
    }

    // ================= tools 降级判定 =================

    @Test
    fun looksLikeToolsUnsupportedRecognizesCommonErrors() {
        check(LocalEngine.looksLikeToolsUnsupported("The model does not support tools")) { "does not support 应识别" }
        check(LocalEngine.looksLikeToolsUnsupported("tools unsupported")) { "unsupported 应识别" }
        check(LocalEngine.looksLikeToolsUnsupported("unknown parameter: tools")) { "unknown parameter 应识别" }
        check(LocalEngine.looksLikeToolsUnsupported("tools: additional properties are not allowed")) { "additional properties 应识别" }
        check(LocalEngine.looksLikeToolsUnsupported("tools request failed: HTTP 400 Bad Request")) { "400 应识别" }
    }

    @Test
    fun looksLikeToolsUnsupportedExcludesToolCallIdError() {
        // 2026-09-18 实测默认厂商该报错含 invalid+400 曾被误判为 tools 不支持, 必须排除
        val err = "HTTP 400: invalid tool_call_id, Duplicate tool_call_id"
        check(!LocalEngine.looksLikeToolsUnsupported(err)) { "tool_call_id 相关错误不应降级(会放大 DSML 泄漏)" }
    }

    @Test
    fun looksLikeToolsUnsupportedRejectsIrrelevantErrors() {
        check(!LocalEngine.looksLikeToolsUnsupported("401 Unauthorized")) { "401 不应识别为 tools 不支持" }
        check(!LocalEngine.looksLikeToolsUnsupported("context length exceeded")) { "超长错误不应误判" }
    }
    // ================= assistant tool_calls 回填配对(2026-10-05 400 修复) =================

    private fun newStreamResult(calls: List<Pair<String, String>>, ids: List<String>): LocalEngine.StreamResult =
        LocalEngine.StreamResult("", calls, toolCallIds = ids, dsmlRaw = null, interrupted = false)

    @Test
    fun assistantToolCallsMatchesAllExecuted() {
        // 无截断: 回填数量 = 实际执行数量, id 与 StreamResult.toolCallIds 一一对应
        val calls = listOf("scan" to "{}", "click" to "{\"index\":0}", "text" to "{}")
        val ids = listOf("call_scan_1", "call_click_2", "call_text_3")
        val msg = LocalEngine.buildAssistantToolMessage(newStreamResult(calls, ids), calls)
        val arr = msg.getJSONArray("tool_calls")
        check(arr.length() == 3) { "无截断时回填 3 条, 实际 " + arr.length() }
        for (i in 0 until 3) {
            val tc = arr.getJSONObject(i)
            check(tc.getString("id") == ids[i]) { "第 " + i + " 条 id 应 " + ids[i] + ", 实际 " + tc.getString("id") }
            check(tc.getJSONObject("function").getString("name") == calls[i].first) { "第 " + i + " 条函数名不符" }
        }
    }

    @Test
    fun assistantToolCallsTruncatedToExecutedSubset() {
        // 截断场景(400 bug 回归): 模型请求 5 个调用, 实际只执行前 2 个(额度耗尽),
        // 回填必须只带 2 条 tool_calls, 不能回填全集 5 条(否则 tool 结果消息不足被拒)
        val full = (0 until 5).map { "tool_" + it to "{}" }
        val executed = full.take(2)
        val ids = (0 until 5).map { "call_real_" + it }
        val msg = LocalEngine.buildAssistantToolMessage(newStreamResult(full, ids), executed)
        val arr = msg.getJSONArray("tool_calls")
        check(arr.length() == 2) { "截断后回填应只 2 条(实际执行数), 实际 " + arr.length() + "; 回填全集 5 条即 400 根因" }
        check(arr.getJSONObject(0).getString("id") == "call_real_0") { "首条 id 应对应实际执行的第 0 个" }
        check(arr.getJSONObject(1).getString("id") == "call_real_1") { "次条 id 应对应实际执行的第 1 个" }
    }

    @Test
    fun assistantToolCallsEmptyWhenNoneExecuted() {
        val msg = LocalEngine.buildAssistantToolMessage(newStreamResult(emptyList(), emptyList()), emptyList())
        check(msg.getJSONArray("tool_calls").length() == 0) { "无调用时 tool_calls 应为空数组" }
    }
}
