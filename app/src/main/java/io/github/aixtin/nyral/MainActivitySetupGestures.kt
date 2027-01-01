package io.github.aixtin.nyral

import android.graphics.Rect
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.Toast
import android.widget.FrameLayout
import kotlin.math.abs
import io.github.aixtin.nyral.app.DrawerDragController
import io.github.aixtin.nyral.app.closeDrawer
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.BROWSER_CLOSED_HINT
import io.github.aixtin.nyral.browser.BrowserPage
import io.github.aixtin.nyral.browser.TAKEN_HINT
import io.github.aixtin.nyral.browser.WebProbeFormat
import io.github.aixtin.nyral.browser.bitmapFrameMark
import io.github.aixtin.nyral.browser.bitmapLooksBlank
import io.github.aixtin.nyral.browser.browserOffscreen
import io.github.aixtin.nyral.browser.callWebMcpTool
import io.github.aixtin.nyral.browser.captureVisibleWebView
import io.github.aixtin.nyral.browser.clearCacheForAi
import io.github.aixtin.nyral.browser.clickIndex
import io.github.aixtin.nyral.browser.clickText
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.cookieStringFor
import io.github.aixtin.nyral.browser.drawWebViewSoftware
import io.github.aixtin.nyral.browser.elementsSnapshot
import io.github.aixtin.nyral.browser.ensureLoad
import io.github.aixtin.nyral.browser.expandFromCapsule
import io.github.aixtin.nyral.browser.fetchTextSync
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.browser.probeNow
import io.github.aixtin.nyral.browser.scanSync
import io.github.aixtin.nyral.browser.scrollBySync
import io.github.aixtin.nyral.browser.showTakeoverBanner
import io.github.aixtin.nyral.browser.toggleTakeover
import io.github.aixtin.nyral.browser.typeIndex
import io.github.aixtin.nyral.browser.uploadIndex
import io.github.aixtin.nyral.browser.waitLoaded
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tools.WebTools
internal fun MainActivity.setupBrowserControllers() {
    // 抽屉跟手拖拽: root 拦截水平边缘/遮罩手势, 1:1 跟随 + 抬手吸附(替代旧 fling 固定动画)
    drawerDrag = DrawerDragController(this)
    // 前台浏览器全屏层(无抽屉手势: 入口只有胶囊/暗号卡/show=true)
    browserPage = BrowserPage(this)
    // 启动完成后预装载欢迎页, 展开全屏直接见欢迎页, 不再白屏等待
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        if (!browserPage.open) browserPage.ensureLoad()
    }, 5000)
    // AI open_browser 工具桥接: 默认挂胶囊不盖聊天, show=true 才展开全屏接管
    LocalEngine.onOpenBrowser = { url, show, showReason ->
        if (browserPage.taken) {
            TAKEN_HINT
        } else {
            runOnUiThread { browserPage.open(url, show = show, showReason = showReason) }
            // 等待页面加载完成并同步扫描回填, 确保后续 browser_scan/click 拿到新页元素(慢网/重站点防串页)
            // 2026-12-05: 回执按真实加载结果给, 不再无条件说"已打开"
            val ok = browserPage.waitLoaded(10_000)
            if (ok) {
                browserPage.scanSync(4000)
                (if (show) "已展开浏览器全屏层: $url (页面已加载完成; 系统横幅已把理由和接管/交还按钮给使用者, 你不用在正文喊他点接管, 全屏盖着聊天他看不见)"
                 else "已打开并挂成胶囊(没盖聊天): $url (页面已加载完成, 可直接 scan/click)") +
                    // 工具回显钉死(2026-12-27 atin: 她调用浏览器不丢暗号卡):
                    // 打开了也要在正文留卡, 不然划历史预览就没了; 胶囊收起一并交代
                    (if (url?.startsWith("http://") == true || url?.startsWith("https://") == true)
                        "\n回复正文里必须丢一张网页暗号卡留预览(单独一行围栏):\n```nyral-web $url\n```\n" +
                        (if (show) "并告诉使用者: 处理完点顶栏「收起」可缩成胶囊挂着不挡聊天, 点胶囊展开全屏。"
                         else "并告诉使用者: 浏览器已挂成胶囊不挡聊天, 点胶囊展开全屏, 卡片双击全屏看活页面。")
                     else "") +
                    WebProbeFormat.toolsSuffix(browserPage.webProbeJson)
            } else {
                "页面打开超时: 10 秒内未完成加载(慢网或被拦截), 可先 browser(action=text) 看当前内容"
            }
        }
    }
    // 2026-12-05: 读取类也过闸——关页后不再读幽灵 DOM, 接管期间 AI 也不该继续扫页面
    LocalEngine.onBrowserScan = { browserOp {
        browserPage.scanSync(4000)
        // 探到的 WebMCP 工具跟元素清单一起给她; 没探到尾巴为空, 不加噪音
        browserPage.elementsSnapshot().toString() +
            WebProbeFormat.toolsSuffix(browserPage.webProbeJson)
    } }
    LocalEngine.onBrowserProbe = { browserOp { browserPage.probeNow() } }
    LocalEngine.onBrowserWebMcpCall = { name, args -> browserOp { browserPage.callWebMcpTool(name, args) } }
    LocalEngine.onBrowserText = { browserOp { browserPage.fetchTextSync(4000) } }
    // 2026-12-05: 使用者接管期间操作类工具一律拒绝, AI 收到提示后自然停下等交还
    LocalEngine.onBrowserScroll = { d -> browserOp { browserPage.scrollBySync(d) } }
    LocalEngine.onBrowserClick = { i -> browserOp { browserPage.clickIndex(i) } }
    LocalEngine.onBrowserClickText = { t -> browserOp { browserPage.clickText(t) } }
    LocalEngine.onBrowserType = { i, t -> browserOp { browserPage.typeIndex(i, t) } }
    LocalEngine.onBrowserUpload = { i, local -> browserOp { browserPage.uploadIndex(i, local) } }
    LocalEngine.onBrowserClear = { full -> browserPage.clearCacheForAi(full) }
    LocalEngine.onBrowserSaveCookies = { site -> browserPage.cookieStringFor(site) }
    // 浏览器截图回传(2026-12-26, 2026-12-27 修滚动后空白): PixelCopy 复制窗口合成帧,
    // JS 滚动后的画面也在帧里; 旧软件 Canvas draw 拿不到 GPU 合成内容, 滚后截出白底。
    // PixelCopy 失败才退回软件层 draw(见 BrowserCapture)。接管中也允许 shot(只看不操作)
    LocalEngine.onBrowserShot = {
        if (!browserPage.open) "浏览器当前未打开, 不要为截图展开全屏; 不露面看页用 browser(action=offscreen,url=...), 要活页面操作先 browser(action=open) 挂胶囊"
        else if (browserPage.capsuled) "浏览器收在胶囊里(使用者在翻历史), 画面在屏外截不到; 不要为截图展开全屏打扰使用者, 用 browser(action=offscreen,url=当前网址) 不露面看页"
        else {
            val w = browserPage.web
            // 截图前藏高亮圈+接管橙框: PixelCopy 截窗口合成帧会把覆盖层一起截进去,
            // 她看见橙框以为是自己页面代码的毛病。藏一帧再截, 截完恢复
            val hl = browserPage.highlight
            val frame = browserPage.takeoverFrame
            val hlWas = hl.visibility
            val frameWas = frame.visibility
            val banner = if (browserPage.bannerViewInitialized) browserPage.bannerView else null
            val bannerWas = banner?.visibility
            val hideLatch = java.util.concurrent.CountDownLatch(1)
            runOnUiThread {
                hl.visibility = android.view.View.INVISIBLE
                frame.visibility = android.view.View.INVISIBLE
                banner?.visibility = android.view.View.INVISIBLE
                hl.postDelayed({ hideLatch.countDown() }, 80)
            }
            hideLatch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            var bmp = try { captureVisibleWebView(this, w) } finally {
                runOnUiThread { hl.visibility = hlWas; frame.visibility = frameWas; if (banner != null && bannerWas != null) banner.visibility = bannerWas }
            }
            if (bmp == null) {
                val latch = java.util.concurrent.CountDownLatch(1)
                runOnUiThread {
                    bmp = runCatching { drawWebViewSoftware(w) }.getOrNull()
                    latch.countDown()
                }
                latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            val b = bmp
            if (b == null) "截图失败: 页面还没画出来, 稍等再 shot"
            else {
                val blankNote = if (bitmapLooksBlank(b)) "(画面近乎纯色, 可能页面还没渲染完, 稍等再 shot)" else ""
                val out = "[browser shot] 已截当前页(" + b.width + "x" + b.height + ", 接管高亮橙框已隐藏不入镜; 若画面仍有橙框那是接管标记不是页面内容)" +
                    blankNote + ", 图片注入本轮供查看 " + bitmapFrameMark(b)
                b.recycle()
                out
            }
        }
    }
    // 离屏渲染(2026-12-27): 不打开可见页, 后台 WebView 真渲染取文本+截图; 与真浏览器共享登录态
    LocalEngine.onBrowserOffscreen = { url, shot, timeoutMs, waitMs ->
        browserOffscreen(this, url, shot, timeoutMs, waitMs)
    }
    // 2026-12-05: AI 主动关页 / 交还使用者接管(遇到验证码时由模型自己交权, 不必等使用者点)
    LocalEngine.onBrowserClose = {
        if (!browserPage.open) "浏览器当前未打开"
        else {
            runOnUiThread { browserPage.close() }
            "已关闭浏览器页"
        }
    }
    LocalEngine.onBrowserTakeover = { on ->
        if (!browserPage.open) "浏览器当前未打开"
        else {
            // 交还使用者接管(验证码/登录)时浏览器若在胶囊里先展开, 不然他看不见要点的页
            runOnUiThread {
                if (on && browserPage.capsuled) browserPage.expandFromCapsule()
                // 横幅先挂再切接管态: toggleTakeover 交还方向会清理由,
                // 接管方向不清, 顺序反了横幅会被自己清掉
                if (on) browserPage.showTakeoverBanner()
                if (browserPage.taken != on) browserPage.toggleTakeover()
            }
            if (on) "已交还使用者接管: 使用者现在可直接点网页(验证码/登录)。使用者答复后再调 browser(action=takeover,on=false) 交还 AI"
            else "已交还 AI 继续操作"
        }
    }
    // AI ask_user 澄清桥接(2026-12-06 合并门禁底部面板): question 壳走 SecurityUi 队列,
    // work 线程阻塞等待使用者在底部面板点选/输入, 决策后同步返回文本回注模型
    LocalEngine.onAskUser = { question, options, allowCustom ->
        if (!SecurityUi.hasForeground()) {
            "[ask_user] 需要向你确认: $question (当前无界面可弹窗, AI 请基于已有信息自行判断继续)"
        } else {
            val answer = java.util.concurrent.atomic.AtomicReference<String>(null)
            // request 在 work 线程阻塞, 返回即已决策/超时(2 分钟由 SecurityUi 兜底)
            SecurityUi.request(this, tool = "ask_user", arg = question,
                risk = SecurityConfig.RiskLevel.LOW,
                template = "question", title = getString(R.string.ask_user_title),
                body = question, options = options, allowCustom = allowCustom,
                textResult = { answer.set(it) })
            val sel = answer.get() ?: "使用者未作答(超时/取消)"
            // 2026-12-07 使用者拍板: 留痕不进聊天流——问题已在面板展示, 决策即完事,
            // 聊天里那份只读复读是二次确认, 无操作价值; 选择经返回值回注模型
            sel
        }
    }
    // 自动落盘: 页面加载后检测到当前域 Cookie 变化即写入 site_auth.json(浏览器登录一次, 静默通道自动带登录态)
    browserPage.autoSaveCookie = { host, cookie ->
        val ok = runCatching {
            val jo = org.json.JSONObject()
                .put("action", "set").put("site", host).put("cookie", cookie)
            WebTools.siteAuth(this, jo.toString())
        }.getOrNull()?.contains("已保存") == true
        if (ok && autoSavedHinted.add(host)) {
            Toast.makeText(this, getString(R.string.ma_site_saved, host), Toast.LENGTH_SHORT).show()
        }
    }
}
internal fun MainActivity.setupSwipeDetector() {
    swipeDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (drawerDrag.isDragging()) return false
            val dx = e2.x - (e1?.x ?: e2.x)
            val dy = e2.y - (e1?.y ?: e2.y)
            if (abs(dx) > abs(dy) * 1.5f && abs(dx) > dp(60).toFloat() && abs(velocityX) > 500f) {
                // 兜底 fling: 左抽屉展开态左滑快甩关闭(浏览器全屏层无滑动手势, 返回/顶栏关闭)
                if (drawerOpen && dx < 0) closeDrawer()
                return true
            }
            return false
        }
    })
}
internal fun MainActivity.setupSystemGestures() {
    setContentView(root)
    // 全面屏手势导航(Android10+): 左边缘横滑默认是系统"返回", 会抢走抽屉跟手手势。
    // 学 AndroidX DrawerLayout / QQ 侧边栏: 把整块抽屉区域(左缘 0..280dp 宽, 全屏高)声明为系统手势排除区,
    // 该区域内系统返回全程让位, 边缘慢拖 1:1 跟手; 区域之外(屏幕右侧/中间)系统返回照常。
    // (系统文档称每边沿边长度限 200dp, 但 DrawerLayout 式整块排除在 Android12+ 及国产 ROM 实践中全屏有效, 微信/QQ 同款)
    root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (v.height > 0) {
            // 只排除左抽屉区: 右缘不再有浏览器手势, 系统返回照常
            v.systemGestureExclusionRects = listOf(Rect(0, 0, DRAWER_WIDTH, v.height))
        }
    }
    // 背景层只允许"变大"到当前完整窗口高度: 首次布局若赶上窗口还没完全展开/键盘动画中,
    // 记录到的高度会偏小, 以前只锁一次就永久裁掉底部(键盘收起后输入栏下面全白);
    // 这里持续监听, 只在 root 变高时抬高, 键盘压缩时保持不动(壁纸不跟随抬起)。
    root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            val rh = root.height
            if (rh <= 0) return
            val lp = bgLayer.layoutParams as FrameLayout.LayoutParams
            if (rh > lp.height) {
                lp.height = rh
                lp.gravity = Gravity.TOP
                bgLayer.layoutParams = lp
            }
        }
    })
}

/** 使用者接管期间的操作闸门(2026-12-05): 统一拒绝, 避免四份 if 把入口函数顶过复杂度阈值 */
private fun MainActivity.browserOp(block: () -> String): String = when {
    !browserPage.open -> BROWSER_CLOSED_HINT
    browserPage.taken -> TAKEN_HINT
    else -> block()
}
