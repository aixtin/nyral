package io.github.aixtin.nyral.tools

import android.content.Context
import org.json.JSONObject
import io.github.aixtin.nyral.browser.browserHelp
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.files.stripMediaMarkers
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.LocalEngine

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
    // 终端当前目录(2026-12-27): cd 不再报"没有这个工具"——她按 shell 习惯敲 cd 是老问题。
    // cd 只在工作目录内移动(围栏同 WorkDir), 之后 sh_run 自动在该目录执行; pwd 显示。
    @Volatile var cwd: String = ""

    private fun tools(): List<TermTool> = LocalEngine.toolRegistry.map {
        TermTool(it.name, it.summary, it.summary + "\n参数: " + it.params, it.desc)
    }

    /** 执行一条终端命令, 返回终端输出文本; 同步记屏幕历史(2026-12-24) */
    fun run(context: Context, line: String, who: TermLock.Holder, silent: Boolean = false, allowTools: Set<String> = emptySet()): String {
        screenAdd("$ $line")
        val out = runInner(context, line, who, silent, allowTools)
        // 结果摘要: 只记头几行, 长输出不刷屏; 媒体标记 payload 是整段 base64,
        // 流水里折叠成一句话, 不然终端屏被一整行乱码糊满(2026-12-25)
        val stripped = stripMediaMarkers(out)
        val lines = stripped.split("\n")
        val summary = if (lines.size > 6) lines.take(6).joinToString("\n") + "\n...(共 ${lines.size} 行)" else stripped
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
            // 切分走 splitTermChain(2026-12-26): payload 正文与 heredoc 里的 ; && 不切
            val segments = splitTermChain(line)
            if (segments.size > 1) {
                val outs = mutableListOf<String>()
                var lastOk = true
                for ((seg, needOk) in segments) {
                    if (needOk && !lastOk) { outs.add("(跳过: 前一条失败) $seg"); continue }
                    val c = parseTermCmd(seg) ?: continue
                    try {
                        val r = dispatch(context, seg, silent, allowTools); outs.add(r)
                        // 工具失败多以字符串返回不抛异常, 认标记判成败, && 才能真短路
                        lastOk = !isFail(r)
                    }
                    catch (e: Exception) { outs.add(termError("${c.tool} 执行失败: ${e.message}", "见底层日志", "敲 log 看日志")); lastOk = false }
                }
                val dur = System.currentTimeMillis() - t0
                log.op("$line -> chain ${dur}ms")
                return outs.joinToString("\n---\n") + "\nexit=${if (lastOk) 0 else 1}  ${dur}ms"
            }
            val out = dispatch(context, segments.firstOrNull()?.first ?: line, silent, allowTools)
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

    private fun dispatch(context: Context, segment: String, silent: Boolean, allowTools: Set<String>): String {
        val cmd = parseTermCmd(segment)
            ?: return termError("空命令", "没有输入", "敲 help 列可用工具")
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
            "cd" -> {
                val target = resolveCd(cwd, cmd.args.joinToString(" ").trim())
                    ?: return termError("cd 目标不合法: ${cmd.args.joinToString(" ")}",
                        "终端 cd 只在工作目录内移动", "敲 cd works 进子目录, cd .. 回上一级, cd 回根目录")
                cwd = target
                return "已切换到 " + if (cwd.isEmpty()) "工作目录根 (${WorkDir.RELATIVE}/)" else "${WorkDir.RELATIVE}/$cwd/"
            }
            "pwd" -> return WorkDir.displaySubPath(cwd)
        }
        val spec = LocalEngine.toolRegistry.firstOrNull { it.name == cmd.tool }
            ?: return termError("没有这个工具: ${cmd.tool}", "工具名写错了", "敲 help 列可用工具")
        // JSON 参数形(2026-12-29): 说明书参数写的是 JSON: {"name":...}, 她照抄敲
        // pdf_page '{"name":"att://...pdf","page":600}' 时, 旧分发不认 JSON, 把整段
        // JSON 当裸文件名塞进 name, 工具拿它查附件库必报"未落盘"——文件其实在库里,
        // 长名 PDF 连环误报就是这么来的。整段参数是 JSON 对象且含本工具已知键时原样直传。
        val jsonArg = parseJsonArg(segment, spec.name, knownKeysOf(spec))
        if (jsonArg != null) {
            if (jsonArg.has("path") && !jsonArg.has("name")) jsonArg.put("name", jsonArg.getString("path"))
            applyCwd(spec.name, jsonArg)
            return ToolExecutor.execute(context, spec.name, jsonArg.toString(), mutableSetOf(), silent, allowTools)
        }
        // payload 原样通道(2026-12-26): script/code/content 后整段正文不分词不剥引号,
        // heredoc 与带转义的源码才能完整落盘; 正文里的 --help 也不再误触发说明书
        val rawPayload = parseRawPayload(spec.name, segment, knownKeysOf(spec))
        if (rawPayload != null) {
            val json = JSONObject()
            for ((k, v) in rawPayload.params) putParam(json, k, v)
            json.put(rawPayload.payloadKey, rawPayload.payload)
            if (json.has("path") && !json.has("name")) json.put("name", json.getString("path"))
            applyCwd(spec.name, json)
            return ToolExecutor.execute(context, spec.name, json.toString(), mutableSetOf(), silent, allowTools)
        }
        // --help 出现在任何位置都出说明书, 不当文件名(2026-12-24)
        if ("--help" in cmd.args) {
            // browser 说明书分层(2026-12-27): 简版一屏, 细节 browser --help <动作>,
            // 不再把工具描述整堵墙当全版吐出来
            if (cmd.tool == "browser") {
                val i = cmd.args.indexOf("--help")
                return browserHelp(cmd.args.getOrNull(i + 1))
            }
            return termHelp(tools, cmd.tool, cmd.args.lastOrNull() == "full")
        }
        // 参数翻译: 第一个参数是 action, 其余 key=value 或裸文本
        val json = JSONObject()
        val rest = cmd.args.toMutableList()
        // 只有带 action 的工具才吃第一个词; 单参数工具第一个词就是值
        val actionTools = setOf("web", "browser", "app", "workdir", "file", "mcp_config", "site_auth", "security_set")
        if (spec.name in actionTools && rest.isNotEmpty() && !rest[0].contains('=')) {
            json.put("action", rest.removeAt(0))
        }
        val bare = mutableListOf<String>()
        val knownKeys = knownKeysOf(spec)
        for (a in rest) {
            val i = a.indexOf('=')
            if (i > 0 && a.substring(0, i) in knownKeys) {
                val k = a.substring(0, i)
                // 非 payload 的 key=value 仍展开反斜杠 n/t(旧习惯: 一行里写多行文本);
                // payload 正文不走这里, 里面的反斜杠 n 是字面量, 展开会把源码写坏
                val v = a.substring(i + 1).replace(92.toChar()+"n", 10.toChar().toString()).replace(92.toChar()+"t", 9.toChar().toString())
                putParam(json, k, v)
            } else bare.add(a)
        }
        if (bare.isNotEmpty()) {
            // 单参数工具允许位置传参: calc 1+1 / sh_run echo hi
            val key = when (spec.name) {
                "calc" -> "expr"; "sh_run", "ssh_run" -> "script"; "js_run" -> "code"
                "memory_search" -> "query"; "web" -> "q"; "workdir", "file" -> "name"; "gen_image" -> "prompt"
                // 附件类单参数工具位置传参就是文件名/路径: image_view 下载/x.jpg 直接能敲(2026-12-25)
                "image_view", "pdf_page", "audio_read", "attach_read", "file_export" -> "name"
                // browser 裸参数就是地址: browser offscreen works/index.html 不能把地址塞进 text,
                // 否则 offscreen 报缺 url, 她转头改 open 把可见浏览器拉到使用者脸上(2026-12-27)
                "browser" -> "url"; else -> "text"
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
        applyCwd(spec.name, json)
        val argRaw = if (json.length() == 0 && bare.isEmpty()) "" else json.toString()
        return ToolExecutor.execute(context, spec.name, argRaw, mutableSetOf(), silent, allowTools)
    }

    /** sh_run 继承终端 cd 目录(没 cd 过就是工作目录根): 拼接规矩见 shScriptWithCwd */
    private fun applyCwd(tool: String, json: JSONObject) {
        if (tool != "sh_run") return
        val script = json.optString("script", "")
        if (script.isBlank()) return
        json.put("script", shScriptWithCwd(cwd, script, WorkDir.displayPath.trimEnd('/')))
    }

    /**
     * 整段参数是 JSON 对象时解析直传: 认带外包引号与不带两种, 引号内空格/逗号原样保留
     * (从 segment 原文切, 不经分词)。至少含一个本工具已知键才认, 免得把 sh_run 的
     * JSON 字面脚本误吞; 解析失败/键全不认识返回 null 走原分词路径。
     */
    private fun parseJsonArg(segment: String, tool: String, knownKeys: Set<String>): JSONObject? {
        var cand = segment.trim().removePrefix(tool).trim()
        if (cand.length >= 2 && (cand.first() == '\'' || cand.first() == '"') && cand.last() == cand.first()) {
            val inner = cand.substring(1, cand.length - 1).trim()
            if (inner.startsWith("{")) cand = inner
        }
        if (!cand.startsWith("{") || !cand.endsWith("}")) return null
        val jo = try { JSONObject(cand) } catch (e: Exception) { return null }
        val keys = jo.keys().asSequence().toList()
        if (keys.isEmpty() || keys.none { it in knownKeys }) return null
        return jo
    }

    /** 已知参数名: 工具 schema 自动提取 + 兜底表(2026-12-25 根治, 不再手维护漏字段) */
    private fun knownKeysOf(spec: LocalEngine.ToolSpec): Set<String> {
        val keys = mutableSetOf("script","command","cmd","expr","code","query","q","action","name","content","subdir","url","path","env","timeout_ms","wait_ms","shot","show","show_reason","setup","background","lease_minutes","kw","ext","case","lines","chars","offset","limit","max_results","max_chars","index","text","pkg","local","full","delta","question","options","allow_custom","continue_slow","termux_opened","background_list","background_stop","long_compute","prompt","size","n","style","model","provider","voice","lang","speed","pitch","format","quality","count","seed","negative","goal","cron","at","allow_tools","title","desc","description","when","repeat","enabled","silent","notify")
        runCatching {
            val props = spec.schema.optJSONObject("properties")
            if (props != null) { val it = props.keys(); while (it.hasNext()) keys.add(it.next()) }
        }
        Regex("\"([a-z_][a-z0-9_]*)\"\\s*:").findAll(spec.params).forEach { keys.add(it.groupValues[1]) }
        return keys
    }

    /** 放一个参数进 JSON: 数组参数 options/allow_tools 转 JSON 数组, 其余原样字符串 */
    private fun putParam(json: JSONObject, k: String, v: String) {
        if (k == "options" || k == "allow_tools") {
            val arr = org.json.JSONArray()
            if (v.trim().startsWith("[")) {
                runCatching { val ja = org.json.JSONArray(v); for (x in 0 until ja.length()) arr.put(ja.optString(x)) }
            } else v.split("|").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
            json.put(k, arr)
        } else json.put(k, v)
    }
}

/**
 * cd 目标解析(纯函数, 单测钉死): 空/斜杠回根, .. 回上一级(不越根),
 * 相对路径在当前目录下拼, Download/Nyral_work 前缀剥掉; 出工作目录返回 null。
 */
internal fun resolveCd(current: String, arg: String): String? {
    var a = arg.trim().trim('\'', '"')
    if (a.isEmpty() || a == "/" || a == "~") return ""
    // 工作目录根的各种写法(带不带尾斜杠/子路径)都认根, 不能跟当前目录再拼一遍:
    // cd works 后再 cd Download/Nyral_work(无尾斜杠)曾拼成 works/Download/Nyral_work,
    // 之后 sh_run 自动 cd 过去必失败、脚本一行跑不成(2026-12-27 真机报告)
    for (pre in listOf("/storage/emulated/0/", "/sdcard/", "~/", "./")) {
        if (a.startsWith(pre)) { a = a.removePrefix(pre); break }
    }
    workRootRel(a)?.let { return it }
    if (a.startsWith("/")) return null
    val segs = (if (current.isEmpty()) mutableListOf() else current.split('/').toMutableList())
    for (seg in a.trim('/').split('/')) {
        when {
            seg.isEmpty() || seg == "." -> {}
            seg == ".." -> if (segs.isNotEmpty()) segs.removeAt(segs.lastIndex)
            else -> segs.add(seg)
        }
    }
    return WorkDir.normalizeSubDir(segs.joinToString("/"))
}

/**
 * 工作目录根写法识别: Download/Nyral_work、Nyral_work/works、./Download/Nyral_work 等
 * 返回根下相对子目录(""=根); 不是根写法返回 null。带不带尾斜杠都认——
 * 只认带斜杠前缀正是 works/Download/Nyral_work 重复拼接的根因(2026-12-27)。
 */
private fun workRootRel(target: String): String? {
    var a = target.trim().trimEnd('/')
    if (a.startsWith("./")) a = a.removePrefix("./")
    if (a.startsWith("~/")) a = a.removePrefix("~/")
    for (base in listOf("Download/Nyral_work", "Download/Nyral_work_dbg", "Nyral_work", "Nyral_work_dbg")) {
        if (a == base) return ""
        if (a.startsWith("$base/")) return WorkDir.normalizeSubDir(a.removePrefix("$base/"))
    }
    return null
}

/**
 * sh_run 脚本拼终端当前目录(纯函数, 单测钉死):
 * shell 进程起始目录不在工作目录, 不拼的话相对路径全靠她自己 cd 补;
 * 脚本开头自己 cd 到工作目录根的相对写法(Download/Nyral_work…)改写成绝对路径,
 * 不能在已 cd 进 works 后再相对拼一遍变成 works/Download/Nyral_work;
 * 开头 cd 绝对路径听她的原样; 其余情况(含开头 cd 相对子目录)先 cd 到终端当前目录再跑。
 */
internal fun shScriptWithCwd(cwd: String, script: String, rootAbs: String = "/storage/emulated/0/Download/Nyral_work"): String {
    if (script.isBlank()) return script
    val root = rootAbs.trimEnd('/')
    val sub = WorkDir.normalizeSubDir(cwd) ?: ""
    val here = if (sub.isEmpty()) root else "$root/$sub"
    val m = Regex("""^(\s*cd\s+)(['"]?)([^\s'";&|]+)\2""").find(script)
    if (m != null) {
        val target = m.groupValues[3]
        if (target.startsWith("/")) return script
        val rel = workRootRel(target)
        if (rel != null) {
            val dest = if (rel.isEmpty()) root else "$root/$rel"
            return script.replaceRange(m.range, m.groupValues[1] + "'" + dest + "'")
        }
    }
    return "cd '$here' && " + script
}
