package io.github.aixtin.nyral.tools

import android.content.Context
import org.json.JSONObject
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.KNOWN_TEXT_EXTS
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.update.markdown

/**
 * WorkTools: 手机本地工作目录(Download/Nyral_work/)的文本读写工具。
 * 用途: AI 从服务器拉文件 -> 本地查看/修改 -> 传回, 绕开 SSH 命令行嵌套转义。
 * 非文本文件请用 ssh_download / web_download 落盘, 不要用本工具读。
 */
@Suppress("TooManyFunctions") // 工作目录读写工具聚合
object WorkTools {

    private const val MAX_READ_CHARS = 200000  // 单次最多返回 20 万字符, 防刷屏

    /** 列工作目录文件; subdir 可填工作目录内任意相对子目录(diary/works/…), 围栏见 WorkDir.normalizeSubDir */
    fun list(context: Context, arg: String = ""): String {
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        val r = WorkDir.list(context, sub)
        // 没所有文件访问时分不清真空和看不见, 不许报空糊弄
        return if (!WorkDir.hasBroadFileAccess() && WorkDir.entries(context, sub).isEmpty())
            r + "\n注意：当前没有「所有文件访问」权限，别的应用放进来的文件对 Nyral 不可见，" +
                "所以不能断定文件夹是空的。缺的权限是「所有文件访问」，使用者打开后重新列。"
        else r
    }

    /**
     * 读不到时的回报：没「所有文件访问」时，别的应用放进工作目录的文件对 Nyral 不可见，
     * 只报"不存在"会让模型瞎猜。点名缺哪个权限、去哪开，开完继续（干活时才要权限）。
     */
    private fun notFoundNote(name: String): String =
        if (!WorkDir.hasBroadFileAccess())
            "错误: 工作目录里读不到该文件: $name。注意：当前没有「所有文件访问」权限，" +
                "别的应用或使用者手动放进 Download/Nyral_work/ 的文件对 Nyral 不可见，看起来就像不存在。" +
                "请告诉使用者去「设置 → 权限管理 → 所有文件访问」打开，打开后告诉你继续；" +
                "不想开的话，让使用者把文件作为附件发进来，或确认文件名后用 workdir_list 看 Nyral 能看见哪些。"
        else "错误: 工作目录不存在该文件: $name (可用 workdir_list 查看)"

    private const val SUBDIR_ERR =
        "错误: subdir 只认工作目录内的相对子目录(如 diary、works、下载), 不填就是工作目录根; " +
            "不许 .. 穿越、绝对路径、反斜杠或隐藏目录"

    /** subdir 围栏: 空=根目录; 其余过 WorkDir.normalizeSubDir(2026-12-27 放开 works 等子目录, 此前只认 diary 与提示词打架) */
    private fun parseSubDir(arg: String): String? {
        val t = arg.trim()
        if (!t.startsWith("{")) return ""
        val v = try { JSONObject(t).optString("subdir") } catch (e: Exception) { "" }
        return WorkDir.normalizeSubDir(v)
    }

    /**
     * 读取工作目录文本文件内容
     * 参数: {"name":"文件名"}
     */
    fun read(context: Context, arg: String): String {
        val name = parseName(arg)
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        if (name.isEmpty()) return "错误: 缺少 name(文件名), 如 {\"name\":\"a.txt\"}"
        if (WorkDir.isSensitiveName(name))
            return "错误: 安全拦截 — 敏感凭据文件($name)禁止 AI 读取, 如需访问请由使用者在手机端手动操作"
        val bytes = WorkDir.read(context, name, sub)
            ?: return notFoundNote(name)
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return "错误: 文件不是有效的 UTF-8 文本: $name"
        }
        if (text.length > MAX_READ_CHARS) {
            return text.substring(0, MAX_READ_CHARS) + "\n...[已截断, 共 ${text.length} 字符]"
        }
        return text
    }

    /**
     * 写入工作目录文本文件(同名覆盖)
     * 参数: {"name":"文件名","content":"内容"}
     */
    fun write(context: Context, arg: String): String {
        val p = try { JSONObject(arg) } catch (e: Exception) { JSONObject() }
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        val rawName = p.optString("name").trim()
        val content = p.optString("content", "")
        if (rawName.isEmpty()) return "错误: 缺少 name(文件名), 如 {\"name\":\"a.txt\",\"content\":\"...\"}"
        if (rawName.contains('/')) return "错误: 文件名不能含路径分隔符, 只能填文件名"
        if (content.length > 10 * 1024 * 1024) return "错误: 内容超过 10MB 上限"
        // 2026-11-13: 模型常把 name 传成 "早报-2026-11-13.md.txt"(在正确扩展名后又叠 .txt),
        // 落盘出现双后缀且与它自己回复的"已存档 xxx.md"不一致。这里做一次白名单纠正。
        val name = stripRedundantTxtSuffix(rawName)
        // fix(2026-11-15): 回报 MediaStore 里的真实 DISPLAY_NAME, 不再把期望名当结果回给模型,
        // 否则模型会照着写错的期望名去跟使用者说"已存为 xxx.md"(实际可能被补成 xxx.md.txt)
        val actual = WorkDir.writeNamed(context, name, content.toByteArray(Charsets.UTF_8), sub)
        return if (actual != null) {
            val fixNote = if (name != rawName) " (已纠正重复后缀, 请求名: $rawName)" else ""
            val nameNote = if (actual != name) " [落盘名已被系统调整为: $actual]" else ""
            "已写入: ${WorkDir.displaySubPath(sub)}$actual (${content.length} 字符)$fixNote$nameNote"
        } else "错误: 写入失败: $name"
    }

    /** 已知文本类扩展名: 出现 xxx.<ext>.txt 时判定为模型误叠后缀 */
    private val KNOWN_TEXT_EXTS = setOf(
        "md", "markdown", "html", "htm", "json", "kt", "java", "py", "css", "js",
        "ts", "csv", "yaml", "yml", "xml", "log", "sh", "txt", "ini", "toml"
    )

    /** 去掉多余的尾部 .txt: "早报-2026-11-13.md.txt" -> "早报-2026-11-13.md"; 非白名单原样返回 */
    internal fun stripRedundantTxtSuffix(name: String): String {
        if (!name.endsWith(".txt", ignoreCase = true)) return name
        val base = name.dropLast(4)
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return name
        return if (base.substring(dot + 1).lowercase() in KNOWN_TEXT_EXTS) base else name
    }

    /** 单文件内容搜索上限(超过跳过该文件, 防读大文件卡死) */
    private const val GREP_MAX_FILE_BYTES = 8 * 1024 * 1024
    /** 每个文件最多返回命中行数 */
    private const val GREP_MAX_HITS_PER_FILE = 30
    /** 最多扫描文件数(防工作目录文件过多超时) */
    private const val GREP_MAX_FILES = 200

    /**
     * 全文搜索工作目录文本文件(批量, 一次代替多次 workdir_read)
     * 参数: {"kw":"关键词","ext":"可选按扩展名过滤如 .kt","case":true}
     * 返回: 文件名:行号: 命中行(去首尾空白), 按文件分块
     */
    fun grep(context: Context, arg: String): String {
        val p = try { JSONObject(arg) } catch (e: Exception) { JSONObject() }
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        val kw = p.optString("kw").trim()
        val ext = p.optString("ext").trim().lowercase()
        val caseSensitive = p.optBoolean("case", false)
        if (kw.isEmpty()) return "错误: 缺少 kw(搜索关键词), 如 {\"kw\":\"TODO\"} 或 {\"kw\":\"fun main\",\"ext\":\".kt\"}"
        val files = WorkDir.entries(context, sub)
        if (files.isEmpty()) return emptyNote()
        val sb = StringBuilder()
        var scanned = 0
        var hitFiles = 0
        for (f in files) {
            if (scanned >= GREP_MAX_FILES) break
            if (ext.isNotEmpty() && !f.name.lowercase().endsWith(ext)) continue
            if (f.size > GREP_MAX_FILE_BYTES) continue
            if (WorkDir.isSensitiveName(f.name)) continue
            scanned++
            val bytes = WorkDir.read(context, f.name, sub) ?: continue
            val text = try { String(bytes, Charsets.UTF_8) } catch (e: Exception) { continue }
            val hits = ArrayList<Pair<Int, String>>()
            val lines = text.split("\n")
            for ((idx, line) in lines.withIndex()) {
                val found = if (caseSensitive) line.contains(kw) else line.contains(kw, ignoreCase = true)
                if (found) hits.add((idx + 1) to line.trim())
                if (hits.size >= GREP_MAX_HITS_PER_FILE) break
            }
            if (hits.isNotEmpty()) {
                hitFiles++
                sb.append("[${f.name}]\n")
                for ((ln, lineText) in hits) {
                    val show = if (lineText.length > 200) lineText.take(200) + "…" else lineText
                    sb.append("  $ln: $show\n")
                }
            }
        }
        return if (hitFiles == 0) "未找到包含「$kw」的文件(扫描 $scanned 个文件)"
        else "搜索「$kw」命中 $hitFiles 个文件:\n${sb.toString().trim()}"
    }

    /**
     * 读取工作目录文件头部 N 行/前 N 字符(批量查看, 代替全文 workdir_read 防上下文爆炸)
     * 参数: {"name":"文件名","lines":50} 或 {"name":"文件名","chars":3000}
     * 返回: 文件总行数/大小 + 头部内容
     */
    fun head(context: Context, arg: String): String {
        val p = try { JSONObject(arg) } catch (e: Exception) { JSONObject() }
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        val name = p.optString("name").trim()
        if (name.isEmpty()) return "错误: 缺少 name(文件名), 如 {\"name\":\"build.gradle\",\"lines\":50}"
        if (WorkDir.isSensitiveName(name))
            return "错误: 安全拦截 — 敏感凭据文件($name)禁止 AI 读取, 如需访问请由使用者在手机端手动操作"
        val bytes = WorkDir.read(context, name, sub)
            ?: return notFoundNote(name)
        val text = try { String(bytes, Charsets.UTF_8) } catch (e: Exception) {
            return "错误: 文件不是有效的 UTF-8 文本: $name"
        }
        val totalLines = text.count { it == '\n' } + (if (text.isEmpty()) 0 else 1)
        val lines = p.optInt("lines", -1)
        val chars = p.optInt("chars", -1)
        val body = when {
            lines > 0 -> {
                val head = text.split("\n").take(lines).joinToString("\n")
                "前 $lines 行:\n$head"
            }
            chars > 0 -> {
                val head = text.take(chars)
                "前 $chars 字符:\n$head"
            }
            else -> "错误: 需指定 lines(行数) 或 chars(字符数), 如 {\"name\":\"a.kt\",\"lines\":80}"
        }
        return "[$name] 共 $totalLines 行 / ${bytes.size} 字节\n$body"
    }

    /**
     * 工作目录统计概览(文件数/总大小/按扩展名分布), 扫描前先看全貌
     * 参数: 无
     */
    fun stats(context: Context, arg: String = ""): String {
        val sub = parseSubDir(arg) ?: return SUBDIR_ERR
        val files = WorkDir.entries(context, sub)
        if (files.isEmpty()) return emptyNote()
        val totalBytes = files.sumOf { it.size }
        val byExt = LinkedHashMap<String, Int>()
        for (f in files) {
            val dot = f.name.lastIndexOf('.')
            val ext = if (dot > 0 && dot < f.name.length - 1) f.name.substring(dot + 1).lowercase() else "(无扩展名)"
            byExt[ext] = (byExt[ext] ?: 0) + 1
        }
        val sizeStr = if (totalBytes >= 1024 * 1024) String.format("%.1fMB", totalBytes / 1024.0 / 1024.0)
            else if (totalBytes >= 1024) String.format("%.1fKB", totalBytes / 1024.0) else "${totalBytes}B"
        val dist = byExt.entries.joinToString(", ") { "${it.key}×${it.value}" }
        val where = if (sub.isEmpty()) "工作目录" else "工作目录 $sub/"
        return "$where 共 ${files.size} 个文件, 总大小 $sizeStr\n按类型: $dist"
    }

    private fun emptyNote(): String =
        if (!WorkDir.hasBroadFileAccess())
            "(看不到工作目录文件：当前没有「所有文件访问」权限，分不清真空还是不可见，" +
                "不要断定文件夹是空的。缺的权限是「所有文件访问」，使用者打开后重试。)"
        else "(工作目录为空)"

    private fun parseName(arg: String): String {
        val t = arg.trim()
        return if (t.startsWith("{")) {
            try { JSONObject(t).optString("name").trim() } catch (e: Exception) { "" }
        } else t
    }
}
