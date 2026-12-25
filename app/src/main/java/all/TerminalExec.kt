package io.github.aixtin.nyral

import android.content.Context
import org.json.JSONObject

/**
 * 终端执行桥(2026-12-24): 一行命令 -> 旧工具调用。
 * 流水线: 解析 -> 内置命令 -> 前置检查 -> 门禁(ToolExecutor 内) -> 执行 -> 框架写退出码。
 * 失败统一三段式; 成功尾行 exit=0 由框架写, 不靠工具自报。
 */
internal object TerminalExec {
    val log = TermLog()
    // 屏幕历史(2026-12-24): AI/人共用, 退出终端再进回放; 只记命令与结果摘要
    val screen = ArrayDeque<String>()
    @Volatile var screenListener: ((String) -> Unit)? = null
    @Synchronized fun screenAdd(entry: String) {
        screen.addLast(entry); while (screen.size > 200) screen.removeFirst()
        screenListener?.invoke(entry)
    }
    @Synchronized fun screenTail(): List<String> = screen.toList()
    /** 新一轮清屏(2026-12-25): 终端只留本轮流水, 上一轮归 history/log, 打开不再重头滚旧账 */
    @Synchronized fun newRound() { screen.clear(); screenListener?.invoke("\u0000CLEAR") }
    private val FAIL_MARKERS = listOf("失败:", "失败：", "计算失败", "错误:", "错误：", "未成功执行", "已拦截", "拒绝执行", "syntax error", "Exception", "没有这个工具", "仅支持", "不支持", "无法", "不能", "执行超时", "已停止", "exit=?")
    private fun isFail(out: String) = exitOf(out) != 0
    private fun exitOf(out: String): Int {
        val head = out.lineSequence().take(5).joinToString(" ")
        Regex("exit=([0-9]+)").find(head)?.let { return it.groupValues[1].toInt() }
        return if (FAIL_MARKERS.any { it in head }) 1 else 0
    }
    val lock = TermLock()

    private fun tools(): List<TermTool> = LocalEngine.toolRegistry.map {
        TermTool(it.name, it.summary, it.summary + "\n参数: " + it.params, it.desc)
    }

    /** 执行一条终端命令, 返回终端输出文本; 同步记屏幕历史(2026-12-24) */
    fun run(context: Context, line: String, who: TermLock.Holder, silent: Boolean = false, allowTools: Set<String> = emptySet()): String {
        screenAdd("$ $line")
        val out = runInner(context, line, who, silent, allowTools)
        // 结果摘要: 只记头几行, 长输出不刷屏
        val lines = out.split("\n")
        val summary = if (lines.size > 6) lines.take(6).joinToString("\n") + "\n...(共 ${lines.size} 行)" else out
        screenAdd(summary)
        return out
    }

    private fun runInner(context: Context, line: String, who: TermLock.Holder, silent: Boolean, allowTools: Set<String>): String {
        val cmd = parseTermCmd(line)
            ?: return termError("空命令", "没有输入", "敲 help 列可用工具")
        if (!lock.acquire(who)) {
            return termError("终端被占用", "另一方正在干活", "等它干完, 或按停止键")
        }
        val t0 = System.currentTimeMillis()
        try {
            // 串联: && 前条成功才跑后条; ; 不管成败都跑(2026-12-24 她自己问的)
            val segments = splitChain(line)
            if (segments.size > 1) {
                val outs = mutableListOf<String>()
                var lastOk = true
                for ((seg, needOk) in segments) {
                    if (needOk && !lastOk) { outs.add("(跳过: 前一条失败) $seg"); continue }
                    val c = parseTermCmd(seg) ?: continue
                    try {
                        val r = dispatch(context, c, silent, allowTools); outs.add(r)
                        // 工具失败多以字符串返回不抛异常, 认标记判成败, && 才能真短路
                        lastOk = !isFail(r)
                    }
                    catch (e: Exception) { outs.add(termError("${c.tool} 执行失败: ${e.message}", "见底层日志", "敲 log 看日志")); lastOk = false }
                }
                val dur = System.currentTimeMillis() - t0
                log.op("$line -> chain ${dur}ms")
                return outs.joinToString("\n---\n") + "\nexit=${if (lastOk) 0 else 1}  ${dur}ms"
            }
            val out = dispatch(context, cmd, silent, allowTools)
            val dur = System.currentTimeMillis() - t0
            val ok = exitOf(out)
            log.op("${cmd.raw} -> exit=$ok  ${dur}ms")
            return out + "\nexit=$ok  ${dur}ms"
        } catch (e: Exception) {
            val dur = System.currentTimeMillis() - t0
            log.op("${cmd.raw} -> exit=1 ${dur}ms")
            log.raw("exec fail ${cmd.tool}: ${e.message}")
            return termError(
                "${cmd.tool} 执行失败: ${e.message ?: e.javaClass.simpleName}",
                "见底层日志",
                "敲 log 看最新日志, 或 ${cmd.tool} --help 查说明书",
            ) + "\nexit=1 ${dur}ms"
        } finally {
            lock.release(who)
        }
    }

    /** 切串联命令, 引号内不切; 返回 (命令, 是否需前条成功) */
    private fun splitChain(line: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        var cur = StringBuilder(); var quote: Char? = null; var needOk = false; var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                quote != null -> { cur.append(ch); if (ch == quote) quote = null }
                ch == '"' || ch == '\'' -> { quote = ch; cur.append(ch) }
                ch == '&' && line.getOrNull(i + 1) == '&' -> { out.add(cur.toString().trim() to needOk); cur = StringBuilder(); needOk = true; i++ }
                ch == ';' -> { out.add(cur.toString().trim() to needOk); cur = StringBuilder(); needOk = false }
                else -> cur.append(ch)
            }
            i++
        }
        out.add(cur.toString().trim() to needOk)
        return out.filter { it.first.isNotEmpty() }
    }

    private fun dispatch(context: Context, cmd: TermCmd, silent: Boolean, allowTools: Set<String>): String {
        val tools = tools()
        when (cmd.tool) {
            "help" -> return termHelpList(tools)
            "log" -> {
                // 底层日志接 LogStore(2026-12-24): 工具内部/网络/进程都在那
                val tail = LogStore.snapshot(null).takeLast(50).map { it.line() }
                val own = log.rawTail()
                return (tail + own).joinToString("\n").ifEmpty { "(底层日志为空)" }
            }
            "history" -> return log.opsTail().joinToString("\n").ifEmpty { "(操作日志为空)" }
        }
        // --help 出现在任何位置都出说明书, 不当文件名(2026-12-24)
        if ("--help" in cmd.args) {
            return termHelp(tools, cmd.tool, cmd.args.lastOrNull() == "full")
        }
        val spec = LocalEngine.toolRegistry.firstOrNull { it.name == cmd.tool }
            ?: return termError("没有这个工具: ${cmd.tool}", "工具名写错了", "敲 help 列可用工具")
        // 参数翻译: 第一个参数是 action, 其余 key=value 或裸文本
        val json = JSONObject()
        val rest = cmd.args.toMutableList()
        // 只有带 action 的工具才吃第一个词; 单参数工具第一个词就是值
        val actionTools = setOf("web", "browser", "app", "workdir", "file", "artifact", "mcp_config", "site_auth", "security_set")
        if (spec.name in actionTools && rest.isNotEmpty() && !rest[0].contains('=')) {
            json.put("action", rest.removeAt(0))
        }
        val bare = mutableListOf<String>()
        // key=value 只认已知参数名, 脚本里的 = 不误判(2026-12-24 她抓的)
        // 已知参数名根治(2026-12-25): 从工具 schema 自动提取 + 兜底表, 不再手维护漏字段
        val knownKeys = mutableSetOf("script","command","cmd","expr","code","query","q","action","name","content","subdir","url","path","env","timeout_ms","setup","background","lease_minutes","kw","ext","case","lines","chars","offset","limit","max_results","max_chars","index","text","pkg","local","full","delta","question","options","allow_custom","continue_slow","termux_opened","background_list","background_stop","long_compute","prompt","size","n","style","model","provider","voice","lang","speed","pitch","format","quality","count","seed","negative","goal","cron","at","allow_tools","title","desc","description","when","repeat","enabled","silent","notify")
        runCatching {
            val props = spec.schema.optJSONObject("properties")
            if (props != null) { val it = props.keys(); while (it.hasNext()) knownKeys.add(it.next()) }
        }
        // 说明书 params 文本里的 "key" 也提取
        Regex("\"([a-z_][a-z0-9_]*)\"\\s*:").findAll(spec.params).forEach { knownKeys.add(it.groupValues[1]) }
        for (a in rest) {
            val i = a.indexOf('=')
            if (i > 0 && a.substring(0, i) in knownKeys) {
                val k = a.substring(0, i)
                val v = a.substring(i + 1).replace(92.toChar()+"n", 10.toChar().toString()).replace(92.toChar()+"t", 9.toChar().toString())
                // 数组参数(2026-12-24 ask_user options): options=a|b 或 options=["a","b"] 都转 JSON 数组
                if (k == "options" || k == "allow_tools") {
                    val arr = org.json.JSONArray()
                    if (v.trim().startsWith("[")) {
                        runCatching { val ja = org.json.JSONArray(v); for (x in 0 until ja.length()) arr.put(ja.optString(x)) }
                    } else v.split("|").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
                    json.put(k, arr)
                } else json.put(k, v)
            } else bare.add(a)
        }
        if (bare.isNotEmpty()) {
            // 单参数工具允许位置传参: calc 1+1 / sh_run echo hi
            val key = when (spec.name) {
                "calc" -> "expr"; "sh_run", "ssh_run" -> "script"; "js_run" -> "code"
                "memory_search" -> "query"; "web" -> "q"; "workdir", "file" -> "name"; "gen_image" -> "prompt"; else -> "text"
            }
            // workdir/file: 第一个裸词是 name, 其余裸词拼 content(2026-12-24)
            if (spec.name in setOf("workdir", "file")) {
                if (!json.has("name")) {
                    json.put("name", bare[0])
                    if (bare.size > 1 && !json.has("content")) json.put("content", bare.drop(1).joinToString(" "))
                } else if (!json.has("content")) {
                    json.put("content", bare.joinToString(" "))
                }
            } else if (!json.has(key)) json.put(key, bare.joinToString(" "))
        }
        if (json.has("path") && !json.has("name")) json.put("name", json.getString("path"))
        val argRaw = if (json.length() == 0 && bare.isEmpty()) "" else json.toString()
        return ToolExecutor.execute(context, spec.name, argRaw, mutableSetOf(), silent, allowTools)
    }
}
