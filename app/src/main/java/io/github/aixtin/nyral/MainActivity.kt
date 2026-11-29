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
    private var lastModeValue = -1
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
    private var lastAvatarStamp = 0L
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
    private var touchDownX = 0f
    private var touchDownY = 0f
    private val touchSlopPx by lazy { android.view.ViewConfiguration.get(this).scaledTouchSlop }
    // AI 输出阶段/正文跟随模式已抽离至 ChatSessionState
    private var jumpFab: android.widget.TextView? = null
    internal var activeAiHolder: AiBubbleHolder? = null   // 当前流式会话的 AiBubbleHolder: scrollToBottom 打字期滚动分支判据
    /** 流式草稿在 messages 中的下标(2026-11-06): 切后台/销毁前兜底落库的占位 AI 条; -1=本轮无草稿 */
    internal var streamDraftIndex = -1
    /** 内存草稿同步上次时间戳(2026-11-06): 纯内存更新, 500ms 节流, 不写库 */
    internal var lastDraftSyncMs = 0L
    private var pendingAlign = 0             // scrollToBottom 的 preDraw 对齐待执行计数(防重复注册泄漏)
    private var lastAutoScrollTs = 0L        // 流式追底去抖时间戳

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
    private lateinit var bgLayer: FrameLayout
    internal lateinit var bodyWrap: LinearLayout
    // 层级: bodyWrap = 消息区(chatArea)+输入框整体(dockContent)+表情抽屉(占位, 展开顶起输入框)
    /** 输入框整体(attachPreviewWrap+inputBar), 基础层, 只被键盘 insets 顶起/回落 */
    internal lateinit var dockContent: LinearLayout
    /** 最近一次键盘高度(px): 档位B基准, 键盘收回后小抽屉按键盘高度档展开 */
    internal var imeHeightField = 0
    /** fix(11-21): imeHeightField 突变待确认值(防动画中途值/打断帧污染基准) */
    private var imeHeightPending = 0
    /** fix(11-21): 静息态(键盘关闭)采样的 bodyWrap 清洁全高(px), 键盘态压缩目标唯一可信基准 */
    private var bodyWrapFullClean = 0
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
    private var padShrinkAllowed = false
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
    private lateinit var chatArea: FrameLayout
    /** 浮层容器(10-30 第二批): 消息区 + 悬浮输入栏同层叠放 */
    private lateinit var overlayHost: FrameLayout
    /** 安全确认微暗遮罩(2026-10-04): 有待确认申请时聊天区背景暗化提示 */
    internal lateinit var securityDim: View
    // 扩展函数文件中直接读 lateinit 成员会触发 K2 字段可见性限制, 统一走此访问器
    internal fun securityDimOrNull(): View? = if (::securityDim.isInitialized) securityDim else null
    internal lateinit var inputBar: LinearLayout
    // 浏览器入口(2026-10-30): 面板/接管两个胶囊挂在输入框上方状态带右侧, 常态隐藏, 浏览器打开才露出
    private lateinit var browserBarSeg: LinearLayout
    private lateinit var browserBarTakeover: TextView
    private lateinit var browserBarPanel: TextView
    internal lateinit var input: EditText
    internal lateinit var modelBtn: Button
    internal lateinit var attachBtn: ImageView
    internal lateinit var attachBtn2: ImageView   // 槽A(语音槽内)的门禁按钮, 输入文字时显示
    private lateinit var attachWrap: FrameLayout
    /** 输入栏下方常驻的附件行(拍照/相册/文件), 始终可见 */
    private lateinit var attachRow: LinearLayout
    private lateinit var attachRowBg: GradientDrawable
    /** 相册入口(能力不支持时置灰) */
    internal var attachAlbumEntry: LinearLayout? = null
    /** 拍照入口(模型不支持识图时置灰, 与相册同款) */
    internal var attachCameraEntry: LinearLayout? = null
    /** 左抽屉里的"安全模式"状态文字, 门禁切换后同步刷新 */
    internal var gateStatusTv: TextView? = null
    /** 门禁档位变化监听(SecurityConfig 单例回调): 统一刷新底栏锁图标/抽屉文字/首屏分段控件 */
    private var gateModeListener: ((String) -> Unit)? = null
    /** 首屏门禁分段控件的刷新回调, 由卡片构建时赋值 */
    private var welcomeGateRefresh: (() -> Unit)? = null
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
    internal lateinit var drawerPanel: LinearLayout
    internal lateinit var drawerMask: View
    internal lateinit var sessionList: LinearLayout
    internal lateinit var main: LinearLayout
    internal var drawerOpen = false
    internal var imeShown = false  // 键盘弹起状态(提升为成员, 供抽屉联动冻结判断)
    // 抽屉联动: 主界面下沉进度(0=全尺寸 1=完全下沉), 由跟手/动画统一驱动
    private var mainSinkP = 0f
    private var hamburgerSinkBase = 0f
    private var hamburgerSinkAnimator: android.animation.ValueAnimator? = null
    private var drawerAnimator: ValueAnimator? = null
    // 顶栏/底栏对侧圆角背景(常驻内侧两角圆角, 抽屉联动时外侧两角随进度圆角化)
    private lateinit var titleBarBg: GradientDrawable
    /** 状态带胶囊背景: 跟随标题栏透明(外观设置滑条 alpha) */
    private lateinit var statusWrapBg: GradientDrawable
    private lateinit var inputBarBg: GradientDrawable
    private lateinit var swipeDetector: GestureDetector
    /** 抽屉跟手拖拽控制器(微信式): root 拦截水平边缘/遮罩手势, 1:1 跟随 + 抬手吸附 */
    private lateinit var drawerDrag: DrawerDragController
    /** 右侧整屏浏览器操作页(自研 Agent 浏览器雏形): 全屏 WebView + AI 状态条/高亮圈/思考摘要 */
    internal lateinit var browserPage: BrowserPage
    private val autoSavedHinted = java.util.HashSet<String>()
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
    private lateinit var browserSlide: BrowserSlideController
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
    private lateinit var mainTitleText: TextView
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


    private fun initThemeAndWindow() {
        // 应用当前主题（默认=现有视觉零变化）：全局语义色 + 气泡色
        val theme = ThemeManager.current(this)
        Ui.applyTheme(theme)
        applyBubbleTheme(theme)
        BUBBLE_USER = theme.bubbleUser
        BUBBLE_USER_TEXT = theme.bubbleUserText
        instance = this
        // 视频气泡并发配额: 按设备内存动态定级; 名额让出广播挂"对账补建", 弹窗关闭/被踢行不滚动也自愈
        ExoGate.initByDevice(this)
        ExoGate.sOnGateReleased = { chatRec?.post { reconcileVideoBubbles(chatRec) } }
        // 2026-09-14 废弃启动强制权限引导: 权限全权交给 FirstRunSetupActivity 逐项授权页
        // (去授权/已完成 + 进入APP) + 功能按需请求, 不再在启动时把全部权限轰炸一遍。
        // window.decorView.post { runFirstRunPermissionGuide() }
        // 悬浮终端已移除(2026-11-29): 相关文件 AITerminal.kt/TerminalGate.kt/AITerminalService.kt 已删除
        SecurityUi.register(this)
        // 安全确认队列回调(2026-10-04): 气泡行同步 + 聊天区背景微暗
        SecurityUi.onQueueChanged = { list ->
            chatRec?.post { syncSecurityRows(list) }
        }
        // 自动检查更新：启动首次立即查，之后 6 小时节流；命中新版本走 Toast 轻提示
        UpdateChecker.checkIfDue(this)
        // 键盘模式: 全局 adjustNothing, 窗口永不被键盘压缩;
        // 通过 WindowInsets.ime()(API30+) 精确取键盘高度, 手动驱动 bodyWrap 平移上移(同微信),
        // 标题栏与背景(挂 root.background)不动。adjustResize 下窗口被系统压缩, ime insets 会被吸收为0无法检测
        // 键盘模式分版本: API30+ 有 WindowInsets.Type.ime(), 窗口保持 adjustNothing(不被压缩),
        // 由我们自己按 insets 精确压缩 bodyWrap(见 setupKeyboardInsets);
        // Android 10 及以下拿不到 ime insets(实测 ADJUST_NOTHING 下 getWindowVisibleDisplayFrame 也不变),
        // 只能把让位交回系统: adjustResize 让窗口被键盘缩短, bodyWrap 权重自适应变矮, 输入栏自然贴键盘顶。
        // 背景挂独立 bgLayer 并已锁定全屏高度, 窗口压缩时壁纸不会跟着抬起。
        window.setSoftInputMode(
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            } else {
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
        )
        window.statusBarColor = Ui.SURFACE
        window.navigationBarColor = Ui.SURFACE
        // 状态栏/导航栏图标明暗随主题底亮度自适应: 浅底深图标, 深底浅图标
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val dark = (Color.red(Ui.SURFACE) + Color.green(Ui.SURFACE) + Color.blue(Ui.SURFACE)) / 3 < 128
            var vis = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= 26 && !dark) vis = vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = vis
        }
    }
    private fun initConfigs() {
        ApiConfig.init(this)
        MemoryApiConfig.init(this)   // 辅助模型配置: 冷启动必须先初始化, 否则归档读不到独立配置, 回退主对话
        TitleConfig.init(this)
        UploadConfig.init(this)
        PersonaConfig.init(this)
        ModeConfig.init(this)
        AvatarConfig.init(this)
        lastAvatarStamp = AvatarConfig.avatarStamp()
        Log.d("AVFIX", "init lastAvatarStamp=" + lastAvatarStamp)
        LogStore.init(this)
        MemoryKeeper.init(this)
        db = MemoryDb(this)
        summary = db.loadSummary()
        lastModeValue = ModeConfig.modeValue()
        // 记忆落库时快照当前会话标题, 长期记忆卡片按会话名分组展示
        MemoryTools.sessionTitleProvider = { currentSessionTitle }

    }
    private fun setupBrowserControllers() {
        // 抽屉跟手拖拽: root 拦截水平边缘/遮罩手势, 1:1 跟随 + 抬手吸附(替代旧 fling 固定动画)
        drawerDrag = DrawerDragController(this)
        // 右侧整屏浏览器页 + 右缘滑入控制器
        browserPage = BrowserPage(this)
        browserSlide = BrowserSlideController(this)
        // AI open_browser 工具桥接: 主线程打开全屏浏览器页
        LocalEngine.onOpenBrowser = { url ->
            runOnUiThread { browserPage.open(url) }
            // 等待页面加载完成并同步扫描回填, 确保后续 browser_scan/click 拿到新页元素(慢网/重站点防串页)
            if (browserPage.waitLoaded(10_000)) browserPage.scanSync(4000)
        }
        LocalEngine.onBrowserScan = { val c = browserPage.scanSync(4000); browserPage.elementsSnapshot().toString() }
        LocalEngine.onBrowserText = { browserPage.fetchTextSync(4000) }
        LocalEngine.onBrowserScroll = { d -> browserPage.scrollBySync(d) }
        LocalEngine.onBrowserClick = { i -> browserPage.clickIndex(i) }
        LocalEngine.onBrowserType = { i, t -> browserPage.typeIndex(i, t) }
        LocalEngine.onBrowserUpload = { i, local -> browserPage.uploadIndex(i, local) }
        LocalEngine.onBrowserClear = { full -> browserPage.clearCacheForAi(full) }
        LocalEngine.onBrowserSaveCookies = { site -> browserPage.cookieStringFor(site) }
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
    private fun setupSwipeDetector() {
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
    private fun setupRootLayout() {
        root = object : FrameLayout(this) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                if (browserSlide.onIntercept(ev)) return true
                if (drawerDrag.onIntercept(ev)) return true
                return super.onInterceptTouchEvent(ev)
            }
            override fun onTouchEvent(ev: MotionEvent): Boolean {
                if (browserSlide.onTouch(ev)) return true
                if (drawerDrag.onTouch(ev)) return true
                return super.onTouchEvent(ev)
            }
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                // 门禁弹窗是非 focusable 浮层, 外部点击不会自动 dismiss: 在这里收口。
                // 点在弹窗内放行; 点在门禁按钮上则消费本次手势(等价于再点一次收起);
                // 点其它地方先关弹窗, 再让事件继续分发。
                if (ev.action == MotionEvent.ACTION_DOWN && gatePopup?.isShowing == true) {
                    val p = gatePopup
                    val pr = android.graphics.Rect()
                    p?.contentView?.getGlobalVisibleRect(pr)
                    val x = ev.rawX.toInt(); val y = ev.rawY.toInt()
                    if (p != null && !pr.contains(x, y)) {
                        val gr = android.graphics.Rect()
                        val anchor = if (attachBtn2.visibility == View.VISIBLE) attachBtn2 else attachBtn
                        anchor.getGlobalVisibleRect(gr)
                        dismissGatePopup()
                        if (gr.contains(x, y)) return true
                    }
                }
                swipeDetector.onTouchEvent(ev)
                // 键盘弹起时, 点击输入区以外(消息区/背景/标题栏)收起键盘并清光标; 未弹键盘或点击输入框/按钮时不影响
                // 优化(2026-09-18 全面扫描): hideSoftInput 的 binder 同步调用会阻塞 UP 分发链, post 到下一帧执行
                if (ev.action == MotionEvent.ACTION_UP && ::inputBar.isInitialized &&
                    !isTouchInsideAttachPreview(ev.rawX, ev.rawY)) {
                    val i3 = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                    if (i3?.isActive == true) {
                        val loc = IntArray(2)
                        inputBar.getLocationInWindow(loc)
                        val inInputBar = ev.rawY.toInt() >= loc[1] - dp(8)
                        if (!inInputBar) {
                            post {
                                i3.hideSoftInputFromWindow(input.windowToken, 0)
                                if (input.isFocused) input.clearFocus()
                            }
                        }
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            // root 作为透明壳: 壁纸改挂独立 bgLayer, 避免 adjustResize 下窗口被键盘压缩时背景跟随抬起
            setBackgroundColor(Color.TRANSPARENT)
        }
        // 独立固定背景层: 全屏高度锁死, 键盘弹出压缩 root 时背景保持顶部不动(壁纸不跟随抬起)
        bgLayer = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        root.addView(bgLayer, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 透明: 让挂在 bgLayer 的聊天背景(预设渐变/自定义图)透出来, 否则不透明底色会盖住背景
            setBackgroundColor(Color.TRANSPARENT)
        }
        // 抽屉展开联动: 主界面整体作为"下沉卡片", 圆角 0→20dp 由 outline 驱动(进度 0 时直角不裁剪)
        main.clipToOutline = true
        main.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, mainSinkP * dp(20))
            }
        }

        // 标题栏
        titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
            // 对侧圆角: 顶栏左下/右下两角圆角(内侧两角), 左上/右上直角贴屏顶; 抽屉联动时外侧两角圆角化
            background = GradientDrawable().apply {
                setColor(Ui.SURFACE)
                val r = dp(16).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
            }.also { titleBarBg = it }
            gravity = Gravity.CENTER_VERTICAL
        }
        titleBar.addView(ImageView(this).apply {
            setColorFilter(Ui.TEXT)
            setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
            setOnClickListener { openDrawer() }
            Ui.press(this)
            // 冷启动不在 onCreate 同步链解析 vector(华为 Android 10 上 getComplexColor 可卡数秒), 延迟一帧加载
            post { setImageResource(R.drawable.ic_menu) }
        })
        titleBar.addView(TextView(this).apply {
            text = TitleConfig.mainTitle()
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            // 点击主页标题进入外观设置（原设置页入口已移除）
            setOnClickListener { startActivity(Intent(this@MainActivity, AppearanceActivity::class.java)) }
            Ui.press(this)
        }.also { mainTitleText = it })
        titleBar.addView(ImageView(this).apply {
            setColorFilter(Ui.TEXT)
            setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
            setOnClickListener { toggleTokenPanel() }
            Ui.press(this)
            post { setImageResource(R.drawable.lucide_sigma) }
        })
        main.addView(titleBar)
        // 状态带: 24dp 细条, 左"模型 · 上下文 tok", 右侧圆点(输出中主色/空闲灰色)
        statusWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 2026-11-10: 右侧不留内边距, 右侧"面板/接管"胶囊右缘与状态带底色右缘齐平
            setPadding(dp(Ui.SP3), 0, 0, 0)
            // 浮动胶囊: 与输入卡片同色, 圆角独立, 不再贴顶做满宽色条
            background = GradientDrawable().apply {
                setColor(Ui.SURFACE)
                cornerRadius = dp(11).toFloat()
            }.also { statusWrapBg = it }
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Ui.SUB)
            }
            layoutParams = LinearLayout.LayoutParams(dp(Ui.SP1), dp(Ui.SP1)).apply { rightMargin = dp(Ui.SP2) }
        }
        statusWrap.addView(statusDot)
        // 模型名: 唯一可压缩的一段, weight=1; 超长走中间省略, 保住尾部版本号
        statusModel = TextView(this).apply {
            textSize = 10.5f
            setTextColor(Ui.SUB)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            letterSpacing = 0.02f
            // 2026-11-10: 不再 weight=1 撑到右端; 模型名瘦身后让「上下文」紧跟其后
            maxWidth = dp(200)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            // 点状态带 = 展开 token 明细面板(与右上角 ∑ 同入口)
            setOnClickListener { toggleTokenPanel() }
            Ui.press(this)
        }
        statusWrap.addView(statusModel)
        // 上下文用量: wrap_content 不参与压缩, 模型名再长也挤不掉它(2026-11-10 修: 曾整条单 TextView, 长模型名把用量省略掉)
        statusCtx = TextView(this).apply {
            textSize = 10.5f
            setTextColor(Ui.SUB)
            isSingleLine = true
            letterSpacing = 0.02f
            setPadding(dp(Ui.SP2), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { toggleTokenPanel() }
            Ui.press(this)
        }
        statusWrap.addView(statusCtx)
        statusStripReady = true
    }
    private fun setupChatList() {
        // 消息区: RecyclerView 可回收传送带——只保留屏幕内可见的气泡, 滚出屏幕即回收销毁,
        // 滚回复用同一框架塞新内容, 不随聊天变长无限堆叠 View(解决 ScrollView+LinearLayout 长会话卡顿/内存增长)
        chatAdapter = ChatAdapter(chatRows, { row -> buildRowView(row) },
            { row -> chatRowPoolType(row) }, { v, row -> bindPooledView(v, row) })
        chatRec = NyralRecyclerView(this).apply {
            layoutManager = NyralLayoutManager(this@MainActivity)
            adapter = chatAdapter
            setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(30))
            clipToPadding = false
            clipChildren = false   // item 气泡阴影不被列表裁剪
            overScrollMode = View.OVER_SCROLL_ALWAYS
            // 修复1: 关闭 item 变化动画(流式中气泡高度增长触发重排动画=跳动) + 加大离屏缓存
            itemAnimator = null
            setItemViewCacheSize(20)
            // 用户一旦手动滑动(上翻阅读), 标记后不再被自动滚动打断
            // 触摸即冻结(09-25 方案2.1): DOWN 立即冻结打字机渲染使布局稳定, 上滑实时跟手
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        touchDownX = ev.x
                        touchDownY = ev.y
                        scrollUserScrolled = true
                        activeAiHolder?.freezeTypewriter()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        // 轻按(位移 <= touchSlop)视为"暂停一下想看", 松手恢复慢打;
                        // 滑动(>= touchSlop)视为上翻阅读, 保持冻结布局稳定
                        val dx = ev.x - touchDownX
                        val dy = ev.y - touchDownY
                        if (dx * dx + dy * dy <= touchSlopPx * touchSlopPx) {
                            activeAiHolder?.resumeTypewriter()
                        }
                    }
                }
                false
            }
            // 用户滚回底部附近时恢复自动追底(上翻阅读仅在离开底部期间让位, 复活旧 ScrollView 版 scrollUserScrolled 语义)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                // fix6: Telegram 式拖动列表时收起键盘(用户翻阅历史意图明确), 文字保留不清空
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    // QQ 式滚动暂停: 滚动起即暂停所有内嵌播放器(冻结帧停解码省资源),
                    // 松手先"原地恢复"在屏播放器(不重建不从头重播), 再错峰补建无播放器的视频行。
                    // 此前松手无条件 notify 所有可见视频行——连正在播的行也整行重建 → 从头重播闪变
                    // + 整行重绑卡顿(09-19 用户反馈"概率性播放、卡顿依旧"主因之一)
                    val wasScrolling = sScrolling
                    sScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                    if (sScrolling && !wasScrolling) {
                        for (p in sBubblePlayers.toList()) { try { p.pause() } catch (_: Exception) {} }
                    }
                    if (newState == RecyclerView.SCROLL_STATE_IDLE && wasScrolling) {
                        // QQ 式统一对账: 以当前可见行为唯一真相, 杀离屏/续播可见/按序补建,
                        // 名额只发可见行, 不再有"离屏行抢名额"的打架(09-19 15 视频连续发送反馈重构)
                        // 补建放下一帧: 避免松手帧同步连建多个 ExoPlayer prepare 硬解码卡顿
                        rv.post { reconcileVideoBubbles(rv) }
                    }
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        // 静态上滑时刷新一键到底显隐(09-24): 输出中按钮隐藏后, 显隐刷新只剩
                        // 输出中的高频调用点, 静态滚动后无人调 -> 按钮永远不出现
                        updateJumpFab()
                        // 修复10: 包在 post 里——hideSoftInput 的 binder 同步调用会阻塞 touch 分发链,
                        // 拖动起始帧被卡 = "停顿一瞬才继续滚动"; post 到下一帧执行避开关键帧
                        rv.post {
                            val act = context as? android.app.Activity
                            val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                            act?.currentFocus?.let { f ->
                                imm?.hideSoftInputFromWindow(f.windowToken, 0)
                                f.clearFocus()
                            }
                        }
                    }
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        updateJumpFab()   // 惯性滚动停: 按最终位置刷新显隐(09-24)
                        // 根治(09-27): 滚动停止后统一执行滑动中挂起的 markdown 替换,
                        // 此刻 sScrolling=false, watchHeightDrift 逐帧补偿钉住阅读位置,
                        // 滑动中不再出现占位→替换的高度突变推挤(多气泡跳)
                        if (pendingMdReplacements.isNotEmpty()) {
                            Log.d("DRIFTDBG", "flush-pending start n=" + pendingMdReplacements.size + " (idle replace defer, batched)")
                            flushPendingMdReplacements()
                        }
                    }
                }
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    // 覆盖式下拉面板不随 item 滚动: 一滚动立即收起(09-25)
                    // 09-25 崩溃修复: onScrolled 可能在 RV 布局帧内同步回调, 直接 removeView
                    // 会破坏 chatArea 正在进行的 layoutChildren 遍历(child.getVisibility NPE on null);
                    // post 延迟到布局遍历完成后移除, 幂等(removeDropPanel 已判 parent)
                    if (statusDropPanel != null) {
                        chatArea.post { if (statusDropPanel != null) dismissStatusDrop(false) }
                    }
                    // 正文跟随中用户手动上翻 -> 让位停滚, 一键到底按钮重新出现
                    if (scrollUserScrolled && session.contentFollow) {
                        session.setContentFollow(false)
                        updateJumpFab()
                    }
                    // FAB 显隐兜底(09-24): 显隐刷新点不全(视口冻结恢复等程序滚动后无人调),
                    // 每帧轻量比对期望态, 不一致才刷新(程序/用户滚动全覆盖)
                    val fabV = jumpFab
                    if (fabV != null && (fabV.visibility == View.VISIBLE) !=
                        (!session.aiBusy && !session.contentFollow && rv.canScrollVertically(1))) {
                        updateJumpFab()
                    }
                    if (!scrollUserScrolled) return
                    // 吸底修复: 原判据 findLastVisibleItemPosition >= count-2 在长气泡场景恒真
                    // (末条比视口高时上翻中视口底端始终"看得见"末条) → 误翻 false → 程序拉底畅通;
                    // 改用 canScrollVertically(1): 真的无法再向下滚才算贴底
                    // 吸底复发修复(2026-09-18 录屏13s形态): 占位→渲染替换使列表高度瞬时变化,
                    // RV clamp 滚动位置会出现单帧"伪贴底"(canScrollVertically(1) 瞬时 false),
                    // 旧逻辑一帧即解除 scrollUserScrolled 守卫, 随后流式/迟到拉底畅通无阻
                    // = 上翻历史被瞬间抽到最新消息(快速吸底);
                    // 改为 postOnAnimation 下一动画帧(当帧布局完成后)二次确认, 布局挤动的
                    // 单帧误判被滤除, 只有真稳定贴底才恢复自动追底
                    // 修复2(09-27): 渲染在途(mdRenderPending>0)期间列表高度偏小会造成
                    // 跨多帧的"伪贴底"(占位高度 < 渲染后高度), 旧二次确认照样放行;
                    // 渲染替换完成那一下高度增长 + 守卫已解除 = 自动追底猛推跳变,
                    // 故在途期间冻结贴底判定, 渲染完成且真贴底才恢复
                    if (!rv.canScrollVertically(1) && mdRenderPending.get() == 0) {
                        rv.postOnAnimation {
                            if (!rv.canScrollVertically(1) && mdRenderPending.get() == 0) {
                                scrollUserScrolled = false
                                activeAiHolder?.resumeTypewriter()   // 滚回底部: 恢复慢打(09-25)
                                updateJumpFab()   // 贴底恢复追底: 按需隐藏按钮(09-24)
                            }
                        }
                    }
                }
            })
        }
        chatAdapter.recyclerView = chatRec
        applyChatBackground()
    }
    private fun setupBodyAndInputArea() {
        // 内容容器: chatRec+inputBar 整体, 键盘弹出时高度动画缩小 = 消息+输入框上移, 标题栏与背景不动(同微信)
        bodyWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        // 消息区独立 FrameLayout: browserBar 悬浮 overlay 不占位, 聊天区高度恒定防气泡抖动
        chatArea = FrameLayout(this)
        chatArea.addView(chatRec, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // 安全确认微暗遮罩: 盖在消息区上(低于输入框), 有待确认申请时可见
        securityDim = View(this).apply {
            setBackgroundColor(Color.argb(70, 15, 15, 20))
            visibility = View.GONE
        }
        chatArea.addView(securityDim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // 浮层结构(10-30 第二批): 消息区与输入栏同层叠放, 输入栏悬浮在消息区之上,
        // 气泡可从输入栏底下滚过(配合底部渐隐), 不再被切成上下两块互不相干的矩形
        overlayHost = FrameLayout(this)
        overlayHost.addView(chatArea, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bodyWrap.addView(overlayHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 竞品式正文一键到底: 正文输出默认停滚(视口停留, 内容在屏外增长), 右下角悬浮按钮
        // 提示"有新内容", 点击后跳到底部并恢复正文跟随(锚底接管原地生长), 上翻阅读再次让位
        jumpFab = android.widget.TextView(this).apply {
            text = "↓"
            textSize = 18f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                // 主题主色 + 80% 透明度: 暗色主题(OLED 纯黑)下不再隐身, 浅色下作点缀
                setColor((Ui.PRIMARY and 0x00FFFFFF) or 0xCC000000.toInt())
            }
            visibility = View.GONE
            elevation = dp(6).toFloat()
            setOnClickListener {
                // 一键到底(09-24 定稿): 仅静态出现(输出中隐藏), 点击=一次性回最新消息,
                // 无跟随语义(跟随=看打字动画非阅读); 输出中想看进度直接手动滚到底即可
                scrollUserScrolled = false   // 解除上翻守卫, 允许回底
                activeAiHolder?.resumeTypewriter()   // 一键到底: 恢复慢打(09-25)
                scrollToBottom(true, force = true)
                updateJumpFab()
            }
        }
        chatArea.addView(jumpFab, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(Ui.SP4)
            bottomMargin = dp(Ui.SP4)
        })

        // 输入框整体(dockContent)直接挂 bodyWrap 底部(基础层), 表情抽屉在其下占位,
        // 抽屉展开时输入框被顶到抽屉上方(微信式)
        dockContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 双指同时点"输入框 + 附件按钮"时, 默认的分发会让两个子控件在一次手势里各收一路
            // 触摸 -> 同一帧执行"开抽屉"和"关抽屉+弹键盘", 状态机被打乱(抽屉和键盘同时可见)。
            // 关闭后整条手势只归第一个落点的控件, 同帧不可能触发两个动作。
            isMotionEventSplittingEnabled = false
        }

        // 状态带(2026-10-30): 移到输入框上方, 作为与输入卡片同层的浮动胶囊,
        // 跟着 dockContent 一起被键盘顶起, 附件预览条/输入栏依次在其下方
        dockContent.addView(statusWrap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(22)).apply {
            leftMargin = dp(Ui.SP4)
            rightMargin = dp(Ui.SP4)
            bottomMargin = dp(Ui.SP2)
        })

        // 附件预览条: 选中附件出现在输入框上方, 可补文字后一并发送; 默认隐藏, 有附件才显示
        attachPreviewWrap = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        attachPreviewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
        }
        attachPreviewWrap.addView(attachPreviewRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dockContent.addView(attachPreviewWrap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 输入区: 按钮在输入框右侧, 底对齐固定在右下角
        inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // 同 dockContent: 双指分别落在输入框与附件按钮时只认第一落点, 堵死"同帧双动作"
            isMotionEventSplittingEnabled = false
            setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
            // 对侧圆角: 底栏左上/右上两角圆角(内侧两角), 左下/右下直角贴屏底; 抽屉联动时外侧两角圆角化
            background = GradientDrawable().apply {
                setColor(Ui.SURFACE)
                val r = dp(16).toFloat()
                // 左上/右上圆角, 左下/右下直角(输入栏与下方附件行拼成一整块)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }.also { inputBarBg = it }
        }
        input = object : EditText(this) {
            // 回车去重: DOWN 放行后系统默认 KeyListener 已插入 \n; 若 IME 再 commitText 纯 "\n" 则丢弃,
            // 防微信输入法(sendKeyEvent + commitText 双路径)导致的一次回车双换行
            var downPassed = false
            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
                val base = super.onCreateInputConnection(outAttrs) ?: return null
                val self = this
                return object : InputConnectionWrapper(base, true) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        val t = text?.toString() ?: ""
                        if ((t == "\n" || t == "\r\n") && self.downPassed) {
                            self.downPassed = false
                            return true
                        }
                        return super.commitText(text, newCursorPosition)
                    }
                }
            }
        }.apply {
            var lastEnterInsert = 0L
            var nlCount = 0
            hint = getString(R.string.ma_hint_input)
            textSize = 15f
            // 显式声明多行文本类型: 未设 MULTI_LINE 时部分输入法会错误地把回车按两次插入
            setInputType(EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE)
            setSingleLine(false)
            minLines = 1
            maxLines = 4
            setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
            background = inputPillBg(Ui.INPUT_BG)
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.SUB)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { onSend(); true } else false
            }
            imeOptions = EditorInfo.IME_ACTION_SEND
            // 回车放行 DOWN(系统默认 KeyListener 插入 \n, 百度 sendKeyEvent 路径); 吞掉 UP/MULTIPLE 防重复。
            // 微信输入法在 DOWN 系统插入后还会 commitText("\n"), 由 InputConnection 包装层去重丢弃, 避免双换行。
            setOnKeyListener { v, keyCode, e ->
                if (keyCode != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
                when (e.action) {
                    KeyEvent.ACTION_DOWN -> {
                        downPassed = true
                        false
                    }
                    KeyEvent.ACTION_UP -> true
                    KeyEvent.ACTION_MULTIPLE -> true
                    else -> false
                }
            }
            // 键盘收起(光标已清)后再次点击: 只恢复焦点与键盘; 不再强制 setSelection 到末尾,
            // 光标定位交给系统默认(点哪光标哪), 否则无法点击定位到任意文本位置
            setOnClickListener { view ->
                view.requestFocus()
                // 键盘目标态已置位时不再重复 showSoftInput(重复请求会打断正在跑的 insets 动画 -> 闪一下)
                if (!imeTargetShown) {
                    (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.showSoftInput(view, 0)
                }
            }
            // 底栏交互: 输入文字时隐藏麦克风显示发送按钮, 清空后恢复麦克风
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                // 曾在此把 \n\n 归一为单个 \n 兜底"输入法双行"——但会吞掉用户刻意连续换行/空行分段，
                // 导致回车只能换一行; 现 MULTI_LINE 输入类型 + Enter 深度拦截已防双行, 删除归一以支持自由多行
                override fun afterTextChanged(s: Editable?) {
                    val n = s?.count { it == '\n' } ?: 0
                    if (n > nlCount) lastEnterInsert = android.os.SystemClock.uptimeMillis()
                    nlCount = n
                    updateInputMode()
                }
            })
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // 输入区容器: 输入框与"按住说话"胶囊叠放在同一 FrameLayout 内, speakBar 作为浮层盖在 input 上
        // 语音模式下 input 用 INVISIBLE(仍占位不重排), 收起结束 INVISIBLE->VISIBLE 不触发 layout, 杜绝闪框
        val inputArea = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputArea.addView(input)
        val modelWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        modelBtn = Button(this).apply {
            text = ""
            // 图标画进 background: 圆角底+居中箭头, 天然居中不偏左
            background = modelIconBg(resources.displayMetrics.density)
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                marginEnd = dp(Ui.SP2)
                bottomMargin = dp(Ui.SP3)
            }
            setOnClickListener { showModelList() }
            Ui.press(this)
        }
        modelWrap.addView(modelBtn)
        inputBar.addView(modelWrap)
        inputBar.addView(inputArea)
        // 按住说话条: 语音模式下以浮层盖在输入框上, 长按录音松手发送, 上滑取消, <1秒不发送
        speakBar = TextView(this).apply {
            text = getString(R.string.ma_hold_to_speak)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(dp(22), Ui.SUB)
            setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP4), dp(Ui.SP3))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            visibility = View.GONE
            setOnTouchListener { _, ev -> handleSpeakTouch(ev); true }
        }
        inputArea.addView(speakBar)
        // 录音入口(麦克风): 点击在 麦克风图标(文字输入) 与 键盘图标(语音模式) 间切换
        // 槽A: 固定 36dp, 与槽B(attachWrap)共同保证输入框左右宽距恒定
        // 无字→语音按钮; 输入文字→切换为附件按钮(原地替换, 不移动)
        val micWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(36), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(Ui.SP2)
            }
        }
        micBtn = Button(this).apply {
            text = ""
            background = micIconBg(false, density = resources.displayMetrics.density)
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                // 底边距由下方 onGlobalLayout 统一精确计算, 此处只给初始占位值
                bottomMargin = dp(Ui.SP3)
            }
            // 仅当前模型支持语音时展示(预设查内置表, 手动按配置勾选)
            visibility = if (currentModelSupportsVoice()) View.VISIBLE else View.GONE
            setOnClickListener { toggleVoiceMode() }
        }
        micWrap.addView(micBtn)
        attachBtn2 = ImageView(this).apply {
            setImageResource(R.drawable.ic_perm_lock)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = glass(dp(16), dp(1))
            setColorFilter(Ui.PRIMARY)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                bottomMargin = dp(Ui.SP3)
            }
            // 默认隐藏: 输入文字后由 updateInputMode 切换为显示(语音槽让位给门禁)
            isFocusable = false
            visibility = View.GONE
            setOnClickListener { showGateMenu(this) }
        }
        micWrap.addView(attachBtn2)
        inputBar.addView(micWrap)
        // 附件入口(+): 输入框与发送按钮之间, 点击弹出相册/文件/音频
        attachWrap = FrameLayout(this).apply {
            // 固定 36dp 槽位: 附件/发送/停止 三按钮叠放共用此位置, 原地替换内容,
            // 输入框左右宽距与按钮位置全程恒定, 不再随文字状态跳动
            layoutParams = LinearLayout.LayoutParams(
                dp(36), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(Ui.SP2)
            }
        }
        attachBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_perm_lock)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = glass(dp(16), dp(1))
            setColorFilter(Ui.PRIMARY)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                // 底边距由 onGlobalLayout 统一计算, 此处只给初始占位值
                bottomMargin = dp(Ui.SP3)
            }
            isFocusable = false
            setOnClickListener { showGateMenu(this) }
        }
        attachWrap.addView(attachBtn)
        sendBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_send)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(Color.WHITE)
            background = rounded(dp(16), Ui.PRIMARY)
            setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                bottomMargin = dp(Ui.SP3)
            }
            // 默认隐藏发送按钮, 输入文字时切换显示 (见 updateInputMode); 与附件按钮原地替换
            visibility = View.GONE
            setOnClickListener {
                // 发送轻震确认(与左抽屉同款, 尊重系统触觉开关, 无需 VIBRATE 权限)
                // 空输入且无附件时不震(与 doSend 判空一致)
                val hasContent = input.text.toString().trim().isNotEmpty() || pendingAttachments.isNotEmpty()
                if (hasContent) {
                    performHapticFeedback(
                        if (android.os.Build.VERSION.SDK_INT >= 27)
                            android.view.HapticFeedbackConstants.CLOCK_TICK
                        else android.view.HapticFeedbackConstants.CONTEXT_CLICK
                    )
                }
                onSend()
            }
            Ui.press(this)
        }
        attachWrap.addView(sendBtn)
        stopBtn = ImageView(this).apply {
            setImageResource(R.drawable.lucide_square)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(Color.WHITE)
            background = rounded(dp(18), Ui.PRIMARY)
            setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
            visibility = View.GONE
            // 固定 36dp, 与附件/发送同槽位叠放
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM).apply {
                bottomMargin = dp(Ui.SP3)
            }
            setOnClickListener {
                // 2026-10-31 三态停止: 第一击=软停(断链+进程组终止), 按钮保留可点并置灰;
                // 第二击=硬停(说明第一击没刹住, 直接 KILL 进程组重来一遍), 不再出现"点一次就死按钮"
                if (!LocalEngine.cancelRequested) {
                    LocalEngine.requestCancel()
                    stopBtn.alpha = 0.45f
                    android.util.Log.i("Nyral", "stop clicked(soft)")
                } else {
                    LocalEngine.requestCancelHard()
                    stopBtn.alpha = 0.25f
                    android.util.Log.i("Nyral", "stop clicked(hard, repeat)")
                }
            }
            Ui.press(this)
        }
        attachWrap.addView(stopBtn)

        // 记忆预取指示点(2026-11-15): 叠在发送按钮左上角外侧, 默认全透明不打扰
        memDot = View(this).apply {
            background = rounded(dp(3), Ui.SUB)
            layoutParams = FrameLayout.LayoutParams(dp(6), dp(6), Gravity.TOP or Gravity.START)
            alpha = 0f
            visibility = View.GONE
        }
        attachWrap.addView(memDot)
        memDotReady = true
        inputBar.addView(attachWrap)
    }
    private fun setupBrowserBar() {
        // 2026-10-30 改版: 取消输入框上方的 ⌃ 折叠手柄与悬浮控制条(展开面板/遮罩那套全废),
        // 只留"面板""接管"两个入口, 挂在状态带右侧; 常态 GONE, 浏览器打开时才显示
        // 2026-11-10: 两个入口合并为一枚分段胶囊(左"面板"/右"接管"), 圆角由外层 clipToOutline 统一裁出,
        // 两段紧密贴合无间隙; 接管态文案固定两字"交还"(不再带 AI), 宽度不跳动
        browserBarSeg = LinearLayout(this).apply {
            // 2026-11-10: 高度撑满状态带底色(22dp), 圆角取底色半径 11dp, 与状态带轮廓完全重合
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 外层底色提供完整胶囊轮廓: 主色 20% 叠在状态带上呈淡蓝, 左段透出它, 右段实色压上,
            // 两段色差即分界线, 无需额外间隙(圆角取半高, 子段不带圆角, 由 clipToOutline 统一裁出)
            background = GradientDrawable().apply {
                setColor((Ui.PRIMARY and 0x00FFFFFF) or (0x33 shl 24))
                cornerRadius = dp(11).toFloat()
            }
            clipToOutline = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        // 左段: 面板(浅底主色字)
        browserBarPanel = TextView(this).apply {
            text = "面板"
            textSize = 11f
            setTextColor(Ui.PRIMARY)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), 0)
            minWidth = dp(40)
            setOnClickListener { toggleBrowserPanel() }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        // 右段: 接管/交还(主色底白字), 两态均两字且 minWidth 一致, 切换不畸变
        browserBarTakeover = TextView(this).apply {
            text = "接管"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            background = GradientDrawable().apply { setColor(Ui.PRIMARY) }
            setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), 0)
            minWidth = dp(40)
            setOnClickListener { browserPage.toggleTakeover() }
            Ui.press(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        browserBarSeg.addView(browserBarPanel)
        browserBarSeg.addView(browserBarTakeover)
        // 2026-11-10: 右侧对齐——弹性占位吃掉模型名与胶囊之间的空隙, 胶囊始终贴状态带右端
        statusWrap.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        statusWrap.addView(browserBarSeg)
    }

    private fun setupAttachPanelAndSideDrawer() {
        dockContent.addView(inputBar)
        // 常驻附件行: 输入框下方, 拍照/相册/文件三个小按钮, 点击直接调系统入口
        attachRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), dp(Ui.SP2))
            background = GradientDrawable().apply {
                setColor(Ui.SURFACE)
                val r = dp(16).toFloat()
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            }.also { attachRowBg = it }
        }
        fun entry(icon: Int, onClick: () -> Unit): LinearLayout {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(0, dp(Ui.SP1), 0, dp(Ui.SP1))
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                Ui.press(this)
                setOnClickListener { onClick() }
            }
            item.addView(ImageView(this).apply {
                setImageResource(icon)
                // 玻璃底 + 次级灰图标: 透明底栏压在壁纸上也看得清
                setColorFilter(Ui.SUB)
                background = glass(dp(10), dp(1))
                setPadding(dp(7), dp(7), dp(7), dp(7))
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            })
            return item
        }
        // 拍照只产出图片: 模型不支持识图时与相册同样置灰, 点击再判一次防切换模型后状态过期
        val camera = entry(R.drawable.ic_upload_camera) {
            val caps = ApiConfig.modelCapabilities(ApiConfig.providerId(), ApiConfig.model())
            if (ApiConfig.CAP_IMAGE in caps) {
                launchCamera()
            } else {
                Toast.makeText(this, getString(R.string.mui_toast_cap_unsupported), Toast.LENGTH_SHORT).show()
            }
        }
        attachCameraEntry = camera
        attachRow.addView(camera)
        val album = entry(R.drawable.ic_upload_image) {
            val caps = ApiConfig.modelCapabilities(ApiConfig.providerId(), ApiConfig.model())
            if (ApiConfig.CAP_IMAGE in caps || ApiConfig.CAP_VIDEO in caps) {
                pickMedia()
            } else {
                Toast.makeText(this, getString(R.string.mui_toast_cap_unsupported), Toast.LENGTH_SHORT).show()
            }
        }
        attachAlbumEntry = album
        attachRow.addView(album)
        attachRow.addView(entry(R.drawable.ic_upload_file) { pickFile() })
        dockContent.addView(attachRow)
        refreshAttachRowCapability()
        refreshGateButtons()
        // 门禁档位全局唯一: 任一处(设置页/首屏卡片/底栏弹窗)改档后统一刷新所有入口显示
        val modeListener: (String) -> Unit = {
            runOnUiThread {
                refreshGateButtons()
                welcomeGateRefresh?.invoke()
            }
        }
        gateModeListener = modeListener
        SecurityConfig.addModeListener(modeListener)
        // 键盘/输入框交接处分割线: 颜色取浏览器主页黑蓝渐变(linear-gradient 160deg #0d1b2a→#1b2a4a→#274060)
        dockContent.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF0d1b2a.toInt(), 0xFF1b2a4a.toInt(), 0xFF274060.toInt())
            )
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply {
            // 分割线两端向中间缩 16dp: 让开 inputBar 圆角弧线, 避免直角改圆角后线端悬空露缝
            leftMargin = dp(Ui.SP4)
            rightMargin = dp(Ui.SP4)
        })
        // 一体式(定稿): dockContent 只挂输入条整体(状态带/附件预览/输入栏), 由键盘 insets 顶起。
        // 附件选择改为 PopupWindow 弹窗, 不再有底部抽屉占位高度。
        // 输入栏浮层: 挂在 overlayHost 底部浮在消息区上, elevation 保证气泡滚过时压在其上
        dockContent.elevation = dp(6).toFloat()
        overlayHost.addView(dockContent, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // 列表底部留出输入栏高度: 最后一条气泡能完整停在栏上方, 滚动过程则可穿到栏下(渐隐吃掉)
        // 底部让位(padding)由布局回调兜底校正(输入栏高度变化/多行输入时跟随)。
        dockContent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            padShrinkAllowed = true
            pendingBottomPad = -1
            applyBottomOcclusion(0)
            padShrinkAllowed = false
        }
        main.addView(bodyWrap, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    // 旧系统(Android 10-)走 adjustResize: 键盘让位由系统压缩窗口实现, bodyWrap 权重自适应变矮。
    // 视口高度变化后按新视口贴底, 语义与 API30 的键盘压缩路径一致(否则键盘弹起后消息不跟随)
    if (Build.VERSION.SDK_INT < 30) {
        bodyWrap.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                bodyWrap.post { alignChatToViewport() }
            }
        }
        setupLegacyImeBridge()
    }
        // 左侧抽屉: 遮罩 + 面板
        drawerMask = View(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            alpha = 0f
            visibility = View.GONE
            elevation = dp(8).toFloat()
            setOnClickListener { closeDrawer() }
        }
        root.addView(drawerMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        buildDrawer()
        // 全局已 adjustNothing(见 onCreate 开头): 键盘始终纯悬浮, 主界面与抽屉底部都不被顶起, 无需按焦点切换
        root.addView(drawerPanel, FrameLayout.LayoutParams(
            DRAWER_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    }
    private fun setupBrowserLayerAndCallbacks() {
        // 浏览器作底层内容层: 先于 main 挂载(同父容器后 addView 在上), 聊天层悬浮其上
        root.addView(browserPage.root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        root.addView(main)
        // 悬浮聊天模式: 浏览器打开时 main 底部让出接管按钮区并半透明化; 接管时聊天层沉底(GONE)
        fun setChatFloatMode(float: Boolean) {
            // 接管按钮/欢迎文字已上移到输入框上方控制条, main 不再让出底部空间(输入框贴底)
            val lp = main.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = 0
            main.layoutParams = lp
            // 面板/接管入口只在浏览器打开时出现在状态带右侧, 浏览器关闭即隐藏
            val v = if (float) View.VISIBLE else View.GONE
            browserBarSeg.visibility = v
        }
        // 动画开始前先收缩浏览器窗口到中间区域(标题栏下~输入框上), 消除"先全屏再跳变"闪一下
        browserPage.onPreOpen = {
            setChatFloatMode(true)
            browserPage.setBottomTakeoverVisible(false)
            adjustBrowserWindow()
        }
        browserPage.onOpenChange = { open ->
            if (open) {
                setChatFloatMode(true)
                browserPage.setBottomTakeoverVisible(false)  // 悬浮模式: 底部按钮让位于控制条
                // 兜底: 任何路径重开浏览器都按 taken 现状同步接管按钮文字, 防残留"交还"
                browserBarTakeover.text = if (browserPage.taken) "交还" else "接管"
                browserBarSeg.visibility = View.VISIBLE
                adjustBrowserWindow()
                // 抽屉展开中打开浏览器: 窗口按当前 sink 缩放/下沉, 与 main 保持一致, 防整屏错位
                if (mainSinkP > 0f) {
                    val s = 1f - 0.12f * mainSinkP
                    browserPage.root.scaleX = s
                    browserPage.root.scaleY = s
                    browserPage.root.translationY = dp(24) * mainSinkP
                }
            } else {
                setChatFloatMode(false)
                main.visibility = View.VISIBLE
                chatRec.visibility = View.VISIBLE
                browserPage.setBottomTakeoverVisible(false)
                // 窗口尺寸常驻: 不还原全屏, 下次打开/手势拖动直接是中间尺寸, 消除"先全屏再跳变"
            }
        }
        browserPage.onTakeoverChange = { taken ->
            // 窗口化交互: 接管仅隐藏消息区, 标题栏/输入框/控制条保留, 浏览器窗口尺寸不变
            chatRec.visibility = if (taken) View.INVISIBLE else View.VISIBLE
            browserBarTakeover.text = if (taken) "交还" else "接管"
            browserPage.setBottomTakeoverVisible(false)
        }
        browserPage.onHamburgerChange = { open ->
            // 汉堡面板已提升到 root 最顶层, 直接覆盖聊天层; 接管时消息区已隐藏, 无需再 GONE main
            browserPage.setBottomTakeoverVisible(false)
        }
    }
    private fun setupTokenAndHamburgerPanels() {
        // Token 面板外点遮罩: 全屏透明, 面板展开时可见, 点击即收起; 置于面板之下、聊天内容之上
        tokenMask = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            visibility = View.GONE
            setOnClickListener { hideTokenPanel() }
        }
        root.addView(tokenMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Token 统计面板改为 root 悬浮层: 锚定标题栏右侧下方, 不参与 main 布局流, 展开时不会推挤聊天记录
        root.addView(buildTokenPanel(), FrameLayout.LayoutParams(
            resources.displayMetrics.widthPixels / 2,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END))
        // 汉堡面板提升到 root 最顶层(覆盖聊天层): 从 browserPage.root 移除并挂到 root 最上, 展开时聊天层不再 GONE(消除闪白)
        browserPage.root.removeView(browserPage.hamburgerMask)
        browserPage.root.removeView(browserPage.hamburgerPanel)
        root.addView(browserPage.hamburgerMask, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(browserPage.hamburgerPanel, FrameLayout.LayoutParams(
            dp(300), (resources.displayMetrics.heightPixels * 78 / 100), Gravity.CENTER))
        browserPage.hamburgerPanel.translationX = (resources.displayMetrics.widthPixels + dp(300)) / 2f
        // 右缘也注册系统手势排除区: 避免手势导航把"右缘左滑"误判为系统返回, 与左缘抽屉同策略
        if (Build.VERSION.SDK_INT >= 29) {
            browserPage.root.addOnLayoutChangeListener { _, l, _, r, b, _, _, _, _ ->
                if (browserPage.root.isAttachedToWindow && r - l > 0 && b > 0) {
                    try {
                        browserPage.root.setSystemGestureExclusionRects(listOf(
                            android.graphics.Rect(r - l - dp(72), 0, r - l, b)))
                    } catch (_: Exception) {}
                }
            }
        }
    }
    private var hamburgerExclusionActive = false

    /** 汉堡面板展开时屏蔽整屏系统返回手势: 右缘左滑不再被当返回收起面板; 收起时恢复抽屉/浏览器默认排除区 */
    fun setHamburgerGestureExclusion(enabled: Boolean) {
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
    private fun setupSystemGestures() {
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
                if (::browserPage.isInitialized && titleBar.height > 0 && inputBar.height > 0) {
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
                val ibh = inputBar.height
                val ih = input.height
                if (ibh > 0 && ih > 0) {
                    val bh = dp(36)
                    // 以输入框中心为基准算出底边距, 再统一微调 7dp 抵消视觉偏上(作用于全部按钮)
                    val bm = (ibh - inputBar.paddingTop - ih / 2f - bh / 2f).toInt() - dp(7)
                    val setMargin = { btn: View ->
                        btn.layoutParams = (btn.layoutParams as FrameLayout.LayoutParams).apply {
                            gravity = Gravity.BOTTOM
                            bottomMargin = bm
                        }
                    }
                    setMargin(modelBtn)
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
    /** API29 及以下: ADJUST_RESIZE 只压缩窗口、不派发 IME inset, 应用侧拿不到键盘高度信号。
     * 这里用 decorView 高度差(fullH - curH)反推键盘高, 补上 API30+ 的 imeH 语义(否则表情抽屉的
     * 键盘/抽屉互斥公式、键盘态判断全部失效: 抽屉收不回、与输入法上下重叠)。
     * 1) 键盘弹起 -> 记录 imeHeightField, 并无条件收起表情区(等价 API30 的 startPanelDropSync)
     * 2) 键盘收起且抽屉待展开 -> 撑起表情区(等价 API30 的 startPanelPopSync)
     * 3) 视口变化后末条贴底(窗口被压缩后消息需跟随上移) */
    private fun setupLegacyImeBridge() {
        if (Build.VERSION.SDK_INT >= 30) return
        // 键盘信号源: bodyWrap 高度。
        // 实测(AEmulator API29): ADJUST_RESIZE 下 decorView.height 恒为 960 不跟随 resize,
        // 真正被压缩的是 bodyWrap(权重吃满窗口剩余高), 因此只能用子视图高度反推键盘高。
        // bodyWrap 变矮 -> 键盘顶起; 复原 -> 键盘收回。
        var bodyFullH = 0
        var lastBodyH = -1
        bodyWrap.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val bh = bottom - top
            if (bh <= 0) return@addOnLayoutChangeListener
            if (bh > bodyFullH) bodyFullH = bh
            if (bh == lastBodyH) return@addOnLayoutChangeListener
            lastBodyH = bh
            val kb = (bodyFullH - bh).coerceAtLeast(0)
            // fix(11-20 冷启动假键盘): 首帧到稳态的布局差(实测 26px)会被反推成"键盘高", preDraw 的
            // 键盘让位分支随即把刚展开的面板压回 0 -> 冷启动首点面板"弹出即收回"(panelOpen 残留 true),
            // 二次点击才走切键盘分支。只接受"无键盘(<=4dp)"与"真实键盘量级(>80dp)"两种信号,
            // 中间灰区视为布局抖动, 并把全高基准重基到当前值(否则偏大值永久污染后续反推)。
            if (kb > dp(4) && kb <= dp(80)) {
                if (legacyImeH <= dp(4)) bodyFullH = bh
                return@addOnLayoutChangeListener
            }
            if (Math.abs(kb - legacyImeH) > dp(4)) {
                val prev = legacyImeH
                legacyImeH = kb
                onLegacyImeChanged(prev, kb)
            }
        }
    }

    /**
     * fix(11-21 输入框悬空/抽屉顶过头): imeHeightField 是"键盘满高基准", 面板目标高(tgt)与
     * bodyWrap 压缩、面板互斥公式全部由它派生。一旦被异常派发(动画中途值、键盘被交叉点击打断
     * 的中间 insets、键盘态 systemBars 膨胀)写成偏大值(实测 1078 vs 真实 738), 之后每次点抽屉/
     * 点输入框都按脏基准撑高, 输入框会整体悬空约 (脏值-真值), 且不会自行恢复。
     * 收口写入: 超出屏幕 55% 直接丢弃; 与已知基准差异 >60dp 时需连续两次一致才采纳。
     */
    private fun setImeHeightVal(v: Int) {
        if (v <= dp(80)) return
        if (v > (root.height * 0.55f).toInt()) return
        if (imeHeightField > dp(80) && kotlin.math.abs(v - imeHeightField) > dp(60)) {
            if (kotlin.math.abs(v - imeHeightPending) <= dp(8)) {
                imeHeightField = v
                imeHeightPending = v
            } else {
                imeHeightPending = v
            }
            return
        }
        imeHeightField = v
        imeHeightPending = v
    }

    private fun onLegacyImeChanged(prev: Int, kb: Int) {
        val nowUp = kb > dp(80)
        imeTargetShown = nowUp   // fix(11-21): API29 无 insets 动画, 反推值即目标态
        if (nowUp) {
            setImeHeightVal(kb)
            // 纯键盘路径贴底: ADJUST_RESIZE 下窗口被压缩 (kb-prev), RecyclerView 保持旧滚动锚点,
            // 末条会被裁在键盘下方(现场即"直接点输入框, 消息不上移"; 只有抽屉路径因改 padding 才带动)。
            // 按压缩量直接补偿滚动, 与 API30 的 onProgress 逐帧压缩驱动同语义。
            compensateViewportChange(kb - prev)
        }
        chatRec.post { alignChatToViewport() }
        chatRec.postDelayed({ alignChatToViewport() }, 80)
    }

    /** 视口变矮 delta px 后按同量上移内容(末条仍在可视区才跟随, 用户翻历史时不打扰)。
     * 用"压缩量直接补偿"而不是回读 lv.bottom 算 gap: 布局尚未完成时 lv.bottom 仍是旧值,
     * gap 会算成 0 从而漏滚 —— 这正是"直接点输入框弹键盘, 消息不上移"的现场。 */
    internal fun compensateViewportChange(delta: Int) {
        val lastPos = (chatRec.adapter?.itemCount ?: 0) - 1
        if (lastPos < 0) return
        if (scrollUserScrolled) return
        // 关键: 内容比视口短时 RV 没有滚动余量, 按 dlta 推算的 scrollBy 会等于空操作
        // (末条被键盘裁掉 = "消息不跟着推上去")。统一改用 scrollToBottom 的 preDraw 精确对齐:
        // 布局完成后以末条子 View 底边与视口底(paddingBottom 之上)的真实像素差一次拉齐。
        if (delta != 0) scrollToBottom(auto = false, force = true)
        chatRec.post { if (!scrollUserScrolled) scrollToBottom(auto = false, force = true) }
        chatRec.postDelayed({ if (!scrollUserScrolled) scrollToBottom(auto = false, force = true) }, 60)
    }

    private fun setupKeyboardInsets() {
        // 键盘检测: WindowInsets.ime()(API30+) 精确报告键盘高度(adjustNothing 下不被窗口吸收)。
        // setDecorFitsSystemWindows(false) 让系统不自动消化 insets, 完整派发到内容层(含 IME), 我们统一处理:
        // 主内容避开状态栏/导航栏(fitsSystemWindows 的替代), 键盘弹起 bodyWrap 高度压缩到键盘顶,
        // 键盘收起(返回键/下滑/点空白) bodyWrap 恢复满高且输入框光标跟随关闭, 再次点击输入框可恢复继续输入
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            var imeFloating = false  // QQ 式悬浮模式: 惯性滚动中弹键盘, bodyWrap 不压缩, 仅输入区悬浮到键盘顶
            var imeAnimator: android.animation.ValueAnimator? = null
            // bodyWrapFullH 已提升为成员(面板高度需与视口共用同一满高基准)
            var lastImeH = 0
            var prevCompressH = 0  // 压缩模式上一帧 bodyWrap 高度, 用于末条不可见时按压缩增量滚动
            var lastProgressImeH = 0  // onProgress 最后一帧键盘高度, onEnd 据此判断动画方向(收起方向需兜底恢复)
            var animSbBottom = 0  // 动画开始前导航栏高快照: 动画期间 systemBars 读数会漂移(实测 sb 48->248), 恢复基准需用快照
            var animStartImeH = 0  // 动画开始前 ime 高快照: onEnd 判断动画方向(弹出/收回), 收回结束立即恢复不等最终 insets 回调
            var imeFloatingListener: RecyclerView.OnScrollListener? = null
            // 键盘收回时 bodyWrap 平滑补完剩余距离: 系统 insets 动画最后几帧 onProgress 可能提前停止,
            // bodyWrap 停在中间高度, 直接恢复权重会从中间跳变到满高(停顿卡一下);
            // 用短动画把剩余高度补完再还原权重, 与键盘收回观感无缝衔接
            fun smoothRestoreBodyWrap() {
                // 补完动画已在跑: 不重启, 交给它收尾(insets 回调与 onEnd post 可能双触发)
                if (imeAnimator?.isRunning == true) return
                val lp0 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                if (lp0.weight == 1f) return
                val remain = bodyWrapFullH - lp0.height
                android.util.Log.i("NyralIme", "smoothRestore remain=$remain bwH=${lp0.height} full=$bodyWrapFullH anim=${imeAnimator?.isRunning}")
                if (remain <= dp(8)) {
                    lp0.height = 0; lp0.weight = 1f
                    bodyWrap.layoutParams = lp0
                    prevCompressH = bodyWrapFullH
                    // fix(09-22): 键盘收回 bodyWrap 恢复全高后聊天区视口变高,
                    // 末条若在压缩态贴底则恢复后底部多出空白, 末条贴底对齐(翻历史时不动)
                    alignChatToViewport()
                    return
                }
                val startH = lp0.height
                imeAnimator?.cancel()
                imeAnimator = android.animation.ValueAnimator.ofInt(startH, bodyWrapFullH).apply {
                    duration = 60
                    interpolator = android.view.animation.DecelerateInterpolator()
                    addUpdateListener {
                        val lp2 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                        val v = animatedValue as Int
                        lp2.height = v
                        bodyWrap.layoutParams = lp2
                        prevCompressH = v
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(a: android.animation.Animator) {
                            val lp3 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                            lp3.height = 0; lp3.weight = 1f
                            bodyWrap.layoutParams = lp3
                            prevCompressH = bodyWrapFullH
                            if (imeAnimator === a) imeAnimator = null
                            // fix(09-22): 平滑恢复动画结束后视口恢复变高, 末条贴底对齐
                            alignChatToViewport()
                        }
                    })
                    start()
                }
            }
            root.setOnApplyWindowInsetsListener { v, insets ->
                val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                main.setPadding(0, sb.top, 0, sb.bottom)
                // 抽屉悬浮于 root 上, 不参与 main 的 insets 派发, 需自行避开状态栏/导航栏,
                // 否则 setDecorFitsSystemWindows(false) 下顶部标题栏被状态栏遮挡、底部被导航栏顶低
                if (::drawerPanel.isInitialized) drawerPanel.setPadding(0, sb.top, 0, sb.bottom)
                // 汉堡面板悬浮于 root 最顶层: 顶/底不设 padding, URL 底栏贴面板底边(用户要求无黑边)
                // 表情抽屉同样贴底避开导航栏(顶起式, 同键盘)
                val imeH = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                lastImeH = imeH
                // fix(11-21): insets 派发的是动画目标值 -> 直接用作用"键盘目标态",
                // 供面板开关判断(键盘正在弹出也算开), 避免动画未落地时的误判
                imeTargetShown = imeH > dp(80)
                if (imeH > dp(80)) setImeHeightVal(imeH)  // fix(11-21): 收口写入, 防异常派发污染基准
                // fix(11-21 抽屉残留): 全高基准改由 bodyWrap 布局回调采样(见下方 addOnLayoutChangeListener)。
                // insets 回调里读到的 height 是"上一次布局"的旧值(main 底部导航 padding 尚未生效),
                // 会采到偏大的窗口高; 曾导致键盘弹起后多压一截/少压一截(表现为键盘上方"隐形抽屉")。
                android.util.Log.i("NyralIme", "insets imeH=$imeH shown=$imeShown w=${(bodyWrap.layoutParams as LinearLayout.LayoutParams).weight} h=${(bodyWrap.layoutParams as LinearLayout.LayoutParams).height}")
                val lp = bodyWrap.layoutParams as LinearLayout.LayoutParams
                if (imeH > dp(80)) {
                    // 补完动画在跑(键盘收回补尾中): 尊重动画不重新压缩, 防"掉下去又上来又下去"震荡
                    if (imeAnimator?.isRunning == true) return@setOnApplyWindowInsetsListener insets
                    if (!imeShown) {
                        // bodyWrapFullH 全高基准必须用公式计算(与 insets targetH 同款),
                        // 不能用 bodyWrap.height: 抽屉切键盘时 bodyWrap 仍顶在抽屉顶位(压缩态),
                        // 记录压缩高度当全高 -> 键盘收回按错误基准恢复: 输入框先被压到接近顶部、
                        // 再停在中间高度卡顿、恢复权重才回底("收回键后跑到顶部又掉中间" bug)
                        val tbF = IntArray(2)
                        titleBar.getLocationInWindow(tbF)
                        bodyWrapFullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                            else (root.height - animSbBottom - (tbF[1] + titleBar.height)).coerceAtLeast(dp(60))
                        // fix8/9: 键盘弹出瞬间若列表还在滚动(惯性 SETTLING), 直接打断滚动走压缩分支(QQ 式"滚停即顶"):
                        // 悬浮分支有"输入框一帧顶到最终位与键盘动画分家 + 惯性停止后切压缩掉落重合"两段瞬态,
                        // 用户意图本就是点输入框打字, 惯性打断符合预期; 消息顶起由 onProgress 逐帧跟随, 无跳变
                        if (chatRec.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                            chatRec.stopScroll()
                        }
                        imeFloating = false   // fix8: 悬浮分支彻底禁用(硬编码), 统一走压缩分支
                        lp.weight = 0f; lp.height = bodyWrapFullH
                        bodyWrap.layoutParams = lp
                        prevCompressH = bodyWrapFullH
                    }
                    imeShown = true
                    // 键盘 insets 动画期间高度由 WindowInsetsAnimation.Callback 逐帧驱动(与键盘弹起同帧);
                    // 此处仅在无动画(键盘瞬时出现/动画结束后最终 insets 兜底)时设置最终高度, 避免提前跳变
                    if (!inImeAnim) {
                        // fix(09-22) 转头跳变根因之稳基: 键盘 insets 稳定(无动画)弹到位时记录满高,
                        // 供压缩/恢复基准。onPrepare 的 animStartImeH 在"弹出动画中途被切换打断"时
                        // 是动画中途值, 不能作为满高(见 onPrepare 保护注释)
                        // fix(11-21 自愈): 键盘稳定满态是唯一可信真值, 无条件覆盖基准;
                        // 否则一次脏写入(如 1078)会让之后每次压缩都过头, 输入框悬空。
                        imeHeightField = imeH
                        imeHeightPending = imeH
                        val tb = IntArray(2)
                        titleBar.getLocationInWindow(tb)
                        val titleBottom = tb[1] + titleBar.height
                        // 底部占用=键盘高度(占位模型: 键盘弹出时抽屉已同步收起, 输入框只随键盘顶起)
                        val bottomOccupy = imeH
                        // fix(11-21 输入框悬空 340px): 键盘态下 titleBar.getLocationInWindow 读到的是
                        // 窗口收缩瞬间的中间位置(实测反推 titleBottom 偏大 340), 用它反推 bodyWrap 全高
                        // 会把内容区多压 340 -> 输入框悬在键盘上方。改用静息态采样的清洁全高,
                        // 压缩量按"键盘高 - 导航栏"计算(内容区本就在导航栏上方)。
                        val fullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                        else ((root.height - kotlin.math.max(bottomOccupy, sb.bottom)) - titleBottom)
                        val targetH = (fullH - kotlin.math.max(imeH - sb.bottom, 0)).coerceAtLeast(dp(60))
                        val lpp = bodyWrap.layoutParams as LinearLayout.LayoutParams
                        prevCompressH = targetH
                        if (lpp.height != targetH) {
                            lpp.height = targetH
                            bodyWrap.layoutParams = lpp
                        }
                        // 顶起: 布局稳定后贴底跟随(09-24 静态键盘贴底: 最新消息底贴输入框顶, 仅!aiBusy)
                        imeLiftToBottom()
                    }
                } else if (imeShown) {
                    // 键盘收起动画期间 insets 可能中途回调, 高度已由 WindowInsetsAnimation 逐帧恢复, 此处等动画结束后最终 insets 再收尾
                    // 注意: onApplyWindowInsets 在动画开始时即派发目标值(imeH=0), 不代表键盘已收完;
                    // 若此时提前恢复会让输入框比键盘先到位(动画慢放时明显)。恢复跟随 onProgress 逐帧, onEnd 兜底补尾。
                    if (inImeAnim) return@setOnApplyWindowInsetsListener insets
                    imeShown = false
                    imeFloatingListener?.let { chatRec.removeOnScrollListener(it) }
                    imeFloatingListener = null
                    if (imeFloating) {
                        // 收起悬浮模式: 输入区落回原位, 列表视口从未变化无需恢复
                        imeFloating = false
                        inputBar.animate().translationY(0f).setDuration(180)
                            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                        if (attachPreviewWrap.visibility == View.VISIBLE)
                            attachPreviewWrap.animate().translationY(0f).setDuration(180)
                                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                    } else {
                        // 收起同步: insets 动画期间每帧已随 imeH 递减同步恢复 bodyWrap 高度
                        if (imeAnimator?.isRunning == true) {
                            // 补完动画进行中, 不动, onAnimationEnd 会恢复权重
                        } else {
                            smoothRestoreBodyWrap()
                        }
                    }
                    // 键盘已收起: 输入框光标跟随关闭
                    if (input.isFocused) input.clearFocus()
                }
                insets
            }
            // 键盘 insets 动画逐帧驱动(API30+): 与系统键盘动画精确同帧, 替代独立压缩动画(延迟)与直接跟随(跳变)
            window.decorView.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(android.view.WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
                override fun onPrepare(animation: android.view.WindowInsetsAnimation) {
                    if ((animation.typeMask and android.view.WindowInsets.Type.ime()) == 0) return
                    inImeAnim = true
                    animSbBottom = try {
                        window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())?.bottom ?: 0
                    } catch (e: Exception) { 0 }
                    animStartImeH = try {
                        window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
                    } catch (e: Exception) { 0 }
                    android.util.Log.i("NyralIme", "onPrepare dur=${animation.durationMillis} shown=$imeShown sb=$animSbBottom")
                    // 键盘收回开始: 记录收回前键盘高, 供表情区撑高基准(一体式: 表情区目标高=键盘高)
                    // fix(09-22) 转头跳变根因: 键盘弹出动画中途被 hideSoftInput 打断时, 系统启动的
                    // 收回动画 animStartImeH 是"动画中途值"(非满高), 若覆盖 imeHeightField 会让互斥
                    // 基准变小 -> 抽屉撑不满/输入框位移(用户现场: 键盘上半闪原位、下半闪底再上来)。
                    // 保护: 只有起点不低于已记录满高(容差 24dp)才更新, 中途值保留旧满高;
                    // 满高兜底由 onApplyWindowInsets 无动画稳定分支持续刷新
                    if (animStartImeH > dp(80) && animStartImeH + dp(24) >= imeHeightField) setImeHeightVal(animStartImeH)
                    // 键盘开始弹出(animStartImeH<=80): 无条件进入压缩初始状态。
                    // fix(09-22) 悬空根因: 转头/打断时 imeShown 可能残留 true, 旧逻辑 !imeShown 分支
                    // 不执行 -> weight 保持 1f -> onProgress 设 height 无效(weight 主导分配)
                    // -> bodyWrap 全高 + 键盘弹满 = 键盘比输入框低、输入框悬空可上下滑
                    if (animStartImeH <= dp(80)) {
                        // fix9: onPrepare 先于 onApplyWindowInsets 执行, 只改 insets 侧会被这里绕过
                        // (悬浮挂起 bh 不压缩、惯性停后输入框才被拉起又掉下 = 用户"分家"现场);
                        // 此处同样 stopScroll + 禁用悬浮, 与 insets 侧两处同步拦截
                        if (chatRec.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                            chatRec.stopScroll()
                        }
                        imeShown = true
                        // 全高基准用公式计算(同 insets 回调注释): 抽屉切键盘时 bodyWrap 仍处压缩态,
                        // bodyWrap.height 会记录到抽屉顶压缩高度 -> 键盘收回输入框先顶到顶再卡中间
                        val tbF = IntArray(2)
                        titleBar.getLocationInWindow(tbF)
                        bodyWrapFullH = if (bodyWrapFullClean > dp(200)) bodyWrapFullClean
                            else (root.height - animSbBottom - (tbF[1] + titleBar.height)).coerceAtLeast(dp(60))
                        imeFloating = false
                        // fix(11-21 抖动): 键盘开始弹出后 bodyWrap 必须由 onProgress 独占驱动;
                        // 若上一轮的 60ms 补完动画还在跑, 它会继续写中间旧值, 与逐帧压缩互相覆盖
                        // = 输入栏上下抖。先取消(其 onEnd 已由 inImeAnim 守卫, 不会抢恢复权重)。
                        imeAnimator?.cancel()
                        imeAnimator = null
                        val lp0 = bodyWrap.layoutParams as LinearLayout.LayoutParams
                        lp0.weight = 0f; lp0.height = bodyWrapFullH
                        bodyWrap.layoutParams = lp0
                        prevCompressH = bodyWrapFullH
                    }
                }
                override fun onProgress(insets: android.view.WindowInsets, runningAnimations: MutableList<android.view.WindowInsetsAnimation>): android.view.WindowInsets {
                    val imeAnim = runningAnimations.firstOrNull { (it.typeMask and android.view.WindowInsets.Type.ime()) != 0 } ?: return insets
                    // 当前帧真实 ime 高度(动画中间值), 与键盘视觉逐帧同步
                    val imeH = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                    val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                    val prevImeH = lastProgressImeH  // 上一帧 ime 高度(方向判断用, 不覆盖原 last 日志语义)
                    lastProgressImeH = imeH
                    android.util.Log.i("NyralIme", "onProgress imeH=$imeH last=$lastProgressImeH shown=$imeShown")
                    if (imeShown) {
                        // 压缩顶起/恢复: 高度随键盘动画进度逐帧同步, 锚定末条保留底部留白
                        val tb = IntArray(2)
                        titleBar.getLocationInWindow(tb)
                        val titleBottom = tb[1] + titleBar.height
                        // 占位式: bodyWrap 只随键盘高度压缩(输入框 dockContent 直接挂 bodyWrap 底部,
                        // 随 bodyWrap 底部贴键盘顶; 表情抽屉已随键盘动画收起让位)
                        val targetH = (bodyWrapFullH - (imeH - animSbBottom).coerceAtLeast(0)).coerceAtLeast(dp(60))
                        val lpp = bodyWrap.layoutParams as LinearLayout.LayoutParams
                        prevCompressH = targetH
                        if (lpp.height != targetH) {
                            lpp.height = targetH
                            bodyWrap.layoutParams = lpp
                        }
                        // 09-24 静态键盘贴底: 动画逐帧压缩视口, 每帧 post 下一帧按真实视口算 gap 贴底(仅!aiBusy)
                        imeLiftToBottom()
                    }
                    return insets
                }
                override fun onEnd(animation: android.view.WindowInsetsAnimation) {
                    if ((animation.typeMask and android.view.WindowInsets.Type.ime()) == 0) return
                    inImeAnim = false
                    // 反悔打断保护: 系统取消本动画并启动反向新动画(键盘收回中切回抽屉/抽屉下滑中切回键盘),
                    // 旧 onEnd 的收尾若按过时状态执行(恢复权重/收抽屉)会与反向动画打架,
                    // 表现为键盘视觉"闪下去再出来"(键盘在下半时)或"闪上去再开始"(键盘在上半时)。
                    // 收尾延迟 16ms 执行(见下), 让反向新动画 onPrepare 的 inImeAnim=true 抢先拦截。
                    // 收起动画结束: 最终 insets 回调常被动画期间挡掉(imeShown 仍 true), bodyWrap 可能停在固定高度。
                    // 补完交给最终 insets 回调(imeH=0 确认)执行 smoothRestoreBodyWrap, 不在 onEnd 立即补:
                    // 立即补会与随后到达的 insets 回调(可能带中间残值>80)竞态 -> 补下去又被压回, 来回震荡
                    // root.post 仅作兜底(最终 insets 回调被吞时)
                    // v8 曾按 lastProgressImeH<=80 判断方向, 但动画被中途打断(如点击视频弹窗抢焦点)时
                    // lastProgressImeH 停在中间值判定不恢复 -> 输入框卡在压缩中间位悬浮半空。
                    // 改为立即复查真实键盘状态: 键盘已收(insets≈0)或输入框已失焦(键盘必然在收/已收) => 强制恢复权重撑满。
                    // 立即执行(下一帧)而非延迟, 避免 bodyWrap 在中间高度停 300ms 造成"两段式"掉底观感。
                    // 反悔打断收尾延迟: post 下一帧可能仍抢在反向新动画 onPrepare 之前执行(旧收尾误伤),
                    // 延迟 16ms 让 onPrepare 先置 inImeAnim=true, 上方 !inImeAnim 检查即可拦截过时收尾。
                    root.postDelayed({
                        android.util.Log.i("NyralIme", "onEnd.post imeShown=$imeShown inAnim=$inImeAnim focused=${input.isFocused} bwH=${(bodyWrap.layoutParams as LinearLayout.LayoutParams).height}")
                        // fix(09-22) 转头竞态: 键盘动画强打断已由 requestIme(insetsController) 保证反向
                        // 动画立即 onPrepare, 此处仅需 inImeAnim 拦截过时收尾(闪底/闪没再被拉回)
                        if (!imeShown || inImeAnim) return@postDelayed
                        val curImeH = try {
                            window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
                        } catch (e: Exception) { 0 }
                        // 用动画方向判据提前恢复: 动画从高位开始且末帧已到低位 => 收回, 不等最终回调
                        val closing = lastProgressImeH <= dp(240) && animStartImeH > dp(240)
                        // fix(09-22) 悬空误收尾: 键盘弹满时若输入框恰好失焦(收尾 clearFocus / 系统抢焦),
                        // 旧 !focused 分支会把 bodyWrap 恢复全高 -> 键盘比输入框低。失焦分支也要求
                        // 键盘确实收到底(curImeH 低位)才允许恢复全高
                        if (curImeH <= dp(80) || (!input.isFocused && curImeH <= dp(240)) || (closing && curImeH <= dp(240))) {
                            if (imeFloating) {
                                imeFloating = false
                                inputBar.translationY = 0f
                                if (attachPreviewWrap.visibility == View.VISIBLE) attachPreviewWrap.translationY = 0f
                            }
                            // 平滑补完剩余距离(内部自判 weight), 消除中间高度跳变
                            smoothRestoreBodyWrap()
                            imeShown = false
                            if (input.isFocused) input.clearFocus()
                        }
                    }, 16L)
                }
            })
            // 全高基准自愈(抽屉残留): 只在"键盘关闭且已恢复权重"的布局落地后采样,
            // 此时 height 就是真实满高。压缩态(约 60% 窗口高)不会命中 75% 阈值;
            // 无条件覆盖而非取最大值, 保证导航栏/窗口尺寸变化后能双向纠正。
            bodyWrap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val l = bodyWrap.layoutParams as LinearLayout.LayoutParams
                if (l.weight > 0f && root.height > 0 &&
                    bodyWrap.height > (root.height * 0.75f).toInt()
                ) {
                    bodyWrapFullClean = bodyWrap.height
                }
            }
        }
        // 键盘弹起时点击输入区以外收起键盘: 在 root.dispatchTouchEvent 实现(见 root 定义处), 无其它点击监听
    }
    private fun finishCreate() {
        TypewriterCenter.initFromSystem(this)   // 气泡打字机慢放倍数跟随系统动画缩放(09-24)
        if (SlowBall.isEnabled(this)) SlowBall.show(this)   // 重启后恢复悬浮慢放球(09-24)
        summary?.let { appendSys(getString(R.string.ma_sys_loaded_summary)) }
        appendWelcomeIntro()
        // 恢复最近一次会话，避免杀后台后聊天记录与列表丢失
        val recent = db.listSessions(1, ModeConfig.modeValue())
        val canOpen = recent.isNotEmpty() && db.loadSessionMessages(recent[0].id).isNotEmpty()
        Log.d("SCROLLDBG", "finishCreate recent=" + recent.size + " canOpen=" + canOpen + " attached=" + chatRec.isAttachedToWindow + " h=" + chatRec.height + " itemCount=" + chatAdapter.itemCount)
        if (canOpen) {
            openSession(recent[0].id)
        }
        // 设备面板「问 AI」唤入已移除(DeviceAssist.kt 已删除, 相关 intent 不再分发)
        // 开发者调试服务: 默认关闭; 设置开启且为 debug 构建时在 onCreate 末尾拉起
        DebugServer.init(this)
        // 保活: 前台服务防止退后台后进程被冻结, DebugServer accept 线程停摆
        DebugService.start(this)
        // 工作目录 MediaStore 索引自愈: adb push 等非 MediaStore 落盘的文件默认不在索引,
        // 启动时后台触发系统媒体扫描, 让 workdir_list/read 立即可见(修复 site_auth 读取失效)
        Thread { WorkDir.rescan(this) }.start()
    }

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
    private fun applyChatBackground() {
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
    private fun inputPillBg(fill: Int, stroke: Boolean = false): GradientDrawable {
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

    /** 流式行气泡盒入场: v8.7 去掉"上移+淡入"蹦出动画(用户反馈消息是'蹦'出来的), 直接显示 */
    internal fun enterBubble(v: View) {
        v.post { v.alpha = 1f; v.translationY = 0f }
    }

    internal fun appendUser(content: String) {
        // 阶段4 时间标签: 首条消息或距上条消息 >=30 分钟时, 先插分组标签(appendUser 前 messages 已含本条)
        val last = messages.getOrNull(messages.size - 2)
        val ts = System.currentTimeMillis()
        if (last == null || ts - last.ts >= TIME_TAG_GAP) {
            // 稳定 id: 用消息时间戳 ms 作 rowId, 与重建公式一致, 全量重建后 DiffUtil 视为同一行不再"删+增"闪跳
            chatAdapter.add(ChatRow.TimeTag(ts, formatTimeTag(ts)))
        }
        // 稳定 id: 本条在 messages 中的索引(messages.add 在 appendUser 之后), 与重建公式一致;
        // fix4: 追底挂到 diff 提交后(onCommitted), itemCount 已是新值, 否则 skip 判断用旧值误跳过拉底
        chatAdapter.add(ChatRow.User(sessionBaseSeq + messages.size.toLong(), content)) {
            scrollToBottom()   // 用户气泡照常拉底
        }
    }

    /** 一键到底按钮显隐: 正文阶段(未跟随)且可向下滚动时显示 */
    internal fun updateJumpFab() {
        val fab = jumpFab ?: return
        // 09-24 定稿: AI 输出中隐藏(跟随=看打字动画不是读消息, 输出中滚到底只是瞄进度,
        // 无按钮语义); 仅静态显示"跳到最新", 点击一次性回底, 无跟随
        val show = !session.aiBusy && !session.contentFollow && chatRec.canScrollVertically(1)
        fab.visibility = if (show) View.VISIBLE else View.GONE
    }

    internal fun appendSys(content: String) {
        chatAdapter.add(ChatRow.Sys(nextTempRowId(), content)) { scrollToBottom(true) }
    }

    /** 温和错误卡(带重试): 流式出错入行, 取代原红字 Sys 行(2026-10-29) */
    internal fun appendError(msg: String, detail: String = "") {
        chatAdapter.add(ChatRow.Error(nextTempRowId(), msg, detail)) { scrollToBottom(true) }
    }

    /** 新会话开场介绍卡片：首启/新建会话时展示（文案集中在 strings.xml 便于迭代，预留可进化接口） */
    internal fun appendWelcomeIntro() {
        chatAdapter.add(ChatRow.Welcome(nextTempRowId())) { scrollToBottom() }
    }

    /** RecyclerView 行渲染分发: 每条 ChatRow 对应一个气泡(复用既有 bubble/aiBubbleWithThinking 渲染, 不重造轮子) */
    // ===== 滑动丝滑优化（09-28）：形态池化 =====
    // 气泡定位标记：chatWrap 容器内唯一标识气泡 View（User/Ai 池化行使用）
    internal val POOLED_BUBBLE_TAG = "nyral_pooled_bubble_" + System.identityHashCode(this)
    internal val AVATAR_AI_TAG = "nyral_avatar_ai_" + System.identityHashCode(this)
    internal val AVATAR_USER_TAG = "nyral_avatar_user_" + System.identityHashCode(this)
    // ===== 滑动丝滑优化（09-28 第二波）：AiRich 行内部池化 =====
    internal val aiRichSegPool = ArrayList<TextView>()      // AiRich 正文分片 TextView 池
    internal val aiRichWrapPool = ArrayList<LinearLayout>() // AiRich chatWrap(横向容器)池
    internal val aiAvatarPool = ArrayList<View>()           // AiRich chatWrap 的 AI 头像池


    /**
     * 空会话欢迎区(2026-11-14 二版)。
     *
     * 空会话本身就是一个"整屏空态", 再套一层描边卡片会显得多余;
     * 这一版去掉卡片壳, 内容直接坐在聊天背景上、垂直居中, 与 APP 融为一体:
     *  - 一句标题 + 一行副标题, 只回答"这里能干嘛"
     *  - 三条起手式(只填充输入框, 不自动发送, 避免误触产生调用)
     *  - 门禁三档用分段控件, 选中态唯一
     * 介绍类内容已由引导页承担, 这里不再重复。
     */
    internal fun welcomeCardView(): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "有什么可以帮你？"
                    textSize = 20f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT)
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@MainActivity).apply {
                    text = "直接提问，或从下面挑一个开始"
                    textSize = 13f
                    setTextColor(Ui.SUB)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(8), 0, 0)
                })

                // 起手式: 点击只填入输入框, 不直接发送
                listOf("帮我做一次手机体检", "创建一个每天 9 点的岗位", "总结一下最近的聊天").forEachIndexed { i, s ->
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = rounded(dp(14), Ui.INPUT_BG)
                        setPadding(dp(Ui.SP3), dp(Ui.SP2) + dp(2), dp(Ui.SP3), dp(Ui.SP2) + dp(2))
                        isClickable = true
                        Ui.press(this)
                        setOnClickListener {
                            input.setText(s)
                            input.setSelection(input.text.length)
                            input.requestFocus()
                        }
                        addView(TextView(this@MainActivity).apply {
                            text = s
                            textSize = 14f
                            setTextColor(Ui.TEXT)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = "›"
                            textSize = 16f
                            setTextColor(Ui.SUB)
                            setPadding(dp(Ui.SP2), 0, 0, 0)
                        })
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = if (i == 0) dp(28) else dp(10)
                    })
                }

                // ===== 危险操作门禁三档快捷切换(保留原逻辑, 视觉改分段控件) =====
                addView(TextView(this@MainActivity).apply {
                    text = "危险操作门禁"
                    textSize = 12f
                    setTextColor(Ui.SUB)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(30)
                })
                val modeHint = TextView(this@MainActivity).apply {
                    textSize = 11f
                    setTextColor(Ui.SUB)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                }
                addView(modeHint)
                val modeBtns = LinkedHashMap<String, TextView>()
                var currentMode = SecurityConfig.dangerMode(this@MainActivity)
                fun refreshModeBtns() {
                    modeBtns.forEach { (k, b) ->
                        val sel = k == currentMode
                        b.setTextColor(if (sel) Color.WHITE else Ui.SUB)
                        b.background = if (sel) rounded(dp(9), Ui.PRIMARY) else null
                    }
                    modeHint.text = when (currentMode) {
                        "strict" -> "每次危险操作都要你确认"
                        "auto" -> "低风险自动放行，高风险仍要确认"
                        else -> "全部放行，风险自负"
                    }
                }
                // 其它入口(设置页/底栏弹窗)改档时, 同步刷新首屏分段控件选中态与说明
                welcomeGateRefresh = {
                    currentMode = SecurityConfig.dangerMode(this@MainActivity)
                    refreshModeBtns()
                }
                fun applyMode(m: String) {
                    SecurityConfig.setDangerMode(this@MainActivity, m)
                    SecurityConfig.audit(this@MainActivity, "security_mode", m, "ui_user", "welcome_card")
                    currentMode = m
                    refreshModeBtns()
                }
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = rounded(dp(12), Ui.INPUT_BG)
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    val modes = listOf("strict" to "严格", "auto" to "自动", "off" to "放行")
                    modes.forEachIndexed { i, (key, label) ->
                        val b = TextView(this@MainActivity).apply {
                            text = label
                            textSize = 13f
                            gravity = Gravity.CENTER
                            isClickable = true
                            setPadding(0, dp(Ui.SP2), 0, dp(Ui.SP2))
                            Ui.press(this)
                            setOnClickListener {
                                if (key == currentMode) return@setOnClickListener
                                if (key == "off") {
                                    SecurityUi.confirmDisableGate(this@MainActivity, onConfirm = { applyMode("off") })
                                } else {
                                    applyMode(key)
                                }
                            }
                        }
                        modeBtns[key] = b
                        addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (i > 0) leftMargin = dp(3)
                        })
                    }
                    refreshModeBtns()
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                })
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /** AI ask_user 澄清对话框: 标题+问题正文+候选选项按钮(全宽浅色), 可选自定义输入; 点外部/返回视为取消 */
    private fun showAskUserDialog(question: String, options: List<String>, allowCustom: Boolean, onPick: (String) -> Unit) {
        val picked = AtomicBoolean(false)
        val (dlg, box) = Ui.dialog(this, getString(R.string.ask_user_title), maxHeightRatio = 0.75)
        dlg.setOnDismissListener {
            if (!picked.get()) {
                picked.set(true)
                onPick(getString(R.string.ask_user_cancel))
            }
        }
        box.addView(Ui.dialogText(this, question))
        options.forEach { opt ->
            box.addView(TextView(this).apply {
                text = opt
                textSize = 15f
                gravity = Gravity.CENTER
                isClickable = true
                setTextColor(Ui.PRIMARY)
                background = Ui.rounded(Ui.PRIMARY_LIGHT, 12, this@MainActivity)
                setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
                Ui.press(this)
                setOnClickListener {
                    picked.set(true)
                    dlg.dismiss()
                    onPick(getString(R.string.ask_user_pick, opt))
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(Ui.SP2)
            })
        }
        if (allowCustom) {
            val edit = Ui.input(this, getString(R.string.ask_user_custom_hint))
            box.addView(edit)
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(Ui.SP3), 0, 0)
                addView(Ui.dialogCancelBtn(this@MainActivity, getString(R.string.ask_user_submit), {
                    val t = edit.text.toString().trim()
                    if (t.isEmpty()) {
                        Toast.makeText(this@MainActivity, getString(R.string.ask_user_empty), Toast.LENGTH_SHORT).show()
                        return@dialogCancelBtn
                    }
                    picked.set(true)
                    dlg.dismiss()
                    onPick(getString(R.string.ask_user_typed, t))
                }))
            })
        }
        dlg.show()
    }




    internal var pendingFlushScheduled = false






    /** 键盘弹起贴底跟随(09-24): 静态(非 AI 输出)时键盘顶起压缩视口, 列表同帧上滚让
     *  最新消息底部始终贴住输入框顶; 强制拉回底(翻阅历史中途点输入框也追底——复制粘贴
     *  发送场景必须能看到最新消息)。AI 输出中(aiBusy)完全不响应, 输出结束键盘还开着也
     *  不补抬(保正文阅读位)。post 到下一帧按压缩后真实视口算 gap(同表情抽屉 alignChatToViewport) */
    private fun imeLiftToBottom(force: Boolean = false) {
        if (session.aiBusy) return
        if (chatAdapter.itemCount == 0) return
        chatRec.post {
            val lmA = chatRec.layoutManager as? LinearLayoutManager ?: return@post
            val n = chatAdapter.itemCount
            if (n == 0) return@post
            val lastChild = lmA.findViewByPosition(n - 1)
            if (lastChild != null) {
                val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
                // 默认仅内容溢出视口底时下滚贴底; force(输出完成重建后)则无论正负都滚到贴底,
                // 消除"重建后视口留白未滚到底"造成的空隙(09-25)
                if (gap > 0 || (force && gap != 0)) chatRec.scrollBy(0, gap)
            } else {
                lmA.scrollToPosition(n - 1)   // 翻阅历史中: 强制拉回最新
                LogStore.i(LogStore.MAIN, "imeLift jump-to-bottom n=$n")
            }
        }
    }

    // ===== 打字机帧合并锚底(2026-09-23, 对齐竞品/Kuikly 同帧 diff) =====
    // 打字期间内容每帧增长(stepBlock setText), 本帧 preDraw(布局完成后、绘制前)里
    // scrollBy 补偿该帧增长量 -> 视口锚底, 视觉上内容在底部原地生长、无追滚滞后;
    // 用户上翻阅读(scrollUserScrolled)或打字结束自动停。
    private var typeAnchorActive = false
    private val typeAnchorPreDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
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

    /** 打字机每帧内容增长回调(AiBubbleHolder.tickFrame -> 本方法): 启用同帧锚底;
     *  finished=true 表示本帧刚收尾排版(短正文推完即收尾), typing 已结束也放行注册一次,
     *  由 preDraw 先补偿后停兜住最后一次增长 */
    internal fun onTypeGrownFrame(finished: Boolean = false) {
        // 输出完成已置空(09-25): 收尾帧不再注册锚底, 中间态补偿交给 onDone 重建后统一贴底
        if (activeAiHolder == null) return
        if (typeAnchorActive || scrollUserScrolled || chatAdapter.itemCount == 0) return
        // 09-24 追底回填: 删"正文默认停滚"拦截(思考自动滚动已退役, 无闪烁源), 正文打字恢复锚底;
        // 用户上滑守卫(scrollUserScrolled)仍在前一行生效, 上翻阅读即停不互相打扰
        if (activeAiHolder?.hasActiveTypewriter() != true && !finished) return
        typeAnchorActive = true
        chatRec.viewTreeObserver.addOnPreDrawListener(typeAnchorPreDraw)
    }

    /** 思考/工具状态行增长回调(AiBubbleHolder 状态行更新 -> 本方法): 启用同帧锚底,
     *  与打字锚底同机制; 思考/工具阶段无打字机驱动, 单独注册入口(09-24) */
    internal fun onStatusGrown() {
        if (typeAnchorActive || scrollUserScrolled || chatAdapter.itemCount == 0) return
        if (activeAiHolder?.hasStatusRow() != true) return
        typeAnchorActive = true
        chatRec.viewTreeObserver.addOnPreDrawListener(typeAnchorPreDraw)
    }

    /** 用户接管滚动(09-24): 点击状态行展开/收起思考/工具时间线时, 点击落在可点击子 view 上,
     *  RV 的 onTouch(ACTION_DOWN 置 scrollUserScrolled)不触发, 自动滚动源畅通会把视口拉底;
     *  展开/收起点击视同用户接管, 置标记掐断一切自动拉底(贴底或下轮发送时自动复位) */
    internal fun markUserTakeover() {
        scrollUserScrolled = true
    }

    /** 流式状态行展开/收起后的滚动补偿(09-24): 状态行 col 高度变化引起 RV 布局漂移,
     *  用 getLocationInWindow 实测展开前后 col 顶部窗口位移差, 反向 scrollBy 钉住原位 */
    internal fun compensateStatusToggle(col: View, colH0: Int, colBaseY: Int = -1) {
        chatRec.post {
            val loc = IntArray(2)
            col.getLocationInWindow(loc)
            val delta = if (colBaseY >= 0) loc[1] - colBaseY else col.height - colH0
            if (delta != 0) chatRec.scrollBy(0, delta)
        }
    }

    // ==== 历史状态行窗帘式下拉面板(09-25): 覆盖式挂 chatArea, 不参与 RV 布局流, 杜绝锚点漂移 ====
    private var statusDropPanel: ScrollView? = null    // 当前展开的历史状态行下拉面板(带滚动)
    private var statusDropAnchor: View? = null          // 触发锚点(summary), 同一锚点再点=收起
    private var statusDropAnim: ValueAnimator? = null   // 展开/收起动画
    private var statusDropToken = 0   // 动画代际(09-25 连点竞态修复): 每次新操作递增, 旧动画回调 token 不匹配一律忽略

    internal fun toggleStatusDrop(summary: View, events: List<StatusEvent>) {
        markUserTakeover()   // 展开/收起视同用户接管, 防自动滚动追底(09-24)
        if (statusDropPanel != null && statusDropAnchor === summary) {
            dismissStatusDrop(true)
            return
        }
        // 已有面板先移除(换锚点)
        dismissStatusDrop(false)
        val token = ++statusDropToken   // 本代展开动画标识: 取代一切旧动画回调
        val host = this
        val tl = buildStatusTimeline(host, events)
        val panel = ScrollView(host).apply {
            isFillViewport = true   // 内容宽铺满面板
            setPadding(dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2), dp(Ui.SP2))
            background = rounded(dp(12), floatBubbleColor(THINK_BG))
            elevation = dp(8).toFloat()
            isClickable = true   // 拦截点击不穿透到底层
        }
        panel.addView(tl, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // 定位: summary 窗口坐标 -> chatArea 内坐标(锚点正下方, 窗帘向下垂)
        val sLoc = IntArray(2); summary.getLocationInWindow(sLoc)
        val cLoc = IntArray(2); chatArea.getLocationInWindow(cLoc)
        val left = sLoc[0] - cLoc[0]
        val gap = dp(8)   // 面板与气泡间距(09-27 用户反馈: 顶部边框贴太近)
        val top = sLoc[1] - cLoc[1] + summary.height + gap
        // 目标高度: 内容全高 clamp 到聊天区可视下边界(dp(12) 留白), 超高时面板内 ScrollView 可滚动
        // 宽度解耦(2026-10-20): 展开面板不固定跟随 summary 宽; 先按内容自然宽测量,
        // 再 clamp 到 [max(summary宽,120dp), 各模式最大宽 chatMaxW] 之间, 宽度随内容自适应
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val naturalW = panel.measuredWidth.coerceAtLeast(dp(120))
        val rightLimit = (chatArea.width - dp(12) - left).coerceAtLeast(dp(120))
        val wMaxLimit = minOf(chatMaxW(), rightLimit)
        val wMax = naturalW.coerceIn(summary.width.coerceAtLeast(dp(120)), wMaxLimit)
        // 最终宽度重测高度(宽度 clamp 后文本换行变化, 高度需按最终宽重算)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(wMax, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val contentH = panel.measuredHeight.coerceAtLeast(1)
        val availBottom = cLoc[1] + chatArea.height - dp(12)
        val maxH = (availBottom - (sLoc[1] + summary.height + gap)).coerceAtLeast(dp(80))
        val targetH = contentH.coerceAtMost(maxH)
        val lp = FrameLayout.LayoutParams(wMax, 0).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = left
            topMargin = top
        }
        chatArea.addView(panel, lp)
        statusDropPanel = panel
        statusDropAnchor = summary
        val dur = (220L * TypewriterCenter.slowMul()).toLong().coerceAtLeast(1L)
        statusDropAnim = ValueAnimator.ofInt(0, targetH).apply {
            duration = dur
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                if (token != statusDropToken) { va.cancel(); return@addUpdateListener }   // 旧代帧: 自停, 不碰新状态
                lp.height = va.animatedValue as Int
                panel.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (token != statusDropToken) return   // 已被新代取代: 状态归新代管
                    lp.height = targetH   // 保持 clamp 后高度, 防 ScrollView wrap 回内容全高超屏
                    statusDropAnim = null
                }
            })
            start()
        }
    }

    internal fun dismissStatusDrop(animate: Boolean) {
        val panel = statusDropPanel ?: return
        val lp = panel.layoutParams as? FrameLayout.LayoutParams ?: return
        val token = ++statusDropToken   // 本代操作: 旧动画回调(token 不匹配)全部失效, 防连点竞态
        val startH = lp.height
        statusDropAnim?.cancel()
        statusDropAnim = null
        if (!animate || startH <= 0) {
            removeDropPanel(panel)
            return
        }
        val dur = (180L * TypewriterCenter.slowMul()).toLong().coerceAtLeast(1L)
        statusDropAnim = ValueAnimator.ofInt(startH, 0).apply {
            duration = dur
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                if (token != statusDropToken) { va.cancel(); return@addUpdateListener }   // 旧代帧: 自停
                lp.height = va.animatedValue as Int
                panel.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (token != statusDropToken) return   // 已被新代取代: 不碰状态
                    removeDropPanel(panel)
                }
            })
            start()
        }
    }

    /** 幂等移除下拉面板(09-25 连点竞态修复): 仅当仍在 chatArea 才移除, 同步清状态引用 */
    private fun removeDropPanel(panel: View) {
        if (panel.parent === chatArea) chatArea.removeView(panel)
        if (statusDropPanel === panel) {
            statusDropPanel = null
            statusDropAnchor = null
        }
        statusDropAnim = null
    }

    /** 状态行展开/收起锚点位移补偿(09-24): RV 布局锚点行为(贴底时保持 item 底部)会把
     *  状态行顶出视口(向上展开); 用 getLocationInWindow 测展开前后状态行顶部屏幕位移差,
     *  反向 scrollBy 补偿, 状态行原位不动、时间线原地向下展开。中间阅读态位移≈0 自动不滚 */
    internal fun scrollToBottom(auto: Boolean = false, force: Boolean = false) {
        Log.d("SCROLLDBG", "scrollToBottom auto=" + auto + " force=" + force + " itemCount=" + chatAdapter.itemCount + " attached=" + chatRec.isAttachedToWindow + " h=" + chatRec.height + " uScroll=" + scrollUserScrolled + " lastVis=" + ((chatRec.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.findLastVisibleItemPosition()))
        if (auto && scrollUserScrolled) {
            return
        }
        if (chatAdapter.itemCount == 0) return
        // 流式追底去抖: 高频 delta 合并, 避免滚动请求堆积与反复重定位
        // force=true 用于收尾/静默渲染等低频关键帧: 文本变高后必须重新对齐, 不能被去抖吞掉
        if (auto && !force) {
            val now = System.currentTimeMillis()
            if (now - lastAutoScrollTs < 25) return
            lastAutoScrollTs = now
        }
        // 同步设 pending 位置(抢在会话打开首个数据布局帧之前生效, 消除"先顶后底"闪跳);
        // 先杀惯性: 滑动途中切会话时 fling 会持续覆盖新锚点导致"停在中间"
        val lmX = chatRec.layoutManager as? LinearLayoutManager
        val lastVisX = lmX?.findLastVisibleItemPosition() ?: -1
        chatRec.stopScroll()
        // 用 != 精确匹配: 切会话时 lastVis 是旧列表布局残留(如旧 72 行的 65), 若用 < 比较会误判
        // "已在新末条"而跳过重定位, RV 锚点错乱先渲染中间位置再被 align 拉底 = 打开长消息会话闪一次
        if (lastVisX != chatAdapter.itemCount - 1) {
            chatRec.scrollToPosition(chatAdapter.itemCount - 1)
        }
        // 修复(2026-09-18): 原先整段包在 chatRec.post{} 里, scrollToPosition 的
        // 顶锚布局帧会先渲染一帧, preDraw 注册晚一帧才补拉底 = 长气泡两帧位置天差地别(顶锚→底部
        // 大跳); 短气泡 gap≈0 无感, 这正是"特定长度才触发"的原因。现在同步注册 preDraw:
        // 本帧 layout(顶锚)完成后、绘制前同帧执行 align 拉底, 单帧直达底部无中间态上屏
        if (chatAdapter.itemCount == 0) return
        val n = chatAdapter.itemCount
        // 绝对底部对齐: 末条长文高度>视口时 scrollToPosition 只能让其可见无法贴底,
        // 布局完成后按差值一次拉齐; 用末条子 View 真实像素差而非 range 估算
        // (变高消息下 computeVerticalScrollRange 基于平均行高, 估算严重失真会拉错位置)
        val align = Runnable {
            if (auto && scrollUserScrolled) return@Runnable
            if (chatAdapter.itemCount != n) return@Runnable
            pendingAlign--
            val lmA = chatRec.layoutManager as? LinearLayoutManager
            val lastChild = lmA?.findViewByPosition(n - 1)
                ?: lmA?.getChildAt((lmA?.childCount ?: 1) - 1)
            val gap = if (lastChild != null) {
                lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
            } else {
                val target = chatRec.computeVerticalScrollRange() - chatRec.computeVerticalScrollExtent()
                target - chatRec.computeVerticalScrollOffset()
            }
            if (gap != 0) {
                Log.d("SCROLLDBG", "align gap=" + gap + " n=" + n + " lastChild=" + (lastChild != null) + " h=" + chatRec.height + " lastVis=" + (lmA?.findLastVisibleItemPosition()))
                chatRec.scrollBy(0, gap)
            } else {
                Log.d("SCROLLDBG", "align gap=0 n=" + n + " lastChild=" + (lastChild != null) + " h=" + chatRec.height + " lastVis=" + (lmA?.findLastVisibleItemPosition()))
            }
        }
        pendingAlign++
        val vto = chatRec.viewTreeObserver
        val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                if (pendingAlign > 0) align.run()
                return true
            }
        }
        vto.addOnPreDrawListener(preDraw)
        // 兜底: preDraw 未触发时 200ms 后对齐一次(并清掉监听)
        chatRec.postDelayed({
            chatRec.viewTreeObserver.removeOnPreDrawListener(preDraw)
            if (pendingAlign > 0) align.run()
        }, 200)
    }

    /** AI 是否正在打字输出: 供块容器长按复制守卫(与 makeCopyable 打字中不弹窗一致, 2026-10-02) */
    internal fun aiTypewriting(): Boolean = activeAiHolder?.hasActiveTypewriter() == true

    /** 流式收尾定位(2026-10-27 用户反馈): 旧行为收尾无条件贴底, 长回答会把视口拽到回答末尾,
     *  用户想从头读却被丢到结尾。现长短分流:
     *  - 回答整体能在一屏内完整放下(短回复) → 照旧贴底(防末行被输入框遮挡)
     *  - 超长 → 定位到回答开头(首条 AI 行顶对齐列表顶, 开卷即读)
     *  firstIdx = 本轮回答首条 AI 行下标。 */
    internal fun scrollAnswerFinish(firstIdx: Int) {
        if (scrollUserScrolled) return
        val n = chatAdapter.itemCount
        if (n == 0) return
        val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
        chatRec.stopScroll()
        // 先滚到末条让布局撑开, preDraw 里量首尾可见性决定贴底还是置顶
        chatRec.scrollToPosition(n - 1)
        val decide = Runnable {
            if (scrollUserScrolled) return@Runnable
            if (chatAdapter.itemCount != n) return@Runnable
            val bottomEdge = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
            val first = lm.findViewByPosition(firstIdx)
            val last = lm.findViewByPosition(n - 1)
            val fits = first != null && last != null &&
                first.top >= chatRec.paddingTop && last.bottom <= bottomEdge + chatRec.paddingTop
            if (fits) {
                // 短回复: 照旧贴底(含 150ms 延迟补一次, 覆盖渲染后增高的末行)
                scrollToBottom(auto = true, force = true)
                chatRec.postDelayed({
                    if (!scrollUserScrolled) scrollToBottom(auto = true, force = true)
                }, 150)
            } else {
                // 长回复: 首条 AI 行顶对齐列表顶(scrollToPositionWithOffset 一次性精确到位)
                lm.scrollToPositionWithOffset(firstIdx, chatRec.paddingTop)
                // 程序化滚动后刷新回到底部悬浮球; scrollToPositionWithOffset 下一帧才布局,
                // 立即判断 canScrollVertically 仍是旧位置, 延迟到布局完成后刷新
                chatRec.postDelayed({ updateJumpFab() }, 120)
            }
        }
        val vto = chatRec.viewTreeObserver
        val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                decide.run()
                return true
            }
        }
        vto.addOnPreDrawListener(preDraw)
        chatRec.postDelayed({
            chatRec.viewTreeObserver.removeOnPreDrawListener(preDraw)
        }, 200)
    }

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
