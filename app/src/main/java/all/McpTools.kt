@file:Suppress("InvalidPackageDeclaration", "TooGenericExceptionCaught", "TooManyFunctions")
// all/ 目录沿用 io.github.aixtin.nyral 包名, 与同目录既有文件一致;
// 网络/JSON 异常统一按"接入失败 + 原因"回给模型, 不区分具体异常类型(与 McpClientManager 同风格);
// list/test/add/del 四个动作及其辅助函数集中在本文件, 属有意聚合(同 ToolWhitelist 等)

package io.github.aixtin.nyral

import android.content.Context
import io.github.aixtin.nyral.Diag
import org.json.JSONObject

/**
 * mcp_config 工具(2026-12-12): 让模型自己接入/查看/移除 MCP 服务。
 *
 * 安全设计:
 *  - add/del 属"给自己装能力", 必须用户当面确认; 确认框展示真实地址 + 该端点声明的工具清单,
 *    让用户在批准前就能看出是不是可信服务(比手填配置时更透明)。
 *  - 确认在工具内部完成(而非 ToolExecutor 的通用门禁), 因为需要先握手拿到工具清单才能预览;
 *    silent 定时任务直接拒绝, 不挂起等待。
 *  - add/del 未登记进 SecurityConfig.ALLOW_CATALOG, 即定时任务无法预授权接入 MCP。
 *  - list/test 只读, 免确认。
 */
object McpTools {

    private const val PREVIEW_MAX = 20
    private const val NAME_MAX = 32
    private const val NAME_FROM_SERVER_MAX = 24
    private const val DEFAULT_NAME = "MCP"

    fun run(context: Context, argRaw: String, silent: Boolean): String {
        val jo = try {
            JSONObject(argRaw.trim())
        } catch (e: org.json.JSONException) {
            return "参数需为 JSON, 例如 {\"action\":\"add\",\"url\":\"http://127.0.0.1:8787\"}(解析失败: ${e.message})"
        }
        return when (val action = jo.optString("action", "").trim().ifEmpty { "list" }) {
            "list" -> list(context)
            "test" -> test(context, jo)
            "add" -> add(context, jo, silent)
            "del", "delete", "remove" -> del(context, jo, silent)
            else -> "未知 action: $action(支持 list/test/add/del)"
        }
    }

    // ===== list =====

    private fun list(context: Context): String {
        val servers = McpConfigStore.load(context).filter { it.url.isNotBlank() }
        if (servers.isEmpty()) {
            return "当前未配置任何 MCP 服务。用户给出地址时可直接调用本工具 action=add 接入; " +
                "内置预设: " + McpConfigStore.presets().joinToString("; ") { "${it.name}=${it.url}" }
        }
        val sb = StringBuilder("已配置 ${servers.size} 个 MCP 服务:\n")
        servers.forEach { s ->
            val n = McpClientManager.toolCount(s.name)
            val state = if (n > 0) "已加载 $n 个工具" else "未加载(服务可能未启动)"
            sb.append("· 「${s.name}」${s.url} — $state\n")
        }
        McpClientManager.lastError()?.let { sb.append("最近错误: $it\n") }
        return sb.toString().trimEnd()
    }

    // ===== test =====

    private fun test(context: Context, jo: JSONObject): String {
        val target = resolveTarget(context, jo)
            ?: return "请提供 url, 或提供已配置服务的 name。例如 {\"action\":\"test\",\"url\":\"http://127.0.0.1:8787\"}"
        val token = jo.optString("token", "").orEmpty().ifBlank { target.second }
        return try {
            describeProbe(target.first, McpClientManager.probe(target.first, token))
        } catch (e: Exception) {
            "连接失败(${target.first}): ${e.message}。" +
                "请确认服务已启动、地址与端口正确(部分服务需带 /mcp 路径)。" + cleartextHint(e.message)
        }
    }

    private fun describeProbe(url: String, probe: McpClientManager.Probe): String {
        if (probe.tools.isEmpty()) {
            return "连接成功($url), 但该服务未声明任何工具, 接入后不会增加可用能力。"
        }
        return "连接成功($url), 共 ${probe.tools.size} 个工具: " +
            preview(probe.tools) +
            (probe.serverName?.let { "\n服务自报名称: $it" } ?: "")
    }

    // ===== add =====

    @Suppress("ReturnCount") // 地址缺失/连不上/无工具/静默任务/确认拒绝均需各自给出可执行提示
    private fun add(context: Context, jo: JSONObject, silent: Boolean): String {
        val url = normalizeUrl(jo.optString("url", ""))
        if (url.isEmpty()) {
            return "请提供 url, 例如 {\"action\":\"add\",\"url\":\"http://127.0.0.1:8787\"}"
        }
        val token = jo.optString("token", "").orEmpty().ifBlank { null }
        // 先只读探测: 连不上就不弹确认(避免用户为无效地址做决定), 也顺带拿到工具清单做预览
        val probe = try {
            McpClientManager.probe(url, token)
        } catch (e: Exception) {
            return "接入失败: 无法连接 $url(${e.message})。请确认 MCP 服务已启动、地址/端口正确" +
                "(部分服务需带 /mcp 路径), 或先用 action=test 单独验证。" + cleartextHint(e.message)
        }
        if (probe.tools.isEmpty()) {
            return "接入失败: $url 可连通, 但未声明任何工具(MCP tools/list 为空), 接入后不会增加可用能力。"
        }
        val name = deriveName(jo, url, probe.serverName)
        if (silent) {
            return "【安全确认】静默定时任务不能自行接入 MCP 服务, 已拒绝。请提示用户在对话中发起接入。"
        }
        val existed = McpConfigStore.load(context).any { it.name == name }
        val display = buildDisplay(name, url, token != null, probe.tools, existed)
        // 审计用参数不含 Token: requestConfirm 的 arg 会写入审计文件
        val auditArg = JSONObject()
            .put("action", "add").put("name", name).put("url", url)
            .put("token", if (token != null) "***" else "").toString()
        when (SecurityUi.requestConfirm(context, "mcp_config:add", auditArg, SecurityConfig.RiskLevel.HIGH, display)) {
            true -> Unit
            false -> return "【安全确认】用户拒绝了接入 MCP 服务「$name」, 未写入配置。"
            null -> return "【安全确认】确认通道不可用(应用不在前台且通知被禁用), 请在打开 App 后重试。"
        }
        return applyAdd(context, name, url, token, probe.tools.size)
    }

    private fun buildDisplay(
        name: String,
        url: String,
        hasToken: Boolean,
        tools: List<String>,
        existed: Boolean
    ): String {
        val sb = StringBuilder()
        sb.append("服务名: ").append(name).append('\n')
        sb.append("地址: ").append(url).append('\n')
        sb.append("Token: ").append(if (hasToken) "已填写" else "无").append('\n')
        sb.append("该服务声明的工具 ").append(tools.size).append(" 个:").append('\n')
        sb.append(preview(tools)).append('\n').append('\n')
        if (existed) sb.append("（同名服务已存在, 本次将覆盖）").append('\n')
        sb.append("批准后写入 MCP 配置库并立即可用。远端服务可声明任意工具(读写文件/执行命令等), ")
        sb.append("批准即把这些能力授予本机 AI, 请确认地址可信。")
        return sb.toString()
    }

    private fun applyAdd(context: Context, name: String, url: String, token: String?, declared: Int): String {
        val all = McpConfigStore.load(context).filter { it.name != name }.toMutableList()
        all.add(McpConfigStore.McpServer(name = name, url = url, token = token))
        McpConfigStore.save(context, all)
        McpClientManager.clearCache()
        McpClientManager.reload(context)
        Diag.i("Mcp", "tool add name=$name url=$url declared=$declared")
        val active = McpClientManager.toolNames(name)
        if (active.isEmpty()) {
            return "已写入配置「$name」-> $url, 但本次加载未成功" +
                (McpClientManager.lastError()?.let { ": $it" } ?: "") + "。稍后会自动重试。"
        }
        return "已接入 MCP 服务「$name」($url), 共 ${active.size} 个工具可调用:\n" +
            preview(active) +
            "\n工具名带「$name」前缀, 现在可直接调用。"
    }

    // ===== del =====

    @Suppress("ReturnCount") // 参数/目标/确认任一不通过即返回, 逐条给出可执行提示
    private fun del(context: Context, jo: JSONObject, silent: Boolean): String {
        val name = jo.optString("name", "").trim()
        val servers = McpConfigStore.load(context)
        if (name.isEmpty()) {
            val names = servers.joinToString(", ") { "「${it.name}」" }
            return if (names.isEmpty()) "当前未配置任何 MCP 服务。" else "请指定要移除的服务名 name, 可选: $names"
        }
        val target = servers.firstOrNull { it.name == name }
            ?: return "未找到名为「$name」的 MCP 服务。已配置: " + servers.joinToString(", ") { "「${it.name}」" }
        if (silent) {
            return "【安全确认】静默定时任务不能移除 MCP 服务, 已拒绝。请提示用户在对话中发起。"
        }
        val display = "移除服务「$name」(${target.url}), 其 ${McpClientManager.toolCount(name)} 个工具将立即不可用。" +
            "配置本身会从本地删除, 之后可重新接入。"
        when (SecurityUi.requestConfirm(context, "mcp_config:del", name, SecurityConfig.RiskLevel.HIGH, display)) {
            true -> Unit
            false -> return "【安全确认】用户拒绝了移除 MCP 服务「$name」。"
            null -> return "【安全确认】确认通道不可用(应用不在前台且通知被禁用), 请打开 App 后重试。"
        }
        McpConfigStore.save(context, servers.filter { it.name != name })
        McpClientManager.clearCache()
        McpClientManager.reload(context)
        Diag.i("Mcp", "tool del name=$name")
        return "已移除 MCP 服务「$name」。"
    }

    // ===== 辅助 =====

    private fun preview(tools: List<String>): String =
        tools.take(PREVIEW_MAX).joinToString(", ") + if (tools.size > PREVIEW_MAX) " …" else ""

    /**
     * 明文 HTTP 被系统策略拦截时的补充说明: 本机 network_security_config 只放行 localhost/127.0.0.1,
     * 用户粘局域网 http 地址会得到 "Cleartext ... not permitted", 不说清楚会被误判成地址填错。
     */
    private fun cleartextHint(msg: String?): String =
        if (msg != null && msg.contains("Cleartext", ignoreCase = true))
            "注意: 该地址是明文 HTTP, 本机仅放行 localhost/127.0.0.1 的明文流量; " +
                "局域网地址需改用 https, 或让服务监听在本机回环地址。"
        else ""

    /** 地址归一: 补全协议, 兼容用户粘贴 "127.0.0.1:8787" 这种裸 host:port */
    private fun normalizeUrl(raw: String): String {
        val u = raw.trim()
        return when {
            u.isEmpty() -> ""
            u.startsWith("http://") || u.startsWith("https://") -> u
            else -> "http://$u"
        }
    }

    /** test 的目标: 显式 url 优先, 否则按已配置服务名反查 url */
    private fun resolveTarget(context: Context, jo: JSONObject): Pair<String, String?>? {
        val url = normalizeUrl(jo.optString("url", ""))
        val name = jo.optString("name", "").trim()
        val hit = if (name.isEmpty()) null else McpConfigStore.load(context).firstOrNull { it.name == name }
        val token = jo.optString("token", "").orEmpty().ifBlank { null }
        return when {
            url.isNotEmpty() -> url to (token ?: hit?.token)
            hit != null -> hit.url to hit.token
            else -> null
        }
    }

    /** 服务名: 模型指定优先, 其次预设地址匹配, 其次服务自报名, 最后用 host:port */
    private fun deriveName(jo: JSONObject, url: String, serverName: String?): String {
        val hostPort = url.substringAfter("://").substringBefore("/").substringBefore("?")
        return jo.optString("name", "").trim().takeIf { it.isNotEmpty() }
            ?: McpConfigStore.presets()
                .firstOrNull { it.url.trimEnd('/').equals(url.trimEnd('/'), ignoreCase = true) }?.name
            ?: serverName?.trim()?.takeIf { it.isNotEmpty() }?.take(NAME_FROM_SERVER_MAX)
            ?: hostPort.ifBlank { DEFAULT_NAME }.take(NAME_MAX)
    }
}
