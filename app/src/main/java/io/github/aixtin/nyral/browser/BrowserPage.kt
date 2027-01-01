package io.github.aixtin.nyral.browser

import android.annotation.SuppressLint
import android.view.View
import android.net.Uri
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import android.os.Looper
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.MainActivity

/**
 * 前台浏览器全屏层(2026-12-27 砍抽屉后唯一形态, 旧抽屉备份在
 * backups_browser_drawer_20261227/): 气泡暗号卡静止预览双击全屏、
 * 胶囊挂活页面点开全屏、browser open 默认胶囊、show=true 全屏展开,
 * 四条路最后都落到这一层。顶栏: 后退/地址栏/刷新/接管/收起/关闭;
 * 接管橙框只在全屏层出现, 截图前隐藏。Cookie 与离屏/暗号卡共用
 * 同一本账(WebView 默认 profile), 本层不清缓存不清 Cookie。
 */
@SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
internal class BrowserPage(internal val act: MainActivity) {

    internal lateinit var root: FrameLayout
    // WebView 懒创建: 冷启动不再构造 WebView(Trichrome provider 的 ApkAssets.nativeLoad 是启动 ANR 根因),
    // 仅真正打开网页/首次访问 web 时才创建, 由 createWeb() 挂到 root 底层
    private var webImpl: WebView? = null
    internal val web: WebView
        get() {
            webImpl?.let { return it }
            if (Looper.myLooper() == Looper.getMainLooper()) return createWeb().also { webImpl = it }
            // 非主线程首次访问(工具回调线程): 切主线程构造, 避免 WebView 跨线程构造崩溃
            var made: WebView? = null
            val latch = CountDownLatch(1)
            act.runOnUiThread {
                made = createWeb().also { webImpl = it }
                latch.countDown()
            }
            latch.await(10, TimeUnit.SECONDS)
            return made ?: throw IllegalStateException("WebView 创建超时")
        }

    /** 关页时清空心里的 DOM(2026-12-05): 懒创建语义下只在已创建时执行, 避免 close 后仍能读文本/扫元素 */
    internal fun wipeDom() {
        if (webImpl == null) return
        // 2026-12-09: 欢迎页无隐私, 不清空——收回再开直接见欢迎页, 免白屏重装
        val u = runCatching { webImpl!!.url }.getOrNull()
        if (u?.startsWith("file:///android_asset/home.html") == true) return
        runCatching { web.loadUrl("about:blank") }
        // 2026-12-07 白屏修复: DOM 已清空, loaded 必须复位——否则重开时 ensureLoad
        // 认为"已加载过"什么都不装, WebView 停在 about:blank 上全白(重装进程重启才恢复)
        loaded = false
    }
    internal lateinit var highlight: BrowserHighlightView
    internal var thinkLog = ""   // AI 步骤播报留痕(调试 think 接口), 界面只显状态行
    internal val statusViewInitialized: Boolean get() = ::statusView.isInitialized
    internal val addressBarInitialized: Boolean get() = ::addressBar.isInitialized
    internal lateinit var toolbar: LinearLayout
    internal lateinit var addressBar: EditText
    internal lateinit var statusView: TextView
    internal lateinit var takeoverBtn: TextView
    internal lateinit var takeoverFrame: View
    // 接管横幅(2026-12-27 atin: 全屏盖着聊天, 她在正文喊点接管使用者看不见,
    // 靠意念传输): show=true 展开时系统自动横幅显示 show_reason + 接管/交还钮
    internal lateinit var bannerView: LinearLayout
    internal lateinit var bannerText: TextView
    internal lateinit var bannerBtn: TextView
    internal val bannerViewInitialized: Boolean get() = ::bannerView.isInitialized
    @Volatile internal var bannerReason = ""  // 非空才显横幅; 交还/关页清空
    @Volatile internal var taken = false      // 使用者是否接管中(AI 工具线程会读, 见 TAKEN_HINT)
    internal var loaded = false     // 网页是否已加载(首个页面)
    internal var lastUrl = ""       // 最近一次 open 指定的地址(WebView.getUrl 加载完成前为空, 用于调试状态回显)

    // 扫描到的高亮候选元素(视口坐标)
    internal val elements = mutableListOf<Element>()
    internal var textResult: String = ""
    internal var textLatch: CountDownLatch? = null
    internal var elemPos = -1       // 当前高亮的是第几个

    // JS 桥回传结果(click/type 的执行回执), 供调试/日志查看
    @Volatile internal var actionResult = ""

    // AI 上传: browser_upload 预设的工作目录文件 content uri, onShowFileChooser 触发时直接注入
    internal var pendingUpload: Array<Uri>? = null

    /** 旧数据中文名 -> 预设 key 迁移 */

    internal val engines = mutableListOf<Engine>()
    internal var engineIdx = 0
    @Volatile internal var lastKeyword = ""   // 最近一次搜索关键词, 供聚合引擎复用
    internal val ENGINE_PREFS = "browser_engines"

    internal var open = false
    // 胶囊态(见 BrowserCapsule): open 仍为 true(页面活着、AI 工具照常),
    // 只是全屏层移到屏外、界面上挂一枚胶囊; 真关页走 close()
    internal var capsuled = false
    // 全屏层展开/收起动画进行中: 期间布局变化不重贴屏外位移, 防跳变
    @Volatile internal var layerAnimating = false

    // ===== 供 DebugServer(/v1/browser) 调试接口读取的内部状态 =====
    /** 当前 WebView 地址(未初始化/无页面时返回空串); 加载完成前回显 lastUrl */
    internal val currentUrl: String
        get() {
            val u = runCatching { web.url }.getOrNull()
            return if (!u.isNullOrBlank()) u else lastUrl
        }
    internal val elementCount: Int get() = elements.size
    internal val highlightedIndex: Int get() = elemPos

    @Volatile
    internal var actionLatch: CountDownLatch? = null

    @Volatile internal var scanLatch: CountDownLatch? = null

    // WebMCP/WebGPU 探针结果(2026-12-26): 页面加载完自动探, scan 时把工具列给她;
    // 探不到保持空串, 不报错不打扰。见 BrowserWebProbe.kt
    @Volatile internal var webProbeJson: String = ""
    @Volatile internal var webProbeLatch: CountDownLatch? = null

    @Volatile internal var loadDoneLatch: CountDownLatch? = null

    /** 自动落盘回调: 页面加载后检测到当前域 Cookie 变化时回调宿主写入 site_auth.json */
    var autoSaveCookie: ((host: String, cookie: String) -> Unit)? = null

    /** 全屏层即将展开回调: 宿主在此收起聊天层相关浮层 */
    var onPreOpen: (() -> Unit)? = null

    /** 全屏层即将关闭回调: 宿主在此恢复聊天层 */
    var onPreClose: (() -> Unit)? = null

    /** 全屏层展开/关闭回调: true=已全屏展开, false=已关闭(胶囊态不走这里) */
    var onOpenChange: ((Boolean) -> Unit)? = null

    /** 接管状态变化回调: true=使用者接管(taken), false=交还 AI */
    var onTakeoverChange: ((Boolean) -> Unit)? = null

    /** 胶囊态变化回调: true=收起成胶囊(恢复聊天+挂胶囊), false=胶囊消失(展开/关页) */
    var onCapsuleChange: ((Boolean) -> Unit)? = null

    internal val hostCookieCache = HashMap<String, String>()

    internal fun destroy() {
        webImpl?.let { runCatching { it.destroy() } }
        webImpl = null
    }

    init {
        initHighlightView()
        initRootUi()
        loadEngines()
    }

}

/** 使用者接管期间操作类工具的拒绝文案(2026-12-05): 明确告诉模型别重试, 让它自然让位 */
internal const val TAKEN_HINT = "使用者已接管, 操作暂停。不要重试, 等使用者交还后再继续"

/** 浏览器未打开时所有浏览器工具的拒绝文案(2026-12-05): 关页后不允许再读幽灵 DOM */
internal const val BROWSER_CLOSED_HINT = "浏览器已关闭, 请先用 browser(action=open) 打开目标页面"
