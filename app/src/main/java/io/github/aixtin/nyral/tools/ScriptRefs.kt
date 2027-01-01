package io.github.aixtin.nyral.tools

import android.content.Context
import java.io.File
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R

/**
 * 命令里引用的脚本文件(2026-12-21): 模型实证了把被拦命令写进 py.sh 再 `sh py.sh`
 * 就能绕过危险拦截, 确认框也只看见文件名。这层把常见形态里被执行的脚本文件认出来,
 * 让黑名单连文件内容一起过、确认框把内容亮给使用者。
 *
 * 认的形态: sh/bash/zsh/dash/ksh [选项] 文件、. 文件、source 文件、python3/node/perl/ruby/php 文件、
 * ./文件 与 /路径/文件 直接执行、sh < 文件、exec/command/env 前缀、cd 目录 && 后面的相对路径、
 * F=路径; sh $F 这类简单赋值。脚本里再引用脚本跟两层。
 *
 * 认不全是必然的(shell 是图灵完备的): 下载完现跑、变量拼路径、eval 拼字符串都追不到。
 * 所以这层定位是堵住日常形态 + 让确认框诚实, 不是号称无漏; 真正的闸仍是使用者确认。
 * 读不到的文件不硬拦: 这条命令里现写的(heredoc, 内容就在命令文本里、已经过筛)、
 * Termux 私有目录 ~/x.sh(Nyral 读不到属正常)都会读不到, 硬拦会把正常活儿逼向更隐蔽的写法。
 * 读不到就在确认框明确标「内容没读到, 你批的是一个没看过内容的文件」, 决定权交使用者。
 */
internal object ScriptRefs {
    /** 一条命令最多追几个文件、每个最多读多少: 防确认框/内存被超大文件撑爆 */
    private const val MAX_FILES = 8
    private const val MAX_DEPTH = 2
    private const val MAX_READ = 256 * 1024
    /** 确认框每个文件最多亮多少字符(头尾各一半, 注明总长) */
    private const val SHOW_CHARS = 4000

    private val SHELLS = setOf("sh", "bash", "zsh", "dash", "ksh", "ash")
    private val INTERPRETERS = SHELLS + setOf(
        "python", "python2", "python3", "node", "nodejs", "perl", "ruby", "php", "lua")
    /** 解释器带这些选项时后面是内联代码不是文件(python -c / node -e / perl -e), 内联代码已在命令文本里过筛 */
    private val INLINE_OPTS = setOf("-c", "-e", "-m", "-")
    private val WORK = "/storage/emulated/0/Download/Nyral_work"
    private const val TERMUX_HOME = "/data/data/com.termux/files/home"
    private const val TERMUX_PREFIX = "/data/data/com.termux/files/usr"

    /** 没读到的原因只记种类, 话到确认框再按界面语言说——这层不该决定使用者看哪种语言。 */
    internal enum class Why { VARIABLE, BINARY, NO_PERMISSION, PRIVATE, MISSING }

    /** 一个被引用脚本的解析结果。content=null 就是没读到, why 说清是哪种没读到。 */
    internal data class Ref(val path: String, val content: String?, val why: Why? = null,
                            val clipped: Boolean = false)

    /**
     * 从命令里找出被执行的脚本文件并尽量读出内容。
     * termux=true 时 ~ 与 $HOME 按 Termux 的 home 解, 相对路径先按共享工作目录找(两条通道的落点都在那一带)。
     */
    internal fun collect(script: String, termux: Boolean): List<Ref> {
        val out = mutableListOf<Ref>()
        val seen = mutableSetOf<String>()
        fun walk(text: String, depth: Int) {
            for (written in referencedPaths(text)) {
                if (out.size >= MAX_FILES) return
                val ref = resolve(written, termux)
                if (!seen.add(ref.path)) continue
                out.add(ref)
                // 脚本里再跑脚本: 跟进去, 但只跟两层、总共八个, 免得循环引用转圈
                if (depth < MAX_DEPTH && ref.content != null) walk(ref.content, depth + 1)
            }
        }
        walk(script, 0)
        return out
    }

    /** 确认框要亮的那一段: 没引用脚本返回空串, 有就逐个亮内容或标明没读到。 */
    internal fun displaySection(c: Context, refs: List<Ref>): String {
        if (refs.isEmpty()) return ""
        val sb = StringBuilder()
        for (r in refs) {
            sb.append(c.getString(R.string.sec_script_head, r.path))
            val body = r.content
            if (body == null) {
                val why = c.getString(when (r.why) {
                    Why.VARIABLE -> R.string.sec_script_why_variable
                    Why.BINARY -> R.string.sec_script_why_binary
                    Why.NO_PERMISSION -> R.string.sec_script_why_permission
                    Why.PRIVATE -> R.string.sec_script_why_private
                    else -> R.string.sec_script_why_missing
                })
                sb.append(c.getString(R.string.sec_script_unread, why))
            } else if (body.length <= SHOW_CHARS) {
                sb.append(body.trimEnd('\n'))
                if (r.clipped) sb.append(c.getString(R.string.sec_script_clipped))
            } else {
                sb.append(body.take(SHOW_CHARS / 2))
                    .append(c.getString(R.string.sec_script_truncated, body.length))
                    .append(body.takeLast(SHOW_CHARS / 2).trimEnd('\n'))
                if (r.clipped) sb.append(c.getString(R.string.sec_script_clipped))
            }
        }
        return sb.toString()
    }

    // ---------- 路径解析 ----------

    private fun resolve(written: String, termux: Boolean): Ref {
        var p = written.trim()
        p = when {
            p == "~" || p.startsWith("~/") ->
                (if (termux) TERMUX_HOME else "~") + p.drop(1)
            p.startsWith("\$HOME/") -> (if (termux) TERMUX_HOME else "\$HOME") + p.drop(5)
            p.startsWith("\${HOME}/") -> (if (termux) TERMUX_HOME else "\$HOME") + p.drop(7)
            p.startsWith("\$PREFIX/") -> TERMUX_PREFIX + p.drop(7)
            p.startsWith("/sdcard/") -> "/storage/emulated/0/" + p.drop(8)
            p.startsWith("/storage/self/primary/") -> "/storage/emulated/0/" + p.drop(22)
            else -> p
        }
        if (p.contains('$') || p.startsWith("~"))
            return Ref(p, null, Why.VARIABLE)
        val candidates = if (p.startsWith("/")) listOf(p)
            else listOf("$WORK/$p", "/storage/emulated/0/$p", "/$p")
        for (cand in candidates) {
            val f = File(cand)
            if (!f.isFile) continue
            return try {
                val bytes = f.inputStream().use { it.readNBytesCompat(MAX_READ + 1) }
                if (bytes.any { it.toInt() == 0 }) Ref(cand, null, Why.BINARY)
                else Ref(cand, String(bytes.take(MAX_READ).toByteArray(), Charsets.UTF_8),
                    clipped = bytes.size > MAX_READ)
            } catch (e: Exception) {
                Ref(cand, null, Why.NO_PERMISSION)
            }
        }
        val shown = candidates.first()
        // Termux 私有目录从外面连存在与否都看不出来, 说法要跟「不存在」分开
        val why = if (shown.startsWith("/data/data/com.termux/") || shown.startsWith("/data/user/"))
            Why.PRIVATE else Why.MISSING
        return Ref(shown, null, why)
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val buf = ByteArray(n); var got = 0
        while (got < n) { val r = read(buf, got, n - got); if (r < 0) break; got += r }
        return buf.copyOf(got)
    }

    // ---------- 命令词法 ----------

    /** 一段命令的词表 + 重定向输入(sh < file 里的 file) */
    private class Seg(val words: List<String>, val stdinFile: String?)

    /**
     * 找出命令文本里被当脚本执行的路径(原文写法, cd 过的相对路径已拼上目录)。
     * 纯函数方便单测: 不碰文件系统, 存在与否由 resolve 管。
     */
    internal fun referencedPaths(script: String): List<String> {
        val found = mutableListOf<String>()
        val vars = mutableMapOf<String, String>()
        var cwd: String? = null
        fun expand(w: String): String {
            // 简单变量: $F / ${F} / $F/x.sh, 只认前面真赋过值的
            val m = Regex("""\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?""").find(w) ?: return w
            val v = vars[m.groupValues[1]] ?: return w
            return w.substring(0, m.range.first) + v + w.substring(m.range.last + 1)
        }
        fun add(w0: String) {
            var w = expand(w0)
            if (w.isBlank() || w == "-" || w.startsWith("/dev/")) return
            // cd 过之后相对路径拼目录, 不然 resolve 会按工作目录找错文件
            val c = cwd
            if (c != null && !w.startsWith("/") && !w.startsWith("~") && !w.startsWith("$"))
                w = c.trimEnd('/') + "/" + w.removePrefix("./")
            if (w !in found) found.add(w)
        }
        for (seg in segments(script)) {
            val words = seg.words
            if (words.isEmpty()) continue
            // 赋值段: F=/path/x.sh(可带 export/local), 记下来供后面 $F 用
            var i = 0
            if (words[0] in setOf("export", "local", "declare", "readonly")) i = 1
            while (i < words.size) {
                val m = Regex("""^([A-Za-z_][A-Za-z0-9_]*)=(.+)$""").find(words[i]) ?: break
                vars[m.groupValues[1]] = expand(m.groupValues[2]); i++
            }
            if (i >= words.size) continue
            // 跳过不改变「跑什么」的前缀
            while (i < words.size && words[i].substringAfterLast('/') in
                setOf("exec", "command", "nohup", "setsid", "time", "sudo", "do", "then", "else", "!", "{")) i++
            if (i < words.size && words[i].substringAfterLast('/') == "timeout") {
                i++
                while (i < words.size && words[i].startsWith("-")) i++
                if (i < words.size) i++  // 时长
            }
            if (i < words.size && words[i].substringAfterLast('/') == "env") {
                i++
                while (i < words.size && (words[i].startsWith("-") || Regex("""^[A-Za-z_][A-Za-z0-9_]*=""").containsMatchIn(words[i]))) i++
            }
            if (i >= words.size) continue
            val head = words[i]
            val name = head.substringAfterLast('/')
            when {
                name == "cd" -> words.getOrNull(i + 1)?.takeIf { !it.startsWith("-") }?.let {
                    val d = expand(it)
                    cwd = if (d.startsWith("/") || d.startsWith("~") || d.startsWith("$")) d
                        else (cwd?.trimEnd('/') ?: WORK) + "/" + d.removePrefix("./")
                }
                name == "." || name == "source" -> words.getOrNull(i + 1)?.let { add(it) }
                // su -c "sh x.sh": 内层命令是一个词, 递归拆
                name == "su" -> {
                    val cIdx = words.indexOf("-c")
                    if (cIdx >= 0) words.getOrNull(cIdx + 1)?.let { inner ->
                        referencedPaths(inner).forEach { add(it) }
                    }
                }
                name in INTERPRETERS || Regex("""^python\d+(\.\d+)?$""").matches(name) -> {
                    // sh < file: 文件在重定向里
                    seg.stdinFile?.let { add(it) }
                    var j = i + 1; var inline = false
                    while (j < words.size) {
                        val w = words[j]
                        when {
                            w == "--" -> { j++; break }
                            w in INLINE_OPTS -> { inline = true; break }
                            // -c/-e 粘连或组合选项里带 c/e: 内联代码, 不是文件
                            w.startsWith("-") && w.length > 1 && !w.startsWith("--") &&
                                (name in SHELLS && 'c' in w.drop(1)) -> { inline = true; break }
                            w.startsWith("-") && w.length > 1 -> j++  // -x/-u/-l/-B 这类开关
                            else -> break
                        }
                    }
                    if (!inline) words.getOrNull(j)?.let { add(it) }
                    // sh -c "sh /path/x.sh": 内联代码里再跑的文件也要追
                    else if (name in SHELLS) words.getOrNull(j + 1)?.let { inner ->
                        referencedPaths(inner).forEach { add(it) }
                    }
                }
                // ./x.sh、../x、/path/x.sh 直接执行: 命令位带斜杠就当脚本/程序文件
                head.contains('/') && !head.startsWith("/dev/") -> add(head)
                // $F 直接执行(前面赋过路径)
                head.startsWith("$") && expand(head) != head -> add(head)
            }
        }
        return found
    }

    /**
     * 按 shell 分隔符切段并分词, 认引号: 引号里的 ; | 空格不算分隔。
     * 注释行(# 开头)整行跳过; heredoc 正文不特殊处理——正文里的危险词本就该过筛,
     * 正文里长得像 `sh x` 的行最多多追一个文件, 宁可多亮不可漏亮。
     */
    private fun segments(script: String): List<Seg> {
        val segs = mutableListOf<Seg>()
        var words = mutableListOf<String>()
        var stdin: String? = null
        val cur = StringBuilder()
        var hasCur = false
        var pendingStdin = false
        fun endWord() {
            if (!hasCur) return
            val w = cur.toString(); cur.clear(); hasCur = false
            if (pendingStdin) { stdin = w; pendingStdin = false } else words.add(w)
        }
        fun endSeg() {
            endWord()
            if (words.isNotEmpty() || stdin != null) segs.add(Seg(words, stdin))
            words = mutableListOf(); stdin = null; pendingStdin = false
        }
        var i = 0
        var lineStart = true
        while (i < script.length) {
            val ch = script[i]
            when {
                lineStart && ch == '#' -> { while (i < script.length && script[i] != '\n') i++; continue }
                ch == '\'' || ch == '"' -> {
                    hasCur = true; lineStart = false; i++
                    while (i < script.length && script[i] != ch) {
                        if (ch == '"' && script[i] == '\\' && i + 1 < script.length) { cur.append(script[i + 1]); i += 2 }
                        else { cur.append(script[i]); i++ }
                    }
                    i++  // 收尾引号
                }
                ch == '\\' && i + 1 < script.length -> {
                    if (script[i + 1] != '\n') { cur.append(script[i + 1]); hasCur = true }
                    lineStart = false; i += 2
                }
                ch == '\n' || ch == ';' -> { endSeg(); lineStart = true; i++ }
                ch == '|' || ch == '&' -> { endSeg(); lineStart = false; i++; if (i < script.length && script[i] == ch) i++ }
                ch == '(' || ch == ')' -> { endSeg(); lineStart = false; i++ }
                ch == '<' -> {
                    endWord(); lineStart = false; i++
                    // << 是 heredoc 不是读文件, 跳过第二个 < 和它后面的结束词由分词自然处理
                    if (i < script.length && script[i] == '<') { i++; if (i < script.length && script[i] == '<') i++ }
                    else pendingStdin = true
                }
                ch == '>' -> { endWord(); lineStart = false; i++; if (i < script.length && script[i] == '>') i++
                    // 输出重定向的目标不是脚本: 用一个占位词吃掉它, 免得它被当参数误认
                    while (i < script.length && script[i] == ' ') i++
                    while (i < script.length && !script[i].isWhitespace() && script[i] !in ";|&()<>") i++
                }
                ch.isWhitespace() -> { endWord(); i++ }
                else -> { cur.append(ch); hasCur = true; lineStart = false; i++ }
            }
        }
        endSeg()
        return segs
    }
}
