package io.github.aixtin.nyral

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.text.style.ForegroundColorSpan
import android.graphics.Typeface
import android.media.AudioRecord
import android.media.MediaPlayer
import android.net.Uri
import io.github.aixtin.nyral.Diag as Log
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.ImageView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.core.MarkwonTheme
import org.commonmark.node.BlockQuote
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Link
import io.noties.markwon.core.CoreProps
import org.commonmark.node.IndentedCodeBlock
import io.noties.markwon.SpanFactory
import io.noties.markwon.RenderProps
import io.noties.markwon.MarkwonConfiguration
import org.commonmark.node.Code
import io.github.aixtin.nyral.app.DrawerDragController
import io.github.aixtin.nyral.app.ExoGate
import io.github.aixtin.nyral.app.NyralApp
import io.github.aixtin.nyral.app.NyralRecyclerView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.applyOrientationLock
import io.github.aixtin.nyral.app.audioDurationMs
import io.github.aixtin.nyral.app.buildDrawer
import io.github.aixtin.nyral.app.closeDrawer
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.fmtDuration
import io.github.aixtin.nyral.app.hideTokenPanel
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.onSend
import io.github.aixtin.nyral.app.refreshStatusStrip
import io.github.aixtin.nyral.app.refreshVoiceButton
import io.github.aixtin.nyral.app.renderDrawer
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.app.updateInputMode
import io.github.aixtin.nyral.browser.BrowserPage
import io.github.aixtin.nyral.browser.browserCapsuleLabel
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.goBack
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.AttLinkSpan
import io.github.aixtin.nyral.chat.BUBBLE_AI
import io.github.aixtin.nyral.chat.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.chat.ChatAdapter
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.InlineCodeSpan
import io.github.aixtin.nyral.chat.MdSpannable
import io.github.aixtin.nyral.chat.MemDotState
import io.github.aixtin.nyral.chat.QuoteBarSpan
import io.github.aixtin.nyral.chat.THINK_BG
import io.github.aixtin.nyral.chat.THINK_TEXT
import io.github.aixtin.nyral.chat.WaveState
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.DebugService
import io.github.aixtin.nyral.debug.FrameStats
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.browserOpen
import io.github.aixtin.nyral.debug.handle
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.files.AttachmentSender
import io.github.aixtin.nyral.files.UploadConfig
import io.github.aixtin.nyral.files.openAttachmentPreview
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.LimitsConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.requestCancel
import io.github.aixtin.nyral.settings.DefaultTheme
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.settings.PersonaConfig
import io.github.aixtin.nyral.settings.ThemeManager
import io.github.aixtin.nyral.settings.TitleConfig
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.tasks.TimerTaskEditActivity
import io.github.aixtin.nyral.update.UpdateChecker
import io.github.aixtin.nyral.update.markdown
import io.github.aixtin.nyral.works.RenderHost
import io.github.aixtin.nyral.app.flushStreamingDraft
import io.github.aixtin.nyral.app.maybeSaveCurrent

/** 帧驱动打字机回调接口与全局打字机中心已抽离至 Typewriter.kt */

class MainActivity : Activity() {
    companion object {
        @Volatile var instance: MainActivity? = null
        /** 阶段5 渲染幂等标记: TextView keyed tag 存"已上屏 md", 池化复用同内容时跳过重复渲染 */
        internal const val KEY_RENDER_MD = 0x4E594D44  // "NYMD"
        /** 历史原文 token 预算(估算 字符数/3), 从最新往回累加, 同时受 KEEP 条数限制 */
        internal const val DEFAULT_KEEP_TOKENS = 6000
        // 系统深浅切换重建时跨实例保草稿/滚动(2026-12-27 跟随系统)
        internal var pendingDraft: String? = null
        internal var pendingDraftSel: Int = 0
        internal var pendingScroll: android.os.Parcelable? = null
    }
    /** 本实例实际应用的主题 id, 系统深浅切换时比对是否要重建 */
    internal var appliedThemeId: Int = -1
    /** 流式中切深浅先记账, 忙完再重建, 不掐回复 */
    internal var pendingThemeRecreate: Boolean = false

    internal val TAG = "Nyral"
    /** 流式会话状态机(2026-10-03 MainActivity 拆分试点): 代际/阶段/跟随/流式行/表情掩码/AI忙 集中管理 */
    internal val session = ChatSessionState()
    /** 兼容外部文件只读访问(DebugServer/MainActivityVoice 扩展函数); 新代码请直接使用 session.aiBusy */
    internal val aiBusy: Boolean get() = session.aiBusy
    internal val executor = Executors.newSingleThreadExecutor()
    // Markdown 专用并行编译池(2026-09-18 吸底跳变复发根治): 旧版 bind miss 的兜底编译任务在单线程
    // executor 里排在 prewarm 整条长循环之后(FIFO), 占位可持续数秒, 替换落在使用者惯性滚动中 → 高度突变挤动;
    // 并行化后: prewarm 拆单消息粒度 3 线程消化(全量提速3倍), bind miss 编译立即获得空闲线程不排队
    internal val mdExecutor = Executors.newFixedThreadPool(3)
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** 全程流式: 流式渲染器与 markwon 收尾共用的表格主题(圆角+斑马纹+居中) */
    internal val mdTableTheme by lazy {
        TableTheme.buildWithDefaults(this)
            .tableCellPadding((7.5f * resources.displayMetrics.scaledDensity).toInt()) // 2026-09-30 决定: 单元格内边距改半个字
            .tableBorderWidth((1 * resources.displayMetrics.density).toInt())
            .tableBorderColor(Ui.STROKE)
            .tableHeaderRowBackgroundColor(Ui.SURFACE)
            .tableOddRowBackgroundColor(Color.TRANSPARENT)
            .build()
    }
    /** markwon 渲染互斥锁(2026-09-27): 主线程同步渲染与后台预热(mdExecutor 3线程)并发调用同一 markwon 单例,
     *  RoundedTablePlugin 的 TableVisitor 持有共享 pendingTableRow, 并发渲染表格时一边遍历一边 add
     *  → ConcurrentModificationException 首启闪退(二次打开正常, 概率性)。解析/渲染段统一串行化 */
    internal val markwonRenderLock = Any()

    init {
        // 第四批: 渲染器宿主锁注入(产物查看器等无 MainActivity 上下文的渲染入口)
        RenderHost.renderLock = markwonRenderLock
    }


    // Markdown 本地渲染 (Markwon, 开源/无网络/不接第三方服务)
    internal val markwon by lazy {
        Markwon.builder(this)
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    // 行内代码灰字无底色(2026-12-23); codeBackgroundColor 只影响 markwon 默认
                    // CodeSpan(已被下方 factory 替换), 置透明防漏网; 代码块底色照旧
                    builder.codeBackgroundColor(0)
                    builder.codeBlockBackgroundColor(Ui.SURFACE)
                    // 标题: 显式设置字号倍率+加粗, 避免默认倍率缺失导致标题不放大
                    builder.headingTextSizeMultipliers(floatArrayOf(1.5f, 1.35f, 1.2f, 1.1f, 1.05f, 1.0f))
                    builder.headingTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                    // 段间距拉开(2026-12-28 观感): 段与段之间 10dp
                    builder.blockMargin((10f * resources.displayMetrics.density).toInt())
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
                    // 行内代码: 等宽 + 次级灰字, 无底色(2026-12-23 参考同类实现;
                    // 灰度=主题 Ui.SUB, 默认主题 #999999, 与 MdSpannable 两线同口径)
                    builder.setFactory(Code::class.java) { _, _ ->
                        InlineCodeSpan(Ui.SUB)
                    }
                    // 引用块: 灰竖条 + 次级灰文字(与流式 QuoteBarSpan 同视觉; 系统 QuoteSpan 不用(自绘 QuoteBarSpan 同视觉))
                    builder.setFactory(BlockQuote::class.java) { _, _ ->
                        arrayOf(
                            QuoteBarSpan(MdSpannable.quoteBarColor, (4f * resources.displayMetrics.density).toInt(), (12f * resources.displayMetrics.density).toInt()),
                            ForegroundColorSpan(Ui.SUB)
                        )
                    }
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
            .build().also { RenderHost.markwon = it }
    }
    // role, content, thinking(assistant 思考内容, 持久化到会话以便切回时恢复思考区), tools(工具调用序列 JSON)
    /** 当前聊天行的皮肤与气泡走廊宽: 任一变化都要整表重建(换肤/平板旋转/折叠屏展开) */
    internal var lastSkinChat = false
    internal var lastChatWidth = 0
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
    internal val MAX_MSG_HISTORY = 8000
    /** 当前会话窗口化加载时, 窗口起点在 DB 中的全局 seq(=总条数-窗口条数); 非窗口化时为 0, 保存时据此保留窗口外旧消息 */
    internal var sessionBaseSeq = 0
    internal var pendingCameraFile: File? = null   // 拍照暂存文件, onActivityResult 消费
    internal var pendingCameraUri: Uri? = null     // 拍照 MediaStore 输出(优先路径), 消费后删除
    /** 上次检测的头像版本戳, 换头像返回时比对变化以刷新旧气泡 */
    internal var lastAvatarStamp = 0L
    internal val chatRows = ArrayList<ChatRow>()
    internal lateinit var chatAdapter: ChatAdapter
    lateinit var chatRec: NyralRecyclerView
    // 流式状态机(代际/阶段/跟随/流式行/表情掩码/AI忙)已抽离至 ChatSessionState
    internal var scrollUserScrolled = false   // 使用者手动上翻/交互接管后不再自动拉底(不打扰阅读)
    // 文档式阅读(2026-12-06): 本轮已翻页钉住 = 一切自动贴底让位(收尾/键盘/insets/追加系统行都不许
    // 把视口拽回底部)。发送时置位, 使用者触摸列表/一键到底/切会话时解除 —— 钉住状态只有一个真相位,
    // 不再靠在每个贴底入口各写一次 if, 这就是"发送翻页又被下一帧拉回底部"的根因。
    // AI 输出阶段/正文跟随模式已抽离至 ChatSessionState
    internal var jumpFab: android.widget.TextView? = null
    // 一键到底按钮自动消失(2026-12-07): 显示即定时 1.5s, 到点只藏按钮不动滚动状态;
    // 使用者再次滑动(onScrolled dy≠0)清标记重现, 无滑动再自动消失
    internal var jumpFabAutoHidden = false
    internal var jumpFabHidePending: Runnable? = null
    internal var activeAiHolder: AiBubbleHolder? = null   // 当前流式会话的 AiBubbleHolder: scrollToBottom 打字期滚动分支判据
    /** 流式草稿在 messages 中的下标(2026-11-06): 切后台/销毁前兜底落库的占位 AI 条; -1=本轮无草稿 */
    internal var streamDraftIndex = -1
    /** 内存草稿同步上次时间戳(2026-11-06): 纯内存更新, 500ms 节流, 不写库 */
    internal var lastDraftSyncMs = 0L

    /** 历史 markdown 气泡预编译缓存(2026-09-18 长气泡吸底跳跃修复):
     *  根因: 上翻历史首次 bind 长气泡时 onBindViewHolder 里同步 markwon.setMarkdown(全文),
     *  commonmark 全量解析+span 化在主线程耗 50-300ms = 掉帧跳变; 打开会话初始布局只覆盖底部(最新消息),
     *  上翻才首次 bind 更旧消息 → "只上翻出现/每条只第一次/重启复发" 全部吻合。
     *  修法: 会话打开后在后台线程预编译存此缓存, bind 时命中直接 set(主线程零解析);
     *  未命中(预热未完成/新消息)回落同步渲染, 行为与旧版一致不劣化 */










    internal lateinit var root: FrameLayout
    /** 返回退出二次确认: 上一次触发"再滑动一次退出"提示的时间戳(2秒窗口) */
    private var lastExitPressTime = 0L
    // 返回键: targetSdk 35+ 起系统改走 OnBackInvokedCallback, onBackPressed 不再被调用
    // 与 TimerTaskEditActivity 同款, onCreate 里注册, onDestroy 里注销
    private var backCallback: OnBackInvokedCallback? = null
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
    /** 上次推给 chatRec 的底部让位值(px): 用于同帧去重, 避免每帧重复 setPadding 触发多余布局 */
    internal var lastBottomPadH = -1
    /** imeLiftToBottom 合并标记: 掉帧时后续帧不再排队 post, 防滚动补偿堆积成"先掉后顶" */
    internal var chatAlignPending = false
    // 键盘动画开始前采样的"贴底"判定(2026-12-07): 动画中视口被逐帧压缩, 原贴底列表的 gap
    // 会瞬间变成已压缩量(远超容差), 用动画后视口算 gap 无法区分"原本贴底"与"上翻阅读"。
    // onPrepare/静态压缩前采样, 动画期间据此逐帧跟随, 对齐贴底后清除。
    internal var imeFollowBottom = false
    /** 切后台瞬间采样的贴底判定(2026-12-22): 开键盘切后台回来, 系统先派发 ime=920 的
     *  幻影 insets 把 bodyWrap 压着(键盘其实没弹), imeFollowBottom 早被开键盘动画 onEnd
     *  清掉, 静态压缩分支的 lift 被 gap 守卫挡掉 -> 点输入框键盘弹起消息不上移。
     *  onStop 存、回前台/下一次键盘弹出时消费, 使用者拖动接管(scrollUserScrolled)时作废。 */
    internal var imeResumeFollow = false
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
    // 输入行直接浮在消息区上, 让位线覆盖 16dp 底外边距并留 4dp 呼吸空隙
    val pad = inputBar.height.coerceAtLeast(dp(52)) + dp(Ui.SP4) + dp(Ui.SP1) + h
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
    // 左右留白(2026-12-13): 12dp 让正文几乎顶到屏幕两侧, 一行拉得过长(实测内容宽约占屏 88%, 阅读型 App 多在 80% 上下),
    // 收到 SP6=24dp; 上/下不动, 底部仍是让位值
    chatRec.setPadding(dp(Ui.SP6), dp(Ui.SP3), dp(Ui.SP6), pad)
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
    /** 键盘状态对账(2026-12-22): setupKeyboardInsets 注册, onResume 调用。
     *  开着键盘切后台时系统常吞掉收起动画/onEnd 与 insets 派发, inImeAnim/imeTargetShown
     *  残留为 true; 回前台点输入框键盘瞬时弹出(无动画逐帧), insets 监听又被残留标记挡住
     *  不压缩 bodyWrap -> 消息不跟着上移、被键盘挡住。回前台主动对账自愈。 */
    internal var imeReconcile: (() -> Unit)? = null
    // 消息区独立 FrameLayout: 浮层 overlay 不占位, 聊天区高度恒定防气泡抖动
    internal lateinit var chatArea: FrameLayout
    /** 浮层容器(10-30 第二批): 消息区 + 悬浮输入栏同层叠放 */
    internal lateinit var overlayHost: FrameLayout
    /** 门禁底部确认面板(2026-12-06): 遮罩+面板一体容器, PENDING 滑入, 决策后收起(留痕走审计页) */
    internal var securitySheetHost: FrameLayout? = null
    internal var securitySheetReqId: String? = null
    internal fun drawerPanelOrNull(): LinearLayout? = if (::drawerPanel.isInitialized) drawerPanel else null
    internal fun browserPageOrNull(): BrowserPage? = if (::browserPage.isInitialized) browserPage else null
    internal fun inputBarOrNull(): LinearLayout? = if (::inputBar.isInitialized) inputBar else null
    internal fun chatAdapterIsInit(): Boolean = ::chatAdapter.isInitialized
    internal fun inputIsInit(): Boolean = ::input.isInitialized
    internal fun inputBarIsInit(): Boolean = ::inputBar.isInitialized
    internal fun browserPageIsInit(): Boolean = ::browserPage.isInitialized
    internal fun statusWrapBgIsInit(): Boolean = ::statusWrapBg.isInitialized
    internal fun titleBarIsInit(): Boolean = ::titleBar.isInitialized
    internal fun titleBarBgIsInit(): Boolean = ::titleBarBg.isInitialized
    lateinit var inputBar: LinearLayout
    // D5-4: 底栏纵向化后的内层输入行(按钮垂直对齐的基准)
    lateinit var inputRowBar: LinearLayout
    // 前台浏览器胶囊(2026-12-27 新做, 见 BrowserCapsule): 应用内悬浮层, 非系统悬浮窗
    internal var browserCapsule: LinearLayout? = null
    internal var browserCapsuleLabel: TextView? = null
    lateinit var input: EditText
    internal lateinit var actionWrap: FrameLayout
    /** 输入行左侧 + 白圆钮: 打开附件/门禁/思考强度/模型抽屉 */
    internal lateinit var plusBtn: ImageView
    /** 左抽屉里的"安全模式"状态文字, 门禁切换后同步刷新 */
    internal var gateStatusTv: TextView? = null
    /** D8: 抽屉盾图标上的安全模式色点, 门禁切换后同步刷新 */
    internal var gateDot: View? = null
    /** 门禁档位变化监听(SecurityConfig 单例回调): 统一刷新底栏锁图标/抽屉文字/首屏分段控件 */
    internal var gateModeListener: ((String) -> Unit)? = null
    /** 首屏门禁分段控件的刷新回调, 由卡片构建时赋值 */
    // 附件预览条: 选中附件先进入输入框上方预览, 补文字后一并发送(仿主流IM)
    internal lateinit var attachPreviewWrap: HorizontalScrollView
    internal lateinit var attachPreviewRow: LinearLayout
    internal val pendingAttachments = mutableListOf<LocalEngine.Attachment>()
    // 附件发送链路(解析/校验/预览) 已抽离 AttachmentSender
    private val attachmentSender = AttachmentSender(this)
    // 附件选择请求码
    internal val REQ_FILE = 1002
    internal val REQ_RECORD = 1005
    internal val REQ_GUIDE_PERMS = 1007  // 首启权限引导: 一次申请运行时权限
    internal val REQ_MEDIA = 1009  // 相册(图片+视频混合): 系统 Photo Picker, 低版本降级 DocumentsUI
    internal val REQ_CAMERA = 1010  // 拍照(2026-11-03 抽屉接入): ACTION_IMAGE_CAPTURE 写 cacheDir/camera/
    internal val REQ_CAMERA_PERM = 1011  // 拍照前申请 CAMERA 权限(声明后不持有会被系统拒绝启动相机)
    // 图片压缩上限: 最长边/质量
    internal val maxFileBytes: Int get() = UploadConfig.maxMb() * 1024 * 1024
    // 录音: 上限 60 秒 / 10MB(语音消息足够, 超限直接拒)
    internal val MAX_RECORD_MS = 60_000L
    internal val MAX_AUDIO_BYTES = 10 * 1024 * 1024
    // 录音状态
    internal lateinit var micBtn: ImageView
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
    /** 侧栏内容视差 wrapper(buildDrawer 挂入, DrawerMotion.renderDrawer 驱动) */
    internal var drawerBody: LinearLayout? = null
    internal lateinit var drawerMask: View
    internal lateinit var sessionList: LinearLayout
    internal lateinit var main: LinearLayout
    internal var drawerOpen = false
    internal var imeShown = false  // 键盘弹起状态(提升为成员, 供抽屉联动冻结判断)
    // 抽屉联动: 主界面下沉进度(0=全尺寸 1=完全下沉), 由跟手/动画统一驱动
    /** 左抽屉进度: 0=贴合 1=全让位。唯一状态量, 只由 DrawerMotion / DrawerDragController 写 */
    internal var drawerP = 0f
    // 顶栏/底栏对侧圆角背景(常驻内侧两角圆角, 抽屉联动时外侧两角随进度圆角化)
    lateinit var titleBarBg: GradientDrawable
    /** 状态带胶囊背景: 跟随标题栏透明(外观设置滑条 alpha) */
    lateinit var statusWrapBg: GradientDrawable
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
    internal val uiTraceFrames = ArrayList<String>(1400)
    internal var uiTracePosted = false
    internal var uiTraceStartAt = 0L
    internal val uiTraceTick = object : android.view.Choreographer.FrameCallback {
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


    fun browserPageReady(): Boolean = ::browserPage.isInitialized

    /** 浏览器是否处于打开状态(供扩展文件判断浏览器控制条显隐) */
    internal fun browserOpen(): Boolean = browserPageReady() && browserPage.open
    internal var summary: String? = null
    internal lateinit var db: MemoryDb
    // AI 忙标记已抽离至 ChatSessionState
    /** 调试服务 SSE 事件转发(事件名, 数据): 由 DebugServer 挂载, continueSend 各回调处触发 */
    @Volatile internal var debugSseSink: ((String, String) -> Unit)? = null
    /** 调试请求完成回调(整条链路结束, 含成功/失败/取消) */
    @Volatile internal var debugChatDone: (() -> Unit)? = null
    internal var currentSaved = false
    internal var currentSessionId: Long? = null
    /** 会话列表分组折叠状态(2026-10-30): 存组 kind, 仅内存不落盘; 默认普通组展开, 定时任务组收起 */
    internal val sessionCollapsedKinds = mutableSetOf(MemoryDb.KIND_TIMER)
    /** 当前会话标题(随切会话/保存更新), 供记忆落库时快照会话名 */
    internal var currentSessionTitle: String? = null
    /** 本轮 AI 请求所属的会话 id(发起时快照), 回调落地时若已切走则不写入新会话历史 */
    internal var replySessionId: Long? = null
    /** 聊天页标题栏右侧 Token 统计下拉面板 */
    internal var tokenPanel: LinearLayout? = null
    /** Token 面板展开时覆盖全屏的透明点击遮罩: 点空白处收起面板 */
    internal lateinit var tokenMask: View
    lateinit var titleBar: LinearLayout
    // 状态带(10-30 主页改造): 标题栏下常显"模型 · 上下文", 免开 ∑ 面板才知当前用量
    internal lateinit var statusModel: TextView
    internal lateinit var statusCtx: TextView
    internal lateinit var statusDot: View
    /** 状态带容器: 2026-10-30 从标题栏下移到输入栏上方(浮动胶囊), 需跨函数引用故提为字段 */
    internal lateinit var statusWrap: LinearLayout
    internal var statusStripReady = false
    internal lateinit var mainTitleText: TextView
    /** 左上角头像按钮的圆形头像层(2026-12-13): 换头像后 onResume 回来重绑 */
    internal var titleAvatarFace: TextView? = null
    internal lateinit var drawerTitleText: TextView
    internal lateinit var drawerNoteText: TextView
    internal lateinit var tokenPanelCtx: TextView
    internal lateinit var tokenPanelSess: TextView
    // 抽屉头部右上角搜索迷你框: 初始仅图标, 点击向左展开成可输入态
    internal lateinit var searchEdit: EditText
    internal lateinit var searchWrap: LinearLayout
    internal var searchExpanded = false

    internal val DRAWER_WIDTH by lazy { dp(280) }

    // 记忆分级: 短期=最近KEEP条直接进上下文; 更早的交给 MemoryKeeper(辅助AI) 后台压缩
    internal val KEEP = 20
    /** 历史原文 token 预算: 估算 字符数/3, 从最新往回累加, 同时不超过 KEEP 条 */
    internal val keepTokens: Int get() { LimitsConfig.init(this); return LimitsConfig.contextTokens() }
    /** 上下文窗口外消息的 seq 上界(不含): seq < 本值即"已移出窗口", 供 memory_search 灰区召回过滤 */
    internal var outsideSeqLimit = 0
    internal val INDEX_PAGE_LIMIT = 30      // 记忆索引页注入条数(约 1.2k token)

    // 气泡配色: AI 侧 4 色(BUBBLE_AI/BUBBLE_AI_TEXT/THINK_TEXT/THINK_BG)已随 AiBubbleHolder 提取至文件级共享
    // 使用者气泡配色: 随主题刷新(onCreate 时同步)
    internal var BUBBLE_USER: Int = DefaultTheme.bubbleUser
    internal var BUBBLE_USER_TEXT: Int = DefaultTheme.bubbleUserText
    internal val SYS_TEXT = Ui.SUB

    // 首启权限引导状态: 0=空闲 1=已弹运行时权限 2/3/4=等待从悬浮窗/所有文件/安装未知来源设置页返回
    internal var firstRunGuideState = 0


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 竖屏锁统一在 NyralApp 的 Activity 创建回调里做(手机 sw<600 全应用锁竖屏, 含设置页/子页面);
        // 原先只锁本页, 其它页面仍会跟随传感器旋转。
        // 返回键: targetSdk 35+ 起系统改走 OnBackInvokedCallback, onBackPressed 不再被调用
        // (Android 17 上主页滑动返回直接回桌面, 就是因为这里没注册回调)。
        // 与 TimerTaskEditActivity 同款: PRIORITY_DEFAULT, onDestroy 里注销。
        // 回调里真正退出时直接 finish(), 不调 super.onBackPressed(), 避免回调循环。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { if (!handleBackPress()) finish() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        initThemeAndWindow()
        // 全程流式: 尽早注入表格主题/密度, 流式渲染器与 markwon 收尾共用同一视觉(避免 markwon lazy 未触发时表格退化)
        MdSpannable.tableTheme = mdTableTheme
        MdSpannable.density = resources.displayMetrics.density
        MdSpannable.codeBlockBg = Ui.SURFACE
        MdSpannable.inlineCodeColor = Ui.SUB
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
        setupAttachPanelAndSideDrawer()
        setupBrowserLayerAndCallbacks()
        setupTokenPanel()
        setupSystemGestures()
        setupKeyboardInsets()
        // 2026-10-30 修复: DebugServer.init 全工程无调用点, 导致 debug 构建下调试服务始终无法启动
        // (release 构建内 init 自行 return, 不影响正式包)
        DebugServer.init(this)
        finishCreate()
    }



    override fun onResume() {
        super.onResume()
        // 流式中记账的深浅切换: 回前台且空闲了就补重建
        if (pendingThemeRecreate && !session.aiBusy) {
            pendingThemeRecreate = false
            recreateForTheme()
            return
        }
        // 前台注册自愈(2026-12-25): Activity 重建时旧实例 onDestroy 可能晚于新实例注册,
        // 把 activity 清成 null, 门禁误判后台走通知、抽屉不弹; 回前台重注册兜底
        SecurityUi.register(this)
        // 门禁抽屉回前台重同步(2026-12-22): 后台期间新门禁/动画竞态可能让抽屉缺席,
        // 岛上却显示待确认; 回来按队列快照重弹, 保证有待确认必有抽屉
        if (::chatRec.isInitialized) {
            chatRec.post { syncSecurityRows(SecurityUi.snapshot()) }
            // 键盘状态对账(2026-12-22): 开键盘切后台回来, 残留动画标记会挡住压缩,
            // 点输入框键盘弹起消息却不上移。立即对一次, 450ms 后再对一次兜住
            // 系统延迟恢复键盘/瞬时弹出无动画的情形; 动画真在跑时对账不误伤(见注册处)
            chatRec.post { imeReconcile?.invoke() }
            chatRec.postDelayed({ imeReconcile?.invoke() }, 450L)
            // 回前台键盘幻影压缩对账(2026-12-22): 系统恢复 ime insets 时 bodyWrap 已压缩
            // 但消息没跟上移(imeFollowBottom 已清)。用切后台存的贴底判定补一次 lift;
            // 键盘随后被收起再点开的路径在静态压缩分支消费同一标记。
            chatRec.post {
                if (imeShown && imeResumeFollow && !scrollUserScrolled) {
                    imeFollowBottom = true
                    Log.d("NyralIme", "resume lift follow=true shown=$imeShown")
                    imeLiftToBottom()
                }
            }
        }
        // 回前台热检测: 距上次检查超 6 小时才真请求, 并启动前台轮询覆长时间驻留不切后台的场景
        UpdateChecker.startForegroundPolling(this)
        // 首启权限引导: 从特殊权限设置页返回后推进到下一项
        if (firstRunGuideState in 2..4) {
            firstRunGuideState = 0
            window.decorView.post { startNextSpecialPermission() }
        }
        // 从设置/模型配置"保存并应用"返回: 图标按钮无需刷新文字, 仅重刷背景
        applyChatBackground()
        // AI 人设页改完名字/头像后回来同步顶栏(2026-12-13)
        titleAvatarFace?.let { bindAvatar(it, true, dp(36)) }
        // 帧统计(self-drawn frame metrics, 2026-11-17): 无 ADB 设备诊断绘制卡顿
        FrameStats.attach(window, "main")
        // 从模型配置页返回: 手动模型能力勾选可能变化, 重刷语音切换按钮显隐
        refreshVoiceButton()
        // 状态带随模型/上下文变化刷新(从模型配置页返回也能立即对上)
        refreshStatusStrip()
        // 从设置页-外观修改标题后返回, 刷新主页标题与侧栏标题
        // 顶栏标题 = AI 名字(2026-12-13), 不再是外观设置里的"标题"
        if (::mainTitleText.isInitialized) mainTitleText.text = aiTitleStageNow ?: PersonaConfig.aiName()
        if (::drawerTitleText.isInitialized) drawerTitleText.text = TitleConfig.drawerTitle()
        if (::drawerNoteText.isInitialized) drawerNoteText.text = TitleConfig.drawerNote()
        // 换肤(2026-12-14): 皮肤只改外观, 会话/消息不随皮肤分叉。
        // 气泡宽度、图片 span、表格容器宽度都在构建期按 chatMaxW() 写死, 切皮肤必须整表重建,
        // 否则窄↔宽切换后旧行仍按旧宽度排版(Markdown 换行/表格/代码块全错位)。
        if (::chatRec.isInitialized) applyChatLayoutIfChanged()
        // 从设置页更换头像返回: 头像文件版本变化时重建当前会话气泡, 旧气泡无需重启即刷新
        refreshChatAvatars()
    }


    override fun onStop() {
        super.onStop()
        // 切后台存贴底判定: 此刻视口还是切走前的真实状态(键盘开着就是压缩态贴底),
        // 回来系统幻影 insets 压缩时据此补 lift, 见 imeResumeFollow 注释
        if (::chatRec.isInitialized) {
            imeResumeFollow = imeWasAtBottom()
            Log.d("NyralIme", "stop save resumeFollow=$imeResumeFollow shown=$imeShown")
        }
        // 退到后台: 停掉前台热检测轮询, 避免后台空跑
        UpdateChecker.stopForegroundPolling()
        // 2026-11-06: 流式正文只在 AiBubbleHolder 内存态里, messages 中尚无此条;
        // 必须先落草稿再走通用兜底, 否则切后台/回前台正文空白(messages 里只有使用者消息)
        flushStreamingDraft(activeAiHolder)
        // 划掉后台/杀进程前兜底保存当前未落库的对话
        maybeSaveCurrent()
        // 2026-11-14: Live Updates(灵动岛/流体云)。应用在前台时系统会抑制 promoted 请求,
        // 且切后台不会自动重新评估; AI 仍在跑时等 Activity 完全不可见后重发一次通知,
        // 让系统在后台上下文重新判定提升, 使用者自己发起的长任务才能上岛。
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
        if (intent?.action == TaskService.ACTION_RETRY) {
            // 重试语义: 先取消当前请求(若在跑), 再重发最后一条使用者消息
            cancelActiveRequest()
            val lastUser = messages.lastOrNull { it.role == "user" && it.content.isNotBlank() } ?: return
            input.setText(lastUser.content)
            pendingAttachments.clear()
            onSend()
        }
    }

    /** AI 阶段标题(微信式"对方正在输入"): 非空=标题栏显示阶段, 空=恢复常规标题。
     *  阶段秒数心跳(2026-11-30): 长思考/长输出期间标题每秒追加已耗时("思考中 · 45s"),
     *  数字在跳=链路活着, 区分"模型在慢慢想"与"卡死"; 阶段切换或复位即停表 */
    internal var aiTitleStageNow: String? = null
    private val aiTitleTicker = android.os.Handler(android.os.Looper.getMainLooper())
    private var aiTitleStageBase: String? = null
    private var aiTitleStageStartMs = 0L
    private val aiTitleTick = object : Runnable {
        override fun run() {
            val base = aiTitleStageBase ?: return
            val sec = (System.currentTimeMillis() - aiTitleStageStartMs) / 1000L
            if (::mainTitleText.isInitialized) mainTitleText.text = "$base · ${sec}s"
            aiTitleTicker.postDelayed(this, 1000L)
        }
    }
    internal fun setAiTitleStage(stage: String?) {
        aiTitleTicker.removeCallbacks(aiTitleTick)
        aiTitleStageNow = stage
        aiTitleStageBase = stage
        if (stage != null) aiTitleStageStartMs = System.currentTimeMillis()
        if (::mainTitleText.isInitialized) {
            mainTitleText.text = stage ?: PersonaConfig.aiName()
            // 空闲时标题是品牌名走主题色; 跑阶段时是状态文案, 退回副色避免抢戏
            mainTitleText.setTextColor(if (stage == null) Ui.PRIMARY else Ui.SUB)
        }
        if (stage != null) aiTitleTicker.postDelayed(aiTitleTick, 1000L)
    }

    /** 取消当前 AI 请求(切会话/新会话调用): 代际自增使迟到回调全部失效, 立即恢复输入态,
     *  不依赖迟到 onDone/onError 清理状态(阶段2 流式竞态治理) */
    internal fun cancelActiveRequest(reason: LocalEngine.CancelReason = LocalEngine.CancelReason.USER_STOP) {
        setAiTitleStage(null)   // 阶段标题随请求取消/切换复位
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
        LogStore.i(LogStore.MAIN, (if (reason == LocalEngine.CancelReason.SESSION_SWITCH) "切会话取消进行中请求" else "使用者停止输出") + ", 代际=${session.epoch}")
    }




    /**
     * 返回处理(抽自 onBackPressed, OnBackInvokedCallback 与低版本兜底共用):
     * 返回 true = 已消费(关面板/弹提示), false = 未消费, 调用方应真正退出。
     * 优先级与双击 2 秒窗口、Toast 文案与旧版完全一致。
     */
    @Suppress("ReturnCount") // 面板/弹窗/浏览器/退出确认 逐级判断, 早退即优先级
    private fun handleBackPress(): Boolean {
        // 胶囊态浏览器在屏外挂着: 返回键归聊天(退出确认), 不许隔空关掉胶囊里的页
        if (browserPage.open && !browserPage.capsuled) {
            if (!browserPage.goBack()) browserPage.close()
            return true
        }
        if (drawerOpen) {
            closeDrawer()
            return true
        }
        if (tokenMask.visibility == View.VISIBLE) {
            hideTokenPanel()
            return true
        }
        // 12-15: 只读查看面板(过程全文等)返回键关闭; 门禁/询问面板必须显式决策, 不接返回键
        if (securitySheetHost?.visibility == View.VISIBLE && securitySheetReqId == null) {
            hideSecuritySheet()
            return true
        }
        // 12-15: 内联抽屉(思考/工具)展开时返回键收起
        if (closeAllInlineDrawers()) return true
        // 二次确认退出: 第一次返回弹提示, 2秒内再返回才真正退到桌面(防误触)
        val now = System.currentTimeMillis()
        if (now - lastExitPressTime > 2000) {
            lastExitPressTime = now
            android.widget.Toast.makeText(this, getString(R.string.toast_exit_again), android.widget.Toast.LENGTH_SHORT).show()
            return true
        }
        lastExitPressTime = 0
        return false
    }

    // API 33 以下仍由系统回调此方法; 33+ 已注册 OnBackInvokedCallback, 这里只作低版本兜底,
    // 与 TimerTaskEditActivity 同款。33+ 时系统不调这里, 只有 DebugInput 等直接调用时才会进;
    // 此时若 handle 返回 false, 直接 finish(), 不调 super.onBackPressed(),
    // 否则 super 会再次触发已注册的回调造成循环。
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (handleBackPress()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            finish()
        } else {
            super.onBackPressed()
        }
    }

    // ===================== 发送与引擎 =====================


    /** 会话流控制器(2026-10-03 自 MainActivity 抽出): 发送/流式回调/收尾编排见 ChatFlowController */
    internal val chatFlow by lazy { ChatFlowController(this, session, uiScope, executor) }

    internal fun doSend(attachments: List<LocalEngine.Attachment>) = chatFlow.doSend(attachments)

    internal fun submitDebugChat(text: String, attachments: List<LocalEngine.Attachment> = emptyList(), onDone: () -> Unit): Boolean =
        chatFlow.submitDebugChat(text, attachments, onDone)




    // ===================== 气泡渲染 =====================
    // ===== 滑动丝滑优化（09-28）：形态池化 =====
    // 气泡定位标记：chatWrap 容器内唯一标识气泡 View（User/Ai 池化行使用）
    internal val POOLED_BUBBLE_TAG = "nyral_pooled_bubble_" + System.identityHashCode(this)
    internal val AVATAR_AI_TAG = "nyral_avatar_ai_" + System.identityHashCode(this)
    internal val AVATAR_USER_TAG = "nyral_avatar_user_" + System.identityHashCode(this)
    // ===== 滑动丝滑优化（09-28 第二波）：AiRich 行内部池化 =====
    internal val aiRichWrapPool = ArrayList<LinearLayout>() // AiRich chatWrap(横向容器)池
    internal val aiAvatarPool = ArrayList<View>()           // AiRich chatWrap 的 AI 头像池

    // ==== 历史状态行窗帘式下拉面板(09-25): 覆盖式挂 chatArea, 不参与 RV 布局流, 杜绝锚点漂移 ====
    internal var statusDropPanel: ScrollView? = null    // 当前展开的历史状态行下拉面板(带滚动)
    internal var statusDropAnchor: View? = null          // 触发锚点(summary), 同一锚点再点=收起
    internal var statusDropAnim: ValueAnimator? = null   // 展开/收起动画
    internal var statusDropToken = 0   // 动画代际(09-25 连点竞态修复): 每次新操作递增, 旧动画回调 token 不匹配一律忽略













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
            // 首启引导: 运行时权限结果已回, 继续特殊权限设置页(使用者拒了的也不再强制)
            firstRunGuideState = 0
            startNextSpecialPermission()
        }
    }

    // 12-05: 旋转不再重建 Activity —— 之前会重建, 而流式请求活在 LocalEngine 单例里,
    // 回调还指向已销毁的实例: 一边是回复断在半路, 一边是全局 chatLock 被旧请求占着,
    // 下一条消息就永远停在"正在连接中…"。宽高变化自己处理, 请求不断。
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 跟随系统深浅(2026-12-27): uiMode 已进 configChanges, 不走默认重建。
        // 解析出的主题变了才动: 流式中先记账(回调指向旧实例, 重建会断回复),
        // 空闲时保草稿+滚动位置重建, 聊天状态从 DB 恢复不丢。
        if (ThemeManager.followSystem(this)) {
            val t = ThemeManager.current(this)
            if (t.id != appliedThemeId) {
                if (session.aiBusy) {
                    pendingThemeRecreate = true
                } else {
                    recreateForTheme()
                    return
                }
            }
        }
        // 聊天区/输入栏是 match_parent 自己会跟; 需要手动重算的是按像素定位的浮层
        // 浏览器全屏层是 match_parent 自跟随, 胶囊/关闭态由根容器布局监听重贴屏外
        updateJumpFab()
        // 旋转后逐帧补底(2026-12-12 使用者复现: 输出/思考中旋转再转回, 之后不再自动滚)。
        // 旋转不重建 Activity, 视口宽高与 IME 全变了, 但思考静默期没有打字机 tick,
        // alignTurnToViewport 根本不会被调用; 一次性 preDraw 也无效——实测首帧拿到的
        // 还是旧视口(viewH=1132), 而键盘随后重新弹起又压一次视口。故在过渡窗口内逐帧补。
        Log.i("NyralScroll", "rotation: ${newConfig.screenWidthDp}x${newConfig.screenHeightDp} " +
            "userScrolled=$scrollUserScrolled")
        // 折叠屏展开/合上不重建 Activity, 创建时锁的方向不会自动跟随: 按新的 sw 重设
        // (手机形态回到竖屏锁, 展开放开后跟随系统)。
        applyOrientationLock(this, newConfig)
        // 平板旋转/折叠屏展开只改宽度不重建 Activity, 而气泡宽度是构建期写死的:
        // 等一帧布局后按新宽度整表重建(Markdown 换行/表格/代码块才会跟着重排)。
        if (::chatRec.isInitialized) chatRec.post { applyChatLayoutIfChanged() }
        rotationFollowBottom()
    }

    /** 深浅切换重建: 先存草稿/光标/滚动, recreate 后 finishCreate 恢复 */
    internal fun recreateForTheme() {
        if (::input.isInitialized) {
            pendingDraft = input.text?.toString()
            pendingDraftSel = input.selectionStart.coerceAtLeast(0)
        }
        if (::chatRec.isInitialized) {
            pendingScroll = chatRec.layoutManager?.onSaveInstanceState()
        }
        recreate()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
        gateModeListener?.let { SecurityConfig.removeModeListener(it) }
        gateModeListener = null
        if (instance == this) instance = null
        // 安全确认桥持有的 Activity 静态引用必须清理, 否则 Activity 销毁后仍被单例强引用导致泄漏
        SecurityUi.unregister(this)
        // 2026-11-06: uiScope.cancel 会连打字机帧回调一起废掉, 正文再也写不回来; 取消前先落草稿
        flushStreamingDraft(activeAiHolder)
        uiScope.cancel()
        aiTitleTicker.removeCallbacks(aiTitleTick)   // 阶段标题心跳随销毁停表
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
                // 使用者按返回取消(RESULT_CANCELED)不打扰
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


    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** 气泡最大宽度: 聊天模式=到对方头像内侧(屏幕宽-两侧padding/头像/间距, 左右对称对齐); Agent 模式=全屏宽 */
    internal fun chatMaxW(): Int {
        // 聊天模式: 屏幕宽-聊天框padding(12*2)-头像(40*2)-间距(8*2)=w-120dp, 气泡右缘停在对头像内侧(左右对称);
        // Agent 模式: 全屏宽 w (2026-10-02 起 Agent 模式全屏, 聊天模式恢复对称收窄)
        return if (ModeConfig.chatMode()) {
            // 2026-11-03 恢复走廊约束: 气泡最宽限制在两侧头像之间的走廊 w-120dp,
            // AI 气泡最宽右缘 = 使用者气泡右锚点(右头像内侧), 使用者气泡最宽左缘 = AI 气泡起始线, 互不越界
            // (2026-10-30 的 78% 方案会让两边气泡压进对方头像区, 按使用者要求回退)
            val w = resources.displayMetrics.widthPixels
            (w - dp(120)).coerceAtLeast(dp(100))
        } else {
            // 2026-12-13: 列表左右 padding 提到 24dp 后, 这里必须同步扣掉(48dp), 否则按全屏宽算出来的
            // 使用者气泡/图片/视频卡片会宽出 24dp, 右缘被裁; AI 文字段的 maxWidth 同理
            (resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(100))
        }
    }


    // ===================== AI 流式气泡容器 =====================

}
