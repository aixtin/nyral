package io.github.aixtin.nyral.browser

import android.graphics.Color
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.RenderProcessGoneDetail
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.R

/**
 * BrowserPage 初始化域(第一刀拆分, BP7):
 * - highlight 浮层(轻量, 构造期即建)
 * - WebView 懒创建: 仅首次真正打开网页/首次访问 web 时构造并挂到 root 底层(索引 0)
 *   背景: Pixel 8 Pro 冷启动 ANR —— 主线程 WebView.<init> 内 ApkAssets.nativeLoad 阻塞 5014ms
 */
internal fun BrowserPage.initHighlightView() {
    highlight = BrowserHighlightView(act).apply { isClickable = false }
}

/** WebView 懒创建(主线程调用): 配置 + WebViewClient/WebChromeClient + JS 桥注册(daBridge) + 滚动高亮跟随 */
internal fun BrowserPage.createWeb(): WebView {
    val page = this
    val w = WebView(act).apply {
        setBackgroundColor(Color.WHITE)
        // 未接管时网页内容不可点击/不可滚动(使用者触摸全拦截), 接管后放行; AI 物理点击走 onTouchEvent 直通不受影响
        setOnTouchListener { _, _ -> if (!taken) true else false }
        settings.userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A.231005.007) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("file://")) return false
                return true // 拦截 intent:// / baiduboxapp:// 等非 http(s) scheme 拉起, 保持 H5 闭环
            }
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                // renderer 崩溃不拖垮 App(软模拟/低内存真机高发): 返回 true 后 reload 复活; Crashpad 默认会 abort 整个进程
                loadDoneLatch?.countDown(); loadDoneLatch = null
                view?.postDelayed({ view.reload() }, 300)
                return true
            }
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // 实时回显当前访问地址(欢迎页/本地页不刷)
                if (url != null && !url.startsWith("file:///android_asset/home.html")) refreshAddressBar(url)
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url?.startsWith("file:///android_asset/home.html") == true) {
                    // 欢迎页即根: 清掉它之前的所有历史(上一次 wipeDom 留下的
                    // about:blank、旧欢迎页), 让欢迎页成为唯一历史项, 下次返回
                    // 直接收起, 不会先退到空白页。clearHistory 只清前后项, 当前页保留。
                    view?.clearHistory()
                    paintStatus(act.getString(R.string.br_welcome_page))
                    loadDoneLatch?.countDown(); loadDoneLatch = null
                    return
                }
                if (url == "about:blank") {
                    // wipeDom 的 about:blank 同样只留自身, 不给下次欢迎页垫空白历史。
                    view?.clearHistory()
                    loadDoneLatch?.countDown(); loadDoneLatch = null
                    return
                }
                loadDoneLatch?.countDown(); loadDoneLatch = null
                tryAutoSaveCookie(url)
                injectScanner()
                // WebMCP/WebGPU 探针跟扫描同批注入: 探到页面工具 scan 时列给她, 探不到静默
                webProbeJson = ""
                injectWebProbe()
                refreshAddressBar(url)
            }
        }
        webChromeClient = object : WebChromeClient() {
            /** 文件上传: browser_upload 先设 pendingUpload(工作目录文件 content uri), 点击 file input 触发本回调时直接注入, 不弹系统文件选择器 */
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val pu = pendingUpload
                if (pu != null && pu.isNotEmpty() && filePathCallback != null) {
                    pendingUpload = null
                    filePathCallback.onReceiveValue(pu)
                    return true
                }
                return super.onShowFileChooser(webView, filePathCallback, fileChooserParams)
            }
        }
        addJavascriptInterface(BrowserPageJsBridge(page), "daBridge")

            setOnScrollChangeListener { _, sx, sy, _, _ ->
                highlight.updateScroll(sx, sy, contentHeight, height, scale.toFloat())
            }

    }
    // 插到 root 最底层(顶栏/橙框/状态行在其上方), 顶栏高度之下起排,
    // 页面首行不被顶栏盖住; 高亮层同偏移(见 initRootUi)
    runCatching {
        root.addView(w, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { topMargin = act.dp(BROWSER_TOOLBAR_DP) })
    }
    return w
}
