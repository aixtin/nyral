package io.github.aixtin.nyral

import android.content.Context
import org.json.JSONObject

/** open_browser 工具: 解析 url/搜索词参数并回调 MainActivity 打开全屏浏览器页 */
internal fun ToolExecutor.openBrowser(argRaw: String): String {
    var url: String? = null
    val t = argRaw.trim()
    if (t.startsWith("{")) {
        val json = try { org.json.JSONObject(t) } catch (e: Exception) { null }
        url = json?.optString("url")?.takeIf { it.isNotBlank() }
    } else if (t.isNotEmpty()) {
        url = t
    }
    // 空参数时返回当前状态, 不误开默认页
    if (url == null) return "请指定要打开的 URL 或搜索词"
    val cb = LocalEngine.onOpenBrowser
    if (cb == null) return "浏览器桥接未初始化"
    return cb(url)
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
    if (raw.isBlank()) return "浏览器页未打开或该站点无登录态 Cookie 可取；请先用 open_browser 打开并登录目标站点后再调用"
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
