package io.github.aixtin.nyral.render

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.browser.bitmapLooksBlank
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import io.github.aixtin.nyral.chat.pump
import io.github.aixtin.nyral.chat.stopLoading
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add

/**
 * 网页卡静止截图占位(2026-12-27): 气泡里不跑活 WebView。
 * 为什么: atin 真机——内嵌网页自己运行, 首次打开软件上滑到卡片处
 * 卡顿一下。活 WebView 的构造+JS+动画全压在滚动那一帧上。
 * 改法: 气泡里只放一张截图(ImageView, 滚动零负担), 截图离屏生成
 * 一次后落盘缓存(cacheDir/webcard), 历史重进/滚动回收直接读图,
 * 不重载不白屏; 活 WebView 只在双击全屏时创建, 返回时截一张新的
 * 换掉占位再销毁。生成串行排队+延后一拍, 多张卡不抢滚动帧。
 * 本地作品文件改了要换图: 生成时记文件内容哈希, 本进程首次见到
 * 缓存图时后台核对一次, 对不上就重新生成(她改完作品不用清缓存)。
 * 外部网页截图是预览不是实时: 可能过期, 全屏进去是活页面, 返回
 * 时刷新占位。截图加载带使用者登录态(与浏览器同 Cookie 罐),
 * 所以只对她明确写进回复的卡生成, 不预抓任何链接。
 */
internal object WebCardSnapshot {

    private val memory = LruCache<String, Bitmap>(24)
    private val handler = Handler(Looper.getMainLooper())
    private val waiters = HashMap<String, MutableList<Pair<(Bitmap) -> Unit, () -> Unit>>>()
    private val queue = ArrayDeque<MarkdownSegment.Web>()
    private val validated = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private var running = false

    /** 缓存键(纯函数, 单测钉死): 目标+高度档+种类, 高度不同构图不同不能共用一张 */
    internal fun snapshotKey(seg: MarkdownSegment.Web): String =
        (if (seg.external) "ext:" else "works2:") + seg.path + ":" + seg.heightDp

    private fun diskFile(context: Context, key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "webcard").apply { mkdirs() }, "$hash.jpg")
    }

    /** 同步查缓存(内存→落盘): 命中直接上图, 这是滚动不卡的那条路 */
    fun cached(context: Context, seg: MarkdownSegment.Web): Bitmap? {
        val key = snapshotKey(seg)
        val bmp = memory.get(key) ?: runCatching {
            val f = diskFile(context, key)
            if (f.exists()) BitmapFactory.decodeFile(f.path) else null
        }.getOrNull()
        // 旧版把本地卡的空白截图缓存了下来(2027-01-01 白条): 作废重生成,
        // 不然代码修好了, 历史卡片还顶着旧白图。
        if (bmp != null && !seg.external && bitmapLooksBlank(bmp)) {
            memory.remove(key)
            runCatching { diskFile(context, key).delete() }
            return null
        }
        return bmp?.also { memory.put(key, it) }
    }

    /**
     * 确保占位图存在: 没缓存就排队离屏生成, 有缓存的本地作品后台核对
     * 文件是否改过。onReady 在主线程回调(可能多次: 先旧图后新图)。
     * 生成失败不回调, 调用方留文字占位; 60 秒内不重复重试防刷屏加载。
     */
    fun ensure(
        context: Context, seg: MarkdownSegment.Web,
        onReady: (Bitmap) -> Unit, onFail: () -> Unit = {},
    ) {
        if (seg.pending) return
        val key = snapshotKey(seg)
        val hit = cached(context, seg)
        if (hit != null) {
            onReady(hit)
            validateWorksOnce(context, seg, key, onReady)
            return
        }
        val lastFail = failedAt[key] ?: 0L
        if (System.currentTimeMillis() - lastFail < 60_000L) { onFail(); return }
        synchronized(waiters) {
            waiters[key]?.let { it.add(onReady to onFail); return }
            waiters[key] = mutableListOf(onReady to onFail)
            queue.addLast(seg)
        }
        pump(context.applicationContext)
    }

    /** 全屏返回时把活页面当前画面存为新占位(调用方已做空白守卫) */
    fun save(context: Context, seg: MarkdownSegment.Web, bmp: Bitmap) {
        val key = snapshotKey(seg)
        memory.put(key, bmp)
        val app = context.applicationContext
        Thread {
            runCatching {
                diskFile(app, key).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                if (!seg.external) worksHash(app, seg)?.let { h ->
                    File(diskFile(app, key).path + ".hash").writeText(h)
                }
            }
        }.start()
    }

    private fun worksHash(context: Context, seg: MarkdownSegment.Web): String? {
        val bytes = readCardFile(context, seg.path) ?: return null
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun validateWorksOnce(
        context: Context, seg: MarkdownSegment.Web, key: String, onReady: (Bitmap) -> Unit,
    ) {
        if (seg.external) return
        synchronized(validated) { if (!validated.add(key)) return }
        val app = context.applicationContext
        Thread {
            val sidecar = runCatching { File(diskFile(app, key).path + ".hash").readText().trim() }
                .getOrNull()
            val now = worksHash(app, seg)
            // 文件没了(now=null)不重生成: 占位图留着比白屏强, 全屏会给不存在提示
            if (now != null && now != sidecar) {
                handler.post {
                    synchronized(waiters) {
                        waiters[key]?.add(onReady to {}) ?: run {
                            waiters[key] = mutableListOf(onReady to {}); queue.addLast(seg)
                        }
                    }
                    pump(app)
                }
            }
        }.start()
    }

    private fun pump(app: Context) {
        if (running) return
        val seg = synchronized(waiters) { if (queue.isEmpty()) null else queue.removeFirst() }
            ?: return
        running = true
        // 延后一拍再起离屏 WebView: 卡片刚滑进屏幕那几帧先让给滚动
        handler.postDelayed({ generate(app, seg) }, 350)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun generate(app: Context, seg: MarkdownSegment.Web) {
        val key = snapshotKey(seg)
        val density = app.resources.displayMetrics.density
        val wPx = (360 * density).toInt()
        val hPx = (seg.heightDp * density).toInt()
        // 本次生成只收尾一次: finished 路径与超时兜底谁先到谁算
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var web: WebView
        web = WebView(app).apply {
            // 离屏铁律同 BrowserOffscreen: 永不挂父容器, 软件层才截得到
            visibility = View.INVISIBLE
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            configureCardWeb(this, seg.external)
            webViewClient = cardWebClient(app, seg.external,
                onFinished = { scheduleDraw(app, seg, key, web, done) })
        }
        web.measure(
            View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY))
        web.layout(0, 0, wPx, hPx)
        loadCardTarget(app, web, seg)
        // 超时兜底: 慢站/挂死不堵队列, 截已渲染部分, 还不行就放弃等下次
        handler.postDelayed({ finishGenerate(app, seg, key, web, done, drawCard(web, seg)) }, 14_000)
    }

    private fun scheduleDraw(
        app: Context, seg: MarkdownSegment.Web, key: String, web: WebView,
        done: java.util.concurrent.atomic.AtomicBoolean,
    ) {
        // finished 不等于画完(canvas/3D/框架首帧晚一拍), 等 700ms 再截;
        // 近乎纯色多半还没画出来, 再等一拍重截, 第二次还纯色就认了
        // (真白页面也存在, 不能无限等)
        handler.postDelayed({
            val bmp = drawCard(web, seg)
            if (bmp != null && bitmapLooksBlank(bmp)) {
                handler.postDelayed({
                    val again = drawCard(web, seg) ?: bmp
                    // 本地卡截出纯色多半是文件没读到/图没画出来(2027-01-01
                    // 白条): 不缓存空白图, 按失败走, 占位文字明说, 下次
                    // 滑到卡片处还会重试; 外部真白页面照旧认。
                    finishGenerate(app, seg, key, web, done,
                        if (!seg.external && bitmapLooksBlank(again)) null else again)
                }, 900)
            } else finishGenerate(app, seg, key, web, done, bmp)
        }, 700)
    }

    private fun finishGenerate(
        app: Context, seg: MarkdownSegment.Web, key: String, web: WebView,
        done: java.util.concurrent.atomic.AtomicBoolean, bmp: Bitmap?,
    ) {
        if (!done.compareAndSet(false, true)) return
        runCatching { web.stopLoading(); web.destroy() }
        if (bmp != null) save(app, seg, bmp) else failedAt[key] = System.currentTimeMillis()
        val cbs = synchronized(waiters) { waiters.remove(key) } ?: emptyList()
        running = false
        if (bmp != null) cbs.forEach { it.first(bmp) } else cbs.forEach { it.second() }
        handler.postDelayed({ pump(app) }, 150)
    }

    private fun drawCard(web: WebView, seg: MarkdownSegment.Web): Bitmap? = runCatching {
        if (web.width <= 0 || web.height <= 0) return null
        Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(if (seg.external) Color.WHITE else Ui.SURFACE)
            web.draw(Canvas(it))
        }
    }.getOrNull()
}
