package io.github.aixtin.nyral.browser

import android.content.Context
import android.graphics.RectF
import android.view.View
import android.webkit.CookieManager
import android.net.Uri
import java.util.concurrent.CountDownLatch
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

internal fun BrowserPage.typeIndex(i: Int, text: String): String {
    val e = elements.getOrNull(i) ?: return "索引越界(共 ${elements.size} 个)"
    paintStatus("输入到「${e.label}」")
    val x = e.x; val y = e.y
    val safe = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
    val latch = CountDownLatch(1)
    actionResult = ""
    actionLatch = latch
    act.runOnUiThread { web.evaluateJavascript(
        "(function(){var i=$i,x=$x,y=$y,s=\"$safe\";" +
        "function findScan(i,doc){" +
        "  var el=doc.querySelector('[data-scan=\"'+i+'\"]');" +
        "  if(el) return el;" +
        "  var fs=doc.querySelectorAll('iframe');" +
        "  for(var j=0;j<fs.length;j++){" +
        "    try{var inner=findScan(i,fs[j].contentDocument); if(inner) return inner;}catch(e){}" +
        "  }" +
        "  return null;" +
        "}" +
        "var el=findScan(i,document);" +
        "if(!el){var p=document.elementFromPoint(x,y);if(p&&(p.tagName==='INPUT'||p.tagName==='TEXTAREA'||p.isContentEditable)){el=p;}}" +
        "if(!el){daBridge.onActionResult('no-element');return;}" +
        "try{" +
        "  el.focus();" +
        "  if(el.isContentEditable||el.hasAttribute('contenteditable')){" +
        "    var rg=document.createRange();rg.selectNodeContents(el);" +
        "    var sv=window.getSelection();sv.removeAllRanges();sv.addRange(rg);" +
        "    var okCE=document.execCommand('insertText',false,s);" +
        "    daBridge.onActionResult('ce:'+(okCE?'ok':'unsupported')+':'+(el.innerText||'').length);" +
        "  }else{" +
        "    var isArea=el.tagName==='TEXTAREA';" +
        "    var setter=(isArea?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype);" +
        "    var d=Object.getOwnPropertyDescriptor(setter,'value');" +
        "    if(d&&d.set){d.set.call(el,s);}else{el.value=s;}" +
        "    el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));" +
        "    daBridge.onActionResult('in:'+el.tagName);" +
        "  }" +
        "}catch(err){daBridge.onActionResult('type-error:'+(err&&err.message?err.message:String(err)));}" +
        "})();", null) }
    try { latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (ex: InterruptedException) {}
    actionLatch = null
    val r = actionResult.trim()
    return when {
        r == "no-element" -> "未找到元素[$i]「${e.label}」(页面可能已重排, 请重新 scan 后再输入)"
        r.startsWith("type-error") -> "输入失败:${r.removePrefix("type-error:")}（元素[$i]「${e.label}」）"
        r.startsWith("ce:ok:") -> "已向正文富文本框[$i]「${e.label}」输入 ${text.length} 字（框内现有 ${r.removePrefix("ce:ok:")} 字）"
        r.startsWith("ce:unsupported") -> "正文框不支持 execCommand 输入（元素[$i]「${e.label}」）, 请换用接管模式手动输入"
        r.startsWith("in:") -> "已向元素[$i]「${e.label}」输入 ${text.length} 字"
        else -> "输入结果未确认(元素[$i]「${e.label}」, 回执=$r)"
    }
}

/** 供调试/兜底: 执行任意 JS 表达式并把结果经 onActionResult 回传(EVAL: 前缀), 调用线程非主线程可同步等结果 */
internal fun BrowserPage.evalScript(script: String, done: CountDownLatch) {
    actionResult = ""
    actionLatch = done
    val js = "try{(function(){var __r=(function(){return (" + script + ");})();" +
             "daBridge.onActionResult('EVAL:'+String(JSON.stringify(__r)));})();}" +
             "catch(e){daBridge.onActionResult('EVAL:ERR:'+e.message);}"
    act.runOnUiThread { web.evaluateJavascript(js, null) }
    Thread { try { Thread.sleep(1500); done.countDown() } catch (e: Exception) {} }.start()
}

/** 取最近一次 JS 执行结果(去掉 EVAL: 前缀) */
internal fun BrowserPage.lastActionResult(): String {
    val r = actionResult
    return if (r.startsWith("EVAL:")) r.substring(5) else r
}

/** scan 同步等待: DebugServer / AI 工具触发重扫时阻塞等 onElements 回填, 防止异步竞态读到旧/空元素 */
/** open 页面就绪等待: 记录最近一次 open 触发的加载, onPageFinished 时置完成 */

/**
 * 供 MainActivity/AI 引擎调用; url 为关键词时自动转默认引擎搜索。
 * show=false(AI open 默认): 页面照常加载活着, 但全屏层贴屏外只挂
 * 胶囊, 不盖聊天。show=true: 展开全屏层交使用者接管(登录/验证码)。
 * 使用者/调试路径保持默认 true。
 */
internal fun BrowserPage.open(url: String? = null, show: Boolean = true, showReason: String = "") {
    // 横幅理由只跟 show=true 的展开走: 胶囊/手动导航/调试打开一律清掉旧理由,
    // 防上次登录的横幅串到这次普通打开上
    bannerReason = if (show) browserBannerReason(showReason) else ""
    refreshTakeoverBanner()
    if (url != null) {
        lastUrl = url; loaded = true; paintStatus(act.getString(R.string.br_opening, url))
        loadDoneLatch = CountDownLatch(1)
        // 本地 HTML(2026-12-25): AI 生成的页面在工作目录, allowFileAccess 关着 file:// 打不开;
        // 读内容灌进去, 不开文件访问权限, 网页仍碰不到本地文件
        val local = localHtml(url)
        if (local != null) act.runOnUiThread {
            web.loadDataWithBaseURL("file:///android_asset/", local, "text/html", "utf-8", null)
        } else act.runOnUiThread { web.loadUrl(toLoadableUrl(url)) }
    } else ensureLoad()
    if (show) showFullscreen() else openCapsuled()
}

/** 本地 HTML 内容: file:// 路径 / 绝对路径 / 工作目录相对名, 不是本地 html 返回 null */
internal fun BrowserPage.localHtml(u: String): String? {
    val t = u.trim()
    val path = when {
        t.startsWith("file://") -> android.net.Uri.parse(t).path ?: return null
        t.startsWith("/") -> t
        t.endsWith(".html", true) || t.endsWith(".htm", true) -> {
            val name = t.substringAfterLast("/")
            val sub = t.substringBeforeLast("/", "")
            return WorkDir.read(act, name, sub)?.toString(Charsets.UTF_8)
        }
        else -> return null
    }
    if (!path.endsWith(".html", true) && !path.endsWith(".htm", true)) return null
    return try { java.io.File(path).readText() } catch (e: Exception) { null }
}

/**
 * 等待最近一次 open 的页面加载完成(onPageFinished), 由非 UI 线程调用。
 * 无进行中加载立即返回 true; 超时返回 false。
 */
internal fun BrowserPage.waitLoaded(timeoutMs: Long): Boolean {
    val l = loadDoneLatch ?: return true
    return try { l.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { false }
}

/** AI 清除浏览器缓存: full=true 连登录 Cookie 一起清(会退出所有站点登录); 清完强制刷新当前页(主线程执行) */
internal fun BrowserPage.clearCacheForAi(full: Boolean): String {
    val latch = CountDownLatch(1)
    val ret = arrayOfNulls<String>(1)
    act.runOnUiThread {
        try {
            val cm = android.webkit.CookieManager.getInstance()
            if (full) cm.removeAllCookies(null)
            web.clearCache(true)
            if (full) cm.flush()
            web.reload()
            ret[0] = if (full) "已清除全部缓存与登录Cookie, 当前页已刷新" else "已清除页面缓存, 当前页已刷新"
        } catch (e: Exception) {
            ret[0] = "清缓存失败: ${e.message}"
        }
        latch.countDown()
    }
    try { latch.await(4, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) { }
    return ret[0] ?: "清缓存操作超时"
}

/** 登录态判定已抽至 SiteAuthDetector(纯函数可单测), 见 all/SiteAuthDetector.kt */
/** 检测当前域 Cookie: 非空、含真实登录态且相对上次有变化则回调 autoSaveCookie */
internal fun BrowserPage.tryAutoSaveCookie(url: String?) {
    val host = runCatching { java.net.URI(url ?: "").host }.getOrNull() ?: return
    if (host.isBlank()) return
    val cm = CookieManager.getInstance()
    val ck = listOf("https://$host", "http://$host")
        .mapNotNull { u -> runCatching { cm.getCookie(u) }.getOrNull()?.takeIf { it.isNotBlank() } }
        .firstOrNull().orEmpty()
    if (ck.isNotBlank() && SiteAuthDetector.hasLoginCookies(ck) && ck != hostCookieCache[host]) {
        hostCookieCache[host] = ck
        autoSaveCookie?.invoke(host, ck)
    }
}
/** AI 提取登录态 Cookie 存 site_auth: domain 非空按该域取(返回 cookie 原文), 为空取浏览器当前页域名(返回 "域名\tcookie") */
internal fun BrowserPage.cookieStringFor(domain: String?): String {
    val latch = java.util.concurrent.CountDownLatch(1)
    val out = arrayOfNulls<String>(1)
    act.runOnUiThread {
        try {
            val curUrl = runCatching { web.url }.getOrNull() ?: lastUrl
            val host = domain?.trim()?.removePrefix("http://")?.removePrefix("https://")?.substringBefore('/')
                ?: runCatching { java.net.URI(curUrl).host }.getOrNull()
            if (host.isNullOrBlank()) { out[0] = ""; return@runOnUiThread }
            val cm = android.webkit.CookieManager.getInstance()
            val ck = listOf("https://$host", "http://$host")
                .mapNotNull { u -> runCatching { cm.getCookie(u) }.getOrNull()?.takeIf { it.isNotBlank() } }
                .firstOrNull().orEmpty()
            out[0] = if (domain.isNullOrBlank()) "$host\t$ck" else ck
        } catch (e: Exception) { out[0] = "" }
        latch.countDown()
    }
    try { latch.await(3, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) { }
    return out[0] ?: ""
}

/** 非 http(s) 开头的文本视为搜索词, 拼百度搜索; 已是网址原样用 */
internal fun BrowserPage.toLoadableUrl(u: String): String {
    val t = u.trim()
    if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("about:") || t.startsWith("file:")) return t
    if (t.isEmpty()) return engines.getOrNull(engineIdx)?.home ?: "https://www.baidu.com"
    lastKeyword = t
    val e = engines.getOrNull(engineIdx) ?: engines.firstOrNull()
        ?: return "https://www.baidu.com/s?wd=" + java.net.URLEncoder.encode(t, "UTF-8")
    return e.search.replace("{q}", java.net.URLEncoder.encode(t, "UTF-8"))
}
internal fun BrowserPage.close() {
    bannerReason = ""
    refreshTakeoverBanner()
    // 关页同时清 DOM/历史, 否则 WebView 仍活着, text/scan 还能读到"幽灵页面";
    // 清理挪到移出动画结束后——起跑前清会让 WebView 闪成白板。
    // 只清 DOM 不清 Cookie/缓存: 登录态保留, 下次打开还是登录着的
    hideFullscreen { wipeDom() }
}
/** 网页后退一步; 无历史可退时返回 false(由调用方决定是否收起浏览器页) */
/** browser_upload 工具: 把工作目录(Download/Nyral_work)文件注入页面第 N 个 file input;
 *  优先用 browser_scan 的元素索引定位(若该元素是 file input), 否则按页面第 N 个 input[type=file] 定位(默认0) */
internal fun BrowserPage.uploadIndex(i: Int, localName: String): String {
    val ctx: Context = act
    if (!WorkDir.exists(ctx, localName)) return "工作目录不存在该文件: $localName (可先用 workdir_list 查看)"
    val uri = Uri.parse("content://${ctx.packageName}.files/work/${Uri.encode(localName)}")
    pendingUpload = arrayOf(uri)
    val js = "(function(){var idx=$i;" +
        "var target=null;" +
        "var marked=document.querySelector('[data-scan=\"'+idx+'\"]');" +
        "if(marked&&marked.tagName==='INPUT'&&marked.getAttribute('type')==='file'){target=marked;}" +
        "if(!target){var all=document.querySelectorAll('input[type=file]');" +
        "if(all.length===0){daBridge.onActionResult('no-file-input');return;}" +
        "target=all[(idx>=0&&idx<all.length)?idx:0];}" +
        "target.click();" +
        "daBridge.onActionResult('file-input-clicked:'+(target.name||'?'));})();"
    act.runOnUiThread { web.evaluateJavascript(js, null) }
    return "已发起上传 $localName 到文件选择框[$i](观察页面是否出现文件)"
}

@Suppress("ReturnCount") // 不可后退/欢迎页/空白页/正常后退 四种结局, 早退即语义
internal fun BrowserPage.goBack(): Boolean {
    // 欢迎页即浏览器根: 从欢迎页返回应由调用方收起浏览器, 不要退到历史里的
    // about:blank/旧欢迎页(上一次 wipeDom 留下的 about:blank 会让欢迎页->
    // 空白页->旧欢迎页->收起, 连退三次才收回, 见 backups_browser_back_20261211_0030)。
    // 上一条是 about:blank 时同样不退, 直接收起, 绝不展示空白页。
    if (!web.canGoBack()) return false
    val currentUrl = runCatching { web.url }.getOrNull()
    if (isBrowserWelcomeUrl(currentUrl) || isBrowserBlankUrl(currentUrl)) return false
    val history = runCatching { web.copyBackForwardList() }.getOrNull()
    val previousUrl = history?.let {
        if (it.currentIndex > 0) it.getItemAtIndex(it.currentIndex - 1)?.url else null
    }
    if (!shouldGoBackToPrevious(currentUrl, previousUrl, true)) return false
    web.goBack()
    return true
}
internal fun BrowserPage.setStatus(s: String) { paintStatus(s) }
internal fun BrowserPage.setThink(s: String) {
    // 思考播报只留痕+状态行一行(旧思考页签随抽屉删除)
    thinkLog = if (thinkLog.isEmpty()) s else thinkLog + "\n" + s
    paintStatus(s)
}
/** 高亮某元素(视口坐标), 高亮圈随页面滚动平移跟随 */
internal fun BrowserPage.highlightElement(x: Int, y: Int, w: Int, h: Int, label: String) {
    highlight.setTarget(RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()))
    highlight.updateScroll(web.scrollX, web.scrollY, web.contentHeight, web.height, web.scale.toFloat())
    paintStatus(act.getString(R.string.br_highlight_fmt, label.ifEmpty { act.getString(R.string.br_element) }))
}
