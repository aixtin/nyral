package io.github.aixtin.nyral


import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
@Suppress("ReturnCount") // 三层早退（无降级/未到点/组合不符）比嵌套 if 更直白
internal fun LocalEngine.toolsDegradedNow(): Boolean {
    val combo = ApiConfig.providerId() + "|" + ApiConfig.model()
    if (toolsUnsupportedCombo != combo) return false
    if (System.currentTimeMillis() - toolsUnsupportedAt >= toolsBackoffMs) {
        // 冷却到期: 放行一次重探; 若仍不支持, markToolsUnsupported() 会重新置位并加倍退避
        toolsUnsupportedCombo = null
        android.util.Log.i("Nyral", "tools 降级冷却到期, 重探组合: " + combo)
        return false
    }
    return true
}

/** 记录当前组合不支持 tools, 并推进退避档位 */
internal fun LocalEngine.markToolsUnsupported() {
    toolsBackoffMs = if (toolsBackoffMs == 0L) TOOLS_BACKOFF_MIN_MS
                    else (toolsBackoffMs * 3).coerceAtMost(TOOLS_BACKOFF_MAX_MS)
    toolsUnsupportedCombo = ApiConfig.providerId() + "|" + ApiConfig.model()
    toolsUnsupportedAt = System.currentTimeMillis()
    android.util.Log.w("Nyral", "tools 降级置位, 退避 " + (toolsBackoffMs / MS_PER_SEC) + "s: " + toolsUnsupportedCombo)
}

/** 本轮尚未产出任何工具调用（断流/泄漏判定里反复出现的组合条件） */
internal fun LocalEngine.noCalls(toolCalls: Collection<*>, nativeAcc: ToolCallAccumulator): Boolean =
    toolCalls.isEmpty() && nativeAcc.isEmpty()

/** 带 tools 的请求成功: 清零降级状态与退避档位 */
internal fun LocalEngine.clearToolsUnsupported() {
    if (toolsUnsupportedCombo != null || toolsBackoffMs != 0L) {
        android.util.Log.i("Nyral", "tools 能力恢复正常, 清零降级状态")
    }
    toolsUnsupportedCombo = null
    toolsBackoffMs = 0L
}



/** toolIndex 瘦索引按热度排序(与 function calling 的 tools 排序保持一致) */
internal fun LocalEngine.hotToolIndex(context: Context): List<Pair<String, String>> {
    val hot = ToolHotStore.load(context)
    if (hot.isEmpty()) return toolIndex.entries.map { it.key to it.value }
    return toolIndex.entries.sortedWith(
        compareByDescending<Map.Entry<String, String>> { hot[it.key]?.count ?: 0 }
            .thenByDescending { hot[it.key]?.lastTs ?: 0L }
    ).map { it.key to it.value }
}

/**
 * 构建 OpenAI 兼容 tools 数组(2026-09-16 动态装载):
 * 内置 = 白名单 + tool_detail 常驻完整 schema, 其余按热度(冷启动按注册序)补位到 BUILTIN_TOP_N;
 * hotLoaded(经 tool_detail 激活)的冷门工具额外注入, 用完当轮即失效;
 * MCP = 按热度取 MCP_TOP_N + hotLoaded 激活项。
 */
internal fun LocalEngine.buildToolsArray(context: Context, hotLoaded: Set<String>): JSONArray {
    val arr = JSONArray()
    val hot = ToolHotStore.load(context)
    // 能力域过滤(2026-10-30 P3): 体检会话只读 → 只下发只读工具; 特权工具任何域都不下发
    val visibleRegistry = toolRegistry.filter { CapabilityScope.allows(it.name, it.zone) }
    val ordered = if (hot.isEmpty()) visibleRegistry else visibleRegistry.sortedWith(
        compareByDescending<LocalEngine.ToolSpec> { hot[it.name]?.count ?: 0 }
            .thenByDescending { hot[it.name]?.lastTs ?: 0L }
    )
    val reserved = visibleRegistry.filter { it.name in TOOL_WHITELIST || it.name == TOOL_DETAIL }
    val activated = ordered.filter { it.name in hotLoaded }
    val rest = ordered.filter { it.name !in TOOL_WHITELIST && it.name != TOOL_DETAIL && it.name !in hotLoaded }
    val top = reserved + activated + rest.take((BUILTIN_TOP_N - reserved.size).coerceAtLeast(0))
    for (spec in top) {
        arr.put(JSONObject()
            .put("type", "function")
            .put("function", JSONObject()
                .put("name", spec.name)
                .put("description", if (spec.name == "gen_image") buildGenImageDesc(context) else spec.desc)
                .put("parameters", builtinSchema(spec.name))))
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
    "用户不指定厂商时走 [默认]; 每次调用需用户确认, 受月度限额保护。"

/** 内置工具参数 JSON Schema(与 executeTool 的字段解析严格对应) */
internal fun LocalEngine.builtinSchema(name: String): JSONObject {
    fun obj(required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>): JSONObject {
        val properties = JSONObject()
        for ((k, v) in props) properties.put(k, v)
        return JSONObject().put("type", "object").put("properties", properties)
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }
    }
    fun str(desc: String, required: Boolean = true, enums: List<String>? = null): JSONObject {
        val s = JSONObject().put("type", "string").put("description", desc)
        if (enums != null) s.put("enum", JSONArray(enums))
        return s
    }
    fun int(desc: String, def: Int? = null): JSONObject {
        val s = JSONObject().put("type", "integer").put("description", desc)
        if (def != null) s.put("default", def)
        return s
    }
    fun bool(desc: String): JSONObject = JSONObject().put("type", "boolean").put("description", desc)
    fun arr(desc: String, itemDesc: String, min: Int = 2, max: Int = 5): JSONObject =
        JSONObject()
            .put("type", "array")
            .put("description", desc)
            .put("items", JSONObject().put("type", "string").put("description", itemDesc))
            .put("minItems", min)
            .put("maxItems", max)

    return when (name) {
        "ask_user" -> obj(listOf("question", "options"),
            "question" to str("要向用户确认的问题(把用户的模糊需求/你理解的候选方案写清楚, 让用户一看就懂)"),
            "options" to arr("候选选项(2~5 个), 用户从中点选其一", "候选选项文本"),
            "allow_custom" to bool("是否允许用户输入自定义答案(默认 true)"))
        "browser" -> obj(listOf("action"),
            "action" to str("操作", enums = listOf(
                "open", "scan", "text", "scroll", "click", "type",
                "upload", "clear_cache", "save_cookies", "close", "takeover")),
            "url" to str("open 时: 要打开的URL(以http开头)或搜索关键词", required = false),
            "delta" to int("scroll 时: 滚动像素(正数向下, 负数向上)"),
            "index" to int("click/type/upload 时: 元素索引(0 起, 来自 scan)"),
            "text" to str("type 时: 要输入的文本", required = false),
            "local" to str("upload 时: 工作目录文件名(Download/Nyral_work 下)", required = false),
            "full" to bool("clear_cache 时: true=连登录Cookie一起清除(退出所有网站登录); false=仅清页面缓存(默认)"),
            "site" to str("save_cookies 时: 目标域名, 不传则自动取浏览器当前页域名", required = false),
            "on" to bool("takeover 时: true=交还用户直接操作(默认, 如点验证码), false=交还 AI 继续"))
        "app" -> obj(listOf("action"),
            "action" to str("操作", enums = listOf("scan", "click", "text", "back", "home", "launch", "installed", "tap", "screenshot")),
            "index" to int("click/text 时: 元素索引(0 起, 来自 scan)"),
            "text" to str("text 时: 要输入的文本", required = false),
            "pkg" to str("launch 时: 要启动的应用包名, 如 com.tencent.mm", required = false),
            "x" to int("tap 时: 屏幕横坐标(px, 0 起)"),
            "y" to int("tap 时: 屏幕纵坐标(px, 0 起)"))
        "js_run" -> obj(listOf("code"),
            "code" to str("要执行的 JS 脚本(应用内就地, 纯计算/逻辑/数据操作)"),
            "timeoutMs" to int("超时毫秒, 默认 8000, 防死循环", 8000))
        "sh_run" -> obj(listOf("script"),
            "script" to str("要执行的 Shell 脚本内容(多行用 \\n)。参数名必须是 script 而不是 command(sh_run 与 ssh_run 参数名不同)"),
            "timeout_ms" to int("超时毫秒(默认15000)", 15000))

        "web" -> obj(listOf("action"),
            "action" to str("操作: search 后台静默搜索 / fetch 抓取网页正文 / download 下载到工作目录", enums = listOf("search", "fetch", "download")),
            "q" to str("search 时: 搜索关键词", required = false),
            "url" to str("fetch/download 时: 目标地址, 以 http:// 或 https:// 开头", required = false),
            "max_results" to int("search 时: 返回结果条数(1-10)", 5),
            "max_chars" to int("fetch 时: 提取正文最大字符数(默认3000)", 3000),
            "name" to str("download 时: 可选保存文件名(不含路径分隔符)", required = false))
        "site_auth" -> obj(listOf("action"),
            "action" to str("操作: list 列出 / set 保存 / del 删除", enums = listOf("list", "set", "del")),
            "site" to str("站点域名, 如 annas-archive.org", required = false),
            "cookie" to str("完整 Cookie 字符串", required = false))
        "get_time" -> obj()
        "calc" -> obj(listOf("expr"), "expr" to str("数学表达式, 如 17*23"))
        "memory_search" -> obj(listOf("query"), "query" to str("要检索的记忆查询内容"))
        "read_file_audit" -> obj(emptyList(),
            "limit" to int("返回最近N条(默认50)", 50))
        "ssh_run" -> obj(listOf("action"),
            "action" to str("操作: exec 远程执行命令 / add_config 新增或更新连接配置", enums = listOf("exec", "add_config")),
            "conn" to str("exec 时: 连接名", required = false),
            "command" to str("exec 时: 命令; 也可整体写成 连接名:命令 单字段形式", required = false),
            "grep" to str("exec 时: 可选, 在输出中按正则过滤并返回命中行号+上下文(不区分大小写)。输出很长时要先 grep 定位, 不要整段读", required = false),
            "grep_ctx" to int("exec 时: grep 的上下文行数(默认3, 0-10)", 3),
            "lines" to str("exec 时: 可选, 按行区间取片, 格式 \"812-860\" 或 \"812\"; 与 grep 同用时以 grep 为准", required = false),
            "name" to str("add_config 时: 连接名, 同名覆盖", required = false),
            "host" to str("add_config 时: 主机地址", required = false),
            "port" to int("add_config 时: 端口(默认22)", 22),
            "user" to str("add_config 时: 用户名", required = false),
            "password" to str("add_config 时: 密码(与 privateKey 至少给一个)", required = false),
            "privateKey" to str("add_config 时: 私钥内容", required = false),
            "passphrase" to str("add_config 时: 私钥口令", required = false),
            "proxyHost" to str("add_config 时: 跳板主机(选填)", required = false),
            "proxyPort" to int("add_config 时: 跳板端口(默认22)", 22),
            "proxyUser" to str("add_config 时: 跳板用户名", required = false))
        "linux_exec" -> obj(listOf("command"),
            "command" to str(
                "要在本机 Linux 沙盒里执行的 shell 命令(支持管道/重定向)。用于一次性小活: " +
                    "装包(apk add/npm i/pip install)、写脚本、抓数据、转格式。" +
                    "注意: 常驻服务、需公网 IP、需与真实生产环境一致的长任务不要用, 走 ssh_run"
            ),
            "timeout" to int("超时秒数(默认60, 上限600)", LinuxExec.DEFAULT_TIMEOUT))
        "linux_env" -> obj(listOf("action"),
            "action" to str("操作: status 查看版本与占用 / reset 重建环境(环境被弄坏时用, 1-2秒)", enums = listOf("status", "reset")))
        "file" -> obj(listOf("action"),
            "action" to str("操作", enums = listOf("list", "read", "info", "write", "upload", "download", "ls")),
            "conn" to str("SSH 连接名"),
            "path" to str("list/info/read/ls 时: 远程路径(目录或文件), 目录默认 ~", required = false),
            "lines" to int("read 时: 最多读取行数(默认200, 上限500)", 200),
            "offset" to int("read 时: 起始行偏移(默认0, 即从第1行起)", 0),
            "grep" to str("read 时: 可选, 在文件内按关键字过滤(远端执行, 返回行号+上下文), 大文件先 grep 定位再按 offset 取片", required = false),
            "grep_ctx" to int("read 时: grep 上下文行数(默认3, 0-10)", 3),
            "content" to str("write 时: 要写入的文件内容", required = false),
            "append" to bool("write 时: true 追加, false 覆盖(默认false)"),
            "local" to str("upload/download 时: 手机工作目录文件名(本地端)", required = false),
            "remote" to str("upload/download 时: 远端绝对路径", required = false))
        "attach_read" -> obj(listOf("name"),
            "name" to str("附件文件名(可带 att:// 前缀)"),
            "offset" to int("起始字符偏移, 默认0", 0),
            "limit" to int("本次最多返回字符数, 默认4000, 最大50000", 4000))
        "image_view" -> obj(listOf("name"),
            "name" to str("附件文件名(可带 att:// 前缀)"))
        "audio_read" -> obj(listOf("name"),
            "name" to str("附件文件名(可带 att:// 前缀)"))
        "write_clipboard" -> obj(listOf("text"),
            "text" to str("要复制到手机系统剪贴板的完整文本(用户可粘贴到其他 App)"))
        "artifact" -> obj(listOf("name", "kind"),
            "name" to str("产物文件名(带扩展名, 如 demo.html / icon.png / clip.mp4)"),
            "kind" to str("产物类型: text 纯文本 / binary 二进制(Base64) / file 本地文件直挂", enums = listOf("text", "binary", "file")),
            "content" to str("kind=text 时: 完整产物内容(整文件一次给全, 不要截断)", required = false),
            "data" to str("kind=binary 时: 完整文件内容的 Base64(标准字母表, 不要换行前缀), 上限跟随设置里的上传上限(默认 20MB)", required = false),
            "path" to str("kind=file 时: 设备本地文件的绝对路径(如 /sdcard/Download/Nyral_work/下载/clip.mp4), 视频/大图/PDF 优先用这种方式", required = false))
        "gen_image" -> obj(listOf("prompt"),
            "prompt" to str("画面描述(必填, 尽量详细: 主体/风格/构图/光线)"),
            "size" to str("图片尺寸(默认 1024*1024, 长*宽)", required = false),
            "n" to int("本次生成张数 1~4(默认 1, 计入月度限额)", 1),
            "provider" to str("可选: 指定厂商显示名(如 通义万相/腾讯混元), 不填走默认", required = false))
        "tool_detail" -> obj(listOf("name"),
            "name" to str("要查询并临时激活的工具名(来自 system 工具索引)"))
        "workdir" -> obj(listOf("action"),
            "action" to str("操作", enums = listOf("list", "read", "write", "grep", "head", "stats")),
            "name" to str("read/write/head 时: 工作目录下的文件名", required = false),
            "content" to str("write 时: 文件内容", required = false),
            "kw" to str("grep 时: 要搜索的关键词", required = false),
            "ext" to str("grep 时: 可选扩展名过滤, 如 .kt", required = false),
            "case" to bool("grep 时: 是否区分大小写(默认false)"),
            "lines" to int("head 时: 读取前 N 行", -1),
            "chars" to int("head 时: 读取前 N 字符", -1))
        else -> obj()
    }
}
