package io.github.aixtin.nyral.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update

/**
 * 公式渲染(2026-12-27): $$...$$ 独立段 + $...$ 行内(InlineMath)共用一条路:
 * KaTeX 离屏渲染成图, 按公式文本+形态缓存 Bitmap(内存+落盘)。
 * 为什么渲染成图不常驻 WebView: 气泡里挂一串公式 WebView 滚动必爆,
 * 图挂 ImageView/ImageSpan 零负担。KaTeX 库+字体内嵌
 * assets/katex/render.html(MIT, 见 THIRD_PARTY_NOTICES), 离线可用。
 * 同一公式同时只渲染一次(流式更新反复触发也不开一串 WebView)。
 */
internal object MathSegmentView {

    val MARK = Any()
    private val cache = LruCache<String, Bitmap>(64)
    private val pending = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private var template: String? = null

    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    private fun keyFor(latex: String, display: Boolean) =
        // v2: 行内测宽修正后旧缓存(320dp 满宽图)作废
        latex + "|" + Ui.TEXT + "|" + if (display) "d2" else "i2"

    fun cached(context: Context, latex: String, display: Boolean): Bitmap? {
        val key = keyFor(latex, display)
        return cache.get(key) ?: loadDisk(context, key)?.also { cache.put(key, it) }
    }

    /** 异步渲染(行内公式用): 先查缓存, 没命中离屏渲染, 同公式并发只开一个 */
    fun renderAsync(context: Context, latex: String, display: Boolean, done: (Bitmap?) -> Unit) {
        cached(context, latex, display)?.let { done(it); return }
        val key = keyFor(latex, display)
        synchronized(pending) {
            pending[key]?.let { it.add(done); return }
            pending[key] = mutableListOf(done)
        }
        renderOffscreen(context, latex, key, display) { bmp ->
            val waiters = synchronized(pending) { pending.remove(key) } ?: emptyList()
            waiters.forEach { it(bmp) }
        }
    }

    fun create(context: Context, seg: MarkdownSegment.Math): View {
        val box = FrameLayout(context).apply {
            tag = MARK
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(context, Ui.SP2); bottomMargin = dp(context, Ui.SP2)
            }
        }
        val cached = cached(context, seg.latex, display = true)
        if (cached != null) {
            box.addView(imageView(context, cached))
        } else {
            // 先摆原文占位, 渲染好换图; 失败就留原文, 不白屏装死
            val tv = TextView(context).apply {
                text = seg.latex; textSize = Ui.FS_SM; gravity = Gravity.CENTER
                setTextColor(Ui.SUB)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            box.addView(tv)
            if (!seg.pending) renderAsync(context, seg.latex, display = true) { bmp ->
                if (bmp != null && box.parent != null) {
                    box.removeAllViews(); box.addView(imageView(context, bmp))
                }
            }
        }
        return box
    }

    fun update(view: View, seg: MarkdownSegment.Math): Boolean {
        if (view.tag !== MARK) return false
        // 流式占位收尾闭合: 原地换成渲染图, 与历史重进同一路径(先查缓存)
        val box = view as FrameLayout
        if (!seg.pending && box.childCount > 0 && box.getChildAt(0) is TextView) {
            val fresh = create(view.context, seg) as FrameLayout
            box.removeAllViews()
            while (fresh.childCount > 0) { val c = fresh.getChildAt(0); fresh.removeView(c); box.addView(c) }
        }
        return true
    }

    // 历史重进一致: 公式图落盘缓存, 重进不重新离屏渲染, 也不闪原文
    private fun diskFile(context: Context, key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "katex").apply { mkdirs() }, "$hash.png")
    }
    private fun loadDisk(context: Context, key: String): Bitmap? = runCatching {
        val f = diskFile(context, key)
        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null
    }.getOrNull()
    private fun saveDisk(context: Context, key: String, bmp: Bitmap) {
        runCatching { diskFile(context, key).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun imageView(context: Context, bmp: Bitmap): ImageView =
        ImageView(context).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    @SuppressLint("SetJavaScriptEnabled")
    private fun renderOffscreen(
        context: Context, latex: String, key: String, display: Boolean,
        done: (Bitmap?) -> Unit,
    ) {
        val tpl = template ?: runCatching {
            context.assets.open("katex/render.html").bufferedReader().readText()
        }.getOrNull()?.also { template = it }
        if (tpl == null) { done(null); return }
        val color = String.format("#%06X", 0xFFFFFF and Ui.TEXT)
        // 独立公式 18px 居中大排; 行内跟正文字号(15sp)左对齐紧裁, 嵌进句子不跳行
        val fontCss = if (display) 18
            else (Ui.FS_BASE * context.resources.configuration.fontScale).toInt().coerceAtLeast(10)
        val html = tpl
            .replace("__LATEX_JSON__", JSONObject.quote(latex))
            .replace("__COLOR__", color)
            .replace("__ALIGN__", if (display) "center" else "left")
            .replace("__FONTSIZE__", fontCss.toString())
            .replace("__DISPLAY__", if (display) "true" else "false")
        // 行内公式画布放宽: 长公式在 320dp 里会被 overflow:hidden 裁尾(2026-12-28 atin 真机
        // 3^2+4^2=9+16 右端被切); 独立公式整宽居中仍 320。行内超气泡宽在 InlineMath 缩放。
        val widthPx = dp(context, if (display) 320 else 720)
        val web = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            setBackgroundColor(0)
            // 离屏 draw 必须软件层: 硬件加速内容在 GPU, 软件 Canvas 截不到(截图空白老坑)
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        var finished = false
        fun finish(bmp: Bitmap?) {
            if (finished) return; finished = true
            if (bmp != null) { cache.put(key, bmp); saveDisk(context, key, bmp) }
            Handler(Looper.getMainLooper()).post {
                done(bmp); runCatching { web.destroy() }
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                // 等字体/KaTeX 落定再量尺寸截图, 太早截是空白(离屏截图老坑)
                // 不能用 view.postDelayed: 离屏 WebView 没 attach, 动作排队永不执行,
                // 公式永远停在原文占位(2026-12-27 真机实锤), 走主线程 Handler
                Handler(Looper.getMainLooper()).postDelayed({
                    view.evaluateJavascript(
                        // 量 .katex 真实内容宽: #m 是块级元素 scrollWidth 恒等于画布宽,
                        // 此前行内 span 全是 320dp 宽, 公式在行中靠右时整段溢出气泡被裁
                        "(function(){var e=document.getElementById('m');" +
                            "var k=e?e.querySelector('.katex'):null;" +
                            "var r=k?k.getBoundingClientRect():null;" +
                            "return e?Math.ceil(r?r.width:e.scrollWidth)+','+e.scrollHeight:'0,0'})()"
                    ) { raw ->
                        val parts = raw?.trim('"')?.split(",") ?: emptyList()
                        val density = context.resources.displayMetrics.density
                        val wCss = parts.getOrNull(0)?.toFloatOrNull()?.toInt() ?: 0
                        val hCss = parts.getOrNull(1)?.toFloatOrNull()?.toInt() ?: 0
                        val hPx = if (hCss > 0) (hCss * density).toInt()
                            .coerceIn(dp(context, 16), dp(context, 400)) else dp(context, 64)
                        // 行内紧裁到公式实际宽; 独立公式整宽居中
                        val bmpW = if (display) widthPx
                            else if (wCss > 0) ((wCss + 8) * density).toInt().coerceIn(dp(context, 8), widthPx)
                            else widthPx
                        view.measure(
                            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY))
                        view.layout(0, 0, widthPx, hPx)
                        Handler(Looper.getMainLooper()).postDelayed({
                            val bmp = runCatching {
                                Bitmap.createBitmap(bmpW, hPx, Bitmap.Config.ARGB_8888).also {
                                    view.draw(Canvas(it))
                                }
                            }.getOrNull()
                            finish(bmp)
                        }, 120)
                    }
                }, 250)
            }
        }
        web.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(context, 64), View.MeasureSpec.EXACTLY))
        web.layout(0, 0, widthPx, dp(context, 64))
        web.loadDataWithBaseURL("https://katex.local/", html, "text/html", "utf-8", null)
        Handler(Looper.getMainLooper()).postDelayed({ finish(null) }, 6000)
    }
}
