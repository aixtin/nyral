@file:Suppress("TooManyFunctions") // 输出/定位/分类工具集中在本文件, 属有意聚合

package io.github.aixtin.nyral

import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSchException

/** SshTools 执行组: 命令路由、单次执行、断线重试与远端清理。 */

internal fun sshRun(context: Context, command: String): String =
    sshRunQuery(context, command, null, DEFAULT_GREP_CTX, null)

/** 带筛选执行: grep 按正则过滤并给行号上下文; lines 按行区间取片("a-b" / "a")。都不传则返回摘要。 */
@Suppress("CyclomaticComplexMethod", "ReturnCount")
internal fun sshRunQuery(context: Context, command: String, grep: String?, grepCtx: Int, lines: String?): String {
    val configs = SshConfigStore.load(context)
    if (configs.isEmpty()) return "未配置 SSH 连接，请先在「SSH 配置」中添加"
    val cfg = pickConfig(configs, command)
    if (cfg == null) {
        val names = configs.joinToString("、") { it.name }
        return "未找到匹配的连接。可用连接：$names。请用格式「连接名: 命令」（如 \"${configs.first().name}: ls /\"）重新执行。"
    }
    // 去掉命令里可能带的目标前缀, 如 "vps: ls /" / "去连接vps:ls /"
    // 无冒号但含空格: 首个空格前是连接名(已被 pickConfig 匹配), 其后是命令本体, 如 "vps ls /"
    val realCmd = if (command.contains(":")) command.substringAfter(":").trim()
    else if (command.contains(" ")) command.substringAfter(" ").trim()
    else ""
    val r = runOn(context, cfg, realCmd.ifEmpty { "echo no-command" })
    // 2026-12-04: 大输出落 App 本地缓存, 换模型"一次执行 + 反复取片", 不用为重看某段重跑命令
    val cacheRef = if (shouldCacheExec(r, grep, lines)) cacheExecOutput(context, r.text) else null
    val target = "[${cfg.name}: ${cfg.user}@${cfg.host}:${cfg.port}" +
        (if (cfg.hasProxy) " 经跳板 ${cfg.proxyHost}:${cfg.proxyPort}" else "") + "]"
    val totalLines = if (r.text.isEmpty()) 0 else r.text.count { it == '\n' } + 1
    val quiet = r.exit == 0 && r.outBytes <= QUIET_MAX_BYTES && r.errBytes == 0 &&
        grep.isNullOrBlank() && lines.isNullOrBlank() && !r.timedOut
    val head = if (quiet) "$target [ok]" else buildString {
        append(target).append(" ")
        append("[exec] exit=").append(r.exit)
        append(" dur=").append(String.format(java.util.Locale.US, "%.1f", r.durMs / DUR_MS_PER_SEC)).append('s')
        append(" out=").append(totalLines).append("行/").append(r.outBytes).append('B')
        append(" err=").append(r.errBytes).append('B')
        if (r.timedOut) append(" [超时截断]")
        if (r.cause.isNotEmpty()) append(" cause=").append(r.cause)
        if (cacheRef != null) append(" 缓存=").append(EXEC_CACHE_SCHEME).append(cacheRef)
    }
    val body: String = when {
        !grep.isNullOrBlank() -> {
            val n = grepCtx.coerceIn(0, MAX_GREP_CTX)
            val (txt, hits) = grepLines(r.text, grep, n)
            when {
                hits < 0 -> "[grep] 正则无效: $grep（请改用字面关键字）"
                hits == 0 -> "[grep] 在 $totalLines 行中未匹配到 \"$grep\"（不区分大小写）"
                else -> "[grep] 命中 $hits 处（不区分大小写，上下文 $n 行）：\n" + clip(txt)
            }
        }
        !lines.isNullOrBlank() -> {
            val txt = sliceLines(r.text, lines)
            if (txt.isEmpty()) "[lines] 区间 \"$lines\" 无效或无内容（共 $totalLines 行）"
            else "[lines] 共 $totalLines 行，显示 $lines：\n" + clip(txt)
        }
        else -> clip(r.text, cacheRef?.let { EXEC_CACHE_SCHEME + it })
    }
    val notes = buildString {
        val diag = diagHint(r.cause)
        if (diag.isNotEmpty()) append("[diag] ").append(diag).append('\n')
        if (cacheRef != null) {
            append("[cache] 完整输出已存 ").append(EXEC_CACHE_SCHEME).append(cacheRef)
            append("，用 file read (path=该引用, 可 offset/lines/grep) 取片, 不要重跑命令\n")
        }
    }
    return head + "\n" + notes + body
}

internal fun pickConfig(configs: List<SshConfigStore.SshConfig>, command: String): SshConfigStore.SshConfig? {
    // 取冒号前的部分作为连接名候选(兼容无冒号写法: "去连接cccSSH")
    var name = command.substringBefore(":").trim().lowercase().replace(" ", "")
    // 剥离常见引导词: "去连接cccSSH" / "连接 ccc SSH" / "连到vps" / "ssh到dev" / "ssh vps"
    for (prefix in listOf("去连接", "连接到", "连接", "连到", "连", "ssh到", "ssh", "使用", "用")) {
        if (name.startsWith(prefix)) {
            name = name.removePrefix(prefix)
            break
        }
    }
    if (name.isEmpty()) return null
    val normalized = configs.map { it to it.name.lowercase().replace(" ", "") }
    // 1) 完全相等 2) 连接名以候选开头(如 "ccc" -> "cccSSH") 3) 候选以连接名开头(如 "cccSSH查磁盘" -> cccSSH)
    return normalized.firstOrNull { it.second == name }?.first
        ?: normalized.firstOrNull { it.second.startsWith(name) }?.first
        ?: normalized.firstOrNull { name.startsWith(it.second) }?.first
}

/** 标记"远端命令尚未开始执行"的失败: 仅这类失败允许自动重试。
 *  修复(2026-10-31): 旧实现 execOnce 一抛异常就整体重跑, 非幂等命令
 *  (追加写/发请求)在"远端已执行、结果丢失"的断线场景下副作用翻倍。 */
private class NotStartedException(cause: Exception) : Exception(cause.message, cause)

@Suppress("ReturnCount")
internal fun runOn(context: Context, cfg: SshConfigStore.SshConfig, command: String): ExecResult {
    val tag = "SshTools"
    Log.i(tag, "runOn: conn=" + cfg.name + " target=" + cfg.user + "@" + cfg.host + ":" + cfg.port +
            " proxy=" + (if (cfg.hasProxy) cfg.proxyHost + ":" + cfg.proxyPort else "none") + " cmdLen=" + command.length)
    // 断线自动重连: 仅"命令尚未开始执行"的失败(连接/建通道阶段)自动重试一次;
    // 执行中断线的失败不重试 —— 远端往往已执行完, 重跑会双执行
    return try {
        execOnce(context, cfg, command)
    } catch (e: Exception) {
        val cause = (e as? NotStartedException)?.cause ?: e
        val msg = cause.message ?: ""
        // 2026-12-15: JSch 对未知主机可能抛 UnknownHostKey 或 reject HostKey(不同版本/路径措辞不一)。
        // 信任门降级后两者含义不同: UnknownHostKey=首次见面查无来头(信任提示);
        // reject HostKey=已信任主机指纹变化(劫持告警, 一律拦截)。按白名单有无记录区分。
        if (cause is JSchException && (msg.contains("UnknownHostKey") || msg.contains("reject HostKey"))) {
            val changed = hostHasTrustedEntries(context, cfg)
            return ExecResult(
                if (changed) hostKeyChangedPrompt(cfg) else unknownHostPrompt(cfg, cause),
                -1, 0, 0, 0, false, "hostkey")
        }
        if (e !is NotStartedException) {
            Log.e(tag, "runOn FAILED(命令可能已开始执行, 不自动重试)", e)
            return ExecResult("SSH 错误: " + e.message +
                "\n(连接中断且命令可能已在远端开始执行, 已跳过自动重试以防重复执行; 如需重试请再次调用)",
                -1, 0, 0, 0, false, "interrupted")
        }
        Log.w(tag, "runOn attempt1 FAILED before start, auto-reconnect once: " + msg)
        try {
            execOnce(context, cfg, command)
        } catch (e2: Exception) {
            Log.e(tag, "runOn FAILED after retry", e2)
            ExecResult("SSH 错误: " + e2.message, -1, 0, 0, 0, false, classifySshFailure(e2))
        }
    }
}

/** 单次 SSH 执行, 失败抛异常由 runOn 决定是否重连重试 */
@Suppress("LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
private fun execOnce(context: Context, cfg: SshConfigStore.SshConfig, command: String): ExecResult {
    val tag = "SshTools"
    Log.i(tag, "execOnce: conn=" + cfg.name + " target=" + cfg.user + "@" + cfg.host + ":" + cfg.port +
            " proxy=" + (if (cfg.hasProxy) cfg.proxyHost + ":" + cfg.proxyPort else "none") + " cmdLen=" + command.length)
    // 2026-10-31 停止链路: 给远端命令打唯一标记(注释式 no-op, 不影响命令语义),
    // 客户端断链后按标记在目标机整组清理, 防 nohup/& 起的远端进程继续跑
    val mid = "NYRAL_TASK_" + System.currentTimeMillis().toString(36) + "_" + (System.nanoTime() % 997L).toString(36)
    // 打标: 导出 NYRAL_TASK_ID 环境变量(供 nohup/setsid 起的子进程继承, 后续按 /proc/*/environ 兜底清理)
    //      + 写 pid 文件(供停止时按进程组整组 KILL, 正常结束顺手删掉防 /tmp 残留堆积)
    val marked = "sh -c 'export NYRAL_TASK_ID=" + mid + "; echo $$ > /tmp/.nyral_" + mid + ".pid; " +
            command.replace("'", "'\\''") + "'; rc=\$?; rm -f /tmp/.nyral_" + mid + ".pid; exit \$rc"
    var started = false
    try {
        val session = connect(context, cfg)
        val channel = session.openChannel("exec") as ChannelExec
        channel.setCommand(marked)
        channel.setInputStream(null)
        // 不调用 setErrStream(System.err): 它会关闭内部 pipe 导致 stderr 永远读不到
        val out = channel.inputStream
        val errStream = channel.errStream
        Log.i(tag, "connecting channel...")
        channel.connect(15000)
        // 命令已下发到远端: 此后失败不再允许上层自动重试(防双执行)
        started = true
        Log.i(tag, "channel connected, waiting output")
        val buf = ByteArray(1024)
        val sb = StringBuilder()
        val errSb = StringBuilder()
        val idleTimeoutMs = 8000L   // 连续无新输出超过该时长视为命令结束
        val totalTimeoutMs = 300000L // 总硬超时兜底(5min, B3 修复 2026-10-20 调大以容纳静默命令), 防止隧道下 close 信号丢失导致死等
        val startTime = System.currentTimeMillis()
        var lastDataTime = System.currentTimeMillis()
        var timedOut = false
        while (true) {
            // 2026-10-31: 停止按下立刻收口(旧实现只能等 idle 8s 或总超时 5min, 停不下来)
            if (LocalEngine.cancelRequested) {
                Log.i(tag, "execOnce cancelled by user, mark=" + mid)
                try { channel.disconnect() } catch (_: Exception) {}
                try { session.disconnect() } catch (_: Exception) {}
                remoteKill(context, cfg, mid)
                val cancelledMs = System.currentTimeMillis() - startTime
                return ExecResult("[已停止] 使用者中断执行(远端已按标记清理)",
                    -1, cancelledMs, sb.length, errSb.length)
            }
            if (out.available() > 0) {
                val n = out.read(buf, 0, buf.size)
                if (n < 0) break
                sb.append(String(buf, 0, n))
                lastDataTime = System.currentTimeMillis()
            } else if (errStream.available() > 0) {
                val n = errStream.read(buf, 0, buf.size)
                if (n < 0) break
                errSb.append(String(buf, 0, n))
                lastDataTime = System.currentTimeMillis()
            } else if (channel.isClosed) {
                // 收到 close 后把剩余数据读尽再退出
                if (out.available() == 0 && errStream.available() == 0) break
                Thread.sleep(50)
            } else if (System.currentTimeMillis() - lastDataTime > idleTimeoutMs) {
                // B3 修复(2026-10-20): idle 超时不再直接判定结束——通道未关闭(exitStatus<0)说明是静默命令仍在运行, 刷新计时继续等待
                if (channel.isClosed || channel.exitStatus >= 0) {
                    timedOut = true
                    break
                }
                lastDataTime = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - startTime > totalTimeoutMs) {
                timedOut = true
                break
            } else {
                Thread.sleep(100)
            }
        }
        // drain 剩余输出(close 竞态下可能还有残留)
        try {
            while (out.available() > 0) {
                val n = out.read(buf, 0, buf.size)
                if (n < 0) break
                sb.append(String(buf, 0, n))
            }
            while (errStream.available() > 0) {
                val n = errStream.read(buf, 0, buf.size)
                if (n < 0) break
                errSb.append(String(buf, 0, n))
            }
        } catch (_: Exception) {
        }
        Log.i(tag, "channel done timedOut=" + timedOut + " exit=" + channel.exitStatus +
                " outBytes=" + sb.length + " errBytes=" + errSb.length)
        try { channel.disconnect() } catch (_: Exception) {}
        try { session.disconnect() } catch (_: Exception) {}
        val rawOut = sb.toString()
        val rawErr = errSb.toString()
        val outB = sb.length
        val errB = errSb.length
        val text = cleanTerm(rawOut + (if (rawErr.isNotBlank())
            (if (rawOut.isNotBlank()) "\n[stderr]\n" else "") + rawErr else ""))
        return ExecResult(
            if (text.isBlank()) "(无输出, 退出码 " + channel.exitStatus + ")" else text,
            channel.exitStatus, System.currentTimeMillis() - startTime, outB, errB, timedOut,
            sshExecCause(channel.exitStatus, timedOut))
    } catch (e: Exception) {
        Log.e(tag, "execOnce FAILED started=" + started, e)
        // 只有"命令尚未开始执行"的失败包装后允许上层自动重试
        if (!started) throw NotStartedException(e)
        throw e
    }
}

/** 长输出截断: 超过上限只保留头尾, 中间用省略行标注, 防单次结果刷爆上下文 */

/** 远端兜底清理(2026-10-31): 原通道已断, 新开独立连接按标记 pkill + 进程组 KILL */
private fun remoteKill(context: Context, cfg: SshConfigStore.SshConfig, mid: String) {
    val t = Thread {
        var s: com.jcraft.jsch.Session? = null
        var ch: ChannelExec? = null
        try {
            s = connect(context, cfg)
            ch = s.openChannel("exec") as ChannelExec
            // 清理策略(2026-10-31 跨机实测后重写, 见下):
            //   旧实现先 kill -9 -pgid 整组杀, 实测暴露致命缺陷 —— pid 文件里的进程若属某 sshd 会话进程组
            //   (pgid != pid 的常态), 组杀会把该会话连同"清理命令自身"一起带走, 后面的 environ / pgrep 层根本
            //   没机会执行, setsid 逃逸的孙进程(pid==pgid==sid)100% 存活(跨机实测残留 sleep 600 实证)。
            //   新策略: 全程只按单 PID 精确终止, 绝不整组杀(零误伤), 顺序按覆盖面从大到小:
            //     ① environ 两遍扫描 —— 覆盖 nohup/setsid/双 fork 逃逸(只要继承环境变量就能抓到, 这是唯一能抓
            //        setsid 孙进程的层); 且清理命令自身命令行不含标记值, 不会自伤, 更不会波及 sshd 会话。
            //     ② pid 文件 + 其直接子进程 —— environ 不可读(跨 uid / root 任务由非 root 清理)时的兜底。
            //     ③ pgrep 按标记单杀 —— 命令行含标记但环境变量被清空的场景(如 exec env -i)。
            val pf = "/tmp/.nyral_" + mid + ".pid"
            val pat = "[" + mid.substring(0, 1) + "]" + mid.substring(1)   // 方括号避免匹配清理命令自身
            val envTag = "NYRAL_TASK_ID=" + mid
            ch.setCommand(
                "K=" + pf + "; P=\$(cat \$K 2>/dev/null); " +
                // ① 环境变量标记: 两遍(第一遍杀父后, 第二轮收拢刚被 init 收养的孙子)
                "for i in 1 2; do " +
                    "for e in /proc/[0-9]*/environ; do " +
                        "if grep -qa '" + envTag + "' \$e 2>/dev/null; then " +
                            "p=\${e#/proc/}; p=\${p%/environ}; kill -9 \$p 2>/dev/null; " +
                        "fi; " +
                    "done; " +
                "done; " +
                // ② pid 文件单杀 + 直接子进程
                "if [ -n \"\$P\" ]; then " +
                    "for c in \$(pgrep -P \$P 2>/dev/null); do kill -9 \$c 2>/dev/null; done; " +
                    "kill -9 \$P 2>/dev/null; rm -f \$K; " +
                "fi; " +
                // ③ 按标记 pgrep 单杀(排除自身与父 shell)
                "for p in \$(pgrep -f '" + pat + "' 2>/dev/null); do " +
                    "if [ \"\$p\" = \"\$\$\" ] || [ \"\$p\" = \"\$PPID\" ]; then continue; fi; " +
                    "kill -9 \$p 2>/dev/null; " +
                "done; " +
                "echo REMOTE_KILL_DONE")
            ch.setInputStream(null)
            val ins = ch.inputStream
            ch.connect(8000)
            val buf = ByteArray(512)
            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + 8000
            while (System.currentTimeMillis() < deadline) {
                if (ins.available() > 0) {
                    val n = ins.read(buf, 0, buf.size)
                    if (n < 0) break
                    sb.append(String(buf, 0, n))
                } else if (ch.isClosed) {
                    break
                } else {
                    Thread.sleep(50)
                }
            }
            Log.i("SshTools", "remoteKill done: " + sb.toString().trim())
        } catch (e: Exception) {
            Log.w("SshTools", "remoteKill failed: " + e.message)
        } finally {
            try { ch?.disconnect() } catch (_: Exception) {}
            try { s?.disconnect() } catch (_: Exception) {}
        }
    }
    t.isDaemon = true
    t.start()
}

internal data class ExecResult(
    val text: String, val exit: Int, val durMs: Long,
    val outBytes: Int, val errBytes: Int, val timedOut: Boolean = false,
    val cause: String = "")

/** 2026-12-04: 失败原因码, 供模型判断"为什么断了"而不靠猜 */
private val SSH_AUTH_HINTS = listOf("auth fail", "userauth", "auth cancel", "privatekey", "password")
private val SSH_HOST_HINTS = listOf(
    "unknownhost", "unknown host", "connection refused", "no route", "timed out", "connect failed"
)

private fun classifySshFailure(e: Throwable): String {
    val msg = (e.message ?: "").lowercase()
    return when {
        SSH_AUTH_HINTS.any { msg.contains(it) } -> "auth"
        msg.contains("unknownhostkey") -> "hostkey"
        SSH_HOST_HINTS.any { msg.contains(it) } -> "host"
        else -> "connect"
    }
}

private fun sshExecCause(exit: Int, timedOut: Boolean): String = when {
    timedOut -> "timeout"
    exit > 0 -> "remote_rc"
    else -> ""
}

/** 只有未被 grep/lines 定位过、且输出够大的正常结果才落缓存 */
private fun shouldCacheExec(r: ExecResult, grep: String?, lines: String?): Boolean =
    r.outBytes > EXEC_CACHE_MIN_BYTES && grep.isNullOrBlank() && lines.isNullOrBlank() && r.exit >= 0

internal fun cacheExecOutput(context: Context, text: String): String? = try {
    val dir = java.io.File(context.filesDir, EXEC_CACHE_DIR).apply { mkdirs() }
    val name = "e" + System.currentTimeMillis().toString(36) + "_" + (System.nanoTime() % 997L).toString(36) + ".log"
    java.io.File(dir, name).writeText(text)
    pruneExecCache(dir)
    name
} catch (e: Exception) {
    Log.w("SshTools", "cache exec output failed: " + e.message)
    null
}

/** 保留最近 20 个且不超过 24 小时, 防缓存堆满使用者存储 */
private fun pruneExecCache(dir: java.io.File) {
    val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
    val now = System.currentTimeMillis()
    files.forEachIndexed { i, f ->
        if (i >= EXEC_CACHE_MAX_FILES || now - f.lastModified() > EXEC_CACHE_TTL_MS) f.delete()
    }
}

private fun diagHint(cause: String): String = when (cause) {
    "auth" -> "认证失败: 检查密码/私钥; 该主机若禁用密码登录, 只能改用私钥"
    "host" -> "连不上目标: 检查主机地址/端口/跳板机与网络可达性"
    "connect" -> "连接阶段失败(未下发命令): 可安全重试一次"
    "hostkey" -> "主机指纹未信任: 先在应用内信任该主机再执行"
    "interrupted" -> "链路中断且命令可能已在远端执行: 已跳过自动重试, 重试前先确认远端状态"
    "timeout" -> "总超时被截断: 输出可能不完整, 建议后台运行并重定向到文件, 再用 file_read 取片"
    "remote_rc" -> "远端命令返回非 0: 属命令本身失败, 看上面的 stderr 段与退出码"
    else -> ""
}

internal const val EXEC_CACHE_SCHEME = "nyral-exec://"
internal const val EXEC_CACHE_DIR = "exec_cache"
private const val EXEC_CACHE_MIN_BYTES = 40000
private const val EXEC_CACHE_MAX_FILES = 20
private const val EXEC_CACHE_TTL_MS = 86400000L

private const val DUR_MS_PER_SEC = 1000.0
private const val DEFAULT_GREP_CTX = 3
private const val MAX_GREP_CTX = 10
private const val QUIET_MAX_BYTES = 600
private const val DEFAULT_RANGE_LINES = 40
private const val GREP_MAX_HITS = 40
private const val CLIP_MAX_CHARS = 20000
private const val CLIP_HEAD = 25
private const val CLIP_TAIL = 15

private val ANSI_OSC = Regex("\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)")
private val ANSI_CSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
private val ANSI_ESC = Regex("\u001B[@-Z\\\\-_]")

/** 终端输出净化: 去 ANSI/OSC、折叠 \r 覆写只留最终态、去退格与响铃、压缩连续空行 */
internal fun cleanTerm(raw: String): String {
    if (raw.isEmpty()) return raw
    val s = raw.replace(ANSI_OSC, "").replace(ANSI_CSI, "").replace(ANSI_ESC, "")
        .replace("\u0008", "").replace("\u0007", "").replace("\r\n", "\n")
    val sb = StringBuilder(s.length)
    var blankRun = 0
    for (line in s.split('\n')) {
        val cut = line.lastIndexOf('\r')
        val l = (if (cut >= 0) line.substring(cut + 1) else line).trimEnd()
        if (l.isEmpty()) {
            blankRun++
            if (blankRun > 1) continue
        } else blankRun = 0
        sb.append(l).append('\n')
    }
    return sb.toString().trimEnd()
}

/** 行区间 "12-40" / "12" / "12,40" → 带行号片段; 无效返回空 */
@Suppress("ReturnCount")
internal fun sliceLines(text: String, range: String): String {
    val m = Regex("^\\s*(\\d+)\\s*(?:[-~,]\\s*(\\d+))?\\s*$").find(range) ?: return ""
    val a = m.groupValues[1].toIntOrNull() ?: return ""
    val b = m.groupValues[2].toIntOrNull() ?: (a + DEFAULT_RANGE_LINES - 1)
    if (a < 1 || b < a) return ""
    val all = text.split('\n')
    if (a > all.size) return ""
    val hi = b.coerceAtMost(all.size)
    return (a..hi).joinToString("\n") { "$it: " + all[it - 1] }
}

/** 正则过滤并附上下文; 返回 (文本, 命中数); 正则非法时命中数 = -1 */
@Suppress("ReturnCount")
internal fun grepLines(text: String, pattern: String, ctx: Int): Pair<String, Int> {
    val re = try { Regex(pattern, RegexOption.IGNORE_CASE) } catch (_: Exception) { return Pair("", -1) }
    val all = text.split('\n')
    val hits = ArrayList<Int>()
    for (i in all.indices) if (re.containsMatchIn(all[i])) hits.add(i)
    if (hits.isEmpty()) return Pair("", 0)
    val cap = GREP_MAX_HITS
    val shown = if (hits.size > cap) hits.take(cap) else hits
    val ranges = ArrayList<IntRange>()
    for (h in shown) {
        val st = (h - ctx).coerceAtLeast(0)
        val en = (h + ctx).coerceAtMost(all.size - 1)
        if (ranges.isNotEmpty() && st <= ranges.last().last + 1) {
            val p = ranges.removeAt(ranges.size - 1)
            ranges.add(p.first..maxOf(p.last, en))
        } else ranges.add(st..en)
    }
    val sb = StringBuilder()
    for (r in ranges) for (i in r) sb.append(i + 1).append(": ").append(all[i]).append('\n')
    val tail = if (hits.size > cap) "\n... 命中 " + hits.size + " 处，仅显示前 " + cap + " 处，请加更精确的关键字 ...\n" else ""
    return Pair(sb.toString().trimEnd() + tail, hits.size)
}

/** 长输出按行保留头 25 / 尾 15 行, 中间给行数提示与取片建议(替代原字符对半截断) */
internal fun clip(text: String, cachedRef: String? = null): String {
    val maxChars = CLIP_MAX_CHARS
    if (text.length <= maxChars) return text
    val all = text.split('\n')
    val headN = CLIP_HEAD
    val tailN = CLIP_TAIL
    val skipped = (all.size - headN - tailN).coerceAtLeast(0)
    val headPart = all.take(headN).joinToString("\n")
    val tailPart = all.takeLast(tailN).joinToString("\n")
    val hint = if (cachedRef != null) {
        "完整输出已缓存(" + cachedRef + "), 用 file read 的 offset/lines/grep 取片, 不要重跑命令"
    } else {
        "可用 lines=\"a-b\" 或 grep=\"关键字\" 精确取片(会重跑命令)；输出稳定的话建议先重定向到文件, 再用 file_read 按行读取"
    }
    return headPart + "\n... [共 " + all.size + " 行/" + text.length + " 字符，中间省略 " + skipped +
        " 行。" + hint + "] ...\n" + tailPart
}
