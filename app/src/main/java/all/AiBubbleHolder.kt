package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextSwitcher
import android.widget.TextView
import io.github.aixtin.nyral.render.SegmentStreamApplier

// AI 气泡配色: 文件级变量, 随当前主题刷新(MainActivity 启动/切换时调用 applyBubbleTheme)
internal var BUBBLE_AI: Int = DefaultTheme.bubbleAi
internal var BUBBLE_AI_TEXT: Int = DefaultTheme.bubbleAiText
internal var THINK_TEXT: Int = DefaultTheme.thinkText
internal var THINK_BG: Int = DefaultTheme.thinkBg

// 全局消息气泡透明度: 文字类气泡背景统一按 msgBubbleAlpha(0-255) 带 alpha, 与浏览器展开态解耦
// 滑条 0-100 语义: 0=完全不透明(alpha 255), 100=全透明(alpha 0), 默认 60(alpha 102)
// 图片/视频/文件气泡不跟随: 背景为 null 或打 NO_FLOAT_TAG 标记, 刷新遍历时跳过
internal var msgBubbleAlpha = 255   // 由聊天背景页滑条换算后由 MainActivity 刷新, 255=完全不透明
/** 图片/视频/文件等要求始终不透明的 view 打此 tag, 全局透明度遍历时跳过 */
internal const val NO_FLOAT_TAG = "nyral_no_float_alpha"

/** 单段正文上限(字符): 流式累计超过立即封段另起气泡, 历史恢复按同阈值分片,
 *  避免超长回复单行超大 TextView 一次性全量 markdown 渲染卡顿(阶段2 content 分片) */
internal const val SPLIT_CONTENT_LEN = 4000

/** 块级增量上屏(2026-10-31): 单块字数上限, 满即切块排版上屏——已上屏块是最终形态, 永不重排 */
/** 单块字数下限: 不足不切(避免碎成豆腐块) */
/** 闲置兜底: 模型停顿超此时长, 不足下限也切出上屏(防调工具/卡顿期屏幕僵住) */
/** 段式流式重渲节流(ms): 末段 Markwon 原地重渲最高频率, 兼顾打字感与排版成本 */
internal const val SEG_APPLY_MS = 32L

/** 活段逐字刷新节流间隔(ms): raw 文本增量上屏节奏, 弱机 setText 重排成本封顶 */
internal const val LIVE_TICK_MS = 200L

/** 思考摘要节流(2026-11-06): 句末即时切, 其余按此间隔节流, 胶囊文字不再逐字闪 */
internal const val THINK_TITLE_THROTTLE_NS = 600_000_000L
// ==== 单行状态行(09-24 重构) ====
/** 片段轮播停留时长(ms): 展示→停约1s→切下一片段(快速刷新形态) */
internal const val STATUS_CAROUSEL_MS = 1000L
/** 片段最大字符数: 超长截断加省略号 */
internal const val STATUS_SNIPPET_LEN = 20
/** 思考交互自适应(2026-10-31): 点击思考入口, 内容 <= 阈值就地展开, 超出弹底部抽屉;
 *  聊天状态行 / Agent 胶囊 / 历史摘要行三路径共用同一规则 */

internal class AiBubbleHolder(internal val host: MainActivity) : TypewriterTickable {
    internal var bubbleBox: LinearLayout? = null
    internal var statusView: TextView? = null
    // 思考块列表: 每段思考独立一行, 按真实顺序竖向排列成时间线
    internal val thinkingBlocks = ArrayList<ThinkingBlock>()
    internal var activeThinking: ThinkingBlock? = null
    // 工具块列表: 每个工具调用独立一行, 折叠点击展开
    internal val toolBlocks = ArrayList<ToolBlock>()
    // 交错时间线: 思考块/工具块/正文标记按真实出现顺序追加, 供持久化恢复交替顺序(v8)
    internal val timelineEvents = ArrayList<Any>()
    /** 本条回复的行号：朗读点亮靠它认领，不再拿正文文本比对 */
    internal var rowSeq: Long = -1L
    internal var done = false
    internal var loadingRow: View? = null   // 思考完成等待正文时的加载指示行(chatMode 下为 chatWrap 外层行)
    internal var loadingAnim: ValueAnimator? = null   // 三点呼吸灯动画(阶段3: 对齐竞品 isLoading 呼吸灯)
    // 等待计时(2026-10-31): 三点指示器右侧显示已等待时长, 秒→分秒
    internal var dotsTimer: TextView? = null
    // D6-4: 等待行骷髅眨眼循环(自调度 runnable, removeCallbacks 全清)
    internal var blinkRunnable: Runnable? = null
    internal var dotsStartMs = 0L
    internal var maxW = 0
    // 正文多段化: 思考/工具穿插时正文拆成多个独立气泡, 每段独立打字机(v9)
    // 打字机(游标+帧驱动): text 只累积不删除, shownLen 控制显示进度
    internal class ContentBlock {
        val text = StringBuilder()
        var view: TextView? = null
        var done = false               // 该段已封段/整体完成: 不再追加, 剩余字符打完即收尾排版
        var isTable = false            // 表格独立气泡(2026-10-18 方案C): 表格块独占一段, 不与其他内容混段
        var shownLen = 0
        var lastFrameNs = 0L
        var typeActive = false
        var inkAnim: android.animation.ValueAnimator? = null
        var typeFinishedRender = false
        var lastAdvanceNs = 0L         // 上次实际推进字符的时间戳(防长时间冻结)
        var lastRenderNs = 0L          // 上次真正 setText 渲染的时间戳(批量渲染节流, 消除蹦迪)
        var revealed = false                    // 收尾显现动画已执行(三点淡出+文字淡入)
        var maxShownW = 0              // 本段气泡历史最大测量宽度(px): 单向性约束, 文本变短只扩不缩防跳动
        var dimmed = false             // 输出中暗色态: 打字期间气泡+文字调暗, 完成后渐亮
        var dimAnim: ValueAnimator? = null   // 完成渐亮动画
        var dimBg: GradientDrawable? = null  // 暗色态背景 drawable(渐亮直接 setColor, 不重建)
        var dimBaseBg = 0              // 原始亮背景色
        var dimBaseText = 0            // 原始亮文字色
        var dimFactor = 0f             // 本段实际暗度因子(随模型速率动态)
        var brightenMs = 0L            // 本段实际渐亮时长(随模型速率动态)
        var everVisible = false         // D26: 段是否曾上屏可见(超屏冲刺只对曾可见后滚出的段生效)
        var lastRate = 0.0             // 流式期最近一帧实际速率(字符/秒): done 起步连续化的锚点
        var doneAtNs = 0L              // done 生效时刻: 收尾追平从此刻起由墨速滑向 cap 曲线
        var doneRate0 = 0.0            // done 起步速率(=流式末帧速率, 钳到 [16, cap])
    // D30 段式流式(青春版搬入): 容器 + 增量 diff 渲染器, 末段原地更新
    var segApplier: SegmentStreamApplier? = null
    var lastSegApplyNs = 0L         // 上次段式重渲时刻(节流)
    }
    internal val contentBlocks = ArrayList<ContentBlock>()
    internal var activeContent: ContentBlock? = null   // 当前正在接收 delta 的正文段
    // 打字速率自适应: 跟随模型实际吐字节奏(字符/秒 EMA), 避免"急打急停"的顿挫卡顿感
    internal var modelRate = 0.0          // 模型吐字速率(字符/秒) EMA
    internal var lastDeltaNs = 0L         // 上次收到 delta 的时间戳
    // 墨水节奏(方案2): 瞬时速率环形窗(最近 4 次 delta 的字符数/间隔),
    // 区别于钝 EMA, 直接反映"模型这一瞬在快吐还是停顿", 供打字机弹性映射
    internal val instChars = DoubleArray(4)
    internal val instDts = DoubleArray(4)
    internal var instHead = 0
    internal var instFill = 0
    internal var charBudget = 0.0         // 浮点字符预算累积器(严格按速率推进, 消除"每帧+1"的强制快打)
    internal var lastTitleNs = 0L         // 思考摘要上次刷新时间(句末即时切, 其余 600ms 节流)
    internal var lastTlRefreshNs = 0L     // 展开态时间线全文块上次刷新(200ms 节流, 防每帧全量重排)

    // 帧级节流: 高频 delta 合并到 16ms 一帧刷新一次, 避免全量 setText + 滚动积压导致卡顿/拖影
    internal val uiHandler = Handler(Looper.getMainLooper())
    internal var refreshPending = false

    // ==== 单行状态行(09-24 重构): 流式期间思考/工具不再建独立大气泡, 统一进单行状态行 ====
    // 形态: [💭/🔧 片段轮播(TextSwitcher 淡入淡出)] + [字数/工具计数实时跳动], 点击原地展开脉络时间线
    // statusCol = chatWrap 外层行内的竖容器(状态行+展开的时间线同属一个头像行)
    internal var statusCol: LinearLayout? = null
    internal var statusWrap: View? = null         // 状态行整行挂到 bubbleBox 的实际 view(chatWrap 外层)
    // ==== 内联呈现(2026-12-01, 青春版同款): 整条回复一个头像 ====
    // 思考行/工具行/正文段按真实顺序竖排在同一列(contentCol), 该列整体包进单个 chatWrap(头像);
    // 旧状态行/片段轮播机制(statusCol 及以下至 waitStage)退役, 代码暂留待清理批删除
    internal var contentCol: LinearLayout? = null
    // ==== 行动轨道(方案A 原型): 时间轴分轨 —— 行动珠子轨道 + 无框文本轨道 ====
    // 开启 actionTrack 时, 思考/工具不再折叠进轮播状态行, 而是沿时间轴实时补珠子;
    // 正文走无框文本轨道(去气泡), 打字机机制原样复用。
    internal var trackCol: LinearLayout? = null   // 轨道容器(行动行/正文无框行的纵向容器)
    internal var trackEndRow: View? = null        // 轨道末尾 route 结尾标记行(流程终点)
    internal var trackWrap: View? = null          // 轨道整条挂到 bubbleBox 的实际 view(chatWrap 外层)
    internal var statusSwitcher: TextSwitcher? = null
    internal var statusCounter: TextView? = null
    internal var statusArrow: TextView? = null   // 轻量版形态: 思考结束后出现的展开箭头(›)
    internal var statusExpanded = false          // 状态行是否已展开脉络时间线
    internal var statusToggleAnim: ValueAnimator? = null  // 展开/收起动画(09-24)
    internal var timelineView: View? = null      // 展开的时间线容器
    internal var carouselRunnable: Runnable? = null   // 片段轮播驱动
    internal var lastSnippet: String? = null     // 当前展示片段(相同不重切, 避免动画空转)
    internal var lastThinkChars = 0              // 思考封段时的字数(完成→收尾间计数过渡展示)
    internal var statusSealed = false            // 收尾定格后不再轮播
    // 12-05: 正文开始输出后, 前面的思考行/工具行收成一条摘要(点击展开还原)
    internal var progressSummary: TextView? = null
    internal val progressRows = ArrayList<View>()
    internal var progressBox: LinearLayout? = null
    internal var progressAction: LinearLayout? = null
    internal val progressHistory = ArrayList<View>()
    internal var progressOpen = false
    internal var waitStartMs = 0L                // 等待计时起点(思考/工具态), 0=未激活
    internal var waitStage = ""                  // 等待阶段名("思考"/"工具"), 非空=计时激活

    // 输出中暗色态(解决闪感): AI 流式输出期间气泡背景+文字亮度压低(暗色降低逐字刷新感知),
    // 输出完成(finishTypeRender)后渐亮回原始色, 视觉上"安静打字 -> 完成后亮起";
    // 参数随模型速率动态: 快模型轻暗+短过渡(避免"闪一下"), 慢模型重暗+长缓出(避免"突亮")
    internal val TYPE_DIM_FACTOR_SLOW = 0.40f   // 慢模型(<=10字/s): 重暗
    internal val TYPE_DIM_FACTOR_FAST = 0.60f   // 快模型(>=40字/s): 轻暗
    internal val TYPE_BRIGHTEN_MS_SLOW = 1400L  // 慢模型: 长缓出
    internal val TYPE_BRIGHTEN_MS_FAST = 500L   // 快模型: 短过渡

    /** 一段思考: 全文进脉络时间线, 字数供计数与收尾摘要 */
    internal class ThinkingBlock {
        val text = StringBuilder()
        var tailStart = 0   // 尾段起点(最后一个"\n\n"之后): 增量维护, 替代每 delta 全文倒扫
        var collapsed = false   // 该段思考是否已封段
        var tlView: TextView? = null   // 脉络时间线里的全文块(展开状态下流式实时刷新)
        var titleView: TextView? = null   // 行动轨道: 标题行(尾部摘要, 实时刷新)
        // 内联思考行(2026-12-01): 整行点击原地展开/收起单事件抽屉
        var rowShell: LinearLayout? = null
        var label: TextSwitcher? = null   // 流式片段/收尾摘要切换器
        var countView: TextView? = null   // "N字"计数
        var arrow: ImageView? = null      // 展开箭头(图标, 收起指右/展开指下)
        var lastSnippet: String? = null   // 当前展示片段(相同不重切)
        var lastSnippetNs = 0L            // 上次片段切换时刻(句末即时切, 其余 600ms 节流)
        val count: Int get() = text.codePointCount(0, text.length)
    }

    /** 一次工具调用: 名称/参数/结果进脉络时间线 */
    internal class ToolBlock(val name: String, val arg: String) {
        var result: String? = null
        var tlView: TextView? = null   // 脉络时间线里的详情块(展开状态下结果回填实时刷新)
        var titleView: TextView? = null   // 行动轨道: 标题行(工具名)
        // 内联工具卡(2026-12-01, 青春版同款): 浅色圆角卡, 左标题右状态, 无箭头
        var rowShell: LinearLayout? = null
        var label: TextView? = null      // "工具 · 名称"
        var statusView: TextView? = null // 运行中 / 成功 · 耗时
        var startMs = 0L                 // 执行起点(耗时计算)
        var durationMs = 0L              // 执行耗时(结果回填时落定)
        fun expandedText(host: android.content.Context): String = buildString {
            append(host.getString(R.string.timeline_tool, name))
            if (arg.isNotBlank()) append(host.getString(R.string.timeline_arg, arg))
            result?.takeIf { it.isNotBlank() }?.let { append(host.getString(R.string.timeline_result, it)) }
        }
    }

    // 触摸冻结(09-25 方案2.1): 用户触摸列表(ACTION_DOWN)即冻结打字机渲染/推进,
    // 布局立即稳定, 上滑滚动实时跟手(不再"延迟一下"——原方案1 flush 追平让用户
    // 感觉"摁了没反应", 本版冻结保留当前半截文字, 布局完全静止; 静态(输出完成)
    // 后才允许长按复制窗, 打字中长按不弹窗避免抢占触摸)
    @Volatile var userTakeover = false

    /** 帧回调(Choreographer): 依次推进各正文段打字机, 全部段完成收尾后停止驱动 */
    override fun tickFrame(frameNs: Long): Boolean {
        var running = false
        var advanced = false
        var finished = false
        for (b in contentBlocks) {
            if (b.typeFinishedRender) continue
            if (!b.typeActive) continue
            running = true
            val before = b.shownLen
            stepBlock(b, frameNs)
            if (b.shownLen > before) advanced = true
            if (b.typeFinishedRender) finished = true   // 本帧刚收尾排版(短正文常见: 推完即收尾)
        }
        // 帧合并锚底(2026-09-23): 本帧内容真实增长过 -> 通知主层在同一个 preDraw 里
        // scrollBy 补偿增长量, 视口锚底 = 内容原地生长, 不再依赖 delta 事件事后追滚;
        // 收尾帧(09-24): finished 一并上报, 允许 preDraw 在 typing 已结束时仍补偿最后一次排版增长
        if (!running) {
            TypewriterCenter.unregister(this)   // 无活跃打字段: 退出帧循环
            return false
        }
        // 本轮对齐(2026-12-06 抄底): 本帧文字真实增长过 -> 布局后按唯一不变量对齐视口
        if (advanced) host.chatRec.post { host.alignTurnToViewport() }
        return true
    }


internal val PURE_TOOL_TAG_LINE = Regex(
    "^\\s*</?(?:tool_call|tool_calls|tool_name|tool_use|tool_result|tool_detail|function_call|function_calls|invoke|arg_key|arg_value)\\s*>\\s*$",
    RegexOption.IGNORE_CASE
)

internal var pendingToolLabel: String? = null

internal val dotsTicker = object : Runnable {
    override fun run() {
        val tv = dotsTimer ?: return
        if (!tv.isAttachedToWindow) { dotsTimer = null; return }
        if (dotsStartMs == 0L) dotsStartMs = SystemClock.uptimeMillis()
        tv.text = dotsText()
        uiHandler.removeCallbacks(this)
        uiHandler.postDelayed(this, 1000L)
    }
}

internal var bodyDots: View? = null   // 静默分层: 正文输出期三点占位(收尾原位切换成真实气泡)

internal var liveTicking = false

internal val liveTick = object : Runnable {
    override fun run() {
        val b = activeContent
        if (done || b == null || b.done || b.isTable) { liveTicking = false; return }
        // D26: chunked 活尾巴改由打字机帧循环逐字驱动(stepBlock), 200ms 整段糊出退役
        val tv = b.view
        // 触摸冻结(同旧打字机): 用户拖动列表时不改布局, 松手后下一 tick 自动追平
        if (tv != null && b.segApplier == null && !userTakeover) {
            val raw = suppressCards(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
            if (tv.text?.toString() != raw) {
                tv.text = raw
                keepBubbleWidth(b, tv)
            }
        }
        uiHandler.postDelayed(this, LIVE_TICK_MS)
    }
}
}
