package io.github.aixtin.nyral.tools

import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.rootOk
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.MemoryTools
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.web.download

/**
 * 就地写脚本能力(2026-09-14, 阶段1: js_run 应用内 JS)
 * 决策: 记忆_2026-09-13_2300_就地写脚本两层定位.md
 *  - JS(本类 runJs) 管应用内就地: 纯计算/逻辑/数据操作, 断网可用, 不依赖服务器;
 *  - Shell+root(阶段2 sh_run) 管系统级就地: su 提权执行 SH 脚本.
 *
 * Rhino 用法参考 MemoryTools.calc: Android 上必须解释模式 optimizationLevel=-1,
 * 否则动态字节码生成报"无法加载类文件".
 */
object ScriptEngine {

    /**
     * 构建受限 JS 作用域(H1 安全修复, 2026-10-03):
     * 1) ClassShutter 全拒: 阻止任何 Java 类经 LiveConnect 暴露给脚本;
     * 2) 删除顶层 Java 访问对象: Packages/java/javax/org/com/JavaImporter/JavaAdapter/getClass。
     * 脚本仅剩纯 JS 能力(计算/字符串/数组/JSON), 无法反射调用 Runtime.exec 等逃逸。
     * 内部函数: MemoryTools.calc 复用同一安全底座。
     */
    internal fun secureScope(cx: Context): ScriptableObject {
        cx.setClassShutter(object : ClassShutter {
            override fun visibleToScripts(fullClassName: String?): Boolean = false
        })
        val scope = cx.initStandardObjects()
        for (p in listOf("Packages", "java", "javax", "org", "com", "JavaImporter", "JavaAdapter", "getClass")) {
            runCatching { ScriptableObject.deleteProperty(scope, p) }
        }
        // 2026-11-09 全工具压测: 模型默认写 console.log 输出, Rhino 沙箱无 console 会直接
        // ReferenceError 浪费一次调用。这里注入纯 JS 的 console 桩(不暴露任何 Java 能力),
        // 输出进 __consoleBuf, 脚本无返回值时回吐缓冲内容。
        runCatching {
            cx.evaluateString(scope, """
                var __consoleBuf = [];
                function __nyFmt(x) {
                    try {
                        if (x === null) return "null";
                        if (typeof x === "object") return JSON.stringify(x);
                        return String(x);
                    } catch (e) { return String(x); }
                }
                function __nyPush(a) {
                    var parts = [];
                    for (var i = 0; i < a.length; i++) parts.push(__nyFmt(a[i]));
                    __consoleBuf.push(parts.join(" "));
                }
                var console = {
                    log: function () { __nyPush(arguments); },
                    info: function () { __nyPush(arguments); },
                    warn: function () { __nyPush(arguments); },
                    error: function () { __nyPush(arguments); }
                };
            """.trimIndent(), "console_init", 1, null)
        }
        return scope
    }

    /**
     * 执行 JS 脚本(应用内就地)
     * @param code  JS 脚本
     * @param timeoutMs 超时毫秒, 默认 8000; 防死循环卡死
     * @return 结果字符串(结果 JSON 序列化); 超时/异常返回错误描述
     */
    fun runJs(code: String, timeoutMs: Long = 8000L): String {
        if (code.isBlank()) return "脚本为空: 请提供 code"
        val task = FutureTask(Callable<String> {
            val cx = Context.enter()
            try {
                cx.optimizationLevel = -1
                val scope = secureScope(cx)
                val res = cx.evaluateString(scope, code, "js_run", 1, null)
                // 结果 JSON 序列化: 利用 Rhino 内置 JSON.stringify(版本无关, 支持对象/数组/字符串/数字)
                if (res == null || res is Undefined) {
                    // console-only 脚本: 回吐 console 输出而不是干瘪的 undefined
                    val buf = runCatching {
                        cx.evaluateString(scope, "__consoleBuf.join('\\n')", "console_out", 1, null)
                    }.getOrNull()
                    val bufStr = buf?.toString().orEmpty()
                    if (bufStr.isNotBlank() && bufStr != "undefined") bufStr else "undefined"
                } else {
                    ScriptableObject.putProperty(scope, "__res", res)
                    val s = cx.evaluateString(scope, "JSON.stringify(__res)", "js_run", 1, null)
                    if (s is Undefined) res.toString() else s.toString()
                }
            } finally {
                Context.exit()
            }
        })
        // 每次独立线程执行: 单线程池会被死循环任务卡死, 独立线程超时后放弃等待即可隔离
        Thread(task, "js-run").apply { isDaemon = true; start() }
        return try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            "执行超时(>${timeoutMs}ms): 请检查脚本是否死循环"
        } catch (e: Exception) {
            val cause = (e as? java.util.concurrent.ExecutionException)?.cause
            "执行失败: ${cause?.message ?: e.message}"
        }
    }

    // ================= 阶段2: sh_run 系统级 Shell =================
    // 两层定位(记忆_2026-09-13_2300): JS(runJs)管应用内就地, Shell+root 管系统级就地。
    // root 态 su -c 提权执行, 非 root 降级普通 sh; 危险命令黑名单整脚本拦截。
    // 新工具沿用既有四补丁模式注册: LocalEngine 四处 + DebugServer /v1/sh/run 端点。

    /** root 探测结果缓存(进程级): true/false */
    @Volatile private var rootCheckedAt = 0L
    @Volatile private var rootOk = false
    /** 最近一次探 root 时 su 明摆着在、调用却被拒绝(进程起得来, 就是拿不到 uid=0)。
     *  压根没有 su 时 ProcessBuilder 直接抛异常, 这就是两档的分界——用的是现成那次
     *  su 调用的结果, 不去查文件痕迹: KSU/SukiSU 的隐藏环境查也查不准, 而且隐藏
     *  是使用者自己的选择, 绕过隐藏去查既不可靠又不礼貌(2026-12-21)。 */
    @Volatile internal var suPresentButDenied = false

    /** 危险命令黑名单: 子串命中即整脚本拒绝执行(保守优先; 误伤时让模型跟使用者说清, 不教它绕) */
    private val DANGER_WORDS = listOf(
        "rm -rf /", "rm -fr /", "rm -rf /*", "rm -fr /*",
        "mkfs", "dd if=/dev/zero", "dd of=/dev/",
        "> /dev/sd", "> /dev/mmcblk", "format /", "wipe",
        "reboot", "poweroff", "shutdown", "halt",
        ":(){ :|:& };:", "chmod -R 777 /",
        // H4 加固(2026-10-03): 扩充破坏性命令/设备操作
        "fdisk", "blkdiscard", "parted", "mkswap", "cryptsetup", "pvcreate", "vgremove",
        "kill -9 1", "kill -9 0", "chown -R /", "chmod -R 777 /boot",
        "> /dev/disk", "> /dev/mapper", "> /dev/loop", "> /boot", "> /proc",
        // R3-4(2026-10-04): 反向 Shell 构造面(nc 原始层直接子串拦截, 规范化层靠 nce)
        "nc -e", "nc -l -e", "nc -lvp", "nc -nlvp"
    )

    /** H4 规范化危险模式(2026-10-03): 去空白/反斜杠/引号后匹配, 防黑名单绕过
     *  (如 "rm -rf  /" / "r\m -rf /" / "dd if=/dev/ze ro" 等变体)
     *  2026-12-14: 解释器/解码构造面不再做整脚本子串匹配——"python" 会把 python3.14 全拦,
     *  "nce" 误伤 isinstance/once/since, "printf" 误伤 print(f"…"), "base64" 误伤 import base64。
     *  模型本就有 sh_run/js_run 全能力, 子串拦解释器挡不住恶意, 只误伤正常工具链。
     *  对应构造面改由 blockReasonCmdPos 按"命令位"精确检查。 */
    private val DANGER_NORMALIZED = listOf(
        "rmrf/", "rmfr/", "rmrf/*",
        "mkfs", "ddiv=/dev/zero", "ddof=/dev/", "if=/dev/", "of=/dev/",
        ">/dev/sd", ">/dev/mmcblk", ">/dev/disk", ">/dev/mapper", ">/dev/loop", ">/boot", ">/proc",
        "format/", "wipe", "reboot", "poweroff", "shutdown", "halt",
        ":{(", "chmodr777/", "chownr/", "kill91", "kill90",
        "fdisk", "blkdiscard", "parted", "mkswap", "cryptsetup", "pvcreate", "vgremove",
        // $(...) 只在 Termux 放宽(TERMUX_OK_NORMALIZED); 默认后端是 root 系统 shell, 保持严格
        "$(", "/dev/fd"
    )

    /** 命令位构造面(2026-12-14): 只在"段首命令名"位置命中才拦。
     *  这样 python 代码里的 import base64 / print(f"") / eval(x) 等不会触发,
     *  而 shell 中真正把 base64/printf/xargs 当命令跑仍会被拦。 */
    private val CMD_POS_BLOCKED = setOf("eval", "printf", "xargs", "base64", "xxd", "busybox")

    /**
     * Termux 后端放宽的构造面(2026-12-21): 那边跑的是正经 Linux 工具链,
     * $(...)、printf、xargs、base64、xxd、busybox、dd if=/dev/urandom 全是日常写法。
     * 拦着它们挡不住任何事——python3 -c 一行什么都能干, 模型只会被逼去把命令藏进
     * 脚本文件绕路, 反而让确认框看不见内容(真机上实证过)。所以 Termux 只保留
     * 真危险: 破坏性命令(rm 递归系统路径/mkfs/dd 写设备/重启)、nc -e 反连、/dev/fd 与 eval
     * (这两个正常活儿几乎用不上, 出现多半是在拼字符串藏东西)。
     * 默认后端不放宽: 那边是 root 系统 shell, 没正经工具链, 构造面出现的可疑度完全不同。
     */
    private val CMD_POS_BLOCKED_TERMUX = setOf("eval")
    private val TERMUX_OK_WORDS = setOf("dd if=/dev/zero")
    private val TERMUX_OK_NORMALIZED = setOf("$(", "if=/dev/", "ddiv=/dev/zero")

    /** H4: 脚本规范化(去空白/反斜杠/引号/短横线, 转小写), 用于防绕过匹配; R3-4: 去 '-' 使 nc -e 命中 nce */
    private fun normalizeDanger(s: String): String =
        s.filterNot { it.isWhitespace() || it == '\\' || it == '\'' || it == '"' || it == '-' }.lowercase()

    /**
     * 带 H3 硬门禁的 SH 执行(2026-10-03 安全审查修复): 供 executeTool / DebugServer 等外部入口调用。
     * 先过黑名单(命中永远拒绝, 无窗口期豁免), 再走 SecurityConfig 使用者确认(与 executeTool 同款票据机制)。
     * skipConfirm(2026-10-31): 调用方已完成同参数确认时传 true, 修复 strict 档"要点两次确认"。
     */
    fun runShConfirmed(context: android.content.Context, argRaw: String, skipConfirm: Boolean = false, silent: Boolean = false): String {
        val script = parseScript(argRaw)
        if (script.isBlank() && parseSetup(argRaw) !in setOf("install", "mirror") && !bgQuery(argRaw))
            return "脚本为空: 跑命令请提供 script; 查后台带 background_list=true, 停后台带 background_stop=id, 配 Termux 带 env=termux 加 setup=install/mirror, 后几种不用编 script"
        val blocked = blockReasonAll(script, parseEnv(argRaw) == "termux")
        if (blocked != null) return blocked
        if (!skipConfirm && SecurityConfig.needsConfirm(context, "sh_run", argRaw)) {
            // 调试直调也亮脚本内容, 别只在模型那条路上诚实
            val refList = ScriptRefs.collect(script, parseEnv(argRaw) == "termux")
            val refs = ScriptRefs.displaySection(context, refList)
            val esc = parseEnv(argRaw) == "termux" && (BgProcs.escalates(script) ||
                refList.any { it.content != null && BgProcs.escalates(it.content) })
            when (SecurityUi.requestConfirm(context, "sh_run", argRaw,
                if (esc) SecurityConfig.RiskLevel.CRITICAL else SecurityConfig.riskOf("sh_run"),
                run { val note = if (parseEnv(argRaw) == "termux")
                        TermuxShell.packageDefaultsNote(context, listOf(script) + refList.mapNotNull { it.content }) else ""
                    val jo = try { org.json.JSONObject(argRaw.trim()) } catch (_: Exception) { null }
                    val bg = BgProcs.confirmNote(context, jo?.optString("background", "").orEmpty().trim(),
                        jo?.optInt("lease_minutes", 0) ?: 0,
                        jo?.optBoolean("long_compute", false) == true, parseEnv(argRaw) == "termux")
                    if (refs.isEmpty() && !esc && note.isEmpty() && bg.isEmpty()) null
                    else script + (if (esc) BgProcs.escalationWarning(context) else "") + refs + note + bg })) {
                true -> { /* 允许: 票据已签发, 继续执行 */ }
                false -> return "【安全确认】使用者拒绝了工具 [sh_run] 的执行请求，本次调用已停止。如需执行，请使用者重新发起。"
                null -> return "【安全确认】当前无前台界面可弹出确认框，请在前台打开 App 后重试本调用。"
            }
        }
        return doRunSh(context, argRaw, script, silent)
    }

    /**
     * 整条命令的危险判定: 命令文本 + 它会运行的脚本文件内容一起过筛。
     * 2026-12-21 堵脚本文件洞: 之前把被拦命令写进 py.sh 再 sh py.sh 就整段漏过去了,
     * 两个后端都堵(默认后端是 root shell, 洞在那边更危险)。读不到的文件不在这里硬拦,
     * 理由见 ScriptRefs——确认框会明确标出内容没读到, 决定权在使用者。
     */
    internal fun blockReasonAll(script: String, termux: Boolean): String? {
        blockReason(script, termux)?.let { return it }
        for (ref in ScriptRefs.collect(script, termux)) {
            val c = ref.content ?: continue
            blockReason(c, termux)?.let {
                return it.replaceFirst("已拦截: ", "已拦截: 这条命令要运行的脚本文件 ${ref.path} 里") +
                    "。文件内容跟命令过同一道筛子, 换个地方藏也一样; 要么改掉那一行, 要么跟使用者说清为什么非跑不可。"
            }
        }
        return null
    }

    /** 危险命令拦截判定: 原始子串 + 规范化双重匹配, 命中返回拦截消息, 未命中返回 null */
    private fun blockReason(script: String, termux: Boolean): String? {
        for (w in DANGER_WORDS) {
            if (termux && w in TERMUX_OK_WORDS) continue
            if (script.contains(w)) return "已拦截: 脚本命中危险命令[$w], 拒绝执行。不要换写法、拆字符串或藏进脚本文件绕这道拦截; 确实需要就跟使用者说清你要干什么、让他自己来"
        }
        val norm = normalizeDanger(script)
        for (w in DANGER_NORMALIZED) {
            if (termux && w in TERMUX_OK_NORMALIZED) continue
            if (norm.contains(w)) return "已拦截: 脚本命中危险命令(规范化)[$w], 拒绝执行。不要换写法、拆字符串或藏进脚本文件绕这道拦截; 确实需要就跟使用者说清你要干什么、让他自己来"
        }
        blockReasonCmdPos(script, termux)?.let { return it }
        // M1 修复(2026-10-20): 解析型检查兜底, 堵子串匹配可被参数顺序/选项变体绕过的形态
        blockReasonSemantic(script)?.let { return it }
        return null
    }

    /** 命令位检查(2026-12-14): 按 shell 分隔符切段, 只看每段段首的命令名。
     *  - eval/xargs/busybox/base64/xxd/printf 作为命令执行 → 拦(原整脚本子串会误伤 python 代码)
     *  - nc 带 -e(反连) → 拦(原 "nce" 子串会误伤 isinstance/once)
     *  跳过注释段与 `name =` 赋值/`VAR=value` 前导形态, 避免 python/perl 代码里的同名变量被拦。 */
    private fun blockReasonCmdPos(script: String, termux: Boolean = false): String? {
        for (seg in script.split(Regex("[\\n;|&]+"))) {
            val s = seg.trim()
            if (s.isEmpty() || s.startsWith("#")) continue
            val toks = s.split(Regex("\\s+")).filter { it.isNotEmpty() }
            var i = 0
            while (i < toks.size && ((toks[i].contains('=') && !toks[i].startsWith("/")) ||
                    (i + 1 < toks.size && toks[i + 1] == "="))) i++
            if (i >= toks.size) continue
            val name = toks[i].trim('"', '\'').substringAfterLast('/')
            if (name in (if (termux) CMD_POS_BLOCKED_TERMUX else CMD_POS_BLOCKED))
                return "已拦截: 脚本使用高危构造命令[$name], 拒绝执行。把要跑的东西直白写出来, 别拼字符串藏着; 不要换写法或藏进脚本文件绕这道拦截"
            // nc 反连: 覆盖 "nc -e" / "nc-e" / "ncat -e" 等形态
            val isNc = name == "nc" || name == "ncat" || name == "netcat" ||
                name.startsWith("nc-") || name.startsWith("ncat-") || name.startsWith("netcat-")
            if (isNc) {
                val attached = if (name.contains('-')) listOf("-" + name.substringAfter('-')) else emptyList()
                val opts = (attached + toks.drop(i + 1)).filter { it.startsWith("-") }.flatMap { o ->
                    if (o.length > 2 && !o.startsWith("--")) o.drop(1).map { "-$it" } else listOf(o)
                }.toSet()
                if ("-e" in opts) return "已拦截: 脚本使用 nc 反向连接(-e), 拒绝执行"
            }
        }
        return null
    }

    /** 解析型危险命令检查(2026-10-20 M1 修复): 词法切分 + 选项感知,
     *  拦截 rm/chmod/chown 递归作用于系统路径、dd 直写设备等子串层漏网的变体
     *  (如 "rm -rf --no-preserve-root /" / "chmod 777 -R /" / "chown -hR root:root /") */
    private fun blockReasonSemantic(script: String): String? {
        val sysRoots = listOf("/", "/*", "/boot", "/dev", "/etc", "/usr", "/var", "/proc", "/sys",
            "/root", "/home", "/opt", "/bin", "/sbin", "/lib", "/lib64", "/data", "/cache")
        val toks = script.split(Regex("[\\s;|&()]+")).map { it.trim('"', '\'').trim() }.filter { it.isNotEmpty() }
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            val cmdName = when {
                t == "rm" -> "rm"
                t.startsWith("chmod") -> "chmod"
                t.startsWith("chown") -> "chown"
                t == "dd" -> "dd"
                else -> null
            }
            if (cmdName != null) {
                val opts = mutableListOf<String>()
                val args = mutableListOf<String>()
                var j = i + 1
                while (j < toks.size && !toks[j].startsWith("$") && toks[j] !in setOf("&&", "||", ";", "|")) {
                    if (toks[j].startsWith("-")) opts.add(toks[j]) else args.add(toks[j])
                    j++
                }
                if (cmdName == "dd" && args.any { it.startsWith("of=/dev/") })
                    return "已拦截: 脚本含 dd 直接写设备(of=/dev/), 拒绝执行"
                val shortOpts = opts.flatMap { o ->
                    if (o.length > 2 && !o.startsWith("--")) o.drop(1).map { "-$it" } else listOf(o)
                }.toSet()
                val recursive = shortOpts.any { it in setOf("-r", "-R", "-f", "-rf", "-fr", "-fR", "--recursive", "--force") }
                val targetRoot = args.any { a -> sysRoots.any { r -> a == r || a.startsWith(r + "/") } }
                if (recursive && targetRoot)
                    return "已拦截: 脚本含破坏性命令 $cmdName(递归作用于系统路径), 拒绝执行。不要换写法或藏进脚本文件绕这道拦截"
                i = j
                continue
            }
            i++
        }
        return null
    }

    /** 执行主体: 黑名单已通过后的实际就地执行 */
    private fun doRunSh(context: android.content.Context, argRaw: String, script: String, silent: Boolean = false): String {
        // 2026-10-31 停止链路: 统一交给 ProcGuard 以 setsid 独立进程组执行——
        // 停止/超时按 pgid 整组 TERM->KILL(旧实现只 destroyForcibly 顶层 su, 派生 shell 变孤儿继续烧 CPU),
        // 且轮询等待每 100ms 检查一次取消, 停止按钮按下即可收口。
        val timeoutMs = parseTimeout(argRaw)
        // 2026-12-21 Termux 后端: 黑名单已在分流之前过完, 两条路共用同一道筛子
        // 后台登记册(2026-12-21): 查/停/巡逻不跑脚本; 带 background 标签的是正式登记启动
        val jo = try { org.json.JSONObject(argRaw.trim()) } catch (_: Exception) { null }
        if (jo?.optBoolean("background_list", false) == true) return BgProcs.list(context)
        jo?.optString("background_stop", "")?.trim()?.ifEmpty { null }?.let { return BgProcs.stop(context, it) }
        if (jo?.optBoolean("bg_patrol", false) == true) return BgProcs.patrol(context)
        val bgLabel = jo?.optString("background", "")?.trim().orEmpty()
        if (bgLabel.isNotEmpty()) return BgProcs.start(context, script, bgLabel,
            jo?.optInt("lease_minutes", 0) ?: 0, jo?.optBoolean("long_compute", false) == true,
            parseEnv(argRaw) == "termux", silent)
        if (parseEnv(argRaw) == "termux") return TermuxShell.run(context, script, timeoutMs, parseSetup(argRaw), silent, parseTermuxOpened(argRaw), parseContinueSlow(argRaw))
        return ProcGuard.runSh(context, script, timeoutMs)
    }

    /**
     * 安装本地 APK(2026-12-13, app(action=install) 的实现):
     * root 走 pm install -r 静默安装; 未 root 明确说明只能由使用者手动确认,
     * 避免模型再给出"我没有安装权限"这类能力否认(实测导致使用者以为应用装不了东西)。
     */
    fun installApk(path: String): String {
        val p = path.trim()
        if (p.isEmpty()) return "请提供 APK 的绝对路径 path"
        val f = java.io.File(p)
        if (!f.isAbsolute) return "path 需为绝对路径: $p"
        if (!f.exists()) return "APK 不存在: $p(先用 web(action=download) 下载到工作目录)"
        if (!f.name.endsWith(".apk", true)) return "不是 apk 文件: ${f.name}"
        if (!isRootAvailable()) return "Nyral 这次没拿到 root, 没法静默安装: 请在文件管理器打开 $p, 由使用者点确认安装。" +
            (if (suPresentButDenied) ROOT_NOT_GRANTED_HINT else "")
        val quoted = "'" + f.absolutePath.replace("'", "'\\''") + "'"
        return try {
            val proc = ProcessBuilder("su", "-c", "pm install -r $quoted").redirectErrorStream(true).start()
            if (!proc.waitFor(120, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return "安装超时(120s): $p"
            }
            val out = proc.inputStream.readBytes().toString(Charsets.UTF_8).trim()
            if (out.contains("Success", ignoreCase = true)) "安装成功: ${f.name}"
            else "安装失败: " + out.ifBlank { "pm install 无输出" }
        } catch (e: Exception) {
            "安装异常: ${e.message}"
        }
    }

    /**
     * su 在但被拒时的口径(2026-12-21, 三档里的第二档): Magisk 31.1 起也
     * 取消了授权弹窗, 跟 KernelSU 一样要去 Superuser 页提前开开关, 没提前开的应用
     * 喊 su 会被干净拒绝。压根探不到 su 的时候这段话不许出现——普通使用者听不懂,
     * 把 root 隐藏了的使用者是故意的, 两边都不该被念叨, 安安静静走没 root 的路就行。
     * 第三档(使用者自己在聊天里说他有 root)不用代码判定, 分寸写在 sh_run 描述里。
     */
    internal const val ROOT_NOT_GRANTED_HINT =
        "有件事值得一提: 这台手机的 su 明摆着在, 但调用被拒绝了, 这是没提前授权的典型样子——" +
        "KernelSU 一直这样, Magisk 31.1 起也改成提前授权了, 都不会当场弹窗。" +
        "请他去 KernelSU 或 Magisk 的 Superuser 页把 Nyral 的开关打开, 回来你再真调一次重新探, " +
        "别拿这次的结论当永久的; 他不想给也没关系, 别反复劝。"

    /** 拿到过 root 就一直算数(授权不会自己消失到值得反复喊 su); 没拿到只缓存
     *  二十秒, 免得一次工具调用里确认框、执行各探一遍 su, 又不挡使用者开完开关回来重探。 */
    internal fun rootCacheFresh(ok: Boolean, checkedAt: Long, now: Long): Boolean =
        checkedAt > 0 && (ok || now - checkedAt < 20_000)

    /**
     * root 可用性探测: su -c id 输出含 uid=0 即拿到 root。顺手分清否定是哪一种:
     * su 进程压根起不来(抛异常)是没这个东西, 起得来却拿不到 uid=0(被拒/超时)
     * 是 su 在但没授权。否定结论不长缓存, 理由见上。
     */
    fun isRootAvailable(): Boolean {
        if (rootCacheFresh(rootOk, rootCheckedAt, System.currentTimeMillis())) return rootOk
        var denied = false
        val r = try {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            denied = true // su 起得来就说明它在; 下面拿到 uid=0 再改回来
            if (!p.waitFor(3000, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); false }
            else p.inputStream.readBytes().toString(Charsets.UTF_8).contains("uid=0")
        } catch (e: Exception) { false }
        suPresentButDenied = denied && !r
        rootOk = r; rootCheckedAt = System.currentTimeMillis()
        return r
    }

    private fun parseScript(argRaw: String): String {
        val t = argRaw.trim()
        return if (t.startsWith("{")) {
            try { org.json.JSONObject(t).optString("script", "") } catch (e: Exception) { t }
        } else t
    }

    private fun parseEnv(argRaw: String): String {
        val t = argRaw.trim()
        if (!t.startsWith("{")) return ""
        return try { org.json.JSONObject(t).optString("env", "").trim().lowercase() } catch (e: Exception) { "" }
    }

    private fun parseSetup(argRaw: String): String {
        val t = argRaw.trim()
        if (!t.startsWith("{")) return ""
        return try { org.json.JSONObject(t).optString("setup", "").trim().lowercase() } catch (e: Exception) { "" }
    }

    /** 使用者亲口说 Termux 打开了/小窗挂着了。模型自己猜的不算, 话术里写明了分寸。 */
    private fun parseTermuxOpened(argRaw: String): Boolean {
        val t = argRaw.trim()
        if (!t.startsWith("{")) return false
        return try { org.json.JSONObject(t).optBoolean("termux_opened", false) } catch (e: Exception) { false }
    }

    /** 使用者明确说过慢也接着跑: Termux 长命令看门狗这次闭嘴, 跟通用下载同名同规矩。 */
    private fun parseContinueSlow(argRaw: String): Boolean {
        val t = argRaw.trim()
        if (!t.startsWith("{")) return false
        return try { org.json.JSONObject(t).optBoolean("continue_slow", false) } catch (e: Exception) { false }
    }

    private fun bgQuery(argRaw: String): Boolean {
        val t = argRaw.trim(); if (!t.startsWith("{")) return false
        return try { val j = org.json.JSONObject(t)
            j.optBoolean("background_list", false) || j.optBoolean("bg_patrol", false) ||
                j.optString("background_stop", "").isNotBlank() } catch (_: Exception) { false }
    }

    private fun parseTimeout(argRaw: String): Long {
        val t = argRaw.trim()
        if (!t.startsWith("{")) return 15000L
        return try { org.json.JSONObject(t).optLong("timeout_ms", 15000L) } catch (e: Exception) { 15000L }
    }

}
