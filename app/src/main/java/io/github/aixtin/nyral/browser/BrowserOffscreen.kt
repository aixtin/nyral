package io.github.aixtin.nyral.browser

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import io.github.aixtin.nyral.chat.stopLoading
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.tools.localRelPath

/**
 * 离屏渲染(2026-12-27): web 静默抓取与真浏览器之间的中间档。
 * web(action=fetch) 是纯 HTTP 抓正文, JS 渲染的页面抓不到;
 * browser(action=open) 能渲染但要把页面摆到使用者脸上。
 * offscreen 在后台起一个不上屏的 WebView 真加载真渲染(JS 跑完),
 * 取可见文本 + 软件层 draw 截图经 FRAME 喂回, 用完即销毁不露面。
 *
 * 与真浏览器同进程同 Cookie 罐: 登录态自动带上(和 open 一致),
 * 所以它不是匿名爬虫; 验证码/登录墙它过不去, 那时仍要 open 交使用者接管。
 * 一次只跑一个(并发会互相抢渲染进程与内存), 超时/出错都走 finally 清理,
 * WebView 不泄漏: stopLoading -> 移出父容器(本就没挂) -> destroy。
 */
private val offscreenBusy = AtomicBoolean(false)

/** offscreen 入口(工具线程): url 已由 ToolBrowser 归一, shot=是否带截图 */
internal fun browserOffscreen(act: Activity, url: String, wantShot: Boolean, timeoutMs: Long, waitMs: Long = 2_500L): String {
    if (!offscreenBusy.compareAndSet(false, true)) {
        return "离屏渲染忙: 上一个 offscreen 还没跑完, 稍等再调(一次只跑一个, 防渲染进程互相抢)"
    }
    val webRef = AtomicReference<WebView?>(null)
    val loadLatch = CountDownLatch(1)
    val loadErr = AtomicReference("")
    val handler = Handler(Looper.getMainLooper())
    try {
        // 主线程建 WebView: 软件层(不上屏没合成帧, draw 必须走软件路径才非空白),
        // 按真机屏幕尺寸 measure/layout, 页面拿到的视口与真浏览器一致
        act.runOnUiThread {
            runCatching {
                val dm = act.resources.displayMetrics
                val w = dm.widthPixels.coerceIn(360, 1440)
                val h = dm.heightPixels.coerceIn(640, 2560)
                val web = WebView(act).apply {
                    // 离屏铁律(2026-12-27): 永不挂进任何父容器、永不可见, 纯后台渲染;
                    // 使用者看见浏览器拉起来就不是离屏。visibility 只是双保险, 不挂载才是根本
                    visibility = View.INVISIBLE
                    setBackgroundColor(Color.WHITE)
                    setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    // 不露面就不许出声: 媒体必须等手势, 离屏没有手势等于静音
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A.231005.007) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
                    webViewClient = object : WebViewClient() {
                        // 本地页面拦截(2026-12-27): works.local=works/ 子目录, workdir.local=工作目录根相对路径,
                        // 从工作目录读字节喂 WebView, 不开 file 访问; 围栏与归一共用 localRelPath
                        override fun shouldInterceptRequest(
                            view: WebView?, request: WebResourceRequest?
                        ): android.webkit.WebResourceResponse? {
                            val u = request?.url ?: return null
                            val host = u.host ?: return null
                            if (host != "works.local" && host != "workdir.local") return null
                            val name = (u.path ?: "/index.html").trim('/').ifBlank { "index.html" }
                            val rel = localRelPath(if (host == "works.local") "works/$name" else name)
                                ?: return android.webkit.WebResourceResponse(
                                    "text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                            val dir = rel.substringBeforeLast('/', "")
                            val file = rel.substringAfterLast('/')
                            val bytes = WorkDir.read(act, file, dir)
                                ?: return android.webkit.WebResourceResponse("text/html", "utf-8",
                                    java.io.ByteArrayInputStream(
                                        "<meta charset=utf-8><p style='font-family:sans-serif;padding:24px'>本地页面不存在: $rel</p>".toByteArray()))
                            val mime = when (file.substringAfterLast('.', "").lowercase()) {
                                "html", "htm" -> "text/html"; "js" -> "text/javascript"
                                "css" -> "text/css"; "png" -> "image/png"; "svg" -> "image/svg+xml"
                                "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"
                                "json" -> "application/json"; "woff2" -> "font/woff2"; "woff" -> "font/woff"
                                else -> "application/octet-stream"
                            }
                            return android.webkit.WebResourceResponse(
                                mime, "utf-8", java.io.ByteArrayInputStream(bytes))
                        }
                        override fun shouldOverrideUrlLoading(
                            view: WebView?, request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString() ?: return false
                            return !(u.startsWith("http://") || u.startsWith("https://"))
                        }
                        override fun onPageFinished(view: WebView?, u: String?) {
                            // 首屏 finished 不等于 JS 渲染完: 多等一拍让框架把正文画出来再取
                            handler.postDelayed({ loadLatch.countDown() }, waitMs) // 等页面画稳(canvas/3D 首帧晚于 finished)
                        }
                        override fun onReceivedError(
                            view: WebView?, request: WebResourceRequest?, error: WebResourceError?
                        ) {
                            if (request?.isForMainFrame == true) {
                                loadErr.set("主文档加载失败: ${error?.description ?: "未知错误"}")
                                loadLatch.countDown()
                            }
                        }
                        override fun onRenderProcessGone(
                            view: WebView?, detail: RenderProcessGoneDetail?
                        ): Boolean {
                            loadErr.set("离屏渲染进程崩溃, 已清理; 可重试或改 browser(action=open)")
                            loadLatch.countDown()
                            return true
                        }
                    }
                }
                web.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                web.layout(0, 0, w, h)
                webRef.set(web)
                web.loadUrl(url)
            }.onFailure {
                loadErr.set("离屏 WebView 创建失败: ${it.message}")
                loadLatch.countDown()
            }
        }
        val loaded = loadLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val web = webRef.get()
            ?: return "离屏渲染失败: ${loadErr.get().ifBlank { "WebView 未创建" }}"
        if (!loaded) {
            // 超时不等于没内容: 慢站可能已渲染大半, 照样取文本/截图, 回报里标明超时
            loadErr.compareAndSet("", "加载超时(${timeoutMs / 1000}秒), 以下为已渲染部分")
        } else if (loadErr.get().isNotBlank() && loadErr.get().contains("崩溃")) {
            return "离屏渲染失败: ${loadErr.get()}"
        }
        val (title, text) = offscreenText(act, web)
        val shotMark = if (wantShot) offscreenShot(act, web) else ""
        val sb = StringBuilder("[browser offscreen] 离屏渲染完成(未上屏): $url")
        if (title.isNotBlank()) sb.append("\n标题: $title")
        if (loadErr.get().isNotBlank()) sb.append("\n注意: ${loadErr.get()}")
        sb.append("\n正文:\n").append(
            text.ifBlank { "(无可见文本: 可能是纯图/画布页或登录墙, 看截图判断; 需登录/验证码改 browser(action=open) 交使用者接管)" })
        if (shotMark.isNotBlank()) sb.append("\n截图注入本轮供查看 ").append(shotMark)
        else if (wantShot) sb.append("\n(截图失败或为空白, 已只回文本)")
        return sb.toString()
    } finally {
        // 清理在主线程: stopLoading + destroy, 不清 Cookie/缓存(与真浏览器共享登录态)
        val web = webRef.get()
        if (web != null) {
            act.runOnUiThread {
                runCatching {
                    web.stopLoading()
                    web.webViewClient = WebViewClient()
                    (web.parent as? android.view.ViewGroup)?.removeView(web)
                    web.destroy()
                }
            }
        }
        offscreenBusy.set(false)
    }
}

/** 取标题+可见文本(主线程 evaluateJavascript, 工具线程等回填) */
private fun offscreenText(act: Activity, web: WebView): Pair<String, String> {
    val latch = CountDownLatch(1)
    val out = AtomicReference("" to "")
    act.runOnUiThread {
        runCatching {
            web.evaluateJavascript(
                "(function(){try{return JSON.stringify({t:document.title||''," +
                    "x:(document.body?document.body.innerText:'').slice(0,8000)});}catch(e){return '';}})()",
            ) { v ->
                runCatching {
                    val raw = JSONTokener(v ?: "null").nextValue() as? String
                    if (!raw.isNullOrBlank()) {
                        val jo = JSONObject(raw)
                        out.set(jo.optString("t").trim() to jo.optString("x").trim())
                    }
                }
                latch.countDown()
            }
        }.onFailure { latch.countDown() }
    }
    latch.await(4, TimeUnit.SECONDS)
    return out.get()
}

/**
 * 离屏截图: measure/layout 后软件层 draw; 空白则 invalidate 等一拍重试一次。
 * 返回 FRAME 标记, 失败/仍空白返回空串(调用方只回文本并说明)。
 */
private fun offscreenShot(act: Activity, web: WebView): String {
    repeat(4) { attempt ->
        val latch = CountDownLatch(1)
        val mark = AtomicReference("")
        act.runOnUiThread {
            runCatching {
                if (web.width <= 0 || web.height <= 0) {
                    val dm = act.resources.displayMetrics
                    val w = dm.widthPixels.coerceIn(360, 1440)
                    val h = dm.heightPixels.coerceIn(640, 2560)
                    web.measure(
                        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    web.layout(0, 0, w, h)
                }
                web.invalidate()
                val bmp = drawWebViewSoftware(web)
                if (bmp != null) {
                    if (!bitmapLooksBlank(bmp)) mark.set(bitmapFrameMark(bmp))
                    bmp.recycle()
                }
            }
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)
        if (mark.get().isNotBlank()) return mark.get()
        if (attempt < 3) Thread.sleep(800) // 首帧还没栅格化完: 等一拍再画, 最多等三拍
    }
    return ""
}
