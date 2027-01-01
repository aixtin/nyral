package io.github.aixtin.nyral.tools

import android.content.Context
import org.json.JSONObject
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.browser.BrowserPage
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.MainActivity

/** open_browser 工具: 默认只把活页面挂成胶囊不盖聊天; show=true 才展开全屏层给使用者接管 */
internal fun ToolExecutor.openBrowser(argRaw: String): String {
    var url: String? = null
    // 默认不展开全屏(2026-12-27 atin 真机: 提示词说了她仍走老路, 靠自觉靠不住):
    // open 只把页面装进胶囊后台活着, 正文丢暗号卡给使用者看; 只有登录/验证码/
    // 要使用者亲手点输入时才 show=true 展开全屏层交接管。takeover/visible 同义兜底。
    var show = false
    var showReason = ""
    val t = argRaw.trim()
    if (t.startsWith("{")) {
        val json = try { org.json.JSONObject(t) } catch (e: Exception) { null }
        url = json?.optString("url")?.takeIf { it.isNotBlank() }
        show = json?.optBoolean("show", false) == true ||
            json?.optBoolean("takeover", false) == true ||
            json?.optBoolean("visible", false) == true
        showReason = json?.optString("show_reason")?.takeIf { it.isNotBlank() }
            ?: json?.optString("reason").orEmpty()
    } else if (t.isNotEmpty()) {
        url = t
    }
    // 空参数时返回当前状态, 不误开默认页
    if (url == null) return "请指定要打开的 URL 或搜索词"
    val cb = LocalEngine.onOpenBrowser
    if (cb == null) return "浏览器桥接未初始化"
    // 硬规矩(2026-12-27 atin 真机: 让她调用浏览器直接全屏拉起): show=true
    // 必须带合格理由(登录/验证码/扫码/接管/使用者明确要看), 无理由或
    // 理由不合格(截图/展示/看看页面都不算)一律降级胶囊, 回执明说。
    // 默认 open 只挂胶囊+正文丢暗号卡, 绝不直接全屏盖聊天。
    if (show && !browserShowAllowed(showReason)) {
        return "【已降级胶囊】show=true 没给合格理由(须 show_reason 写明登录/验证码/扫码/接管/使用者明确要看; 截图请用 offscreen, 给使用者看网页请丢暗号卡), 本次只挂胶囊不展开全屏。" + '\n' +
            cb(url, false, "")
    }
    return cb(url, show, showReason)
}

/** show=true 理由是否合格(纯函数, 单测钉死): 只认登录/验证码/扫码/接管/使用者明确要看 */
internal fun browserShowAllowed(reason: String): Boolean {
    val r = reason.trim().lowercase()
    if (r.isEmpty()) return false
    return listOf("登录", "验证码", "扫码", "接管", "亲手", "手动完成", "输入密码",
        "使用者要看", "使用者想看", "使用者明确", "使用者要求看", "用户要看", "用户想看",
        "login", "captcha", "takeover", "qr code").any { r.contains(it) }
}

/** browser_text 工具: 读取整页可见文字 */
internal fun ToolExecutor.browserText(): String {
    val cb = LocalEngine.onBrowserText ?: return "浏览器桥接未初始化"
    return cb()
}

/** browser_scroll 工具: 滚动浏览器页 */
internal fun ToolExecutor.browserScroll(argRaw: String): String {
    val delta = try { JSONObject(argRaw.trim()).optInt("delta", 0) } catch (e: Exception) { 0 }
    if (delta == 0) return "请指定非零 delta(像素, 正数向下/负数向上)"
    val cb = LocalEngine.onBrowserScroll ?: return "浏览器桥接未初始化"
    return cb(delta)
}

/** browser_scan 工具: 触发重扫并同步返回当前元素清单 */
internal fun ToolExecutor.browserScan(): String {
    val cb = LocalEngine.onBrowserScan ?: return "浏览器桥接未初始化"
    return cb()
}

/** browser_click 工具: 点击第 index 个元素 */
internal fun ToolExecutor.browserClick(argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { null }
    val idx = j?.optInt("index", -1) ?: -1
    if (idx < 0) {
        val text = j?.optString("text", "").orEmpty().trim()
        if (text.isEmpty()) return "请指定 index(来自 browser(action=scan) 结果)或 text(按文字匹配点击)"
        val cb = LocalEngine.onBrowserClickText ?: return "浏览器桥接未初始化"
        return cb(text)
    }
    val cb = LocalEngine.onBrowserClick ?: return "浏览器桥接未初始化"
    return cb(idx)
}

/** browser_type 工具: 向第 index 个元素输入文本 */
internal fun ToolExecutor.browserType(argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { return "参数格式错误" }
    val idx = j.optInt("index", -1); val text = j.optString("text", "")
    val cb = LocalEngine.onBrowserType ?: return "浏览器桥接未初始化"
    if (idx < 0) return "请指定 index(来自 browser(action=scan) 结果)"
    if (text.isBlank()) return "请指定要输入的 text"
    return cb(idx, text)
}

/** browser_upload 工具: 把工作目录文件注入浏览器页第 N 个 file input(配合 browser_scan 定位); 返回指令结果 */
internal fun ToolExecutor.browserUpload(context: Context, argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { return "参数格式错误" }
    val idx = j.optInt("index", 0)
    val local = j.optString("local", "").trim()
    if (local.isBlank()) return "请指定要上传的工作目录文件名(local)"
    if (!WorkDir.exists(context, local)) return "工作目录不存在该文件: $local (可先用 workdir_list 查看可上传文件)"
    // M3 修复(2026-10-03): 上传前过敏感文件名规则, 防止 key/凭证等泄露到浏览器
    if (WorkDir.isSensitiveName(local)) return "已拦截: 文件名 [$local] 命中敏感文件规则(key/pem/凭证等), 禁止上传到浏览器, 防止泄露"
    val cb = LocalEngine.onBrowserUpload ?: return "浏览器桥接未初始化"
    return cb(idx, local)
}

/** browser(action=close|takeover): AI 主动关页, 或把控制权交还使用者点验证码 */
internal fun ToolExecutor.browserControl(action: String, argRaw: String): String =
    if (action == "close") {
        LocalEngine.onBrowserClose?.invoke() ?: "浏览器桥接未初始化"
    } else {
        val on = try {
            val j = JSONObject(argRaw.trim())
            if (j.has("on")) j.optBoolean("on") else true
        } catch (e: Exception) { true }
        LocalEngine.onBrowserTakeover?.invoke(on) ?: "浏览器桥接未初始化"
    }

/** browser_clear_cache 工具: 清浏览器页缓存(+登录Cookie), 交由 MainActivity 主线程执行并返回结果 */
internal fun ToolExecutor.browserClearCache(argRaw: String): String {
    val full = try { JSONObject(argRaw.trim()).optBoolean("full", false) } catch (e: Exception) { false }
    val cb = LocalEngine.onBrowserClear ?: return "浏览器桥接未初始化"
    return cb(full)
}

/** browser_save_cookies 工具: 把浏览器当前登录 Cookie 回灌进 site_auth.json(供 web_fetch/web_download 静默注入) */
internal fun ToolExecutor.browserSaveCookies(context: Context, argRaw: String): String {
    val site = runCatching { JSONObject(argRaw.trim()).optString("site").trim().ifBlank { null } }.getOrNull()
    val cb = LocalEngine.onBrowserSaveCookies ?: return "浏览器桥接未初始化"
    val raw = cb(site)
    if (raw.isBlank()) return "浏览器页未打开或该站点无登录态 Cookie 可取；请先用 browser(action=open,show=true,show_reason=登录) 展开登录目标站点后再调用"
    val esc = { s: String -> s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "") }
    return if (site != null) {
        WebTools.siteAuth(context, "{\"action\":\"set\",\"site\":\"${esc(site)}\",\"cookie\":\"${esc(raw)}\"}")
    } else {
        // 未显式指定 site: BrowserPage 约定返回 "域名\tcookie"
        val idx = raw.indexOf('\t')
        if (idx <= 0) return "未获取到有效站点信息: $raw"
        val d = raw.substring(0, idx); val ck = raw.substring(idx + 1)
        if (ck.isBlank()) return "浏览器当前页($d)无登录态 Cookie; 请先在浏览器页登录该站点"
        WebTools.siteAuth(context, "{\"action\":\"set\",\"site\":\"${esc(d)}\",\"cookie\":\"${esc(ck)}\"}")
    }
}

/** ask_user 工具: 解析 question/options/allow_custom, 经 LocalEngine.onAskUser 桥接弹原生选择框, 返回使用者选择(或降级说明) */

/** browser(action=shot): 截当前浏览器页, 图片经 FRAME 通道注入本轮喂给她自己看(造/看/改闭环) */
internal fun ToolExecutor.browserShot(): String {
    val cb = LocalEngine.onBrowserShot ?: return "浏览器桥接未初始化"
    return cb()
}

/** browser(action=probe): 探本页 WebMCP 工具 + WebGPU adapter, 只读不打扰 */
internal fun ToolExecutor.browserProbe(): String {
    val cb = LocalEngine.onBrowserProbe ?: return "浏览器桥接未初始化"
    return cb()
}

/** browser(action=webmcp_call): 调页面工具; 已在危险名单过门禁(用使用者登录态执行) */
internal fun ToolExecutor.browserWebMcpCall(argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { null }
    val name = j?.optString("name", "")?.trim().orEmpty()
    if (name.isEmpty()) return "请指定 name(来自 scan/probe 列出的 WebMCP 工具名)"
    val args = j?.optJSONObject("args")?.toString() ?: j?.optString("args", "{}")?.ifBlank { "{}" } ?: "{}"
    val cb = LocalEngine.onBrowserWebMcpCall ?: return "浏览器桥接未初始化"
    return cb(name, args)
}

/**
 * browser(action=offscreen): 离屏渲染取文本+截图(不露面)。
 * 何时用: web(action=fetch) 抓不到的 JS 渲染页、使用者没要求看页面时;
 * 何时不用: 验证码/登录墙/要点击输入——改 open 交使用者接管。
 */
internal fun ToolExecutor.browserOffscreenTool(argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { null }
    val url = normalizeOffscreenUrl(j?.optString("url", "").orEmpty())
        ?: return "请指定 url(网址 http(s)/域名, 或工作目录本地页面如 works/index.html、office3d/index.html、" +
            "Download/Nyral_work/works/index.html); 搜索词请先 web(action=search) 拿到链接"
    val shot = if (j?.has("shot") == true) j.optBoolean("shot", true) else true
    val timeout = (j?.optLong("timeout_ms", 20_000L) ?: 20_000L).coerceIn(3_000L, 30_000L)
    // 等待(2026-12-27): 页面 finished 不等于画完, Three.js/canvas 首帧常晚于 finished,
    // 默认多等 2.5 秒再取文本/截图; 3D/动画页可调大 wait_ms(上限 10 秒)
    val wait = (j?.optLong("wait_ms", 2_500L) ?: 2_500L).coerceIn(0L, 10_000L)
    val cb = LocalEngine.onBrowserOffscreen ?: return "浏览器桥接未初始化"
    return cb(url, shot, timeout, wait)
}

/**
 * offscreen 网址归一(纯函数, 单测钉死):
 * - http(s) 网址与裸域名照旧;
 * - 本地页面(2026-12-27 放开): works/index.html、office3d/index.html、裸 xxx.html、
 *   Download/Nyral_work/...、/storage/emulated/0/Download/Nyral_work/...、file:// 同路径,
 *   一律映射到内部拦截域名 works.local / workdir.local, 由离屏 WebView 从工作目录读,
 *   不开 file 访问、不必起临时 HTTP 服务。围栏: 只认工作目录内相对路径,
 *   穿越(..)/隐藏段/工作目录外绝对路径一律拒绝。
 */
internal fun normalizeOffscreenUrl(raw: String): String? {
    val t = raw.trim()
    if (t.isEmpty() || t.any { it.isWhitespace() }) return null
    val lower = t.lowercase()
    if (lower.startsWith("https://works.local/") || lower.startsWith("https://workdir.local/")) {
        val path = t.substringAfter(".local/").substringBefore('?').substringBefore('#')
        return if (localRelPath(path) != null) t else null
    }
    if (lower.startsWith("http://") || lower.startsWith("https://")) return t
    // 本地路径: 剥掉 file:// 与公共目录前缀, 剩工作目录内相对路径
    var p = t.removePrefix("file://").removePrefix("file:")
    for (pre in listOf("/storage/emulated/0/Download/Nyral_work/", "/storage/emulated/0/Download/Nyral_work_dbg/",
        "Download/Nyral_work/", "Download/Nyral_work_dbg/", "Nyral_work/", "Nyral_work_dbg/", "./")) {
        if (p.startsWith(pre)) { p = p.removePrefix(pre); break }
    }
    if (p.startsWith("/")) return null // 工作目录外绝对路径不借离屏 WebView 读(前缀已在上面剥掉)
    val rel = localRelPath(p.substringBefore('?').substringBefore('#'))
    // 只认 .html/.htm 结尾的本地页面: 裸域名 example.com/a 不能被当本地路径吞掉
    if (rel != null && (rel.endsWith(".html", true) || rel.endsWith(".htm", true))) {
        return if (rel.startsWith("works/")) "https://works.local/" + rel.removePrefix("works/")
        else "https://workdir.local/$rel"
    }
    // 其它 scheme(javascript:/intent:…)不许借离屏 WebView 执行
    val colon = t.indexOf(':')
    val slash = t.indexOf('/')
    if (colon >= 0 && (slash < 0 || colon < slash)) return null
    val host = t.substringBefore('/').substringBefore('?').substringBefore('#')
    if (!host.contains('.') || host.startsWith(".") || host.endsWith(".")) return null
    return "https://$t"
}

/** 工作目录内相对路径校验: 目录段走 WorkDir 围栏, 文件名不许穿越/隐藏/分隔符; 合法返回原样 */
internal fun localRelPath(p: String): String? {
    val v = p.trim().trim('/')
    if (v.isEmpty() || v.contains('\\') || v.contains(':')) return null
    if (v.any { it.code < 0x20 || it.code == 0x7f }) return null
    val dir = v.substringBeforeLast('/', "")
    val name = v.substringAfterLast('/')
    if (name.isEmpty() || name == "." || name == ".." || name.startsWith(".")) return null
    if (WorkDir.normalizeSubDir(dir) == null) return null
    return v
}
