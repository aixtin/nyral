package io.github.aixtin.nyral.works

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.ByteArrayInputStream
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.goBack
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.R

/**
 * 作品架(2026-12-26): 她造的网页/小作品的存档页, 顶替已砍知识库的侧栏位置。
 * 内容在工作目录 works/ 子目录(使用者可见可删); 无预置(2026-12-27 atin 拍板放宽),
 * index.html 缺失时只补一张空状态页, 样子她任意造; 已在设备上的作品一概不动。
 * 页面经 works.local 拦截从工作目录读, 相对链接互通; HTML 内无批准能力, 门禁走原生全局抽屉。
 *
 * 全屏无标题栏(2026-12-26 atin 真机定): API36 强制全屏, 整页都是 HTML,
 * 使用者想怎么搞怎么搞; 原生只留一个半透明小圆钮放回列表/退出,
 * 不占标题栏、不改他的页面。返回先走 WebView 历史, 历史空了才退页面——
 * targetSdk36 起系统返回走 OnBackInvokedCallback, onBackPressed 不再被调,
 * 漏注册就是 atin 撞到的「子页划返回直接退回侧边栏」。
 */
class WorksShelfActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var lastState = ""
    private var backCallback: OnBackInvokedCallback? = null
    // 悬浮圆钮显隐(2026-12-27): 滑动/触摸时淡入, 静止几秒淡出不挡内容; 菜单开着不藏
    private var menuBtn: TextView? = null
    private var menuOpen = false
    private val hideMenuBtn = Runnable {
        if (!menuOpen) menuBtn?.animate()?.alpha(0f)?.setDuration(260)
            ?.withEndAction { if (!menuOpen) menuBtn?.visibility = View.INVISIBLE }?.start()
    }

    companion object {
        const val SUB = "works"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        seedEmptyIfMissing()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { handleBack() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    val u = req.url
                    if (u.host != "works.local") return null
                    val name = (u.path ?: "/index.html").trim('/').ifBlank { "index.html" }
                    if (name.contains("..")) return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    val bytes = WorkDir.read(this@WorksShelfActivity, name, SUB)
                        ?: return WebResourceResponse("text/html", "utf-8",
                            ByteArrayInputStream("<meta charset=utf-8><p style='font-family:sans-serif;padding:24px'>这一件不在了。回作品架看看，或让她重新造一件。</p>".toByteArray()))
                    val mime = when {
                        name.endsWith(".html") -> "text/html"; name.endsWith(".js") -> "text/javascript"
                        name.endsWith(".css") -> "text/css"; name.endsWith(".png") -> "image/png"
                        name.endsWith(".jpg") || name.endsWith(".jpeg") -> "image/jpeg"; else -> "application/octet-stream"
                    }
                    return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(bytes))
                }
                override fun onPageFinished(view: WebView, url: String) {
                    pushState(force = true)
                    showMenuButton() // 进页先露一下让人知道入口在哪, 静止后自己淡出
                }
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        // 滑动/触摸时圆钮淡入, 停手几秒淡出: 触摸只观察不消费, 页面滚动照常
        web.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> showMenuButton()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleHideMenuButton()
            }
            false
        }
        web.setOnScrollChangeListener { _, _, _, _, _ -> showMenuButton() }
        root.addView(web)
        root.addView(menuButton())
        setContentView(root)
        web.loadUrl("https://works.local/index.html")
    }

    /** 圆钮淡入并重置隐藏计时: 滑动/触摸/进页时调, 静止 2.8 秒后淡出 */
    private fun showMenuButton() {
        val btn = menuBtn ?: return
        handler.removeCallbacks(hideMenuBtn)
        if (btn.visibility != View.VISIBLE) { btn.visibility = View.VISIBLE; btn.alpha = 0f }
        btn.animate().cancel()
        btn.animate().alpha(0.55f).setDuration(180).start()
        scheduleHideMenuButton()
    }

    private fun scheduleHideMenuButton() {
        handler.removeCallbacks(hideMenuBtn)
        handler.postDelayed(hideMenuBtn, 2800)
    }

    /** 半透明小圆钮: 回列表/退出的入口, 不许长成标题栏; 贴右下角避开手势条 */
    private fun menuButton(): TextView {
        val size = Ui.dp(this, 38)
        val btn = TextView(this).apply {
            text = "⋯"; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Ui.TEXT); alpha = 0.55f; isClickable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Ui.BG); setStroke(Ui.dp(this@WorksShelfActivity, 1), Ui.SUB)
            }
            layoutParams = FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                marginEnd = Ui.dp(this@WorksShelfActivity, 14)
                bottomMargin = Ui.dp(this@WorksShelfActivity, 18)
            }
            setOnClickListener { showMenu(this) }
        }
        menuBtn = btn
        // 全屏下手势条压着圆钮点不到: 按系统栏 inset 把它抬起来, 页面本身仍整页铺满
        btn.setOnApplyWindowInsetsListener { v, insets ->
            val nav = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            (v.layoutParams as FrameLayout.LayoutParams).bottomMargin = nav + Ui.dp(this, 14)
            v.requestLayout()
            insets
        }
        return btn
    }

    /**
     * 圆角菜单(2026-12-27): 系统 PopupMenu 是直角方块, 与作品架圆角卡片不搭。
     * 自绘 PopupWindow: 20dp 圆角 + 细描边 + 投影, 条目按下有底色, 圆角处裁剪不漏方角。
     */
    private fun showMenu(anchor: TextView) {
        menuOpen = true
        handler.removeCallbacks(hideMenuBtn)
        val radius = Ui.dp(this, 20).toFloat()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = radius
                setColor(Ui.SURFACE)
                setStroke(Ui.dp(this@WorksShelfActivity, 1), Ui.STROKE)
            }
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            setPadding(0, Ui.dp(this@WorksShelfActivity, 6), 0, Ui.dp(this@WorksShelfActivity, 6))
        }
        val popup = PopupWindow(box, Ui.dp(this, 196),
            ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            elevation = Ui.dp(this@WorksShelfActivity, 12).toFloat()
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            setOnDismissListener { menuOpen = false; scheduleHideMenuButton() }
        }
        val items = listOf(
            "回到作品架" to { web.loadUrl("https://works.local/index.html") },
            "退出作品架" to { finish() })
        items.forEachIndexed { i, (label, act) ->
            if (i > 0) box.addView(View(this).apply {
                setBackgroundColor(Ui.DIVIDER)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@WorksShelfActivity, 1))
                    .apply { marginStart = Ui.dp(this@WorksShelfActivity, 16)
                        marginEnd = Ui.dp(this@WorksShelfActivity, 16) }
            })
            box.addView(TextView(this).apply {
                text = label; textSize = Ui.FS_BASE; setTextColor(Ui.TEXT)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(this@WorksShelfActivity, 16), Ui.dp(this@WorksShelfActivity, 13),
                    Ui.dp(this@WorksShelfActivity, 16), Ui.dp(this@WorksShelfActivity, 13))
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed),
                        android.graphics.drawable.ColorDrawable(Ui.PRIMARY_LIGHT))
                    addState(intArrayOf(), android.graphics.drawable.ColorDrawable(0))
                }
                isClickable = true
                setOnClickListener { popup.dismiss(); act() }
            })
        }
        // 右对齐圆钮、浮在圆钮上方: 先量高再定位, 不贴屏边不压手势条
        box.measure(View.MeasureSpec.makeMeasureSpec(Ui.dp(this, 196), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        popup.showAsDropDown(anchor, -(Ui.dp(this, 196) - anchor.width),
            -(box.measuredHeight + anchor.height + Ui.dp(this, 8)))
    }

    /** index 缺失才补空状态页; 已有 index 和作品文件一概不动, 预置永不恢复 */
    private fun seedEmptyIfMissing() {
        if (WorkDir.read(this, "index.html", SUB) != null) return
        runCatching { assets.open("works/index.html").use {
            WorkDir.write(this, "index.html", it.readBytes(), SUB) } }
    }

    /** 小房间状态绑真实事件: 等批准 > 干活(对话运行中) > 睡觉(闲着) */
    private fun currentState(): String = when {
        SecurityUi.snapshot().any { it.status == "PENDING" } -> "waiting"
        LocalEngine.chatRunning -> "typing"
        else -> "sleeping"
    }

    private fun pushState(force: Boolean = false) {
        val s = currentState()
        if (!force && s == lastState) return
        lastState = s
        if (::web.isInitialized) web.evaluateJavascript("window.__nyralState&&window.__nyralState('$s')", null)
    }

    private val ticker = object : Runnable {
        override fun run() { pushState(); handler.postDelayed(this, 1000) }
    }

    /** 返回先退网页历史, 历史空了才退作品架; 两条返回通道共用这一份判断 */
    private fun handleBack() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else finish()
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() {
        super.onPause(); handler.removeCallbacks(ticker); handler.removeCallbacks(hideMenuBtn)
    }

    // API33 以下兜底; 33+ 系统走 OnBackInvokedCallback 不调这里
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { handleBack() }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        if (::web.isInitialized) runCatching { web.destroy() }
        super.onDestroy()
    }
}
