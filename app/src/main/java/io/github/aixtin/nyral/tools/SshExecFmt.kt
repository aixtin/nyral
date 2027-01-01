package io.github.aixtin.nyral.tools

import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all

/** SshTools 输出组: 失败分类、输出缓存与文本裁剪(与执行组分开, 同包)。 */

/** 2026-12-04: 失败原因码, 供模型判断"为什么断了"而不靠猜 */
private val SSH_AUTH_HINTS = listOf("auth fail", "userauth", "auth cancel", "privatekey", "password")
private val SSH_HOST_HINTS = listOf(
    "unknownhost", "unknown host", "connection refused", "no route", "timed out", "connect failed"
)

internal fun classifySshFailure(e: Throwable): String {
    val msg = (e.message ?: "").lowercase()
    return when {
        SSH_AUTH_HINTS.any { msg.contains(it) } -> "auth"
        msg.contains("unknownhostkey") -> "hostkey"
        SSH_HOST_HINTS.any { msg.contains(it) } -> "host"
        else -> "connect"
    }
}

internal fun sshExecCause(exit: Int, timedOut: Boolean): String = when {
    timedOut -> "timeout"
    exit > 0 -> "remote_rc"
    else -> ""
}

/** 只有未被 grep/lines 定位过、且输出够大的正常结果才落缓存 */
internal fun shouldCacheExec(r: ExecResult, grep: String?, lines: String?): Boolean =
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
internal fun pruneExecCache(dir: java.io.File) {
    val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
    val now = System.currentTimeMillis()
    files.forEachIndexed { i, f ->
        if (i >= EXEC_CACHE_MAX_FILES || now - f.lastModified() > EXEC_CACHE_TTL_MS) f.delete()
    }
}

internal fun diagHint(cause: String): String = when (cause) {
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
