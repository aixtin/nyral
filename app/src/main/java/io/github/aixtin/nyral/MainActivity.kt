package io.github.aixtin.nyral

import android.graphics.Outline
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.animation.ValueAnimator
import android.view.animation.OvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.os.Handler
import android.view.LayoutInflater
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.MediaController
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.widget.SeekBar
import android.widget.VideoView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.ImageView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.core.MarkwonTheme
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Link
import io.noties.markwon.core.CoreProps
import org.commonmark.node.IndentedCodeBlock
import io.noties.markwon.SpanFactory
import io.noties.markwon.RenderProps
import io.noties.markwon.MarkwonConfiguration
import org.commonmark.node.Code
import android.text.style.TypefaceSpan

/** 帧驱动打字机回调接口与全局打字机中心已抽离至 Typewriter.kt */

class MainActivity : Activity() {
    companion object {
        @Volatile var instance: MainActivity? = null
        /** 阶段5 渲染幂等标记: TextView keyed tag 存"已上屏 md", 池化复用同内容时跳过重复渲染 */
        internal const val KEY_RENDER_MD = 0x4E594D44  // "NYMD"
    }

    internal val TAG = "Nyral"
    /** 流式会话状态机(2026-10-03 MainActivity 拆分试点): 代际/阶段/跟随/流式行/表情掩码/AI忙 集中管理 */
    internal val session = ChatSessionState()
    /** 兼容外部文件只读访问(DebugServer/MainActivityVoice 扩展函数); 新代码请直接使用 session.aiBusy */
    internal val aiBusy: Boolean get() = session.aiBusy
    internal val executor = Executors.newSingleThreadExecutor()
    // Markdown 专用并行编译池(2026-09-18 吸底跳变复发根治): 旧版 bind miss 的兜底编译任务在单线程
    // executor 里排在 prewarm 整条长循环之后(FIFO), 占位可持续数秒, 替换落在用户惯性滚动中 → 高度突变挤动;
    // 并行化后: prewarm 拆单消息粒度 3 线程消化(全量提速3倍), bind miss 编译立即获得空闲线程不排队
    internal val mdExecutor = Executors.newFixedThreadPool(3)
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** 全程流式: 流式渲染器与 markwon 收尾共用的表格主题(圆角+斑马纹+居中) */
    internal val mdTableTheme by lazy {
        TableTheme.buildWithDefaults(this)
            .tableCellPadding((7.5f * resources.displayMetrics.scaledDensity).toInt()) // 2026-09-30 老板: 单元格内边距改半个字
            .tableBorderWidth((1 * resources.displayMetrics.density).toInt())
            .tableBorderColor(Ui.PRIMARY)
            .tableHeaderRowBackgroundColor(Ui.INPUT_BG)
            .tableOddRowBackgroundColor(Ui.INPUT_BG)
            .build()
    }
    /** markwon 渲染互斥锁(2026-09-27): 主线程同步渲染与后台预热(mdExecutor 3线程)并发调用同一 markwon 单例,
     *  RoundedTablePlugin 的 TableVisitor 持有共享 pendingTableRow, 并发渲染表格时一边遍历一边 add
     *  → ConcurrentModificationException 首启闪退(二次打开正常, 概率性)。解析/渲染段统一串行化 */
    internal val markwonRenderLock = Any()

    // Markdown 本地渲染 (Markwon, 开源/无网络/不接第三方服务)
    internal val markwon by lazy {
        Markwon.builder(this)
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    // 代码块/行内代码统一浅灰底; CodeBlockSpan 由 markwon 默认 factory 按 theme 整块绘制
                    builder.codeBackgroundColor(Ui.INPUT_BG)
                    builder.codeBlockBackgroundColor(Ui.INPUT_BG)
                    // 标题: 显式设置字号倍率+加粗, 避免默认倍率缺失导致标题不放大
                    builder.headingTextSizeMultipliers(floatArrayOf(1.5f, 1.35f, 1.2f, 1.1f, 1.05f, 1.0f))
                    builder.headingTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                }
                override fun configureSpansFactory(builder: MarkwonSpansFactory.Builder) {
                    // 代码块圆角背景 + 选中时淡化背景让系统高亮可见 (替换 markwon 默认直角整行背景)
                    val codeBlockFactory = object : SpanFactory {
                        override fun getSpans(configuration: MarkwonConfiguration, props: RenderProps): Any? {
                            return RoundedCodeBlockSpan(configuration.theme(), resources.displayMetrics.density)
                        }
                    }
                    builder.setFactory(FencedCodeBlock::class.java, codeBlockFactory)
                    builder.setFactory(IndentedCodeBlock::class.java, codeBlockFactory)
                    // 产物通道(2026-11-02): att:// 链接走 AttLinkSpan 进宿主预览分发(与自研链同行为),
                    // 其余链接保持 markwon 默认 LinkSpan
                    builder.setFactory(Link::class.java) { configuration, props ->
                        val dest = props.get(CoreProps.LINK_DESTINATION) ?: ""
                        if (dest.startsWith("att://")) AttLinkSpan(dest.removePrefix("att://"))
                        else io.noties.markwon.core.spans.LinkSpan(configuration.theme(), dest, io.noties.markwon.LinkResolverDef())
                    }
                }
            })
            .usePlugin(StrikethroughPlugin.create())
            .build()
    }
    // role, content, thinking(assistant 思考内容, 持久化到会话以便切回时恢复思考区), tools(工具调用序列 JSON)
    internal var lastModeValue = -1
    internal val messages = mutableListOf<MemoryDb.SessionMsg>()
    // 记忆来源标记(甲方案: 仅内存, 重启即失效); key = messages 内索引 RECALLSRC_V1
    internal var activeRecallSource: String? = null
    internal var activeRecallSrcSeq: Long = -1L // RECALLSRC_FIX
    internal val recallSourceBySeq = HashMap<Long, String>()
    /** 超长会话内存瘦身: 仅最近 WINDOW 条消息载入内存渲染, 更早消息保留 DB 供搜索/回溯, 上下文由 summary 承担 */
    internal val MEM_WINDOW = 150
    /** 单附件本地解析文本注入上限(字符): 超过截断防单条请求 token 突增 */
    internal val MAX_ATTACH_TEXT = 40000
    /** 单次提交全部附件解析文本总量上限(字符): 超过部分丢弃防上下文炸裂 */
    internal val MAX_DOC_TOTAL = 120000
    /** 单条消息注入 history 的长度上限(字符): 超长单条消息(如超长回答/粘贴)截断 */
    private val MAX_MSG_HISTORY = 8000
    /** 当前会话窗口化加载时, 窗口起点在 DB 中的全局 seq(=总条数-窗口条数); 非窗口化时为 0, 保存时据此保留窗口外旧消息 */
    internal var sessionBaseSeq = 0
    internal var pendingCameraFile: File? = null   // 拍照暂存文件, onActivityResult 消费
    internal var pendingCameraUri: Uri? = null     // 拍照 MediaStore 输出(优先路径), 消费后删除
    /** 上次检测的头像版本戳, 换头像返回时比对变化以刷新旧气泡 */
    internal var lastAvatarStamp = 0L
    internal val chatRows = ArrayList<ChatRow>()
    internal lateinit var chatAdapter: ChatAdapter
    lateinit var chatRec: RecyclerView
    // 流式状态机(代际/阶段/跟随/流式行/表情掩码/AI忙)已抽离至 ChatSessionState
    internal var scrollUserScrolled = false   // 用户手动上翻/交互接管后不再自动拉底(不打扰阅读)
    // 占位→渲染替换异步在途计数(09-27 修复2): 渲染未完成时列表高度偏小,
    // canScrollVertically(1) 会长时间"伪贴底", 二次确认照样通过 → 误解除守卫,
    // 渲染完成瞬间自动追底猛推 = 录屏末尾"静止→瞬移→底部结论"跳变;
    // 在途 >0 期间禁止解除守卫, 渲染完成且真贴底才恢复自动追底
    internal val mdRenderPending = java.util.concurrent.atomic.AtomicInteger(0)
    // 滑动中渲染完成的替换挂起队列(09-27 根治): 滑动中占位→markdown 高度突变(1500+px)
    // 无人补偿会推挤视口内多行=多气泡跳; 渲染完成先挂起, 滚动完全停止(IDLE)后统一替换,
    // 此时 watchHeightDrift 正常补偿钉住阅读位置, 与手势无打架
    internal val pendingMdReplacements = ArrayList<Runnable>()
    internal val FLUSH_BATCH = 6   // IDLE 后每帧最多执行的挂起替换数(09-28 第二波分批)
    // 触摸即冻结(09-25): 记录 DOWN 坐标, UP 按位移区分轻按(恢复慢打)/滑动(保持接管)
    internal var touchDownX = 0f
    internal var touchDownY = 0f
    internal val touchSlopPx by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop }
    // AI 输出阶段/正文跟随模式已抽离至 ChatSessionState
    internal var jumpFab: android.widget.TextView? = null
    internal var activeAiHolder: AiBubbleHolder? = null   // 当前流式会话的 AiBubbleHolder: scrollToBottom 打字期滚动分支判据
    /** 流式草稿在 messages 中的下标(2026-11-06): 切后台/销毁前兜底落库的占位 AI 条; -1=本轮无草稿 */
    internal var streamDraftIndex = -1
    /** 内存草稿同步上次时间戳(2026-11-06): 纯内存更新, 500ms 节流, 不写库 */
    internal var lastDraftSyncMs = 0L
    internal var pendingAlign = 0             // scrollToBottom 的 preDraw 对齐待执行计数(防重复注册泄漏)
    internal var lastAutoScrollTs = 0L        // 流式追底去抖时间戳

    /** 历史 markdown 气泡预编译缓存(2026-09-18 长气泡吸底跳跃修复):
     *  根因: 上翻历史首次 bind 长气泡时 onBindViewHolder 里同步 markwon.setMarkdown(全文),
     *  commonmark 全量解析+span 化在主线程耗 50-300ms = 掉帧跳变; 打开会话初始布局只覆盖底部(最新消息),
     *  上翻才首次 bind 更旧消息 → "只上翻出现/每条只第一次/重启复发" 全部吻合。
     *  修法: 会话打开后在后台线程预编译存此缓存, bind 时命中直接 set(主线程零解析);
     *  未命中(预热未完成/新消息)回落同步渲染, 行为与旧版一致不劣化 */
    internal val mdCache = LruCache<String, Spanned>(512)
    /** 渲染高度缓存(09-28 一次到位): md分片+当前气泡宽度 -> 渲染后真实高度(px)。
     *  长文未命中 mdCache 时查此缓存做"等高占位"(minimumHeight=真实高度), 异步替换瞬间高度不变=零跳变;
     *  宽度分档(key 拼 chatMaxW), 键盘弹起气泡变窄时高度档不同不串用 */
    internal val mdHeightCache = LruCache<String, Int>(2048)
    /** 预渲染测量队列: prewarm 后台渲染完成的长文分片排队, 主线程用探测 TextView 测最终高度入 mdHeightCache */
    internal val mdMeasureQueue = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Spanned>>()

    /** 危急缓存回收: OOM 兜底路径由 MemGuard.trimAll() 调用, 清空 Markdown 渲染链 LruCache 释放堆 */
    fun trimCachesNow() {
        try { mdCache.evictAll() } catch (_: Throwable) {}
        try { mdHeightCache.evictAll() } catch (_: Throwable) {}
        try { mdMeasureQueue.clear() } catch (_: Throwable) {}
    }
    @Volatile internal var mdMeasureBusy = false
    internal var mdProbeTv: TextView? = null
    // 预热代数(openSession 主线程自增): 切走会话后旧预热任务检测代数不符即自杀, 不空耗CPU不占编译线程
    @Volatile internal var mdPrewarmGen = 0L









    internal val driftPreDraws = HashMap<android.view.View, android.view.ViewTreeObserver.OnPreDrawListener>()
    internal val driftAttaches = HashMap<android.view.View, android.view.View.OnAttachStateChangeListener>()

    internal lateinit var root: FrameLayout
    /** 返回退出二次确认: 上一次触发"再滑动一次退出"提示的时间戳(2秒窗口) */
    private var lastExitPressTime = 0L
    // 独立固定全屏背景层: 壁纸/渐变背景挂此层(不随键盘压缩上移), root 为透明壳
    internal lateinit var bgLayer: FrameLayout
    internal lateinit var bodyWrap: LinearLayout
    // 层级: bodyWrap = 消息区(chatArea)+输入框整体(dockContent)+表情抽屉(占位, 展开顶起输入框)
    /** 输入框整体(attachPreviewWrap+inputBar), 基础层, 只被键盘 insets 顶起/回落 */
    internal lateinit var dockContent: LinearLayout
    /** 最近一次键盘高度(px): 档位B基准, 键盘收回后小抽屉按键盘高度档展开 */
    internal var imeHeightField = 0
    /** fix(11-21): imeHeightField 突变待确认值(防动画中途值/打断帧污染基准) */
    internal var imeHeightPending = 0
    /** fix(11-21): 静息态(键盘关闭)采样的 bodyWrap 清洁全高(px), 键盘态压缩目标唯一可信基准 */
    internal var bodyWrapFullClean = 0
    /** fix(11-21 抖动): 键盘态 bodyWrap 满高基准(px)。提升为成员, 供面板高度按
     * "视口被键盘占用多少" 同帧派生 —— 面板与视口必须共用同一基准, 否则收尾补帧会让输入栏单帧下跳。 */
    internal var bodyWrapFullH = 0
    /** API29-: ADJUST_RESIZE 下系统不派发 IME inset, 用 bodyWrap 高度差反推的键盘高(px) */
    internal var legacyImeH = 0
    /** 上次推给 chatRec 的底部让位值(px): 用于同帧去重, 避免每帧重复 setPadding 触发多余布局 */
    internal var lastBottomPadH = -1
    /** alignChatToViewport 合并标记: 掉帧时后续帧不再排队 post, 防滚动补偿堆积成"先掉后顶" */
    internal var chatAlignPending = false
    /** 底部让位收缩延迟(fix 11-21): 收缩方向等 dockContent 布局落地后再写 padding。
     * 即时写会出现"padding 已缩小、聊天区还是旧高"的错配帧, 表现为消息先掉到底再被顶回
     * (API29 键盘顶起 / 面板收起的掉底主因)。-1 表示无挂起。 */
    internal var pendingBottomPad = -1
    /** dockContent 布局回调内置位: 本轮允许写收缩值 */
    internal var padShrinkAllowed = false
    /** 键盘目标态(fix 11-21): insets 派发的是动画目标值, 用它判断"键盘正在弹出"
     * 而不必等 imeShown 落地; 快速连点时 showAttachPanel 不再把正在弹的键盘误判为未开 */
    internal var imeTargetShown = false
/** 底部让位唯一写入口: 抽屉高度 -> chatRec 底部 padding + 跳转按钮 bottomMargin。
 * 与抽屉高度在同一调用栈内写入, 保证"抽屉长高"和"消息区让位"同一帧生效;
 * 同一 pad 值直接返回, 不产生多余 requestLayout。 */
internal fun applyBottomOcclusion(drawerH: Int) {
    val h = drawerH.coerceAtLeast(0)
    // 附件抽屉已下线: 底部常驻附件行与输入栏一同占用聊天区, 必须计入让位;
    // 漏算会让末条消息被状态带压住(抽屉残留副作用)
    val rowH = if (::attachRow.isInitialized) attachRow.height else 0
    // +dp(30): 状态带胶囊(22dp)+上下间距, 最后一条气泡仍停在状态带上方而非被其压住
    val pad = inputBar.height.coerceAtLeast(dp(52)) + rowH + dp(Ui.SP2) + dp(30) + h
    if (pad == lastBottomPadH) { pendingBottomPad = -1; return }
    // fix(11-21) 收缩原子化: 让位变小 = 底部要让出更少空间, 只有 dockContent 真正变矮之后写才对。
    // 提前写会让聊天区在旧高度下多出空白 -> 末条整体下移一格(观感即"掉底再被顶回")。
    // 放大方向(面板撑起)仍同帧直推, 保证消息立刻让位不被遮。
    if (pad < lastBottomPadH && !padShrinkAllowed) {
        if (pendingBottomPad != pad) {
            pendingBottomPad = pad
            // 兜底: 下一帧若 dockContent 未重布局也强制落地, 防挂起值永久偏大(底部空白)
            dockContent.postOnAnimation { flushPendingBottomPad() }
        }
        return
    }
    pendingBottomPad = -1
    writeBottomPadding(pad)
    driveChatToBottomAfterPad(pad)
}

/** 落地挂起的底部让位收缩(dockContent 布局后 / 下一帧兜底): 目标已被放大则丢弃 */
internal fun flushPendingBottomPad() {
    val p = pendingBottomPad
    if (p < 0) return
    pendingBottomPad = -1
    if (p >= lastBottomPadH) return
    writeBottomPadding(p)
}

/** 底部让位唯一写点: 只改 padding 与跳转按钮 margin, 不触发滚动补偿 */
internal fun writeBottomPadding(pad: Int) {
    lastBottomPadH = pad
    chatRec.setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), pad)
    jumpFab?.let { fab ->
        (fab.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin = pad + dp(Ui.SP2)
        fab.requestLayout()
    }
}

/** 让位写入后的贴底补偿(原 applyBottomOcclusion 尾部逻辑, 抽出供收缩落地路径复用) */
internal fun driveChatToBottomAfterPad(pad: Int) {
    // 抽屉动画路径 bodyWrap 高度不变, chatRec.height 即当前真实可视高 -> 同帧贴底, 不等下一帧 post。
    // 只处理"内容超出可视底"的正向 gap, 避免在 bodyWrap 压缩路径(此处 height 仍为旧值)造成反向跳动。
    val lmNow = chatRec.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
    if (lmNow != null && chatRec.scrollState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
        val lastPos = (chatRec.adapter?.itemCount ?: 0) - 1
        if (lastPos >= 0 && lmNow.findLastVisibleItemPosition() == lastPos) {
            val lv = lmNow.findViewByPosition(lastPos)
            if (lv != null) {
                val gap = lv.bottom - (chatRec.height - pad)
                if (gap > 0) chatRec.scrollBy(0, gap)
            }
        }
    }
}

    internal var inImeAnim = false  // 系统键盘 insets 动画进行中(提升为成员, 供抽屉转头判断 inImeAnim)
    // 消息区独立 FrameLayout: browserBar 悬浮 overlay 不占位, 聊天区高度恒定防气泡抖动
    internal lateinit var chatArea: FrameLayout
    /** 浮层容器(10-30 第二批): 消息区 + 悬浮输入栏同层叠放 */
    internal lateinit var overlayHost: FrameLayout
    /** 安全确认微暗遮罩(2026-10-04): 有待确认申请时聊天区背景暗化提示 */
    internal lateinit var securityDim: View
    // 扩展函数文件中直接读 lateinit 成员会触发 K2 字段可见性限制, 统一走此访问器
    internal fun securityDimOrNull(): View? = if (::securityDim.isInitialized) securityDim else null
    internal fun drawerPanelOrNull(): LinearLayout? = if (::drawerPanel.isInitialized) drawerPanel else null
    internal fun browserPageOrNull(): BrowserPage? = if (::browserPage.isInitialized) browserPage else null
    internal fun inputBarOrNull(): LinearLayout? = if (::inputBar.isInitialized) inputBar else null
    lateinit var inputBar: LinearLayout
    // 浏览器入口(2026-10-30): 面板/接管两个胶囊挂在输入框上方状态带右侧, 常态隐藏, 浏览器打开才露出
    internal lateinit var browserBarSeg: LinearLayout
    internal lateinit var browserBarTakeover: TextView
    internal lateinit var browserBarPanel: TextView
    internal lateinit var input: EditText
    internal lateinit var modelBtn: Button
    internal lateinit var attachBtn: ImageView
    internal lateinit var attachBtn2: ImageView   // 槽A(语音槽内)的门禁按钮, 输入文字时显示
    internal lateinit var attachWrap: FrameLayout
    /** 输入栏下方常驻的附件行(拍照/相册/文件), 始终可见 */
    internal lateinit var attachRow: LinearLayout
    internal lateinit var attachRowBg: GradientDrawable
    /** 相册入口(能力不支持时置灰) */
    internal var attachAlbumEntry: LinearLayout? = null
    /** 拍照入口(模型不支持识图时置灰, 与相册同款) */
    internal var attachCameraEntry: LinearLayout? = null
    /** 左抽屉里的"安全模式"状态文字, 门禁切换后同步刷新 */
    internal var gateStatusTv: TextView? = null
    /** 门禁档位变化监听(SecurityConfig 单例回调): 统一刷新底栏锁图标/抽屉文字/首屏分段控件 */
    internal var gateModeListener: ((String) -> Unit)? = null
    /** 首屏门禁分段控件的刷新回调, 由卡片构建时赋值 */
    internal var welcomeGateRefresh: (() -> Unit)? = null
    // 附件预览条: 选中附件先进入输入框上方预览, 补文字后一并发送(仿主流IM)
    internal lateinit var attachPreviewWrap: HorizontalScrollView
    internal lateinit var attachPreviewRow: LinearLayout
    internal val pendingAttachments = mutableListOf<LocalEngine.Attachment>()
    // 附件发送链路(解析/校验/预览) 已抽离 AttachmentSender
    private val attachmentSender = AttachmentSender(this)
    // 附件选择请求码
    internal val REQ_FILE = 1002
    internal val REQ_RECORD = 1005
    internal val REQ_NOTIF = 1006  // Android 13+ 通知权限(前台服务通知展示用)
    private val REQ_GUIDE_PERMS = 1007  // 首启权限引导: 一次申请运行时权限
    internal val REQ_MEDIA = 1009  // 相册(图片+视频混合): 系统 Photo Picker, 低版本降级 DocumentsUI
    internal val REQ_CAMERA = 1010  // 拍照(2026-11-03 抽屉接入): ACTION_IMAGE_CAPTURE 写 cacheDir/camera/
    internal val REQ_CAMERA_PERM = 1011  // 拍照前申请 CAMERA 权限(声明后不持有会被系统拒绝启动相机)
    // 图片压缩上限: 最长边/质量
    internal val maxFileBytes: Int get() = UploadConfig.maxMb() * 1024 * 1024
    // 录音: 上限 60 秒 / 10MB(语音消息足够, 超限直接拒)
    internal val MAX_RECORD_MS = 60_000L
    internal val MAX_AUDIO_BYTES = 10 * 1024 * 1024
    // 录音状态
    internal lateinit var micBtn: Button
    internal var audioRecord: AudioRecord? = null
    internal var recPcm: ByteArrayOutputStream? = null
    internal var recStop = false
    internal var recThread: Thread? = null
    internal var recStartMs = 0L
    internal var recTimer: Runnable? = null
    // 必须与 postDelayed 使用同一 Handler 实例: removeCallbacks 要求消息 target 匹配, 新建实例移除会静默失败
    internal var recHandler: Handler? = null
    internal lateinit var speakBar: TextView
    internal var voiceMode = false
    internal var speaking = false
    internal var speakCancel = false
    internal var audioPlayer: MediaPlayer? = null
    internal var playingFileName: String? = null
    // 纯语音气泡注册表(弱引用): 播放状态变化时统一刷新播放/暂停图标
    internal val audioBubbles = mutableListOf<WeakReference<TextView>>()
    // 语音气泡内声波动画共享相位 + 驱动动画 (WaveState 已抽离 BubbleSpans.kt)
    internal val waveState = WaveState()
    internal var waveAnim: ValueAnimator? = null
    internal var modelPopup: PopupWindow? = null
    internal var modelClosing = false   // 弹窗收起动画进行中, 防重复触发
    internal var gatePopup: PopupWindow? = null
    internal var gateClosing = false  // 门禁弹窗收起动画进行中, 防重复触发
    internal lateinit var sendBtn: ImageView
    internal lateinit var stopBtn: ImageView
    /** 记忆预取指示点: 发送按钮左上角 6dp 圆点, 静默提示本轮记忆检索状态 */
    internal lateinit var memDot: View
    internal var memDotReady = false
    internal var memDotState = MemDotState.HIDDEN
    internal var memDotAnim: ValueAnimator? = null
    lateinit var drawerPanel: LinearLayout
    internal lateinit var drawerMask: View
    internal lateinit var sessionList: LinearLayout
    internal lateinit var main: LinearLayout
    internal var drawerOpen = false
    internal var imeShown = false  // 键盘弹起状态(提升为成员, 供抽屉联动冻结判断)
    // 抽屉联动: 主界面下沉进度(0=全尺寸 1=完全下沉), 由跟手/动画统一驱动
    internal var mainSinkP = 0f
    private var hamburgerSinkBase = 0f
    private var hamburgerSinkAnimator: android.animation.ValueAnimator? = null
    private var drawerAnimator: ValueAnimator? = null
    // 顶栏/底栏对侧圆角背景(常驻内侧两角圆角, 抽屉联动时外侧两角随进度圆角化)
    internal lateinit var titleBarBg: GradientDrawable
    /** 状态带胶囊背景: 跟随标题栏透明(外观设置滑条 alpha) */
    internal lateinit var statusWrapBg: GradientDrawable
    internal lateinit var inputBarBg: GradientDrawable
    internal lateinit var swipeDetector: GestureDetector
    /** 抽屉跟手拖拽控制器(微信式): root 拦截水平边缘/遮罩手势, 1:1 跟随 + 抬手吸附 */
    internal lateinit var drawerDrag: DrawerDragController
    /** 右侧整屏浏览器操作页(自研 Agent 浏览器雏形): 全屏 WebView + AI 状态条/高亮圈/思考摘要 */
    internal lateinit var browserPage: BrowserPage
    internal val autoSavedHinted = java.util.HashSet<String>()
    // ================= 帧级布局轨迹探针 (fix 11-21) =================
    // 存在意义: "切换时消息掉一下/闪一下"是 1~2 帧的瞬态, 截图与 /v1/ui 轮询(几十毫秒一次)
    // 都抓不到, 只能靠肉眼反复试 -> 修了很多次仍在。这里用 Choreographer 每帧记录输入区位置
    // 与聊天区让位, 把瞬态变成可判定曲线(是否出现非单调位移/单帧跳变)。
    internal var uiTraceOn = false
    private val uiTraceFrames = ArrayList<String>(1400)
    private var uiTracePosted = false
    private var uiTraceStartAt = 0L
    private val uiTraceTick = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            uiTracePosted = false
            if (!uiTraceOn) return
            uiTracePosted = true
            android.view.Choreographer.getInstance().postFrameCallback(this)
            if (!::inputBar.isInitialized || !::chatRec.isInitialized) return
            if (uiTraceFrames.size >= 1400) uiTraceFrames.removeAt(0)
            val loc = IntArray(2)
            inputBar.getLocationInWindow(loc)
            val sb = StringBuilder(96)
            sb.append(frameTimeNanos / 1000000L - uiTraceStartAt).append(',')
                .append(loc[1]).append(',')                                  // 输入框顶 y: 掉底的直接观测量
                .append(inputBar.height).append(',')
                .append(chatRec.height).append(',')
                .append(chatRec.paddingBottom).append(',')                    // 底部让位
                .append(0).append(',')                                        // panelH: 抽屉已下线, 恒 0(保持列序兼容)
                .append(0).append(',')                                        // panelOpen: 同上
                .append(if (imeTargetShown) 1 else 0).append(',')
                .append(if (imeShown) 1 else 0)
            uiTraceFrames.add(sb.toString())
        }
    }

    /** 开启/关闭帧级探针(仅调试口): 开启即清空旧轨迹并开始逐帧采样 */
    internal fun uiTraceSet(on: Boolean) {
        uiTraceOn = on
        if (!on) return
        uiTraceFrames.clear()
        uiTraceStartAt = android.os.SystemClock.uptimeMillis()
        if (!uiTracePosted) {
            uiTracePosted = true
            android.view.Choreographer.getInstance().postFrameCallback(uiTraceTick)
        }
    }

    /** 取轨迹(必须主线程): 返回 CSV 行, 表头见 DebugServer /v1/trace */
    internal fun uiTraceDump(): List<String> = ArrayList(uiTraceFrames)

    /**
     * 主界面布局快照(供 DebugServer /v1/ui 读取, 必须主线程调用):
     * 只读可见性/尺寸/窗口坐标, 供回归脚本断言"输入栏不被压扁/气泡区不重叠/dock 不被顶穿"等不变量。
     */
    internal fun uiLayoutSnapshot(): org.json.JSONObject {
        fun snap(v: android.view.View?): org.json.JSONObject {
            val o = org.json.JSONObject()
            if (v == null) { o.put("null", true); return o }
            o.put("vis", v.visibility)
            o.put("w", v.width)
            o.put("h", v.height)
            val loc = IntArray(2)
            v.getLocationInWindow(loc)
            o.put("x", loc[0])
            o.put("y", loc[1])
            o.put("padT", v.paddingTop)
            o.put("padB", v.paddingBottom)
            return o
        }
        val o = org.json.JSONObject()
        o.put("root", snap(root))
        o.put("chatArea", snap(chatArea))
        o.put("chatRec", snap(chatRec))
        o.put("dockContent", snap(dockContent))
        o.put("inputBar", snap(inputBar))
        o.put("input", snap(input))
        o.put("sendBtn", snap(sendBtn))
        o.put("stopBtn", snap(stopBtn))
        o.put("micBtn", snap(micBtn))
        o.put("attachBtn", snap(attachBtn))
        o.put("attachBtn2", snap(attachBtn2))
        o.put("attachPreviewWrap", snap(attachPreviewWrap))
        o.put("drawerPanel", snap(drawerPanel))
        o.put("speakBar", snap(speakBar))
        o.put("memDot", snap(memDot))
        o.put("attachCount", attachPreviewRow.childCount)
        o.put("attachRow", snap(attachRow))
        o.put("gateMode", SecurityConfig.dangerMode(this))
        o.put("gatePopupShowing", gatePopup?.isShowing == true)
        // 键盘全高基准诊断: fullClean 应恒等于 bodyWrap 满高; 若偏小即"隐形抽屉"残留
        o.put("bodyWrapFullClean", bodyWrapFullClean)
        o.put("bodyWrapFullH", bodyWrapFullH)
        o.put("bodyWrapH", bodyWrap.height)
        o.put("imeShown", imeShown)
        o.put("inputTextLen", input.text?.length ?: 0)
        o.put("minInputBarH", dp(52))
        o.put("density", resources.displayMetrics.density)
        return o
    }

    fun browserPageReady(): Boolean = ::browserPage.isInitialized

    /** 浏览器是否处于打开状态(供扩展文件判断浏览器控制条显隐) */
    internal fun browserOpen(): Boolean = browserPageReady() && browserPage.open
    /** 浏览器页右侧跟手滑入控制器(镜像抽屉): 右缘左滑整页推入, 左缘右滑/✕/返回键推回 */
    internal lateinit var browserSlide: BrowserSlideController
    internal var summary: String? = null
    internal lateinit var db: MemoryDb
    // AI 忙标记已抽离至 ChatSessionState
    /** 调试服务 SSE 事件转发(事件名, 数据): 由 DebugServer 挂载, continueSend 各回调处触发 */
    @Volatile internal var debugSseSink: ((String, String) -> Unit)? = null
    /** 调试请求完成回调(整条链路结束, 含成功/失败/取消) */
    @Volatile internal var debugChatDone: (() -> Unit)? = null
    internal var currentSaved = false
    internal var currentSessionId: Long? = null
    /** 会话列表分组折叠状态(2026-10-30): 存组 kind, 仅内存不落盘; 默认普通组展开, 定时任务/体检组收起 */
    internal val sessionCollapsedKinds = mutableSetOf(MemoryDb.KIND_TIMER, MemoryDb.KIND_DIAG)
    /** 当前会话标题(随切会话/保存更新), 供记忆落库时快照会话名 */
    internal var currentSessionTitle: String? = null
    /** 本轮 AI 请求所属的会话 id(发起时快照), 回调落地时若已切走则不写入新会话历史 */
    internal var replySessionId: Long? = null
    /** 聊天页标题栏右侧 Token 统计下拉面板 */
    internal var tokenPanel: LinearLayout? = null
    /** Token 面板展开时覆盖全屏的透明点击遮罩: 点空白处收起面板 */
    internal lateinit var tokenMask: View
    internal lateinit var titleBar: LinearLayout
    // 状态带(10-30 主页改造): 标题栏下常显"模型 · 上下文", 免开 ∑ 面板才知当前用量
    internal lateinit var statusModel: TextView
    internal lateinit var statusCtx: TextView
    internal lateinit var statusDot: View
    /** 状态带容器: 2026-10-30 从标题栏下移到输入栏上方(浮动胶囊), 需跨函数引用故提为字段 */
    internal lateinit var statusWrap: LinearLayout
    internal var statusStripReady = false
    internal lateinit var mainTitleText: TextView
    internal lateinit var drawerTitleText: TextView
    internal lateinit var drawerNoteText: TextView
    /** 汉堡页知识库入口按钮(2026-10-19): 默认隐藏, 外观快捷开关开启知识库后 openDrawer 显示 */
    internal var kbEntryBtn: TextView? = null
    internal lateinit var tokenPanelCtx: TextView
    internal lateinit var tokenPanelSess: TextView
    // 抽屉头部右上角搜索迷你框: 初始仅图标, 点击向左展开成可输入态
    internal lateinit var searchEdit: EditText
    internal lateinit var searchWrap: LinearLayout
    internal var searchExpanded = false

    internal val DRAWER_WIDTH by lazy { dp(280) }

    // 记忆分级: 短期=最近KEEP条直接进上下文; 更早的交给 MemoryKeeper(辅助AI) 后台压缩
    private val KEEP = 20
    private val INDEX_PAGE_LIMIT = 30      // 记忆索引页注入条数(约 1.2k token)

    // 气泡配色: AI 侧 4 色(BUBBLE_AI/BUBBLE_AI_TEXT/THINK_TEXT/THINK_BG)已随 AiBubbleHolder 提取至文件级共享
    // 用户气泡配色: 随主题刷新(onCreate 时同步)
    internal var BUBBLE_USER: Int = DefaultTheme.bubbleUser
    internal var BUBBLE_USER_TEXT: Int = DefaultTheme.bubbleUserText
    internal val SYS_TEXT = Ui.SUB

    // 首启权限引导状态: 0=空闲 1=已弹运行时权限 2/3/4=等待从悬浮窗/所有文件/安装未知来源设置页返回
    private var firstRunGuideState = 0

    // ========== 首启权限引导 ==========
    /** 首次进入时一次性收取该要的权限; 只触发一次, 已收齐后不再打扰 */
    private fun runFirstRunPermissionGuide() {
        if (isFinishing || isDestroyed) return
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("first_run_perms_done", false)) return
        // 1) 运行时权限: 通知(Android 13+)/麦克风 合并一次弹出
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.RECORD_AUDIO
        if (need.isNotEmpty()) {
            firstRunGuideState = 1
            try {
                requestPermissions(need.toTypedArray(), REQ_GUIDE_PERMS)
                return
            } catch (e: Exception) {
                firstRunGuideState = 0
            }
        }
        // 2) 特殊权限依次引导(无需申请的自动跳过)
        startNextSpecialPermission()
    }

    /** 按 悬浮窗->所有文件->安装未知来源 顺序, 逐个唤起未授权项的系统设置页; 全部满足后收尾 */
    private fun startNextSpecialPermission() {
        if (isFinishing || isDestroyed) return
        // 2.1 悬浮窗(API 23+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            firstRunGuideState = 2
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) { firstRunGuideState = 0 }
            return
        }
        // 2.2 所有文件访问权限(API 30+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            firstRunGuideState = 3
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) { firstRunGuideState = 0 }
            return
        }
        // 2.3 安装未知来源(API 26+, 用于 APP 内自更新安装)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            firstRunGuideState = 4
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) { firstRunGuideState = 0 }
            return
        }
        // 全部满足/跳过: 收尾, 永不再引导
        firstRunGuideState = 0
        getSharedPreferences("app_prefs", MODE_PRIVATE).edit().putBoolean("first_run_perms_done", true).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initThemeAndWindow()
        // 全程流式: 尽早注入表格主题/密度, 流式渲染器与 markwon 收尾共用同一视觉(避免 markwon lazy 未触发时表格退化)
        MdSpannable.tableTheme = mdTableTheme
        MdSpannable.density = resources.displayMetrics.density
        MdSpannable.codeBlockBg = Ui.INPUT_BG
        MdSpannable.inlineCodeBg = Ui.INPUT_BG
        MdSpannable.attLinkOpener = { file -> openAttachmentPreview(listOf(file), 0) }
        // 2026-11-02: 产物卡图标(Lucide package) — 每次新 Drawable 实例, 着色随主题链接色
        MdSpannable.artifactIconFactory = {
            val dr = getDrawable(R.drawable.ic_artifact_package)?.mutate()
            if (dr != null) {
                dr.setTint(MdSpannable.linkColor)
                val sz = (15f * resources.displayMetrics.density).toInt()
                dr.setBounds(0, 0, sz, sz)
            }
            dr
        }
        initConfigs()
        setupBrowserControllers()
        setupSwipeDetector()
        setupRootLayout()
        setupChatList()
        setupBodyAndInputArea()
        setupBrowserBar()
        setupAttachPanelAndSideDrawer()
        setupBrowserLayerAndCallbacks()
        setupTokenAndHamburgerPanels()
        setupSystemGestures()
        setupKeyboardInsets()
        // 2026-10-30 修复: DebugServer.init 全工程无调用点, 导致 debug 构建下调试服务始终无法启动
        // (release 构建内 init 自行 return, 不影响正式包)
        DebugServer.init(this)
        finishCreate()
    }


    internal var hamburgerExclusionActive = false

    override fun onResume() {
        super.onResume()
        // 回前台热检测: 距上次检查超 6 小时才真请求, 并启动前台轮询覆长时间驻留不切后台的场景
        UpdateChecker.startForegroundPolling(this)
        // 首启权限引导: 从特殊权限设置页返回后推进到下一项
        if (firstRunGuideState in 2..4) {
            firstRunGuideState = 0
            window.decorView.post { startNextSpecialPermission() }
        }
        // 从设置/模型配置"保存并应用"返回: 图标按钮无需刷新文字, 仅重刷背景
        applyChatBackground()
        // 帧统计(self-drawn frame metrics, 2026-11-17): 无 ADB 设备诊断绘制卡顿
        FrameStats.attach(window, "main")
        // 从模型配置页返回: 手动模型能力勾选可能变化, 重刷语音切换按钮显隐
        refreshVoiceButton()
        // 状态带随模型/上下文变化刷新(从模型配置页返回也能立即对上)
        refreshStatusStrip()
        // 从设置页-外观修改标题后返回, 刷新主页标题与侧栏标题
        if (::mainTitleText.isInitialized) mainTitleText.text = TitleConfig.mainTitle()
        if (::drawerTitleText.isInitialized) drawerTitleText.text = TitleConfig.drawerTitle()
        if (::drawerNoteText.isInitialized) drawerNoteText.text = TitleConfig.drawerNote()
        // 聊天/Agent 模式切换: 重新加载当前模式最近会话
        if (lastModeValue != ModeConfig.modeValue()) {
            val prevMode = lastModeValue
            lastModeValue = ModeConfig.modeValue()
            maybeSaveCurrent(prevMode)
            session.resetStreamUi()
            updateJumpFab()
            messages.clear()
            chatRows.clear(); chatAdapter.notifyDataSetChanged()
            currentSaved = true
            currentSessionId = null
            currentSessionTitle = null
            // 模式内续接: 切模式后按当前模式取最近会话续接, 不跨模式串
            // (两种模式会话互不干扰, 仅长期记忆相通; 历史会话从抽屉按模式隔离列表进入)
            appendWelcomeIntro()
            val recent = db.listSessions(1, ModeConfig.modeValue())
            if (recent.isNotEmpty() && db.loadSessionMessages(recent[0].id).isNotEmpty()) {
                openSession(recent[0].id)
            }
            refreshSessionList()
        }
        // 从设置页更换头像返回: 头像文件版本变化时重建当前会话气泡, 旧气泡无需重启即刷新
        Log.d("AVFIX", "onResume pre-refresh stamp=" + AvatarConfig.avatarStamp() + " last=" + lastAvatarStamp)
        refreshChatAvatars()
    }

    /** 应用聊天背景: 预设渐变 / 自定义模糊图 / 默认纯色 */
    internal fun applyChatBackground() {
        val type = ChatBackgroundActivity.loadType(this)
        val presets = arrayOf(
            intArrayOf(0xFFF5F7FA.toInt(), 0xFFE4E9F2.toInt()),
            intArrayOf(0xFFFDF6EC.toInt(), 0xFFF5E6D3.toInt()),
            intArrayOf(0xFFF0F7F0.toInt(), 0xFFDCEBDC.toInt()),
            intArrayOf(0xFFF0F4FB.toInt(), 0xFFDCE6F5.toInt()),
            intArrayOf(0xFFFBF0F6.toInt(), 0xFFF0DCE8.toInt()),
            intArrayOf(0xFFF4F0FA.toInt(), 0xFFE4DCF0.toInt())
        )
        // 挂到独立 bgLayer 上: 背景固定, 消息在背景上滚动(类微信)
        bgLayer.background = when (type) {
            "preset" -> {
                val idx = ChatBackgroundActivity.loadPreset(this).coerceIn(0, presets.size - 1)
                GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(presets[idx][0], presets[idx][1]))
            }
            "custom" -> {
                val f = java.io.File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
                if (f.exists()) {
                    try {
                        val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                        if (bmp != null) FixedBgDrawable(bmp) else null
                    } catch (e: Exception) { null }
                } else null
            }
            else -> android.graphics.drawable.ColorDrawable(Ui.BG)
        }
        // 顶栏/输入框栏透明化(普通透明 / 静态毛玻璃), 消息区不参与
        applyBarStyle()
        // 全局消息气泡透明度: 按聊天背景页滑条换算 alpha 并刷新已渲染气泡(文字类; 图片/视频/文件跳过)
        msgBubbleAlpha = (100 - ChatBackgroundActivity.loadMsgAlpha(this)) * 255 / 100
        Log.d("ALPHAFIX", "applyChatBackground msgBubbleAlpha=" + msgBubbleAlpha + " load=" + ChatBackgroundActivity.loadMsgAlpha(this))
        refreshMsgAlphaOnBubbles()
    }

    /** 全局消息气泡透明度就地刷新: 遍历已渲染气泡背景, 统一写入全局 alpha;
     *  图片(背景 null)/视频/文件(NO_FLOAT_TAG)跳过; 流式行 bubbleBox 常驻同样刷新 */
    private fun refreshMsgAlphaOnBubbles() {
        val alpha = msgBubbleAlpha
        Log.d("ALPHAFIX", "refreshMsgAlphaOnBubbles alpha=" + alpha + " child=" + chatRec.childCount + " rows=" + chatAdapter.currentList.size)
        fun apply(v: View) {
            if (v.tag == NO_FLOAT_TAG) return
            if (v.background != null) Log.d("ALPHAFIX", "applybg v=" + v.javaClass.simpleName + " tag=" + v.tag + " bg=" + v.background.javaClass.simpleName + " gd=" + (v.background is android.graphics.drawable.GradientDrawable))
            (v.background as? android.graphics.drawable.GradientDrawable)?.let { d ->
                val cur = d.color?.defaultColor ?: 0
                if (cur != 0) {
                    val g = d.mutate() as android.graphics.drawable.GradientDrawable
                    g.setColor((cur and 0x00FFFFFF) or (alpha shl 24))
                    Log.d("ALPHAFIX", "apply setColor cur=0x" + Integer.toHexString(cur) + " ->alpha=" + alpha)
                }
            }
            if (v is ViewGroup) for (j in 0 until v.childCount) apply(v.getChildAt(j))
        }
        for (i in 0 until chatRec.childCount) {
            val c = chatRec.getChildAt(i)
            Log.d("ALPHAFIX", "child i=" + i + " pos=" + chatRec.getChildAdapterPosition(c) + " rootTag=" + c.tag + " rootBg=" + (c.background?.javaClass?.simpleName ?: "null"))
            apply(c)
        }
        val list = chatAdapter.currentList
        for (row in list) if (row is ChatRow.Streaming) {
            row.bubbleBox?.let { apply(it) }
            // 段级 dimBaseBg/dimAnim 同步: 就地刷新只改 View 背景, 段上缓存旧 alpha 会被渐亮动画打回
            row.holder.refreshMsgAlpha()
        }
        // 池化缓存同步刷新: 分片 TextView/chatWrap 容器不在屏时处于池中,
        // 不刷则滚回复用时背景仍是旧 alpha(气泡透明度"有的透明有的不透明"根因)
        for (tv in aiRichSegPool) apply(tv)
        for (wrap in aiRichWrapPool) apply(wrap)
        // 离屏 holder 可绕过 onBind 直接复用旧树，清形态池后还须让 RecyclerView 缓存行全部重绑
        if (::chatAdapter.isInitialized) {
            chatAdapter.clearPool()
            chatAdapter.notifyDataSetChanged()
        }
    }

    /** 顶栏/输入框栏透明样式: 按聊天背景页设置重挂背景
     *  none  -> Ui.SURFACE 纯色不透明
     *  alpha -> Ui.SURFACE 带不透明度(透出下方聊天背景)
     *  blur  -> 自定义图背景时用已模糊图做毛玻璃; 渐变/纯色背景退化 alpha 模式 */
    private fun applyBarStyle() {
        if (!::titleBarBg.isInitialized || !::inputBarBg.isInitialized || !::inputBar.isInitialized || !::titleBar.isInitialized || !::input.isInitialized) return
        val mode = ChatBackgroundActivity.loadBarMode(this)
        val alpha = ChatBackgroundActivity.loadBarAlpha(this) * 255 / 100
        // 状态带胶囊(模型 · 上下文)跟随标题栏透明; 但至少保留 72% 玻璃底, 全透明时文字仍可读
        fun syncFollowers(a: Int) {
            if (::statusWrapBg.isInitialized) {
                statusWrapBg.setColor(Ui.SURFACE)
                statusWrapBg.alpha = maxOf(a, 0xB8)
            }
        }
        val blurBmp: android.graphics.Bitmap? = if (mode == "blur") {
            val type = ChatBackgroundActivity.loadType(this)
            val f = java.io.File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
            if (type == "custom" && f.exists()) {
                try {
                    android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                } catch (e: Exception) { null }
            } else null
        } else null
        if (blurBmp != null) {
            val r = dp(16).toFloat()
            val all = floatArrayOf(r, r, r, r, r, r, r, r)
            // 输入栏只圆上方两角, 底部与附件行拼平
            val topOnly = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            // 附件行顶部拼平, 底部保留圆角
            val bottomOnly = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            titleBar.background = BlurBarDrawable(blurBmp).apply {
                setCornerRadii(all); this.alpha = alpha
            }
            inputBar.background = BlurBarDrawable(blurBmp).apply {
                setCornerRadii(topOnly); this.alpha = alpha
            }
            input.background = inputPillBg(Ui.INPUT_BG)
            if (::attachRow.isInitialized) {
                // 毛玻璃模式下附件行同样用模糊底, 不再强制不透明白条
                attachRow.background = BlurBarDrawable(blurBmp).apply {
                    setCornerRadii(bottomOnly); this.alpha = alpha
                }
            }
            syncFollowers(alpha)
            return
        }
        titleBar.background = titleBarBg
        inputBar.background = inputBarBg
        if (::attachRow.isInitialized) {
            attachRow.background = attachRowBg
            attachRowBg.setColor(Ui.SURFACE)
            attachRowBg.alpha = if (mode == "alpha") alpha else 255
        }
        titleBarBg.setColor(Ui.SURFACE)
        inputBarBg.setColor(Ui.SURFACE)
        if (mode == "alpha") {
            titleBarBg.alpha = alpha
            inputBarBg.alpha = alpha
            // 输入胶囊只让"填充"跟透明度, 描边保留: 全透明时仍能看到输入框边界
            input.background = inputPillBg(
                (Ui.INPUT_BG and 0x00FFFFFF) or (alpha shl 24), stroke = true)
        } else {
            titleBarBg.alpha = 255
            inputBarBg.alpha = 255
            input.background = inputPillBg(Ui.INPUT_BG)
        }
        syncFollowers(if (mode == "alpha") alpha else 255)
    }

    /** 输入框胶囊: 四角全圆角 */
    internal fun inputPillBg(fill: Int, stroke: Boolean = false): GradientDrawable {
        val r = dp(22).toFloat()
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
            setColor(fill)
            if (stroke) setStroke(dp(1), Ui.STROKE)
        }
    }

    override fun onStop() {
        super.onStop()
        // 退到后台: 停掉前台热检测轮询, 避免后台空跑
        UpdateChecker.stopForegroundPolling()
        // 2026-11-06: 流式正文只在 AiBubbleHolder 内存态里, messages 中尚无此条;
        // 必须先落草稿再走通用兜底, 否则切后台/回前台正文空白(messages 里只有用户消息)
        flushStreamingDraft(activeAiHolder)
        // 划掉后台/杀进程前兜底保存当前未落库的对话
        maybeSaveCurrent()
        // 2026-11-14: Live Updates(灵动岛/流体云)。应用在前台时系统会抑制 promoted 请求,
        // 且切后台不会自动重新评估; AI 仍在跑时等 Activity 完全不可见后重发一次通知,
        // 让系统在后台上下文重新判定提升, 用户自己发起的长任务才能上岛。
        if (session.aiBusy) {
            val app = applicationContext
            android.os.Handler(mainLooper).postDelayed({ TaskService.repromote(app) }, 800L)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 系统内存吃紧: 视频并发配额只降不升, 不杀在播, 新创建按更严名额执行(防 OOM)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) ExoGate.downgrade(level)
    }

    // ===================== 左侧抽屉 =====================


    // ===================== 会话全文搜索 =====================


    // ===================== 多会话 =====================

    /** 胶囊交互卡: 重试动作(通知 Action 携带 ACTION_RETRY 拉起本页) */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // 设备面板 DeviceAssist 已移除, 相关 intent 检查不再需要
        if (intent?.action == TaskService.ACTION_RETRY) {
            // 重试语义: 先取消当前请求(若在跑), 再重发最后一条用户消息
            cancelActiveRequest()
            val lastUser = messages.lastOrNull { it.role == "user" && it.content.isNotBlank() } ?: return
            input.setText(lastUser.content)
            pendingAttachments.clear()
            onSend()
        }
    }

    /** 取消当前 AI 请求(切会话/新会话调用): 代际自增使迟到回调全部失效, 立即恢复输入态,
     *  不依赖迟到 onDone/onError 清理状态(阶段2 流式竞态治理) */
    internal fun cancelActiveRequest(reason: LocalEngine.CancelReason = LocalEngine.CancelReason.USER_STOP) {
        // 丢弃流式行引用(无论 AI 是否还在输出): 防止全量重建(切模式/开会话/新会话)时
        // buildRowsFromMessages 兜底把已收尾的 Streaming 行再次塞回 → 跨模式串写/AI回复重复
        session.resetStreamUi()
        updateJumpFab()
        if (!session.aiBusy) return
        LocalEngine.requestCancel(reason)
        session.bumpEpoch()
        session.endRequest()
        TaskService.stop(this@MainActivity)
        updateInputMode()
        stopBtn.visibility = View.GONE
        LogStore.i(LogStore.MAIN, (if (reason == LocalEngine.CancelReason.SESSION_SWITCH) "切会话取消进行中请求" else "用户停止输出") + ", 代际=${session.epoch}")
    }

    /** 递归刷新一棵 View 子树内所有头像 TextView(findViewWithTag 只返首个, Streaming/AiRich 行多段各带一个头像会漏刷) */
    private fun refreshAvatarsIn(root: View) {
        if (root is TextView) {
            val tag = root.tag as? String
            if (tag == AVATAR_AI_TAG) { bindAvatar(root, isAi = true); return }
            if (tag == AVATAR_USER_TAG) { bindAvatar(root, isAi = false); return }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) refreshAvatarsIn(root.getChildAt(i))
        }
    }

    /** 换头像后刷新当前会话旧气泡: 头像版本戳变化时按 messages 重建 chatRows(RecyclerView), 保留滚动位置 */
    private fun refreshChatAvatars() {
        val stamp = AvatarConfig.avatarStamp()
        Log.d("AVFIX", "refresh enter stamp=" + stamp + " last=" + lastAvatarStamp + " busy=" + session.aiBusy + " msgs=" + messages.size)
        if (stamp == lastAvatarStamp) { Log.d("AVFIX", "refresh skip: same stamp"); return }
        lastAvatarStamp = stamp
        // AI 正在输出时跳过, 避免打断流式渲染(其后的新气泡自然使用新头像)
        // 清池不设前置守卫: 即使 AI 正在流式输出/列表为空, 也必须先让后续 bind 从空池新建(新配置),
        // 否则池化复用旧头像导致"换头像后部分行不跟随"间歇性复现
        if (::chatAdapter.isInitialized) chatAdapter.clearPool()
        aiAvatarPool.clear()
        Log.d("AVFIX", "refresh pools cleared")
        if (session.aiBusy || messages.isEmpty()) { Log.d("AVFIX", "refresh early-return busy=" + session.aiBusy + " msgs=" + messages.size); return }
        // DiffUtil 不感知头像(areContentsTheSame 只比较文本字段), 池化行 bind 也不更新头像,
        // 重建列表无法让旧气泡换图, 只能遍历可见 ViewHolder 直接替换头像内容
        // (此时形态池与 aiAvatarPool 已清, 未在屏的池化行滚回会走 buildRow 重建出新头像)
        chatRec.post {
            val lm = chatRec.layoutManager as? LinearLayoutManager ?: return@post
            val first = lm.findFirstVisibleItemPosition()
            val last = lm.findLastVisibleItemPosition()
            Log.d("AVFIX", "refresh notify first=" + first + " last=" + last)
            if (first < 0 || last < first) return@post
            for (i in first..last) {
                val root = chatRec.findViewHolderForAdapterPosition(i)?.itemView ?: continue
                refreshAvatarsIn(root)
            }
        }
    }



    override fun onBackPressed() {
        if (browserPage.hamburgerOpen) {
            browserPage.collapseHamburger()
            return
        }
        if (browserPage.open) {
            if (!browserPage.goBack()) browserPage.close()
            return
        }
        if (drawerOpen) {
            closeDrawer()
            return
        }
        if (tokenMask.visibility == View.VISIBLE) {
            hideTokenPanel()
            return
        }
        // 二次确认退出: 第一次返回弹提示, 2秒内再返回才真正退到桌面(防误触)
        val now = System.currentTimeMillis()
        if (now - lastExitPressTime > 2000) {
            lastExitPressTime = now
            android.widget.Toast.makeText(this, "再滑动一次退出", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        lastExitPressTime = 0
        super.onBackPressed()
    }

    // ===================== 发送与引擎 =====================

    /** 当前模型是否支持语音输入: 预设=内置能力表, 手动=用户配置勾选(与附件弹窗能力判断同一来源) */
    internal fun currentModelSupportsVoice(): Boolean =
        ApiConfig.modelHasCap(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.CAP_AUDIO)

    /** 面板入口按钮: 展开右侧汉堡面板(引擎管理/登录数据/URL); 浏览器未开先开再展开, 已开直接展开, 已展开则收起 */
    internal fun toggleBrowserPanel() {
        if (browserPage.hamburgerOpen) {
            browserPage.collapseHamburger()
            return
        }
        if (!browserPage.open) {
            browserPage.open()
            statusWrap.postDelayed({ browserPage.expandHamburger() }, 320L)
        } else {
            browserPage.expandHamburger()
        }
    }

    /** 浏览器窗口固定为中间区域(标题栏下 ~ 输入框顶); 手柄/控制条悬浮覆盖其上, 展开收起不顶起浏览器 */
    internal fun adjustBrowserWindow() {
        if (!browserPage.root.isAttachedToWindow) return
        val tLoc = IntArray(2)
        titleBar.getLocationInWindow(tLoc)
        val gap = dp(10)
        // 上下各留 gap 间距: 顶部下移 gap, 高度再扣 gap, 使窗口离标题栏/输入栏都远一点(底部同步上移)
        val top = tLoc[1] + titleBar.height + gap
        // 固定按"键盘未弹出"的完整高度计算: 键盘/输入框/抽屉浮在浏览器之上自然盖住窗口底部,
        // 不跟随 inputBar 当前位置, 否则键盘弹起瞬间窗口被顶起变矮、收回时又残留半屏
        // fix(2026-11-08): 原实现 try/catch(Exception) 拦不住 API<30 的 NoSuchMethodError(Error),
        // vivo V2002A / Android 10 在首帧布局(本函数由 onGlobalLayout 触发)即闪退。
        // 统一走 InsetsX(内部按 SDK 分支, API<30 用 systemWindowInsets)。
        val sb = all.InsetsX.systemBars(window.decorView.rootWindowInsets)
        val fullH = (root.height - top - sb.bottom).coerceAtLeast(dp(120))
        val h = (fullH - inputBar.height - gap).coerceAtLeast(dp(120))
        browserPage.setWindowRect(top, h)
    }

    internal fun setBrowserBarVisible(v: Boolean) {
        // 2026-10-30: 控制条与手柄已废弃, 只切状态带右侧"面板/接管"两个入口
        val vis = if (v) View.VISIBLE else View.GONE
        if (::browserBarSeg.isInitialized) browserBarSeg.visibility = vis
    }

    /** 会话流控制器(2026-10-03 自 MainActivity 抽出): 发送/流式回调/收尾编排见 ChatFlowController */
    internal val chatFlow by lazy { ChatFlowController(this, session, uiScope, executor) }

    internal fun doSend(attachments: List<LocalEngine.Attachment>) = chatFlow.doSend(attachments)

    internal fun submitDebugChat(text: String, attachments: List<LocalEngine.Attachment> = emptyList(), onDone: () -> Unit): Boolean =
        chatFlow.submitDebugChat(text, attachments, onDone)



    /** 记忆索引页(每次实时读库, 辅助AI后台可能已更新) + 短期最近 KEEP 条; 每条消息携带时间戳(如 user[23:05]: ...)让模型建立时间观念 */
    internal fun buildHistory(): String {
        summary = db.loadSummary() ?: summary
        val sb = StringBuilder()
        // 首轮/无历史时也提供时间锚点, 让模型始终有时间观念
        sb.append("[当前时间]\n")
            .append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date()))
            .append("\n\n")
        // v14: 索引页取代 summary 全量注入 —— 只注入「#id 时间 状态 标题」, 细节靠 memory_search 按需取回。
        //      索引页尚未生成(刚升级/新装)时退回旧摘要, 避免长程记忆凭空消失。
        val idxPage = try { db.loadIndexPage(INDEX_PAGE_LIMIT) } catch (e: Exception) { emptyList() }
        if (idxPage.isNotEmpty()) {
            sb.append("[记忆索引]\n")
            for (row in idxPage) {
                sb.append("#").append(row.memId).append(" ")
                    .append(MemoryDb.fmtTs(row.ts)).append(" ")
                val mark = indexStatusMark(row.status)
                if (mark.isNotEmpty()) sb.append(mark).append(" ")
                sb.append(row.title).append("\n")
            }
            sb.append("(以上为历史记忆索引, 需要具体细节时用 memory_search 检索对应主题)\n\n")
        } else {
            summary?.let { sb.append("[历史摘要]\n$it\n\n") }
        }
        val recent = messages.takeLast(KEEP)
        sb.append(recent.joinToString("\n") { m ->
            // DSML 净化(2026-09-18): 剥除历史消息中的 DSML 泄漏块(含半截脏数据),
            // 防止其回流上下文引发模型模仿泄漏格式(恶性循环); 纯 DSML 消息以占位符保留角色时序
            val stripped = LocalEngine.stripDsml(m.content)
            val c = when {
                stripped.isEmpty() -> "(历史工具调用记录)"
                stripped.length > MAX_MSG_HISTORY -> stripped.take(MAX_MSG_HISTORY) + "\n…[该消息过长已截断]"
                else -> stripped
            }
            val t = MemoryDb.fmtTs(m.ts)
            if (t.isEmpty()) "${m.role}: $c" else "${m.role}[$t]: $c"
        })
        // 注意: 不再原地截断 messages —— 否则 onStop 保存时会把被截断的列表写回数据库, 造成旧消息永久丢失。
        // 历史裁剪交给 buildHistory 的 takeLast 窗口即可, 完整历史始终保留在 messages/数据库里。
        return sb.toString()
    }

    /** 索引页状态标记: 0 未分类(不标) / 1 进行中 / 2 待办 / 3 已完成 / 4 已废弃 */
    private fun indexStatusMark(status: Int): String = when (status) {
        1 -> "[进行中]"
        2 -> "[待办]"
        3 -> "[已完成]"
        4 -> "[已废弃]"
        else -> ""
    }

    // ===================== 气泡渲染 =====================
    // ===== 滑动丝滑优化（09-28）：形态池化 =====
    // 气泡定位标记：chatWrap 容器内唯一标识气泡 View（User/Ai 池化行使用）
    internal val POOLED_BUBBLE_TAG = "nyral_pooled_bubble_" + System.identityHashCode(this)
    internal val AVATAR_AI_TAG = "nyral_avatar_ai_" + System.identityHashCode(this)
    internal val AVATAR_USER_TAG = "nyral_avatar_user_" + System.identityHashCode(this)
    // ===== 滑动丝滑优化（09-28 第二波）：AiRich 行内部池化 =====
    internal val aiRichSegPool = ArrayList<TextView>()      // AiRich 正文分片 TextView 池
    internal val aiRichWrapPool = ArrayList<LinearLayout>() // AiRich chatWrap(横向容器)池
    internal val aiAvatarPool = ArrayList<View>()           // AiRich chatWrap 的 AI 头像池

    // ===== 打字机帧合并锚底(2026-09-23, 对齐竞品/Kuikly 同帧 diff) =====
    // 打字期间内容每帧增长(stepBlock setText), 本帧 preDraw(布局完成后、绘制前)里
    // scrollBy 补偿该帧增长量 -> 视口锚底, 视觉上内容在底部原地生长、无追滚滞后;
    // 用户上翻阅读(scrollUserScrolled)或打字结束自动停。
    internal var typeAnchorActive = false
    internal val typeAnchorPreDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (!typeAnchorActive) {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
            val holder = activeAiHolder
            val typing = holder?.hasActiveTypewriter() == true
            val status = holder?.hasStatusRow() == true
            // 用户接管提前判停(09-24): 上翻阅读(scrollUserScrolled)直接让位, 不再先补偿后停(向上展开)
            if (scrollUserScrolled) {
                typeAnchorActive = false
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
            // 输出完成已置空(09-25): 直接停, 不做中间态补偿, 由 onDone 重建后 imeLiftToBottom 统一贴底
            if (activeAiHolder == null) {
                typeAnchorActive = false
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
            // 短正文追底修复(09-24): 先补偿本帧增长/收尾排版高度变化, 再判停——
            // 收尾帧 stepBlock 在 preDraw 前已 finishTypeRender(typing=false), 旧顺序
            // 直接停导致短正文最后一次增长(常为全部增长)被丢弃, 视口差一截不追底
            val lmA = chatRec.layoutManager as? LinearLayoutManager
            if (lmA != null) {
                val n = chatAdapter.itemCount
                val lastChild = lmA.findViewByPosition(n - 1)
                val viewBottom = chatRec.height - chatRec.paddingBottom
                val offset0 = chatRec.computeVerticalScrollOffset()
                if (lastChild != null) {
                    val gap = lastChild.bottom - viewBottom
                    if (gap > 0) {
                        chatRec.scrollBy(0, gap)   // 本帧直接补偿, 与内容增长同帧
                    }
                } else {
                    val range = chatRec.computeVerticalScrollRange()
                    val extent = chatRec.computeVerticalScrollExtent()
                    val gap2 = (range - extent) - offset0
                    if (gap2 > 0) {
                        chatRec.scrollBy(0, gap2)
                    }
                }
            }
            // 无任何增长源(打字结束且状态行已移除/定格)才停; 思考/工具阶段状态行在屏则继续锚底(09-24)
            if (holder == null || (!typing && !status) || chatAdapter.itemCount == 0) {
                typeAnchorActive = false
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
            return true
        }
    }

    // ==== 历史状态行窗帘式下拉面板(09-25): 覆盖式挂 chatArea, 不参与 RV 布局流, 杜绝锚点漂移 ====
    internal var statusDropPanel: ScrollView? = null    // 当前展开的历史状态行下拉面板(带滚动)
    internal var statusDropAnchor: View? = null          // 触发锚点(summary), 同一锚点再点=收起
    internal var statusDropAnim: ValueAnimator? = null   // 展开/收起动画
    internal var statusDropToken = 0   // 动画代际(09-25 连点竞态修复): 每次新操作递增, 旧动画回调 token 不匹配一律忽略





    internal var pendingFlushScheduled = false







    /** 长按进入"原文本模式": 弹窗展示该条消息的原始文本, 在该模式下自由选择/复制全文或片段;
     *  AI 输出(打字机活跃)期间长按不弹窗(09-25): 打字中长按多为"想按住暂停/滑动阅读",
     *  复制窗抢占触摸会打断滚动让位; 静态(输出完成)后再放行长按复制 */
    internal fun makeCopyable(tv: TextView, textProvider: () -> String = { tv.text.toString() }) {
        // 拦截长按, 进入原文本模式(不启用系统文本选择, 避免两套交互冲突)
        tv.setOnLongClickListener {
            if (activeAiHolder?.hasActiveTypewriter() == true) return@setOnLongClickListener false
            openRawText(textProvider())
            true
        }
    }

    /** "原文本模式"对话框: 只读展示原始文本, 支持长按/手柄自由选择复制片段 */
    internal fun openRawText(text: String, source: String? = activeRecallSource) { // RECALLSRC_V1
        val tv = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Ui.TEXT)
            setTextIsSelectable(true)
            setHighlightColor(0x6633B5E5)
            setPadding(dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4))
            typeface = Typeface.MONOSPACE
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val bg = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Ui.INPUT_BG)
        }
        val scroll = ScrollView(this).apply {
            addView(tv) // 背景上移到 panel, 避免圆角叠加 RECALLSRC_V1
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
        }
        val src = source?.trim().orEmpty()
        if (src.isNotEmpty()) {
            val title = TextView(this).apply {
                this.text = src
                textSize = 12f
                setTextColor((Ui.TEXT and 0x00FFFFFF) or 0x99000000.toInt())
                setPadding(dp(14), dp(10), dp(14), 0)
                maxLines = 2
            }
            panel.addView(title, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setContentView(panel)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                (resources.displayMetrics.heightPixels * 0.7f).toInt())
        }
        Ui.blurBehind(this, d)
        d.show()
    }

    /** 切换语音模式: 胶囊 折叠(仅麦克风图标,无背景) <-> 向左果冻展开("按住 说话"胶囊+键盘图标); 录音中禁止切换; 不支持语音禁止进入 */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECORD && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.toast_mic_granted, Toast.LENGTH_SHORT).show()
            return
        }
        if (requestCode == REQ_CAMERA_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchCamera()
            } else {
                Toast.makeText(this, R.string.toast_camera_perm_denied, Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (requestCode == REQ_GUIDE_PERMS) {
            // 首启引导: 运行时权限结果已回, 继续特殊权限设置页(用户拒了的也不再强制)
            firstRunGuideState = 0
            startNextSpecialPermission()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        gateModeListener?.let { SecurityConfig.removeModeListener(it) }
        gateModeListener = null
        welcomeGateRefresh = null
        if (instance == this) instance = null
        // 安全确认桥持有的 Activity 静态引用必须清理, 否则 Activity 销毁后仍被单例强引用导致泄漏
        SecurityUi.unregister()
        // 2026-11-06: uiScope.cancel 会连打字机帧回调一起废掉, 正文再也写不回来; 取消前先落草稿
        flushStreamingDraft(activeAiHolder)
        uiScope.cancel()
        // 优化(2026-09-18 全面扫描): 单线程 executor 是 Activity 成员, 销毁后任务继续跑会持有 Activity 引用; 立即关停
        executor.shutdownNow()
        // mdExecutor 同样是 Activity 成员线程池, 不关闭会持有 Activity 引用泄漏
        mdExecutor.shutdownNow()
        if (::browserPage.isInitialized) browserPage.destroy()
        // 调试服务随 Activity 销毁关闭, 并清引用避免泄漏
        DebugServer.stop()
        DebugService.stop(this)
        DebugServer.detach(this)
        audioPlayer?.release()
        audioPlayer = null
        if (audioRecord != null) {
            recStop = true
            try { audioRecord?.stop() } catch (e: Exception) {}
            try { audioRecord?.release() } catch (e: Exception) {}
            audioRecord = null
        }
        recPcm = null
        recThread = null
    }

    /** 音频文件时长(ms) 与时长格式化已抽离 UiKit.audioDurationMs / fmtDuration */



    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // 拍照: EXTRA_OUTPUT 写文件模式回调 data 为 null, 先于 data 判空处理
        if (requestCode == REQ_CAMERA) {
            val msUri = pendingCameraUri
            val f = pendingCameraFile
            pendingCameraUri = null
            pendingCameraFile = null
            if (msUri != null) {
                if (resultCode == Activity.RESULT_OK) {
                    if (cameraMediaSize(msUri) > 0) {
                        attachmentSender.sendAttachmentFromUri(msUri)
                    } else {
                        // 相机报成功却没落盘(无摄像头/相机异常): 给个反馈
                        Toast.makeText(this, getString(R.string.toast_camera_no_photo), Toast.LENGTH_SHORT).show()
                    }
                }
                // 用户按返回取消(RESULT_CANCELED)不打扰
                // 同一条单线程 executor: 排在附件读取/落库之后执行, 避免删早了把照片删没
                executor.execute { runCatching { contentResolver.delete(msUri, null, null) } }
                return
            }
            if (resultCode == Activity.RESULT_OK) {
                if (f != null && f.isFile && f.length() > 0) {
                    val uri = Uri.Builder().scheme("content").authority(packageName + ".files")
                        .path("/camera/").appendPath(f.name).build()
                    attachmentSender.sendAttachmentFromUri(uri)
                } else {
                    Toast.makeText(this, getString(R.string.toast_camera_no_photo), Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (resultCode != Activity.RESULT_OK || data == null) return
        // 支持一次多选, 但每次携带上限 6 个: 超出部分丢弃并提示
        // 去重: 部分选择器单选时 data 与 clipData 同时携带同一 URI, 直接收集会重复上传同一文件
        val uris = mutableListOf<Uri>()
        val seen = HashSet<String>()
        data.data?.let { if (seen.add(it.toString())) uris.add(it) }
        data.clipData?.let { cd ->
            for (i in 0 until cd.itemCount) {
                val u = cd.getItemAt(i).uri
                if (seen.add(u.toString())) uris.add(u)
            }
        }
        if (uris.isEmpty()) return
        val MAX = 6
        if (uris.size > MAX) {
            Toast.makeText(this, getString(R.string.toast_att_max_trim, MAX, MAX), Toast.LENGTH_SHORT).show()
        }
        uris.take(MAX).forEach { attachmentSender.sendAttachmentFromUri(it) }
    }

    /** 抽屉开合统一动画: 面板位移 + 遮罩深度 + 主界面下沉三路同帧驱动(点击开合/跟手吸附/手势取消共用) */
    internal fun animateDrawer(open: Boolean, dur: Long) {
        drawerAnimator?.cancel()
        drawerOpen = open
        val from = mainSinkP
        val to = if (open) 1f else 0f
        if (open) drawerMask.visibility = View.VISIBLE
        var cancelled = false
        drawerAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = dur
            interpolator = android.view.animation.DecelerateInterpolator(1.3f)
            addUpdateListener {
                val p = it.animatedValue as Float
                drawerPanel.translationX = -DRAWER_WIDTH.toFloat() * (1f - p)
                drawerMask.alpha = p
                setMainSink(p)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (open) drawerMask.alpha = 1f
                    else {
                        drawerMask.alpha = 0f
                        drawerMask.visibility = View.GONE
                    }
                    drawerAnimator = null
                    // 左抽屉展开到位轻震(与汉堡联动同款, 收起不震, 尊重系统触觉开关)
                    if (open && !cancelled) {
                        root.performHapticFeedback(
                            if (android.os.Build.VERSION.SDK_INT >= 27)
                                android.view.HapticFeedbackConstants.CLOCK_TICK
                            else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                        )
                    }
                }
            })
            start()
        }
    }

    internal fun cancelDrawerAnim() {
        drawerAnimator?.cancel()
        drawerAnimator = null
    }

    /** 主界面下沉联动: p∈[0,1] → scale 1→0.88, translationY 0→24dp, 圆角 0→20dp; 跟手与动画共用 */
    internal fun setMainSink(p: Float) {
        val pp = p.coerceIn(0f, 1f)
        if (pp == mainSinkP) return
        mainSinkP = pp
        if (pp > 0.05f && pp < 0.95f) android.util.Log.i("NyralSink", "setMainSink p=$pp")
        val s = 1f - 0.12f * pp
        main.scaleX = s
        main.scaleY = s
        main.translationY = dp(24) * pp
        main.invalidateOutline()
        // 浏览器窗口挂 root 层(main 之下): 随 main 同步缩放/下沉, 抽屉联动时窗口与标题栏/输入框保持一致
        // (窗口 top≈titleBar 底、pivot 中心缩放, 视觉偏差仅几像素; 网页内容随窗口一起缩小)
        if (::browserPage.isInitialized && browserPage.open) {
            browserPage.root.scaleX = s
            browserPage.root.scaleY = s
            browserPage.root.translationY = dp(24) * pp
        }

        // 顶栏/底栏外侧两角随下沉进度 0→16dp 圆角化, 与主界面圆角同相
        if (::titleBarBg.isInitialized) {
            val r = dp(16).toFloat()
            val rr = floatArrayOf(r, r, r, r, r, r, r, r)
            // 输入栏平时底部两角是直角; 下沉时整体圆角化, 收起后恢复直角
            val rb = if (pp > 0f) r else 0f
            val rrInput = floatArrayOf(r, r, r, r, rb, rb, rb, rb)
            // 毛玻璃透明时背景是 BlurBarDrawable, 圆角走它自己的裁剪参数
            if (titleBar.background is BlurBarDrawable) (titleBar.background as BlurBarDrawable).setCornerRadii(rr)
            else titleBarBg.cornerRadii = rr
            if (inputBar.background is BlurBarDrawable) (inputBar.background as BlurBarDrawable).setCornerRadii(rrInput)
            else inputBarBg.cornerRadii = rrInput
        }
    }

    /** 汉堡面板展开联动: 主界面随面板一起下沉(与左抽屉同一 setMainSink), 收起恢复展开前深度 */
    /** 汉堡面板跟手拖动联动起点: 关->开方向拖动开始时记录基准下沉深度(供收起恢复), 已开时保留展开时记录的 base */
    internal fun hamburgerDragBase() {
        hamburgerSinkAnimator?.cancel()
        // 跟手联动期间 main 缓存纹理: 缩放下沉不逐帧重绘(防背景闪烁/掉帧), 吸附动画结束后恢复
        main.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        if (!browserPage.hamburgerOpen) hamburgerSinkBase = mainSinkP
    }

    /** 汉堡联动结束: 释放 main 硬件层, 恢复普通绘制 */
    internal fun hamburgerDragEnd() {
        main.setLayerType(android.view.View.LAYER_TYPE_NONE, null)
    }

    internal fun animateHamburgerSink(open: Boolean, recordBase: Boolean = true) {
        android.util.Log.i("NyralSink", "animateHamburgerSink open=$open from=$mainSinkP")
        hamburgerSinkAnimator?.cancel()
        val from = mainSinkP
        if (open && recordBase) hamburgerSinkBase = mainSinkP
        val to = if (open) 1f else hamburgerSinkBase
        var cancelled = false
        hamburgerSinkAnimator = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 240
            interpolator = android.view.animation.DecelerateInterpolator(1.2f)
            addUpdateListener { setMainSink(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    hamburgerSinkAnimator = null
                    if (!cancelled && open) {
                        // 汉堡展开到位轻震(收起不震, 尊重系统触觉开关)
                        root.performHapticFeedback(
                            if (android.os.Build.VERSION.SDK_INT >= 27)
                                android.view.HapticFeedbackConstants.CLOCK_TICK
                            else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                        )
                    }
                }
            })
            start()
        }
    }

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 气泡最大宽度: 聊天模式=到对方头像内侧(屏幕宽-两侧padding/头像/间距, 左右对称对齐); Agent 模式=全屏宽 */
    internal fun chatMaxW(): Int {
        // 聊天模式: 屏幕宽-聊天框padding(12*2)-头像(40*2)-间距(8*2)=w-120dp, 气泡右缘停在对头像内侧(左右对称);
        // Agent 模式: 全屏宽 w (2026-10-02 起 Agent 模式全屏, 聊天模式恢复对称收窄)
        return if (ModeConfig.chatMode()) {
            // 2026-11-03 恢复走廊约束: 气泡最宽限制在两侧头像之间的走廊 w-120dp,
            // AI 气泡最宽右缘 = 用户气泡右锚点(右头像内侧), 用户气泡最宽左缘 = AI 气泡起始线, 互不越界
            // (2026-10-30 的 78% 方案会让两边气泡压进对方头像区, 按用户要求回退)
            val w = resources.displayMetrics.widthPixels
            (w - dp(120)).coerceAtLeast(dp(100))
        } else {
            resources.displayMetrics.widthPixels
        }
    }


    // ===================== AI 流式气泡容器 =====================

}
