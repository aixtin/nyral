package io.github.aixtin.nyral.gate

import android.content.Context
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.tasks.TimerTaskActivity
import io.github.aixtin.nyral.tools.SshTools
import io.github.aixtin.nyral.tools.ToolExecutor
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.bubble

/**
 * 安全管理开关 v3(2026-10-04 三档门禁):
 * - danger_mode: strict(严格: 每次确认, 禁用窗口期) / auto(自动: 高危确认+窗口期复用, 默认) / off(放行: 关闭门禁)
 * - 兼容旧布尔 danger_confirm: true→auto, false→off
 * - 风险分级 RiskLevel 预留: 自动档内先两级(HIGH/CRITICAL 确认, MEDIUM/LOW 自动放行)
 * - 票据窗口期: auto 档保留(5 分钟同参数复用); strict 档禁用(每次确认)
 */
object SecurityConfig {
    private const val PREFS = "nyral_security"
    private const val KEY_DANGER_MODE = "danger_mode"
    private const val KEY_ROOT_GRANT = "root_auto_grant"

    /** 档位变化监听: 设置页/首屏卡片/底栏弹窗任一处改档后, 统一刷新其它入口的显示 */
    private val modeListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun addModeListener(l: (String) -> Unit) {
        modeListeners.addIfAbsent(l)
    }

    fun removeModeListener(l: (String) -> Unit) {
        modeListeners.remove(l)
    }

    enum class RiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

    fun dangerMode(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DANGER_MODE, "auto") ?: "auto"

    fun setDangerMode(ctx: Context, mode: String) {
        val m = when (mode.trim()) {
            "strict", "auto", "off" -> mode.trim()
            else -> "auto"
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DANGER_MODE, m).apply()
        modeListeners.forEach { it(m) }
    }

    /** 兼容旧布尔: true→auto(开启确认), false→off(关闭) */
    fun dangerConfirm(ctx: Context): Boolean = dangerMode(ctx) != "off"

    fun setDangerConfirm(ctx: Context, on: Boolean) {
        setDangerMode(ctx, if (on) "auto" else "off")
    }

    fun rootAutoGrant(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ROOT_GRANT, false)

    fun setRootAutoGrant(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ROOT_GRANT, on).apply()
    }

    // ===== 风险分级(自动档内两级, 预留多级扩展) =====
    private val CRITICAL_TOOLS = setOf("security_set")
    private val HIGH_TOOLS = setOf(
        "ssh_run", "ssh_run:add_config", "sh_run", "js_run", "browser_eval", "web:download",
        "file:write", "file:upload", "workdir:write",
        "browser:click", "browser:type", "browser:upload", "browser:clear_cache", "browser:save_cookies",
        "browser:webmcp_call", // 页面工具用登录态执行, 与点击同级 HIGH(2026-12-26)
        "app:click", "app:text", "app:tap", "app:launch",
        "gen_image"
    )

    // ===== 能力预授权目录(2026-10-13, 自 TimerTaskActivity 上移共享) =====
    /** 危险工具 key -> 展示名; 与 ToolExecutor 危险工具名单一致, 任务静默执行命中即放行 */
    val ALLOW_CATALOG: Map<String, String> = linkedMapOf(
        "ssh_run" to "SSH 远程执行命令",
        "ssh_run:add_config" to "写入 SSH 配置",
        "sh_run" to "本地 Shell 执行(含 Termux)",
        "js_run" to "JS 代码执行",
        "web:download" to "下载网页文件",
        "file:write" to "写入本地文件",
        "file:upload" to "上传文件到远程",
        "workdir:write" to "写入工作目录",
        "browser:click" to "浏览器点击",
        "browser:type" to "浏览器输入",
        "browser:upload" to "浏览器上传",
        "browser:clear_cache" to "浏览器清缓存",
        "browser:save_cookies" to "浏览器存Cookie",
        "browser:webmcp_call" to "浏览器调页面工具(WebMCP)",
        "app:click" to "App 点击",
        "app:text" to "App 输入",
        "app:tap" to "App 轻点",
        "app:launch" to "App 启动",
        "security_set" to "安全设置变更",
        "gen_image" to "AI 生图(按张计费)"
    )

    /** 旧授权 key 归一(2026-11-11 工具精简): 逻辑工具改复合 key 后, 旧任务库/旧调用沿用旧名 */
    fun normalizeAllowKey(k: String): String = when (val t = k.trim()) {
        "web_download" -> "web:download"
        "ssh_config_add" -> "ssh_run:add_config"
        else -> t
    }

    /**
     * 风险分级: 先做旧名归一(2026-11-11), 保证模型/旧记忆沿用旧工具名(web_download、
     * ssh_config_add)时仍判 HIGH, 不能靠改名绕过确认门禁。裸工具名(browser/app/file/workdir)
     * 归一后仍是裸名 → MEDIUM, auto 档只读动作不弹确认的既有设计不受影响。
     */
    fun riskOf(name: String): RiskLevel = when (val n = normalizeAllowKey(name)) {
        in CRITICAL_TOOLS -> RiskLevel.CRITICAL
        in HIGH_TOOLS -> RiskLevel.HIGH
        else -> if (n.startsWith("mcp:")) RiskLevel.HIGH else RiskLevel.MEDIUM
    }

    /**
     * 2026-12-04: ssh_run 只读查询免确认(auto 档)。
     * 全部满足才放行: action=exec; 命令按 ; && || | 换行 分段后每段首词在白名单;
     * 整串不含重定向/命令替换(> < ` $( ${); sed 必须带 -n 且不含 -i; find 禁 -delete/-exec/-ok。
     * 写操作、未知命令、拼接式危险写法仍按原判定弹确认; strict 档不受影响(每次确认)。
     */
    private val SSH_RO_COMMANDS = setOf(
        "grep", "egrep", "fgrep", "rg", "head", "tail", "wc", "cat", "ls", "stat",
        "du", "df", "ps", "dmesg", "journalctl", "cut", "sort", "uniq", "tr", "nl",
        "file", "date", "whoami", "id", "pwd", "uname", "hostname", "uptime", "free",
        "which", "echo", "seq", "sed", "find"
    )

    internal fun isSshReadOnlyArg(name: String, arg: String): Boolean {
        if (name != "ssh_run") return false
        val t = arg.trim()
        val raw = if (t.startsWith("{")) sshExecCommand(t) else t
        return !raw.isNullOrBlank() && sshBodyIsReadOnly(stripConnPrefix(raw))
    }

    /** JSON 形态只接受 action=exec, 并抽出 command; add_config 等结构化动作返回 null */
    private fun sshExecCommand(json: String): String? {
        val j = try { org.json.JSONObject(json) } catch (_: Exception) { return null }
        val act = j.optString("action", "").trim()
        val cmd = j.optString("command", "").trim().ifEmpty { j.optString("cmd", "").trim() }
        return if (act.isEmpty() || act == "exec") cmd.ifEmpty { null } else null
    }

    /** 去掉 "连接名:" 前缀; 含空白/斜杠/引号的冒号前段不算连接名(如 https://...) */
    private fun stripConnPrefix(cmd: String): String {
        val i = cmd.indexOf(':')
        val head = if (i > 0) cmd.substring(0, i) else ""
        val looksLikeConn = head.isNotEmpty() &&
            head.none { it.isWhitespace() || it == '/' || it == '\'' || it == '"' }
        return if (looksLikeConn) cmd.substring(i + 1).trim() else cmd
    }

    private fun sshBodyIsReadOnly(body: String): Boolean {
        val plain = body.none { it == '>' || it == '<' || it == '`' } &&
            !body.contains("\$(") && !body.contains("\${")
        if (!plain) return false
        val segs = body.split(";", "&&", "||", "|", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        return segs.isNotEmpty() && segs.all { sshSegmentIsReadOnly(it) }
    }

    private fun sshSegmentIsReadOnly(seg: String): Boolean {
        val first = Regex("[ \t]+").split(seg).firstOrNull()?.substringAfterLast('/')?.trim().orEmpty()
        return first in SSH_RO_COMMANDS && sedIsSafe(first, seg) && findIsSafe(first, seg)
    }

    private fun sedIsSafe(first: String, seg: String): Boolean {
        if (first != "sed") return true
        return Regex("(^|\\s)-[a-zA-Z]*n").containsMatchIn(seg) &&
            !Regex("(^|\\s)-[a-zA-Z]*i").containsMatchIn(seg)
    }

    private fun findIsSafe(first: String, seg: String): Boolean {
        if (first != "find") return true
        return !Regex("\\s-(delete|exec|execdir|ok|okdir|fprint|fprintf|fls)\\b").containsMatchIn(seg)
    }

    /** 门禁决策: 是否需要使用者确认(off→不; strict→总是; auto→无票则高危确认, 低危自动放行) */
    fun needsConfirm(ctx: Context, name: String, arg: String): Boolean = when (dangerMode(ctx)) {
        "off" -> false
        "strict" -> true
        // 2026-12-04: ssh_run 只读查询免确认(auto 档), 写操作/未知写法仍走原判定
        else -> !hasTicket(ctx, name, arg) && !isSshReadOnlyArg(name, arg) && riskOf(name) >= RiskLevel.HIGH
    }

    fun modeText(ctx: Context, m: String): String = when (m) {
        "strict" -> ctx.getString(R.string.gate_mode_short_strict)
        "auto" -> ctx.getString(R.string.gate_mode_short_auto)
        "off" -> ctx.getString(R.string.gate_mode_short_off)
        else -> ctx.getString(R.string.gate_mode_short_unknown)
    }

    /** security_set 工具入口: JSON {danger_mode?, danger_confirm?, root_auto_grant?, ssh_trust?} */
    fun set(context: Context, argRaw: String): String {
        val j = try { org.json.JSONObject(argRaw.trim()) } catch (e: Exception) { return "参数格式错误(需 JSON)" }
        val sb = StringBuilder()
        if (j.has("danger_mode")) {
            val m = j.optString("danger_mode").trim()
            setDangerMode(context, m)
            sb.append("危险门禁模式: ").append(modeText(context, dangerMode(context))).append("\n")
        }
        if (j.has("danger_confirm")) {
            val v = j.optBoolean("danger_confirm")
            setDangerConfirm(context, v)
            sb.append("危险操作确认门禁: ").append(if (v) "已开启(auto)" else "已关闭(off, 不推荐)").append("\n")
        }
        if (j.has("root_auto_grant")) {
            val v = j.optBoolean("root_auto_grant")
            setRootAutoGrant(context, v)
            sb.append("root静默自动补权: ").append(if (v) "已开启(注意: 有root即静默补全特殊权限)" else "已关闭(默认, 走手动授权)").append("\n")
        }
        if (j.has("ssh_trust")) {
            val host = j.optString("ssh_trust").trim()
            if (host.isEmpty()) sb.append("ssh_trust 需指定连接名/主机标识\n")
            else sb.append("SSH主机信任: ").append(SshTools.trustHost(context, host)).append("\n")
        }
        return sb.toString().ifEmpty { "security_set 需指定至少一项: danger_mode / danger_confirm / root_auto_grant / ssh_trust" }
    }

    // ===== 票据 + 审计(v2 保留) =====
    private val tickets = java.util.concurrent.ConcurrentHashMap<String, Long>() // key -> expireAtMs
    private const val TICKET_TTL_MS = 5 * 60 * 1000L
    private const val AUDIT_FILE = "nyral_security_audit.log"

    private fun ticketKey(name: String, arg: String): String = "$name|${sha256(name, arg)}"

    private fun sha256(name: String, arg: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val d = md.digest("$name\n$arg".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    /** 使用者允许后签发窗口期票据(5分钟有效, 绑定工具+参数) */
    fun grantTicket(name: String, arg: String) {
        tickets[ticketKey(name, arg)] = System.currentTimeMillis() + TICKET_TTL_MS
    }

    /** 门禁放行前检查票据(窗口期复用, 不消耗); strict 档禁用(每次确认) */
    fun hasTicket(ctx: Context, name: String, arg: String): Boolean {
        if (dangerMode(ctx) == "strict") return false
        val exp = tickets[ticketKey(name, arg)] ?: return false
        return exp > System.currentTimeMillis()
    }

    /** 窗口期复用校验(v2 兼容): 存在且未过期即放行, 不删除票据; strict 档禁用 */
    fun validateTicket(ctx: Context, name: String, arg: String): Boolean {
        if (dangerMode(ctx) == "strict") return false
        val exp = tickets[ticketKey(name, arg)] ?: return false
        return exp > System.currentTimeMillis()
    }

    /** 审计日志: 追加到 filesDir/nyral_security_audit.log (JSON 行) */
    fun audit(ctx: Context, name: String, arg: String, approvedBy: String, channel: String = "bubble") {
        try {
            val f = java.io.File(ctx.filesDir, AUDIT_FILE)
            val line = org.json.JSONObject()
                .put("ts", System.currentTimeMillis())
                .put("tool", name)
                .put("argHash", sha256(name, arg).take(12))
                .put("arg", maskAuditArg(arg))
                .put("approvedBy", approvedBy)
                .put("channel", channel)
                .toString() + "\n"
            f.appendText(line)
        } catch (e: Exception) { /* 审计失败不阻塞主流程 */ }
    }

    /** 审计参数脱敏(2026-10-20 M3 修复): 掩码疑似凭据/私钥/IP/长串, 保留结构摘要 */
    private fun maskAuditArg(arg: String): String {
        var out = arg.take(200)
        out = Regex("(?i)(ghp_[A-Za-z0-9]{6,}|glpat_[A-Za-z0-9_-]{6,}|gho_[A-Za-z0-9]{6,}|github_pat_[A-Za-z0-9_]{6,}|droid-[A-Za-z0-9]{6,})")
            .replace(out) { it.value.take(8) + "***" }
        out = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----.*").replace(out) { "-----BEGIN PRIVATE KEY-----***已脱敏***" }
        out = Regex("(?i)((?:password|passwd|token|secret|api[_-]?key|access[_-]?token|auth[_-]?token)\\s*[=:]\\s*)([^,\\s\"']+)")
            .replace(out) { "${it.groupValues[1]}***" }
        out = Regex("\\b(\\d{1,3}(?:\\.\\d{1,3}){2})\\.\\d{1,3}\\b").replace(out) { "${it.groupValues[1]}.***" }
        out = Regex("(?<![A-Za-z0-9])[A-Za-z0-9_-]{16,}(?![A-Za-z0-9])").replace(out) { it.value.take(8) + "***" }
        return out
    }

    /** 审计文件路径(供审计页/导出查看) */
    fun auditFile(ctx: Context): java.io.File = java.io.File(ctx.filesDir, AUDIT_FILE)
}
