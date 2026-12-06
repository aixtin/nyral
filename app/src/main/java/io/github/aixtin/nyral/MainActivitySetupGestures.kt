package io.github.aixtin.nyral

import android.graphics.Rect
import android.media.MediaPlayer
import android.os.Build
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import android.widget.Toast
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
internal fun MainActivity.setupBrowserControllers() {
    // 抽屉跟手拖拽: root 拦截水平边缘/遮罩手势, 1:1 跟随 + 抬手吸附(替代旧 fling 固定动画)
    drawerDrag = DrawerDragController(this)
    // 右侧整屏浏览器页 + 右缘滑入控制器
    browserPage = BrowserPage(this)
    browserSlide = BrowserSlideController(this)
    // AI open_browser 工具桥接: 主线程打开全屏浏览器页
    LocalEngine.onOpenBrowser = { url ->
        if (browserPage.taken) {
            TAKEN_HINT
        } else {
            runOnUiThread { browserPage.open(url) }
            // 等待页面加载完成并同步扫描回填, 确保后续 browser_scan/click 拿到新页元素(慢网/重站点防串页)
            // 2026-12-05: 回执按真实加载结果给, 不再无条件说"已打开"
            val ok = browserPage.waitLoaded(10_000)
            if (ok) {
                browserPage.scanSync(4000)
                "已打开: $url (页面已加载完成, 可直接 scan/click)"
            } else {
                "页面打开超时: 10 秒内未完成加载(慢网或被拦截), 可先 browser(action=text) 看当前内容"
            }
        }
    }
    // 2026-12-05: 读取类也过闸——关页后不再读幽灵 DOM, 接管期间 AI 也不该继续扫页面
    LocalEngine.onBrowserScan = { browserOp {
        browserPage.scanSync(4000)
        browserPage.elementsSnapshot().toString()
    } }
    LocalEngine.onBrowserText = { browserOp { browserPage.fetchTextSync(4000) } }
    // 2026-12-05: 用户接管期间操作类工具一律拒绝, AI 收到提示后自然停下等交还
    LocalEngine.onBrowserScroll = { d -> browserOp { browserPage.scrollBySync(d) } }
    LocalEngine.onBrowserClick = { i -> browserOp { browserPage.clickIndex(i) } }
    LocalEngine.onBrowserType = { i, t -> browserOp { browserPage.typeIndex(i, t) } }
    LocalEngine.onBrowserUpload = { i, local -> browserOp { browserPage.uploadIndex(i, local) } }
    LocalEngine.onBrowserClear = { full -> browserPage.clearCacheForAi(full) }
    LocalEngine.onBrowserSaveCookies = { site -> browserPage.cookieStringFor(site) }
    // 2026-12-05: AI 主动关页 / 交还用户接管(遇到验证码时由模型自己交权, 不必等用户点)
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
            runOnUiThread { if (browserPage.taken != on) browserPage.toggleTakeover() }
            if (on) "已交还用户接管: 用户现在可直接点网页(验证码/登录)。用户答复后再调 browser(action=takeover,on=false) 交还 AI"
            else "已交还 AI 继续操作"
        }
    }
    // AI ask_user 澄清桥接: 主线程弹原生选择框等待用户点选, work 线程阻塞同步返回用户选择回注模型
    LocalEngine.onAskUser = { question, options, allowCustom ->
        val latch = CountDownLatch(1)
        val answer = arrayOfNulls<String>(1)
        val picked = java.util.concurrent.atomic.AtomicBoolean(false)
        runOnUiThread {
            try {
                showAskUserDialog(question, options, allowCustom) { sel ->
                    if (picked.compareAndSet(false, true)) {
                        answer[0] = sel
                        latch.countDown()
                    }
                }
            } catch (e: Exception) {
                if (picked.compareAndSet(false, true)) {
                    answer[0] = "弹窗失败: ${e.message}"
                    latch.countDown()
                }
            }
        }
        // 阻塞等待用户点选(对话框取消/关闭即返回, 此超时仅为极端兜底)
        latch.await(120, TimeUnit.SECONDS)
        val sel = answer[0] ?: "用户未作答(超时/取消)"
        // 交互留痕: 系统气泡 + 记入 session_msgs(主线程)
        val finalSel = sel
        runOnUiThread {
            appendSys(getString(R.string.ask_user_trace, question, finalSel))
            messages.add(MemoryDb.SessionMsg(
                "system",
                getString(R.string.ask_user_trace, question, finalSel),
                "", "", "", System.currentTimeMillis(), -1))
            currentSaved = false
            maybeSaveCurrent()
        }
        sel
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
            if (drawerDrag.isDragging() || browserSlide.isDragging()) return false
            val dx = e2.x - (e1?.x ?: e2.x)
            val dy = e2.y - (e1?.y ?: e2.y)
            if (abs(dx) > abs(dy) * 1.5f && abs(dx) > dp(60).toFloat() && abs(velocityX) > 500f) {
                // 兜底 fling 与控制器方向一致: 展开态仅反方向快甩才收(汉堡=右滑, 抽屉=左滑);
                // 控制器拖拽中(isDragging)时让位, 避免兜底 fling 与 snap 动画打架(收到半路又弹出)
                // 2026-10-08 手势规则重定义: 关闭态不再用滑动手势展开(抽屉/浏览器/汉堡均走控件), 仅保留展开态反向快甩关闭兜底
                if (browserPage.hamburgerOpen && dx > 0) browserPage.collapseHamburger()
                else if (drawerOpen && dx < 0) closeDrawer()
                return true
            }
            return false
        }
    })
}
/** 汉堡面板展开时屏蔽整屏系统返回手势: 右缘左滑不再被当返回收起面板; 收起时恢复抽屉/浏览器默认排除区 */
internal fun MainActivity.setHamburgerGestureExclusion(enabled: Boolean) {
    if (Build.VERSION.SDK_INT >= 29) {
        hamburgerExclusionActive = enabled
        try {
            root.systemGestureExclusionRects = if (enabled) {
                listOf(Rect(0, 0, root.width, root.height))
            } else {
                listOf(
                    Rect(0, 0, DRAWER_WIDTH, root.height),
                    Rect(root.width - root.width / 3, 0, root.width, root.height)
                )
            }
        } catch (_: Exception) {}
    }
}
internal fun MainActivity.setupSystemGestures() {
    setContentView(root)
    // 全面屏手势导航(Android10+): 左边缘横滑默认是系统"返回", 会抢走抽屉跟手手势。
    // 学 AndroidX DrawerLayout / QQ 侧边栏: 把整块抽屉区域(左缘 0..280dp 宽, 全屏高)声明为系统手势排除区,
    // 该区域内系统返回全程让位, 边缘慢拖 1:1 跟手; 区域之外(屏幕右侧/中间)系统返回照常。
    // (系统文档称每边沿边长度限 200dp, 但 DrawerLayout 式整块排除在 Android12+ 及国产 ROM 实践中全屏有效, 微信/QQ 同款)
    if (Build.VERSION.SDK_INT >= 29) {
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.height > 0) {
                // 汉堡展开期间保持全屏排除(由 setHamburgerGestureExclusion 管理); 否则恢复默认排除区
                v.systemGestureExclusionRects = if (hamburgerExclusionActive) {
                    listOf(Rect(0, 0, v.width, v.height))
                } else {
                    listOf(
                        Rect(0, 0, DRAWER_WIDTH, v.height),
                        Rect(v.width - v.width / 3, 0, v.width, v.height)
                    )
                }
            }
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
    // 首次布局完成即预锁定浏览器窗口尺寸(浏览器初始在屏幕外, 不可见): 打开/手势拖动时已是中间尺寸, 消灭"先全屏再跳变"
    root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            if (browserPageOrNull() != null && titleBar.height > 0 && inputBar.height > 0) {
                adjustBrowserWindow()
                root.viewTreeObserver.removeOnGlobalLayoutListener(this)
            }
        }
    })
    // 布局完成后(OnGlobalLayout保证高度已测量): 按单行输入框中心精确计算按钮bottomMargin, 只执行一次;
    // 之后输入多行margin不变 -> 按钮相对屏幕底部位置固定, 与输入框居中
    // 所有底栏按钮(micBtn/attachBtn/modelBtn/sendBtn/stopBtn)统一走同一套计算, 不再各自硬编码偏移
    inputBar.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            // D5-4: 底栏纵向化后按钮对齐基准改为输入行(状态带不再参与计算)
            val ibh = inputRowBar.height
            val ih = input.height
            if (ibh > 0 && ih > 0) {
                val bh = dp(36)
                // 以输入框中心为基准算出底边距, 再统一微调 7dp 抵消视觉偏上(作用于全部按钮)
                // D5-4 fix2: 输入行不含底栏底部 padding, 补回以保持与旧基准(整栏高-顶padding)等价
                val bm = (ibh + inputBar.paddingBottom - ih / 2f - bh / 2f).toInt() - dp(7)
                val setMargin = { btn: View ->
                    btn.layoutParams = (btn.layoutParams as FrameLayout.LayoutParams).apply {
                        gravity = Gravity.BOTTOM
                        bottomMargin = bm
                    }
                }
                // D5-5: modelBtn 移到附件行(垂直居中), 不再参与输入行按钮对齐
                setMargin(micBtn)
                setMargin(attachBtn2)
                setMargin(attachBtn)
                setMargin(sendBtn)
                setMargin(stopBtn)
                inputBar.viewTreeObserver.removeOnGlobalLayoutListener(this)
            }
        }
    })
}

/** 用户接管期间的操作闸门(2026-12-05): 统一拒绝, 避免四份 if 把入口函数顶过复杂度阈值 */
private fun MainActivity.browserOp(block: () -> String): String = when {
    !browserPage.open -> BROWSER_CLOSED_HINT
    browserPage.taken -> TAKEN_HINT
    else -> block()
}
