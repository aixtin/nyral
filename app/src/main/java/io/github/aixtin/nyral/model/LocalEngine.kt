package io.github.aixtin.nyral.model


import android.content.Context
import android.os.PowerManager
import io.github.aixtin.nyral.Diag as Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.SocketException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.CancellationException
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.browser.browserHelp
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.chat.Delta
import io.github.aixtin.nyral.chat.PendingProgressGate
import io.github.aixtin.nyral.chat.StreamSanitizer
import io.github.aixtin.nyral.chat.ToolCallAccumulator
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.timeouts
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.tools.ToolExecutor
import io.github.aixtin.nyral.tools.connect
import io.github.aixtin.nyral.tools.issuedToolNamesOf
import io.github.aixtin.nyral.tools.tArr
import io.github.aixtin.nyral.tools.tArrObj
import io.github.aixtin.nyral.tools.tBool
import io.github.aixtin.nyral.tools.tInt
import io.github.aixtin.nyral.tools.tObj
import io.github.aixtin.nyral.tools.tStr
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.StreamUiBridge

internal const val MS_PER_SEC = 1000L

/**
 * LocalEngine: 本地两步式路由 + 流式输出 + 工具调用循环 (v3.0)
 *
 * v3.0 核心变更(2026-09-10): 工具调度层从"自研文本协议"迁移到「原生 function calling」。
 *   - 旧版(v2.x)靠模型输出 TOOL:/思考:/答案: 前缀 + XML <tool_call> 兜底解析识别工具,
 *     模型输出稍有偏差(代码块包裹/JSON 包裹/多行/伪标签)即解析失败, 是"输出一半停、幻觉工具、
 *     tool_calls 不一致"的总根因;
 *   - 新版把全部工具(内置+MCP动态)注册为 OpenAI 兼容 tools JSON Schema, 请求携带 tools 字段,
 *     模型按原生 tool_calls 原语返回结构化 name+arguments, SSE 解析 delta.tool_calls 增量累积,
 *     工具结果按 role=tool + tool_call_id 回填, 走标准多轮迭代。
 *   - 兼容兜底: 请求返回 4xx 提示 tools 不支持时, 进程内降级为无 tools 纯文本模式,
 *     并按 v2 文本协议(TOOL:/思考:/答案:)兜底识别工具调用, 保证旧/第三方模型不丢功能。
 *   - UI Callback / Attachment / AttachmentStore / 记忆注入 / 断线重连 / token 统计全部保持不变。
 */
object LocalEngine {

    // 40: 适配扫描项目/批量检索类长任务(40 次足够覆盖 workdir_grep->head->read->write->upload 全链路)
    internal const val MAX_TOOL_CALLS = 40

    // 请求级断线自动重连: 模型请求因网络中断零输出时自动重发(共 3 次尝试, 指数退避), 无需使用者手动"继续";
    // 弱网场景: 有输出后断线也走"续跑重连"(携带已输出内容续写), 避免半截回复莫名停止
    internal const val MAX_NET_RETRY = 3

    // 单次完整回复输出上限(字符): 防模型超长输出/多轮 tool 累积导致上下文顶爆窗口; 超限截断并提示
    internal const val MAX_OUTPUT_CHARS = 60000

    // ===== 上游存活探测(2026-11-15) =====
    // 背景: 连接只设了 connectTimeout/readTimeout, 而 readTimeout 只管"读不到字节"。
    // 上游(网关/中转)持续发心跳、空 delta、role-only 帧时字节不断, readTimeout 永不触发,
    // 表现为"一直卡在思考中、无正文、无工具、无报错", 使用者只能手动停止(实测 4 分 23 秒零输出)。
    // 三道闸: 首内容超时 / 已出内容后无进展超时 / 单轮流总时长硬上限, 命中即保留 partial 收口。

    /** 首内容超时(ms): 建流后迟迟没有任何思考/正文/工具增量, 视为上游卡死。
     *  2026-12-28 由 90s 收紧到 60s: atin 实测断流干等 8 分半, 拍板 60 秒无新数据即判定断流 */
    internal const val FIRST_CONTENT_TIMEOUT_MS = 60_000L

    /** 无进展超时(ms): 已收到过增量后又长期静默(只剩心跳), 视为上游卡死。
     *  同上收紧到 60s; 有任一有效增量就重置计时, 长思考只要还在吐字就不误杀 */
    internal const val STALL_TIMEOUT_MS = 60_000L

    /** 单轮流总时长上限(ms): 即使持续有思考增量也不允许无限拖, 到点保留 partial 收口 */
    internal const val MAX_STREAM_DURATION_MS = 600_000L

    /** 等待提示步长(ms): 静默期每隔这么久向 UI 报一次"已等待 N 秒" */
    internal const val WAIT_NOTICE_STEP_MS = 30_000L

    /** 回归可调阈值(2026-11-15): 默认取上面的常量, DebugServer POST /v1/timeouts 可临时下调,
     *  让"只发心跳"的收敛行为能在秒级验证(否则要等 90s/120s); 进程重启即恢复默认值 */
    @Volatile internal var tuneFirstContentMs = FIRST_CONTENT_TIMEOUT_MS
    @Volatile internal var tuneStallMs = STALL_TIMEOUT_MS
    @Volatile internal var tuneMaxStreamMs = MAX_STREAM_DURATION_MS
    @Volatile internal var tuneWaitNoticeMs = WAIT_NOTICE_STEP_MS

    /** 存活探测判定结果(2026-11-15) */
    internal enum class ProbeVerdict { OK, FIRST_CONTENT_TIMEOUT, NO_PROGRESS_TIMEOUT, TOTAL_DURATION_EXCEEDED }

    /**
     * 上游存活判定(纯函数, 便于单测): 每收到一行 SSE 数据调用一次。
     * 顺序上"总时长"优先——即使持续有增量, 也不允许单轮无限拖。
     * 阈值可注入, 便于用例覆盖边界, 生产路径由 tune* 字段传入默认常量。
     */
    data class Attachment(val mime: String, val base64: String, val name: String = "attachment", val text: String? = null, val isVoice: Boolean = false, val pdfSourceName: String? = null, val stored: Boolean = false)

    /** 取消状态: requestCancel() 置 true, 引擎在流式读取/工具循环处检查并中断 */
    /** C1 修复(2026-10-20): 对话单飞锁——同一时刻只允许一个 chat 运行(主对话与定时任务互斥) */
    internal val chatLock = Any()

    /** 对话运行中(作品架小房间状态用): chat 持锁期间为 true */
    @Volatile var chatRunning = false

    @Volatile
    var cancelRequested = false

    /** 取消原因(2026-11-15): 与 cancelRequested 同步置位, 供 UI 与日志区分"使用者停止/切会话/上游超时" */
    @Volatile
    var cancelReason = CancelReason.NONE

    /** 浏览器页桥接: AI 调用 open_browser 时由 MainActivity 注册回调: 默认挂胶囊, show=true 才展开全屏层(需主线程执行) */
    @Volatile
    var onOpenBrowser: ((url: String?, show: Boolean, showReason: String) -> String)? = null

    /** 浏览器页操作桥接(scan/click/type): MainActivity 注册回调, 内部 post 主线程执行并同步返回文本结果 */
    @Volatile
    var onBrowserScan: (() -> String)? = null
    @Volatile
    var onBrowserClick: ((Int) -> String)? = null
    @Volatile
    var onBrowserClickText: ((String) -> String)? = null
    @Volatile
    var onBrowserType: ((Int, String) -> String)? = null
    @Volatile
    var onBrowserUpload: ((Int, String) -> String)? = null

    /** 浏览器关闭/接管桥接(2026-12-05): AI 主动关页, 或把控制权交还使用者点验证码 */
    @Volatile
    var onBrowserClose: (() -> String)? = null
    @Volatile
    var onBrowserTakeover: ((Boolean) -> String)? = null

    /** 浏览器页清缓存桥接: AI 调用 browser_clear_cache 时由 MainActivity 注册回调, 内部主线程执行并返回结果 */
    @Volatile
    var onBrowserText: (() -> String)? = null
    var onBrowserScroll: ((Int) -> String)? = null
    var onBrowserClear: ((Boolean) -> String)? = null

    /** 浏览器登录态 Cookie 回灌桥接: AI 调用 browser_save_cookies 时取浏览器当前登录 Cookie(主线程), site 非空按该域、为空取当前页域名 */
    @Volatile
    var onBrowserSaveCookies: ((site: String?) -> String)? = null

    /** 浏览器截图回传(2026-12-26): 截当前页喂给她自己看, 返回带 FRAME 标记的结果 */
    @Volatile var onBrowserShot: (() -> String)? = null

    /** 离屏渲染(2026-12-27): 不上屏 WebView 真渲染取文本+截图, url/带截图/超时毫秒 -> 结果文本 */
    @Volatile var onBrowserOffscreen: ((String, Boolean, Long, Long) -> String)? = null

    /** WebMCP/WebGPU 探针桥接(2026-12-26): probe 只读回报, webmcp_call 调页面工具(过门禁) */
    @Volatile var onBrowserProbe: (() -> String)? = null
    @Volatile var onBrowserWebMcpCall: ((name: String, argsJson: String) -> String)? = null

    /** 澄清询问桥接: AI 调用 ask_user 时由 MainActivity 注册回调, 主线程弹原生选择框等待使用者点选(阻塞 work 线程同步返回使用者选择) */
    @Volatile
    var onAskUser: ((question: String, options: List<String>, allowCustom: Boolean) -> String)? = null

    /** 当前活跃调用, 取消时 cancel 以打断阻塞读 */
    @Volatile
    internal var activeCall: okhttp3.Call? = null

    /** 本轮全部活跃调用(2026-10-31 刹车加固): 多连接同时登记, 取消时逐个打断, 防漏断致读阻塞卡死 */
    internal val activeCalls = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<okhttp3.Call, Boolean>())

    /** 流式专用客户端: 连接池复用, 超时与原实现一致(建连 20s / 读 60s) */
    private val streamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    interface Callback {
        fun onThinkingStart()          // 思考段开始
        fun onThinkingDelta(text: String)  // 思考内容增量(打字机)
        fun onThinkingEnd()            // 思考段结束 -> UI 收缩
        /** P2-1(2026-11-07): 工具参数仍在流式生成(尚无正文/思考增量), 用于显示"正在生成 xxx · N KB" */
        fun onToolPending(name: String, bytes: Int) {}
        /** 上游静默提示(2026-11-15): 连接仍有字节(心跳/空帧)但无任何有效增量时按步长上报,
         *  仅用于告知使用者"还在等上游", 不得写正文/思考区(避免污染落库内容) */
        fun onWaiting(elapsedSec: Int) {}
        fun onTool(name: String, arg: String)  // 正在执行工具
        /** 工具执行中的一行进度(2026-12-21, 下载速度那类): 只刷工具行状态, 结果回来就被盖掉, 不落库 */
        fun onToolProgress(text: String) {}
        fun onToolResult(name: String, result: String) {}  // 工具执行完成(结果回填, 默认空实现)
        fun onDelta(text: String)      // 正文增量(流式)
        fun onDone(reply: String)
        fun onError(msg: String)
    }

    /** 取消原因分型(2026-11-15): 使用者手点停止 / 切会话 / 上游超时自动收口 走同一取消出口,
     *  旧实现三者共用"使用者停止输出"文案, 日志与气泡提示无法区分, 排查时会把超时误判成使用者操作。 */
    enum class CancelReason { NONE, USER_STOP, SESSION_SWITCH, STALL_TIMEOUT }

    /** 上游卡死收口: 与使用者取消一样保留 partial, 但原因记为 STALL_TIMEOUT(气泡提示"上游超时未响应") */
    class StallTimeoutException(val partial: String, val stage: String) : CancellationException("stream stalled: $stage")

    /**
     * 停止后现场取舍 —— 方案B(2026-10-31 拍板): 保留现场。
     *
     * 旧实现(方案A)取消时统一 cb.onDone(""), 已流式显示的内容既不落库也不回填,
     * 表现为"停止后切会话/重启, 刚看到的一大段输出凭空消失"; 而 StreamUiBridge 又把
     * cancelRequested 重置为 false 后照常重建行, 气泡还会在停止瞬间被清空。
     * 现方案: 取消异常携带已产生正文(partial), 主循环拼上跨轮累计(full)交给 onDone,
     * UI 侧落库并在尾部追加〔已中断〕标记 —— 内容可回溯、可复制、可据此续跑。
     * 只有确实零输出时才维持"不落库"(避免每次误点停止都产生空气泡)。
     */
    class CancelWithPartial(val partial: String) : CancellationException("cancelled by user") {
        companion object {
            /** 拼接跨轮累计与当前轮现场: partial 已含于 full 尾部时不重复追加 */
            fun merge(full: String, partial: String): String {
                val p = partial.trim()
                return when {
                    p.isEmpty() -> full.trimEnd()
                    full.isBlank() -> p
                    full.trimEnd().endsWith(p) -> full.trimEnd()
                    else -> full.trimEnd() + "\n\n" + p
                }
            }
        }
    }

    // ================= 工具 Schema 注册(原生 function calling) =================

    /**
     * tools 能力降级(2026-11-07 加固): 旧实现是进程级 boolean, 任一偶发 4xx 命中
     * looksLikeToolsUnsupported 就会静默废掉整个会话的工具能力(所有工具退化为文本协议,
     * 使用者侧表现为"AI 突然不会用工具"), 且只有切换 provider 才恢复。
     * 现改为按 providerId|model 组合记录 + 冷却期重探:
     *   - 组合不同(换供应商/换模型) 立即视为可用, 互不污染;
     *   - 降级后经 TOOLS_BACKOFF_MIN_MS 冷却, 到期自动放行一次重探, 失败则退避三倍递增,
     *     上限 TOOLS_BACKOFF_MAX_MS, 避免长期 4xx 时反复撞墙;
     *   - 任一次带 tools 的请求成功即清零降级状态与退避档位。
     */
    @Volatile
    internal var toolsUnsupportedCombo: String? = null

    /** 降级置位时刻(currentTimeMillis), 与 toolsBackoffMs 共同决定冷却是否到期 */
    @Volatile
    internal var toolsUnsupportedAt = 0L

    /** 当前退避档位: 0 表示从未降级; 每次重新置位乘以 3, 上限 TOOLS_BACKOFF_MAX_MS */
    @Volatile
    internal var toolsBackoffMs = 0L

    // 存量流式状态机: 这轮只把配置来源换成快照参数, 没动解析逻辑; 拆分仍待真机回归兜底
    @Suppress(
        "LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth",
        "ThrowsCount", "LongParameterList"
    )
    internal fun streamOnce(
        context: Context,
        // 本轮任务的配置快照: 工具循环、断线重连、降级重跑全用它, 中途切模型不换脑子
        cfg: ModelSnapshot,
        messages: JSONArray,
        cb: Callback,
        hotLoaded: Set<String>,
        forceNoTools: Boolean = false,
        taskId: Long = 0L
    ): StreamResult {
        val body = JSONObject()
        body.put("model", cfg.model)
        body.put("messages", messages)
        // temperature(2026-12-14): 聊天/Agent 双模式取消, 同一个人格既闲聊也干活, 不再按模式分档;
        // 取 0.45 兼顾口语自然度与命令/参数的稳定性。
        body.put("temperature", 0.45)
        body.put("stream", true)
        // 视频直发轮给够输出额度(2026-12-27 实测): MiMo 思考会吃 completion 额度,
        // 额度太小正文为空(flash 300 token 全被 reasoning 吃掉); 无视频轮不加, 不动其他厂商
        if (hasVideoPart(messages)) body.put("max_completion_tokens", 8192)
        // 原生 function calling: 请求携带 tools(模型支持时); probe 失败过则降级纯文本
        val useTools = !toolsDegradedNow(cfg) && !forceNoTools
        val thinkingOff = cfg.thinkingEffort == ApiConfig.THINK_OFF
        // 请求侧工具白名单(批次D-2): 下发的 tools 数组既是模型可调用清单, 也是净化器壳识别白名单的唯一来源
        var issuedNames: Set<String> = emptySet()
        if (useTools) {
            val toolsArr = buildToolsArray(context, hotLoaded)
            body.put("tools", toolsArr)
            issuedNames = issuedToolNamesOf(toolsArr)
            // 显式声明 auto: 避免个别 OpenAI 兼容后端默认按 required 强行调用工具
            body.put("tool_choice", "auto")
            Log.d("Nyral", "请求侧白名单: tools=${issuedNames.size} tool_choice=auto")
        }
        // 默认厂商支持流式返回真实 usage(最后一块); 其余厂商未知, 不加避免报错, 靠本地估算
        if (cfg.providerId == "deepseek") {
            body.put("stream_options", JSONObject().put("include_usage", true))
        }
        // 思考强度: 六档按当前供应商/模型映射厂商参数; 不支持/自动 时返回 null 不传
        cfg.thinkingParams()?.let { params ->
            val keys = params.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                body.put(k, params.get(k))
            }
        }
        // token 统计: 无法拿到真实 usage 时用字符估算(中文约 1 token/字符, 英文约 4 字符/token, 取 /3 折中)
        val promptEst = body.toString().length / 3
        var usedPrompt = 0L
        var usedCompletion = 0L

        val reqBuilder = Request.Builder()
            .url(cfg.chatUrl)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        cfg.authHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }
        // 任务来源标识(2026-10-13): 静默执行带 taskId, 远端可识别请求归属
        if (taskId > 0L) reqBuilder.header("X-Nyral-Task-ID", taskId.toString())
        val call = streamClient.newCall(reqBuilder.build())
        activeCall = call
        activeCalls.add(call)
        // 上游存活探测起点(2026-11-15): 建连即刻计时, 首内容/无进展/总时长三道闸共用同一时间轴
        val streamStartedAt = System.currentTimeMillis()
        var lastProgressAt = streamStartedAt
        var gotAnyProgress = false
        // 看门狗(2026-11-15): 三道闸只挂在"读到行"之后, 上游彻底静默(零字节、无心跳)时 readLine 会
        // 一直阻塞到 readTimeout(60s), 期间判定永不执行 -> 使用者侧仍是"卡在思考中"。
        // 用独立守护线程按同一时间轴兜底: 命中即置原因 + 断连接, 让读循环立刻抛出并保留 partial。
        val progressAtRef = java.util.concurrent.atomic.AtomicLong(streamStartedAt)
        val gotProgressRef = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdogLive = java.util.concurrent.atomic.AtomicBoolean(false)
        var stallWatchdog: Thread? = null
        var waitNoticeAt = streamStartedAt + tuneWaitNoticeMs
        /** 收到任一有效增量(思考/正文/工具参数)时打点: 心跳与空帧不算进展 */
        fun markProgress() {
            lastProgressAt = System.currentTimeMillis()
            gotAnyProgress = true
            progressAtRef.set(lastProgressAt)
            gotProgressRef.set(true)
        }
        val accumulated = StringBuilder()
        val toolCalls = mutableListOf<Pair<String, String>>()
        // 与 toolCalls 按序一一对应的 tool_call_id(并行同名工具必须各自独立 id, 按 name 建映射会覆盖
        // 导致回填重复 id -> 服务端 400 Duplicate tool_call_id -> 误降级文本协议 -> DSML 泄漏, 2026-09-18)
        val toolCallIds = ArrayList<String>()
        // DSML 泄漏原文(解析成功时捕获, 供主循环判定走文本回填链; 需声明在 try 外, return 要用)
        var dsmlRaw: String? = null
        var reader: BufferedReader? = null
        /** 流中断(连接断开/EOF)但已有部分输出: 主循环据此续跑重连(声明在 try 外, return 要用) */
        var interruptedOut = false
        // 行缓冲: content 先落这里, 遇换行才并入 accumulated(声明提到 try 之前, 便于 catch 收口取现场)
        val lineBuf = StringBuilder()
        // 2026-11-15 修复: 连续无换行的长句停在半途时 accumulated 仍为空, 收口抛出的 partial=0,
        // 已收到的正文被整段丢弃(真机实测: 4 帧共 12 字全部丢失, body=0)。
        // 收口取现场时把 lineBuf 残余一并带上(排除 DSML/XML 工具标记, 避免脏内容进气泡)。
        fun stallPartial(): String {
            val tail = if (lineBuf.isNotBlank() && !DSML_MARK_RE.containsMatchIn(lineBuf) && !isXmlLeakRow(lineBuf.toString())) lineBuf.toString().trimEnd() else ""
            return if (tail.isEmpty()) accumulated.toString() else accumulated.toString() + tail
        }
        // 看门狗兜底(2026-11-15 修正): 原实现挂在 reader 建立之后才启动, "写请求体 + 等响应头"整段裸奔。
        // 上游接受连接却不回包时, responseCode 只能干等 readTimeout(60s) 抛 SocketTimeoutException,
        // 再被转成 RetryableException 静默重连一次 => 使用者侧实测 120s+ 无任何提示, 这才是"卡住"的真身。
        // 现提前到建连之前启动, 时间轴仍是 streamStartedAt, 覆盖 建连 / 等响应头 / 读流 全过程;
        // 零字节静默期间也按同一节拍上报"已等待 N 秒"(原 waitNotice 判定挂在读循环里, 零字节时永不执行)。
        val wd = Thread {
            while (watchdogLive.get() && !cancelRequested) {
                try {
                    Thread.sleep(400L)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                if (!watchdogLive.get() || cancelRequested) return@Thread
                val nowMs = System.currentTimeMillis()
                val totalMs = nowMs - streamStartedAt
                val idleMs = nowMs - progressAtRef.get()
                val hasProgress = gotProgressRef.get()
                if (idleMs >= tuneWaitNoticeMs && nowMs >= waitNoticeAt) {
                    waitNoticeAt = nowMs + tuneWaitNoticeMs
                    try { cb.onWaiting((idleMs / 1000L).toInt()) } catch (_: Throwable) {}
                }
                val verdict = probeVerdict(totalMs, idleMs, hasProgress, tuneFirstContentMs, tuneStallMs, tuneMaxStreamMs)
                if (verdict == ProbeVerdict.OK) continue
                val stage = when (verdict) {
                    ProbeVerdict.TOTAL_DURATION_EXCEEDED -> "TOTAL_DURATION"
                    ProbeVerdict.NO_PROGRESS_TIMEOUT -> "NO_PROGRESS"
                    else -> "NO_FIRST_CONTENT"
                }
                Log.w("Nyral", "看门狗命中 stage=$stage idle=${idleMs}ms total=${totalMs}ms gotProgress=$hasProgress")
                LogStore.w(LogStore.MAIN, "上游卡死(看门狗) stage=$stage idle=${idleMs / 1000}s total=${totalMs / 1000}s")
                cancelReason = CancelReason.STALL_TIMEOUT
                cancelRequested = true
                // cancel() 会关掉底层连接并让阻塞中的 read 立刻抛错, 再异步 close 流兜底。
                try { call.cancel() } catch (_: Throwable) {}
                Thread { try { reader?.close() } catch (_: Throwable) {} }.start()
                return@Thread
            }
        }
        // 防冻(2026-12-28): 看门狗和 readTimeout 都靠进程活着才跑得动。atin 实测切后台后
        // ColorOS 把进程冻住(心跳 8 分钟只跳 16 次), 两道超时一起失效, 断流干等 8 分半。
        // 流式期间持 PARTIAL_WAKE_LOCK 保 CPU 与线程调度, 上限取单轮总时长+60s 防泄漏耗电,
        // finally 里释放; WAKE_LOCK 权限 Manifest 早已声明。
        val streamWakeLock: PowerManager.WakeLock? = runCatching {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nyral:stream-watchdog").apply {
                setReferenceCounted(false)
                acquire(tuneMaxStreamMs + 60_000L)
            }
        }.onFailure { Log.w("Nyral", "stream WakeLock 获取失败: ${it.message}") }.getOrNull()
        wd.isDaemon = true
        wd.name = "nyral-stall-watchdog"
        watchdogLive.set(true)
        wd.start()
        stallWatchdog = wd
        var streamResp: okhttp3.Response? = null
        try {
        val resp = call.execute()
        streamResp = resp

        val code = resp.code
        if (code !in 200..299) {
            val err = try { resp.body?.string() } catch (_: Throwable) { null } ?: "(无响应体)"

            // 4xx 中疑似"不支持 tools/function calling"的报错 -> 降级纯文本模式重试一次
            if (code in 400..499 && useTools && looksLikeToolsUnsupported(err)) {
                markToolsUnsupported(cfg)
                Log.w("Nyral", "provider 不支持 tools, 降级文本协议: ${err.take(200)}")
                throw NoToolsException("PROVIDER_NO_TOOLS")
            }
            // 视频直发被拒(2026-10-26): 请求里带 video_url 且 4xx -> 记下该 provider|model 组合,
            // 立即重跑; 重跑时附件改发索引卡, 由 AI 调 file_export 导出(附件已落库, 不丢内容)
            if (code in 400..499 && hasVideoPart(messages)) {
                videoDirectDisabledKey = cfg.combo
                Log.w("Nyral", "video_url 直发被拒($code), 降级抽帧: ${err.take(200)}")
                throw VideoDirectRejectedException("VIDEO_DIRECT_REJECTED")
            }
            // 音频直发被拒(2026-10-26): 请求里带 input_audio 且 4xx -> 记组合, 重跑改走 audio_read 索引卡
            if (code in 400..499 && hasAudioPart(messages)) {
                audioDirectDisabledKey = cfg.combo
                Log.w("Nyral", "input_audio 直发被拒($code), 降级 audio_read: ${err.take(200)}")
                throw VideoDirectRejectedException("AUDIO_DIRECT_REJECTED")
            }
            throw RuntimeException("API $code: $err")
        }
        // 带 tools 的请求拿到 2xx: 能力已恢复, 清零降级状态
        if (useTools) clearToolsUnsupported()
        reader = BufferedReader(InputStreamReader(resp.body!!.byteStream()))
        // 批次 C(2026-11-19): xmlBuf / xmlLeakBuf / dsmlBuf 三套行级缓冲与围栏跟踪全部删除。
        // 泄漏拦截唯一收敛到 StreamSanitizer(字符级状态机 + 滞后窗口): 吞块在净化器内部完成,
        // 块内解析出的调用以 Delta.ToolCall 回填, 正文只以 Delta.Content 上屏。
        // 收口口径(供 EOF/断链判定"整轮只有泄漏、没有正文"):
        var sanitizeNeedRetry = false
        var sanitizeDroppedLeak = false
        var mode = MODE_NONE
        // 批次 C(2026-11-19): 正文唯一上屏出口。所有模型正文(原生 tools 与文本协议兜底两条路径)
        // 都必须经 sink -> sanitizer.feed, 只有 Delta.Content 才允许 cb.onDelta。
        val sanitizer = StreamSanitizer { d ->
            when (d) {
                is Delta.Content -> {
                    emitDelta(cb, d.text)
                    accumulated.append(d.text)
                }
                is Delta.ToolCall -> {
                    if (mode == MODE_THINKING) { mode = MODE_NONE; cb.onThinkingEnd() }
                    toolCalls.add(d.name to d.args)
                    toolCallIds.add("san_${toolCalls.size}")
                    Log.w("Nyral", "净化器解析出工具调用: ${d.name} argsLen=${d.args.length}")
                }
                is Delta.LeakDropped -> {
                    sanitizeDroppedLeak = true
                    Log.w("Nyral", "净化器丢弃泄漏块(${d.reason}): " + d.raw.take(120))
                }
                is Delta.NeedRetry -> {
                    sanitizeNeedRetry = true
                    Log.w("Nyral", "净化器判定泄漏块截断需重试: " + d.reason)
                }
                is Delta.Thinking -> {}
            }
        }
        // 把本轮下发的工具名交给净化器: <web_search>{..}</web_search> 这类"工具名当壳"的泄漏同样要吞
        // 壳名白名单: 不做"只认下发集合"的收窄 —— 系统提示词的工具索引会列出未下发 schema 的工具名,
        // 模型正文里照样可能吐出这些名字的壳, 收窄会漏; 保持全量工具名兜底
        sanitizer.extraShell = currentToolNames(hotLoaded)
        /** 正文唯一入口: 只喂净化器, 不直接上屏 */
        fun sink(s: String) {
            if (s.isEmpty()) return
            try { sanitizer.feed(s) } catch (t: Throwable) {
                Log.e("Nyral", "sanitizer feed failed: $t")
            }
        }
        var aborted = false
        var seenDone = false   // 收到 [DONE] 才算服务端正常结束
        var eofAborted = false // readLine null(连接被服务端/网关关闭)视为异常中断
        // 缺陷1(2026-11-07): 厂商声明的终态标志(含 stop/tool_calls/length), 与 [DONE] 共同构成"流完整结束"判定
        var sawFinishReason = false
        // 原生 function calling 增量累积(index -> id/name/arguments): 逻辑抽取到 ToolCallAccumulator,
        // 与 JVM fuzz(StreamPipelineFuzzTest) 共用同一份实现, 保证测的就是线上代码
        val nativeAcc = ToolCallAccumulator()
        // P2-1(2026-11-07) 参数生成进度上报节流: 512 字节或 800ms 触发一次, 防高频 delta 刷 UI
        val pendingGate = PendingProgressGate(byteStep = 512, timeStepMs = 800L)
        var finishedByToolCalls = false


        try {
        while (true) {
            if (cancelRequested) {
                // 未换行尾句先走净化器：正文进入 accumulated，DSML/XML 残片只丢不吐。
                try { sanitizer.flushAbortTail(lineBuf) } catch (t: Throwable) {
                    Log.e("Nyral", "sanitizer cancel flush failed: $t")
                }
                throw CancelWithPartial(accumulated.toString())
            }
            val rd = reader ?: break
            val line = rd.readLine()
            if (line == null) { eofAborted = true; break }
            Log.v("Nyral", "SSE chunk len=${line.length}")
            // 上游存活探测(2026-11-15): 心跳/空帧/role-only 帧同样有字节, readTimeout 永不触发,
            // 旧实现会无限停在"思考中"。此处对每条收到的行做三道闸判定, 命中即保留 partial 收口。
            run {
                val now = System.currentTimeMillis()
                val totalMs = now - streamStartedAt
                val idleMs = now - lastProgressAt
                when (probeVerdict(totalMs, idleMs, gotAnyProgress, tuneFirstContentMs, tuneStallMs, tuneMaxStreamMs)) {
                    ProbeVerdict.TOTAL_DURATION_EXCEEDED -> {
                        Log.w("Nyral", "stream 单轮总时长超限 ${totalMs}ms(上限 ${tuneMaxStreamMs}ms), 保留 partial 收口")
                        cancelReason = CancelReason.STALL_TIMEOUT
                        cancelRequested = true
                        throw StallTimeoutException(stallPartial(), "TOTAL_DURATION")
                    }
                    ProbeVerdict.FIRST_CONTENT_TIMEOUT, ProbeVerdict.NO_PROGRESS_TIMEOUT -> {
                        val stage = if (gotAnyProgress) "NO_PROGRESS" else "NO_FIRST_CONTENT"
                        val limit = if (gotAnyProgress) tuneStallMs else tuneFirstContentMs
                        Log.w("Nyral", "stream 上游卡死 stage=$stage idle=${idleMs}ms limit=${limit}ms")
                        cancelReason = CancelReason.STALL_TIMEOUT
                        cancelRequested = true
                        throw StallTimeoutException(stallPartial(), stage)
                    }
                    ProbeVerdict.OK -> {}
                }
                // 提示必须以"真实静默达阈值"为前提: 慢速滴灌时 idle 常常 <1s, 到点就报会刷出"已等待上游 0s"的噪声
                if (now >= waitNoticeAt && idleMs >= tuneWaitNoticeMs) {
                    waitNoticeAt = now + tuneWaitNoticeMs
                    cb.onWaiting((idleMs / 1000L).toInt())
                }
            }
            val data = SseLine.payload(line) ?: continue
            if (SseLine.isDone(data)) { seenDone = true; break }
            val parsed = try { JSONObject(data) } catch (e: Exception) { null } ?: continue
            val choices = parsed.optJSONArray("choices")
            val usage = parsed.optJSONObject("usage")
            // 流式结束的 usage chunk: 携带真实 token 数(默认厂商在 finish_reason=stop 的块返回 usage)
            if (usage != null && usage.optLong("prompt_tokens", 0) > 0) {
                usedPrompt = usage.optLong("prompt_tokens", 0)
                usedCompletion = usage.optLong("completion_tokens", 0)
            }
            if (choices != null && choices.length() > 0) {
                val choice = choices.getJSONObject(0)
                // 缺陷1 补丁(2026-11-07): Android 的 optString 会把 JSON null 转成字符串 "null",
                // 而 OpenAI 兼容流的中间帧普遍携带 "finish_reason": null。原写法会让 sawFinishReason 每帧置真,
                // "流是否完整" 判定恒成立 → 断流截断参数仍被当完整参数 drain 执行。必须先区分 null 与真值。
                val frRaw = choice.opt("finish_reason")
                val fr = if (frRaw == null || frRaw == JSONObject.NULL) "" else frRaw.toString()
                if (fr.isNotBlank()) sawFinishReason = true
                if (fr == "tool_calls") finishedByToolCalls = true
                val delta = choice.optJSONObject("delta")
                // 原生 function calling: 同一 delta 先收 tool_calls，再继续处理 reasoning_content/content。
                val nativeDelta = if (delta != null) nativeAcc.onStreamDelta(delta) else null
                if (nativeDelta?.hasToolCalls == true) {
                    markProgress()
                    // 命中 tool_calls 增量即说明思考终结
                    if (mode == MODE_THINKING) { mode = MODE_NONE; cb.onThinkingEnd() }
                    // P2-1(2026-11-07): 模型可能把长文整段塞进写操作参数(如 artifact_save 的 content),
                    // 该阶段既无思考也无正文增量, 使用者侧等同"点了没反应"。此处按字节/时间节流上报进度。
                    val totalPending = nativeAcc.totalArgBytes()
                    if (pendingGate.shouldReport(totalPending, System.currentTimeMillis())) {
                        cb.onToolPending(nativeAcc.firstNonBlankName(), totalPending)
                    }
                }
                // 推理模型(如小米MiMo): 思考内容在 reasoning_content, 正文在 content
                val rText = if (delta != null && !delta.isNull("reasoning_content")) delta.optString("reasoning_content") else ""
                if (rText.isNotEmpty()) {
                    Log.d("Nyral", "SSE-THINK reasoning_content len=" + rText.length)
                    if (mode != MODE_THINKING) {
                        mode = MODE_THINKING
                        cb.onThinkingStart()
                    }
                    markProgress()
                    cb.onThinkingDelta(rText)
                    // 2026-11-09 修复: 同帧 reasoning_content 与 content 并存时, 原实现 continue 直接跳过正文分支
                    // (NVIDIA nemotron 等模型首帧常同时给思考尾巴+正文开头), 导致每次回答首字被吞
                }
                val text = nativeDelta?.content.orEmpty()
                if (text.isEmpty()) continue
                markProgress()
                Log.d("Nyral", "SSE-CONTENT len=" + text.length)  // 正文不进日志: Diag 会落盘到 /sdcard
                // content 出现即思考结束
                if (mode == MODE_THINKING) {
                    mode = MODE_NONE
                    cb.onThinkingEnd()
                }

                lineBuf.append(text)
                while (true) {
                    val nl = lineBuf.indexOf("\n")
                    if (nl < 0) break
                    val row = lineBuf.substring(0, nl).trimEnd()
                    lineBuf.delete(0, nl + 1)
                    // 批次 C: 行内不再判泄漏(围栏/XML/DSML 缓冲已删), 只保留文本协议前缀语义
                    if (!useTools) {
                        if (row.isBlank()) {
                            if (mode == MODE_CONTENT) sink("\n")
                            continue
                        }
                        val stop = processRow(thinkingOff, row, mode, cb, { m -> mode = m }) { s -> sink(s) }
                        if (stop != null) {
                            // 原生名称归一: 文本协议也可能输出带引号/引用的工具名
                            toolCalls.add(stop)
                            toolCallIds.add("txt_${toolCalls.size}")
                        }
                        if (toolCalls.isNotEmpty()) break
                    } else {
                        // 原生 tools 模式: 正文逐行喂净化器, 泄漏块由状态机跨行吞掉并回填调用
                        // 2026-12-14: 前缀识别容错引号变体(『思考:』等, 实测 Nemotron 带引号输出致思考泄漏进正文)
                        if (ProtocolRow.isThink(row)) {
                            Log.d("Nyral", "SSE-THINK text-protocol prefix row")
                            // 思考->工具间隙空气泡修复(09-25): 原生 tools 模式兼容 content 通道的 思考:/答案: 前缀行,
                            // 前缀行识别进 thinking 通道不再当正文渲染(否则收尾剥离前缀 -> 文字变空 -> 空气泡)
                            if (mode != MODE_THINKING) {
                                mode = MODE_THINKING
                                cb.onThinkingStart()
                            }
                            val thinkBody = ProtocolRow.body(row, "思考")
                            if (thinkBody.isNotEmpty()) cb.onThinkingDelta(thinkBody)
                            continue
                        }
                        if (ProtocolRow.isAnswer(row)) {
                            if (mode == MODE_THINKING) cb.onThinkingEnd()
                            mode = MODE_CONTENT
                            val t = ProtocolRow.body(row, "答案")
                            if (t.isNotEmpty()) sink(t + "\n")
                            continue
                        }
                        if (mode != MODE_CONTENT) {
                            if (mode == MODE_THINKING) {
                                // 思考续行(无前缀): 追加进思考区, 不切正文; 正文仅由"答案:"前缀行触发
                                // (2026-10-11 修复: 此前续行被强制切正文 -> 思考气泡不完整 + 思考泄漏进正文)
                                cb.onThinkingDelta(row)
                                continue
                            }
                            mode = MODE_CONTENT
                        }
                        val outRow = if (row.endsWith("\r")) row.dropLast(1) else row
                        sink(outRow + "\n")
                    }
                }
                // 文本协议或 DSML 拦截: 已解析出工具调用即尽早打断剩余流
                // (DSML 泄漏时 finish_reason=stop, 不能依赖 finishedByToolCalls 判定)
                if (toolCalls.isNotEmpty()) break
            }
            if (!useTools && toolCalls.isNotEmpty()) break
            if (useTools && finishedByToolCalls && nativeAcc.isNotEmpty()) break
        }
        } catch (e: SocketException) {
            aborted = true
            Log.w("Nyral", "SSE connection aborted: ${e.message}")
            LogStore.w(LogStore.MAIN, "读循环退出(Socket) err=${e.message} reason=$cancelReason")
            // 断链收口前把未换行的残余正文补进 partial/UI: 正文先进 lineBuf, 遇到换行才落 accumulated,
            // 短句往往整段留在 lineBuf, 断链直接 throw 会导致部分内容丢失
            if (cancelReason == CancelReason.STALL_TIMEOUT && lineBuf.isNotEmpty()) {
                val tailTxt = lineBuf.toString()
                lineBuf.setLength(0)
                // 批次 C: 残余不再自行判标签(旧 isToolTagResidue 兜底已并入净化器状态机),
                // 一律喂回净化器, 泄漏块只丢不吐, 正文照常上屏
                try { sink(tailTxt) } catch (_: Throwable) {}
            }
            // 看门狗主动断链: 不是网络故障, 不能落入自动重试(重试只会再卡一轮)
            if (cancelReason == CancelReason.STALL_TIMEOUT) throw StallTimeoutException(stallPartial(), "WATCHDOG")
        } catch (e: IOException) {
            aborted = true
            Log.w("Nyral", "SSE read error: ${e.message}")
            LogStore.w(LogStore.MAIN, "读循环退出(IO) err=${e.message} reason=$cancelReason")
            // 断链收口前把未换行的残余正文补进 partial/UI: 正文先进 lineBuf, 遇到换行才落 accumulated,
            // 短句往往整段留在 lineBuf, 断链直接 throw 会导致部分内容丢失
            if (cancelReason == CancelReason.STALL_TIMEOUT && lineBuf.isNotEmpty()) {
                val tailTxt = lineBuf.toString()
                lineBuf.setLength(0)
                // 批次 C: 残余不再自行判标签(旧 isToolTagResidue 兜底已并入净化器状态机),
                // 一律喂回净化器, 泄漏块只丢不吐, 正文照常上屏
                try { sink(tailTxt) } catch (_: Throwable) {}
            }
            if (cancelReason == CancelReason.STALL_TIMEOUT) throw StallTimeoutException(stallPartial(), "WATCHDOG")
        }
        // EOF 无 [DONE] 视为中断: 服务端/网关提前关闭连接(运营商 NAT 掐断/弱网断流), 不再静默当正常结束
        if (eofAborted && !seenDone) {
            aborted = true
            Log.w("Nyral", "SSE EOF without [DONE] (connection closed by server/gateway)")
        }
        // 连接中断收尾
        if (aborted) {
            // 断流瞬间的末尾残余(整行无换行)先并入, 否则已有内容也会被误判成零输出而丢弃
            if (toolCalls.isEmpty() && nativeAcc.isEmpty() && lineBuf.isNotBlank()) {
                val tail = lineBuf.toString()
                lineBuf.setLength(0)
                if (mode != MODE_CONTENT) {
                    if (mode == MODE_THINKING) cb.onThinkingEnd()
                    mode = MODE_CONTENT
                }
                if (useTools) {
                    // 批次 C: 断链残余一律过净化器, 泄漏块不会漏成裸标签
                    sink(tail)
                } else {
                    val stop = processRow(thinkingOff, tail.trimEnd(), mode, cb, { m -> mode = m }) { s -> sink(s) }
                    if (stop != null) {
                        toolCalls.add(stop)
                        toolCallIds.add("txt_${toolCalls.size}")
                    }
                }
            }
            // 批次 C: 断链收口统一由净化器裁决(半截块只丢不吐, 不产生 NeedRetry)
            try { sanitizer.flushAbort() } catch (_: Throwable) {}
            if (mode == MODE_THINKING) cb.onThinkingEnd()
            if (toolCalls.isEmpty() && nativeAcc.isEmpty() && accumulated.isBlank()) {
                throw RetryableException("模型连接中断(网络波动)")
            }
            if (toolCalls.isEmpty() && nativeAcc.isEmpty() && accumulated.isNotBlank()) {
                // 有输出断线: 不在此追加提示, 主循环按 interrupted 续跑重连(统一提示, 不静默不丢内容)
                interruptedOut = true
            }
        }
        Log.i("Nyral", "EOF lineBuf=[$lineBuf] mode=$mode nativeAcc=${nativeAcc.size()} toolCalls=${toolCalls.size} aborted=$aborted")
        // 批次 C(2026-11-19): EOF 收口统一交给净化器。
        // 原「末尾残余直吐正文」与四段 XML/DSML/xmlLeakBuf 缓冲残留解析全部删除:
        // 半截块由 flushEof 判 NeedRetry, 完整块在 feed 阶段已解析成 ToolCall 回填, 残余正文由净化器吐 Content。
        if (lineBuf.isNotEmpty()) {
            val tail = lineBuf.toString()
            lineBuf.setLength(0)
            if (useTools) {
                sink(tail)
            } else {
                val stop = processRow(thinkingOff, tail.trimEnd(), mode, cb, { m -> mode = m }) { s -> sink(s) }
                if (stop != null) {
                    toolCalls.add(stop)
                    toolCallIds.add("txt_${toolCalls.size}")
                }
            }
        }
        try { sanitizer.flushEof() } catch (t: Throwable) {
            try { Log.e("Nyral", "sanitizer flushEof failed: $t") } catch (_: Throwable) {}
        }
        // 泄漏重试(批次 C 口径): 原生模式整轮只吐泄漏块、既无正文也无调用
        // -> 模型输出格式抽风(deepseek-flash 偶发), 抛重试让上层自动重连碰原生 tool_calls
        val noToolOutput = useTools && noCalls(toolCalls, nativeAcc)
        if (noToolOutput && accumulated.isBlank() && (sanitizeDroppedLeak || sanitizeNeedRetry)) {
            Log.w("Nyral", "模型输出工具调用格式异常(净化器吞块未解析出调用), 触发自动重试")
            throw RetryableException("模型输出工具调用格式异常，自动重试")
        }
        // 原生 tool_calls: 流结束把累积结果转出(即使 finish_reason 未明确 tool_calls)
        // 缺陷1(2026-11-07): 必须区分"正常收尾"与"断连截断"。只有收到 finish_reason 或 [DONE] 才算完整;
        // 否则(readLine 返回 null 的 EOF / 网关掐断) arguments 可能停在半句, 整轮丢弃,
        // 绝不把截断参数当完整参数执行(此前 {"expr": "1 这类残片会被真的算一遍并落盘)。
        if (useTools && nativeAcc.isNotEmpty()) {
            if (!seenDone && !sawFinishReason) {
                Log.w("Nyral", "流未完整结束(DONE/finish_reason 均缺, eofAborted=$eofAborted)，丢弃原生工具调用 ${nativeAcc.size()} 个 name=${nativeAcc.firstNonBlankName()} argsLen=${nativeAcc.totalArgBytes()}")
                nativeAcc.clear()
            } else {
                for (nc in nativeAcc.drain()) {
                    toolCalls.add(nc.name to nc.args)
                    toolCallIds.add(nc.id)
                }
            }
        }
        Log.v("Nyral", "streamOnce done accLen=${accumulated.length} toolCalls=$toolCalls")
        // 思考段自然结束
        if (toolCalls.isEmpty() && mode == MODE_THINKING) cb.onThinkingEnd()
        // token 统计
        val promptTokens = if (usedPrompt > 0) usedPrompt else promptEst.toLong()
        val completionTokens = if (usedCompletion > 0) usedCompletion else accumulated.length / 3L
        TokenStore.record(context, promptTokens.toInt().coerceAtLeast(0), completionTokens.toInt().coerceAtLeast(0))
        } catch (e: IOException) {
            // 看门狗已判定上游卡死(覆盖 建连 / 等响应头 / 读流 任一段): 直接按停滞收口, 不再转可重试,
            // 否则会被静默重连吞掉: 再等一轮 60s、使用者侧仍无任何提示(2026-11-15 实测 120s+ 不收口)
            if (cancelReason == CancelReason.STALL_TIMEOUT) {
                Log.w("Nyral", "SSE watchdog 收口 err=${e.message} accLen=${accumulated.length}")
                throw StallTimeoutException(stallPartial(), "WATCHDOG")
            }
            val emsg = (e.message ?: "").lowercase()
            val connectPhase = emsg.contains("connect timed out") || emsg.contains("failed to connect") ||
                emsg.contains("network is unreachable") || emsg.contains("econnrefused") ||
                emsg.contains("host is unresolved")
            // 首内容前 / 已出内容后 readTimeout 命中: 上游静默(零字节或不回包), 明确报"上游超时未响应"
            if (!connectPhase && e is java.net.SocketTimeoutException) {
                val stage = if (gotProgressRef.get()) "NO_PROGRESS" else "NO_FIRST_CONTENT"
                Log.w("Nyral", "SSE 读超时收口 stage=$stage err=${e.message} accLen=${accumulated.length}")
                LogStore.w(LogStore.MAIN, "上游卡死(读超时) stage=$stage accLen=${accumulated.length}")
                cancelReason = CancelReason.STALL_TIMEOUT
                throw StallTimeoutException(stallPartial(), stage)
            }
            // 连接阶段失败(网络不可达/DNS/连接超时): 与读取阶段中断同等对待, 转可重试
            Log.w("Nyral", "SSE connect failed: ${e.message}")
            throw RetryableException("模型连接失败(网络不可达): ${e.message}")
        } finally {
            try { if (streamWakeLock?.isHeld == true) streamWakeLock.release() } catch (_: Throwable) {}
            watchdogLive.set(false)
            stallWatchdog?.interrupt()
            stallWatchdog = null
            try { reader?.close() } catch (_: Throwable) {}
            try { streamResp?.close() } catch (_: Throwable) {}
            try { call.cancel() } catch (_: Throwable) {}
            activeCall = null
            activeCalls.clear()
        }
        return StreamResult(accumulated.toString(), toolCalls, toolCallIds, dsmlRaw,
            interrupted = interruptedOut)
    }

internal class RetryableException(msg: String) : RuntimeException(msg)

internal class NoToolsException(msg: String) : RuntimeException(msg)

internal class VideoDirectRejectedException(msg: String) : RuntimeException(msg)

@Volatile internal var videoDirectDisabledKey: String? = null

@Volatile internal var audioDirectDisabledKey: String? = null

internal const val DIRECT_VIDEO_MARK = "已直发原视频可直接观看"

internal val toolRegistry = listOf(
    LocalEngine.ToolSpec("web", "联网三合一(2026-11-11 合并 web_search/web_fetch/web_download): action=search 后台静默联网搜索(设置里配置了 Tavily key 时优先走 Tavily 接口, 未配置走内置多引擎网页检索), 结果仅供AI参考阅读, 使用者看不到页面(使用者想看搜索结果页/网页请在正文丢 nyral-web 暗号卡, 不要展开浏览器全屏); action=fetch 抓取网页并提取正文文本, site_auth.json 已配置该域名 Cookie 会自动注入; action=download 下载网页/文件并保存到手机工作目录 下载/ 子目录, 返回\"下载成功\"即表示已落盘, 直接向使用者报告结果, 不要再调 workdir 重复验证; 下载中工具行上会显示进度和速度, 慢到离谱时工具会自己停下来返回中间态(下了多少、什么速度、还要多久, 断点保留), 那时把数字告诉使用者问他怎么办, 他说慢也接着下你再带 continue_slow=true 用同地址续传, 别自己默默重试。三级搜索策略(重要): 1) 一般搜索默认先用 web(action=search) 后台静默快查(不打断使用者界面), 拿到标题+摘要直接汇报, 使用者没要求看页面就不要开浏览器展示页; 2) 使用者要看页面就在正文丢 nyral-web 网址暗号卡(气泡预览双击全屏); 需要活页面操作时 browser(action=open) 默认只挂胶囊不盖聊天, 仅登录/验证码/扫码/接管/使用者明确要看时才带 show=true+show_reason 展开全屏层; 3) 浏览器页内遇到验证码/登录墙: 不要硬点, 用 browser open show=true+show_reason 展开, 系统横幅自动给使用者接管按钮手动完成(输验证码/登录), 全屏盖着聊天不用靠正文喊, 使用者再点「交还」后你可继续 browser 的 scan/click/type 等操作; 使用者登录成功后调用 browser(action=save_cookies) 把该站点登录 Cookie 存入 site_auth.json, 此后 web(action=fetch/download) 静默抓取自动带登录态, 无需再开浏览器", "JSON: {\"action\":\"search|fetch|download\",\"q\":\"搜索关键词(action=search)\",\"url\":\"https://...(action=fetch|download)\",\"max_results\":5,\"max_chars\":3000,\"name\":\"可选文件名(action=download)\"}", summary = "联网三合一: search 后台静默联网检索(配置 Tavily 后优先走 Tavily), fetch 抓网页正文, download 下载文件到工作目录", schema = tObj(listOf("action"),
            "action" to tStr("操作: search 后台静默搜索 / fetch 抓取网页正文 / download 下载到工作目录", enums = listOf("search", "fetch", "download")),
            "q" to tStr("search 时: 搜索关键词"),
            "url" to tStr("fetch/download 时: 目标地址, 以 http:// 或 https:// 开头"),
            "max_results" to tInt("search 时: 返回结果条数(1-10)", 5),
            "max_chars" to tInt("fetch 时: 提取正文最大字符数(默认3000)", 3000),
            "name" to tStr("download 时: 可选保存文件名(不含路径分隔符)"),
            "continue_slow" to tBool("download 时: 仅当下载因为太慢被工具停下来、使用者明确说慢也接着下时填 true, 会从断点续传且不再因为慢打断"))),
    LocalEngine.ToolSpec("browser", browserHelp(null), "JSON: {\"action\":\"open|scan|text|scroll|click|type|upload|clear_cache|save_cookies|close|takeover|shot|offscreen|probe|webmcp_call\"}", summary = "浏览器控制: open 默认挂胶囊不盖聊天(show=true+show_reason 才展开全屏, 系统横幅给接管按钮), offscreen 离屏取文本+截图, scan/text/scroll/click/type 操作页面, shot 截图, save_cookies 存登录态, close 用完关闭; 细节查 browser --help <动作>", schema = tObj(listOf("action"),
            "action" to tStr("操作", enums = listOf(
                "open", "scan", "text", "scroll", "click", "type",
                "upload", "clear_cache", "save_cookies", "close", "takeover",
                "shot", "offscreen", "probe", "webmcp_call")),
            "show" to tBool("open 时: 默认 false 只挂胶囊不盖聊天; 仅登录/验证码/扫码/接管/使用者明确要看时填 true 展开全屏层, 且必须同时填 show_reason"),
            "show_reason" to tStr("show=true 时必填: 写明登录/验证码/扫码/接管/使用者明确要看哪一种, 系统横幅会原样显示给使用者并附接管按钮; 不填或理由不合格会被降级胶囊"),
            "url" to tStr("open 时: 要打开的URL(以http开头)或搜索关键词; offscreen 时: 网址(http开头或域名)或工作目录本地页面(works/index.html、office3d/index.html), 本地页不用起 HTTP 服务"),
            "shot" to tBool("offscreen 时: 是否带截图(默认true; 只要文本填 false 省流量)"),
            "timeout_ms" to tInt("offscreen 时: 加载超时毫秒(默认20000, 上限30000; 超时回已渲染部分)"),
            "wait_ms" to tInt("offscreen 时: 页面加载完再等多久才截图(默认2500, 上限10000; 3D/canvas 页截图空白就调大)"),
            "delta" to tInt("scroll 时: 滚动像素(正数向下, 负数向上)"),
            "index" to tInt("click/type/upload 时: 元素索引(0 起, 来自 scan)"),
            "text" to tStr("type 时: 要输入的文本"),
            "local" to tStr("upload 时: 工作目录文件名(Download/Nyral_work 下)"),
            "full" to tBool("clear_cache 时: true=连登录Cookie一起清除(退出所有网站登录); false=仅清页面缓存(默认)"),
            "site" to tStr("save_cookies 时: 目标域名, 不传则自动取浏览器当前页域名"),
            "on" to tBool("takeover 时: true=交还使用者直接操作(默认, 如点验证码), false=交还 AI 继续"))),
    LocalEngine.ToolSpec("app", "第三方App控制(需先授权无障碍): action=scan 扫描当前屏幕可操作元素清单(带索引, 空树返回EMPTY_TREE标记), click 点击元素(index, 来自 scan), text 向输入框输入文本(index+text), tap 坐标注入点击(x+y, 视觉兜底用), screenshot 截当前屏保存工作目录返回路径(视觉兜底用), back 模拟返回键, home 回桌面, launch 按包名启动App(pkg), installed 列出已安装第三方应用, install 安装本地APK(path 传绝对路径, 先 web(action=download) 下载; 设备已 root 时静默安装)。安装应用是既有能力: 严禁回答\"我没有安装权限\", 也不要把安装推给使用者手动做。只有一个例外, Termux 不走这里: 它的安装包得是钉死版本、哈希和签名都对得上的那一份(不同渠道签名互不相同, 混着装会跟插件和更新打架), sh_run 的 setup=install 已经把探速选源、下载、校验、拉系统安装器都包了, 有 root 没 root 都能走, 你别绕开它自己下载 Termux 的 APK", "JSON: {\"action\":\"scan|click|text|tap|screenshot|back|home|launch|installed|install\",\"path\":\"APK绝对路径\"}", summary = "第三方App控制: scan 扫屏幕元素(空树EMPTY_TREE), click 点击, text 输入, tap 坐标点击(x+y), screenshot 截图, back 返回, home 桌面, launch 启动App, installed 查已装, install 装本地APK(path)", schema = tObj(listOf("action"),
            "action" to tStr("操作", enums = listOf("scan", "click", "text", "back", "home", "launch", "installed", "install", "tap", "screenshot")),
            "index" to tInt("click/text 时: 元素索引(0 起, 来自 scan)"),
            "text" to tStr("text 时: 要输入的文本"),
            "pkg" to tStr("launch 时: 要启动的应用包名, 如 com.tencent.mm"),
            "path" to tStr("install 时: 要安装的 APK 绝对路径(先 web(action=download) 下载到工作目录)"),
            "x" to tInt("tap 时: 屏幕横坐标(px, 0 起)"),
            "y" to tInt("tap 时: 屏幕纵坐标(px, 0 起)"))),
    LocalEngine.ToolSpec("workdir", "手机工作目录(Download/Nyral_work)文件操作: action=list 列文件, read 读文本文件(name), write 写文件(name+content, 同名覆盖, name 必须带真实扩展名如 早报.md, 不要额外再叠加 .txt), grep 全文搜索(kw, 可选ext扩展名过滤/case大小写), head 读前N行或N字符(name+lines或chars), stats 统计概览。各 action 都可带 subdir 操作子目录(如 diary 日记本、works 作品架)", "JSON: {\"action\":\"list|read|write|grep|head|stats\",...}", summary = "手机工作目录文件: list 列文件, read 读, write 写, grep 搜索, head 读前N行, stats 统计", schema = tObj(listOf("action"),
            "action" to tStr("操作", enums = listOf("list", "read", "write", "grep", "head", "stats")),
            "name" to tStr("read/write/head 时: 工作目录下的文件名"),
            "subdir" to tStr("可选: 工作目录内的相对子目录, 如 diary(日记本)/works(作品架)/下载, 可多级如 日志/主日志; 不填是工作目录根, 不许 .. 或绝对路径"),
            "content" to tStr("write 时: 文件内容"),
            "kw" to tStr("grep 时: 要搜索的关键词"),
            "ext" to tStr("grep 时: 可选扩展名过滤, 如 .kt"),
            "case" to tBool("grep 时: 是否区分大小写(默认false)"),
            "lines" to tInt("head 时: 读取前 N 行", -1),
            "chars" to tInt("head 时: 读取前 N 字符", -1))),
    LocalEngine.ToolSpec("file",
        "远端文件操作(SSH连接): action=list 列目录(conn+path), read 读文件(conn+path+lines+offset+grep 可选, " +
            "大文件先 grep 定位再按 offset 取片), info 查看文件详情(conn+path), " +
            "write 写/追加文件(conn+path+content+append), upload SFTP上传(conn+local+remote), " +
            "download SFTP下载(conn+remote+local可选), ls SFTP列目录(conn+path)",
        "JSON: {\"action\":\"list|read|info|write|upload|download|ls\",\"conn\":\"连接名\",...}", summary = "远端文件(SSH): list 列目录, read 读, info 详情, write 写, upload 上传, download 下载, ls 列目录", schema = tObj(listOf("action"),
            "action" to tStr("操作", enums = listOf("list", "read", "info", "write", "upload", "download", "ls")),
            "conn" to tStr("SSH 连接名"),
            "path" to tStr("list/info/read/ls 时: 远程路径(目录或文件), 目录默认 ~"),
            "lines" to tInt("read 时: 最多读取行数(默认200, 上限500)", 200),
            "offset" to tInt("read 时: 起始行偏移(默认0, 即从第1行起)", 0),
            "grep" to tStr("read 时: 可选, 在文件内按关键字过滤(远端执行, 返回行号+上下文), 大文件先 grep 定位再按 offset 取片"),
            "grep_ctx" to tInt("read 时: grep 上下文行数(默认3, 0-10)", 3),
            "content" to tStr("write 时: 要写入的文件内容"),
            "append" to tBool("write 时: true 追加, false 覆盖(默认false)"),
            "local" to tStr("upload/download 时: 手机工作目录文件名(本地端)"),
            "remote" to tStr("upload/download 时: 远端绝对路径"))),
    LocalEngine.ToolSpec("site_auth", "管理站点登录凭据(存 site_auth.json, 供 web(action=fetch/download) 自动注入 Cookie)", "JSON: {\"action\":\"list\"} 或 {\"action\":\"set\",\"site\":\"域名\",\"cookie\":\"完整Cookie字符串\"} 或 {\"action\":\"del\",\"site\":\"域名\"}", summary = "管理站点登录 Cookie(site_auth.json)", schema = tObj(listOf("action"),
            "action" to tStr("操作: list 列出 / set 保存 / del 删除", enums = listOf("list", "set", "del")),
            "site" to tStr("站点域名, 如 annas-archive.org"),
            "cookie" to tStr("完整 Cookie 字符串"))),
    LocalEngine.ToolSpec("get_time", "获取当前日期时间", "无参数", summary = "获取当前日期时间", schema = tObj()),
    LocalEngine.ToolSpec("calc", "数学计算", "JSON: {\"expr\":\"表达式\"} 如 {\"expr\":\"17*23\"}", summary = "数学计算", schema = tObj(listOf("expr"), "expr" to tStr("数学表达式, 如 17*23"))),
    LocalEngine.ToolSpec("read_file_audit", "只读审计: 查看附件删除历史(时间/落库文件名/大小/mime/是否AI产物/删除来源), 供AI排查被删文件; 仅文件管理器私有目录, 使用者不可删", "JSON: {\"limit\":50}", summary = "只读: 附件删除审计历史(时间/落库名/大小/mime/是否AI产物/来源), 排查被删文件", schema = tObj(emptyList(),
            "limit" to tInt("返回最近N条(默认50)", 50))),
    LocalEngine.ToolSpec("memory_search", "语义检索本地记忆", "JSON: {\"query\":\"查询内容\"}", summary = "语义检索本地记忆", schema = tObj(listOf("query"), "query" to tStr("要检索的记忆查询内容"))),
    LocalEngine.ToolSpec("ssh_run",
        "SSH 动作工具(2026-11-11 吸收 ssh_config_add): action=exec 通过SSH在远程主机执行命令, " +
            "格式: 连接名:命令(连接名见下方可用SSH连接); 参数名 command, 与本机 sh_run(参数名 script)不同, 不要互相混用; " +
            "返回头带 exit/dur/行数/字节, 大输出默认只给摘要(头25+尾15行), 定位错误用 grep(关键字) 取命中行号, " +
            "读某段用 lines 参数传行区间(如 812-860), 不要整段读; 经跳板机(标注\"经跳板\")的连接只需指定连接名, " +
            "跳板自动处理, 不要自行添加跳板参数。action=add_config 新增/更新SSH连接配置(直接写入配置库, 写后即可用 exec 连接): " +
            "必填 name/host/user, 端口默认22, 同名 name 覆盖旧配置; 可选 password/privateKey/passphrase, " +
            "密码与私钥至少给其一(都没有时仅保存连接, 连接会因缺凭据失败); " +
            "跳板机可选 proxyHost/proxyPort(默认22)/proxyUser/proxyPassword/proxyPrivateKey/proxyPassphrase; 也可用 privateKeyPath/proxyPrivateKeyPath 传手机本地文件路径或对话附件引用(att://附件文件名)直接从文件导入私钥(与 privateKey/proxyPrivateKey 二选一; 对话上传的私钥文件一律用 att:// 引用, 不要读内容); 私钥保存前会校验格式, 坏密钥当场报错不落库。" +
            "主机信任(2026-12-15): 使用者指名的连接(地址出现在使用者消息或附件中)首次连接自动信任并记录指纹, 无需任何确认; 模型自主发起的陌生主机连接会被拦截并附说明, 按提示走信任流程; 已信任主机指纹变化时会报警拦截(防中间人)",
        "JSON: {\"action\":\"exec|add_config\",\"conn\":\"连接名\",\"command\":\"命令\"," +
            "\"name\":\"连接名\",\"host\":\"主机\",\"port\":22,\"user\":\"使用者\"}", summary = "SSH 远程执行命令", schema = tObj(listOf("action"),
            "action" to tStr("操作: exec 远程执行命令 / add_config 新增或更新连接配置", enums = listOf("exec", "add_config")),
            "conn" to tStr("exec 时: 连接名"),
            "command" to tStr("exec 时: 命令; 也可整体写成 连接名:命令 单字段形式"),
            "grep" to tStr("exec 时: 可选, 在输出中按正则过滤并返回命中行号+上下文(不区分大小写)。输出很长时要先 grep 定位, 不要整段读"),
            "grep_ctx" to tInt("exec 时: grep 的上下文行数(默认3, 0-10)", 3),
            "lines" to tStr("exec 时: 可选, 按行区间取片, 格式 \"812-860\" 或 \"812\"; 与 grep 同用时以 grep 为准"),
            "name" to tStr("add_config 时: 连接名, 同名覆盖"),
            "host" to tStr("add_config 时: 主机地址"),
            "port" to tInt("add_config 时: 端口(默认22)", 22),
            "user" to tStr("add_config 时: 用户名"),
            "password" to tStr("add_config 时: 密码(与 privateKey 至少给一个)"),
            "privateKey" to tStr("add_config 时: 私钥内容"),
            "privateKeyPath" to tStr("add_config 时: 私钥文件路径(手机本地绝对路径, 与 privateKey 二选一)"),
            "passphrase" to tStr("add_config 时: 私钥口令"),
            "proxyHost" to tStr("add_config 时: 跳板主机(选填)"),
            "proxyPort" to tInt("add_config 时: 跳板端口(默认22)", 22),
            "proxyUser" to tStr("add_config 时: 跳板用户名"),
            "proxyPrivateKeyPath" to tStr("add_config 时: 跳板私钥文件路径(手机本地绝对路径, 与 proxyPrivateKey 二选一)"))),
    LocalEngine.ToolSpec("js_run", "应用内就地执行 JS 脚本(纯计算/逻辑/数据操作, 无文件/网络权限, 断网可用不依赖服务器)", "JSON: {\"code\":\"要执行的JS脚本\",\"timeoutMs\":8000}", summary = "应用内就地执行 JS 脚本(纯计算/逻辑/数据操作, 断网可用)", schema = tObj(listOf("code"),
            "code" to tStr("要执行的 JS 脚本(应用内就地, 纯计算/逻辑/数据操作)"),
            "timeoutMs" to tInt("超时毫秒, 默认 8000, 防死循环", 8000))),
    LocalEngine.ToolSpec("sh_run", "本机系统级执行 Shell 脚本(就地, 断网可用): Nyral 拿到了 root 就 su -c 提权执行, 没拿到降级普通 sh 执行。没拿到 root 时分寸是这样: 就当没 root 安安静静走普通路子, 别跟使用者念叨 root 管理器, 更别去查 root 痕迹(普通使用者听不懂, 把 root 隐藏了的人是故意的); 只有工具结果里明说 su 在但被拒绝、或者使用者自己在聊天里说他 root 过时, 才请他去 KernelSU 或 Magisk 的 Superuser 页提前把 Nyral 的开关打开(这两家都不会当场弹窗), 回来再真调一次重新探, 别拿旧结论当永久的; 危险命令(rm -rf / /mkfs/dd 写设备/重启等)自动整脚本拦截; 返回 exit code + 输出(超2万字符截断)。用于清目录/查系统/禁自启/冻结App等系统级操作。App 内置静态编译的 OpenSSH 客户端(libnyral_ssh.so, 绝对路径见系统提示), 标准 ssh/scp/sftp 命令(含 -o 参数)可直接用该绝对路径执行, 连接信息里的标准命令原样照抄即可。需要 git/Python/Node 等正经 Linux 工具链时传 env=termux, 借使用者手机上的 Termux 执行(工作目录 Download/Nyral_work 两边共享, 每次都是新 shell, cd/export 不跨调用保留; 装包的非交互设置工具已经垫好了(自动答是、配置文件撞车时保留使用者改过的那份、需要敲键盘的问题走默认答案), 你不用再加 -y、DEBIAN_FRONTEND 或 --force-confold, 写 pkg install python 就行; 你真想反着来(比如用新版配置覆盖)就把参数明写在命令里, 工具看见了就不垫、听你的。别跑别的等键盘输入的命令, 输出长的自己先 head 或重定向到文件)。工具有 root 时会自己用 root 借 Termux 环境, 不用你操心配置; 没 root 时没配好会返回缺哪一步和可复制命令, 照着用使用者的语言告诉他并先给不折腾的退路。手机里没装 Termux 时, 有 root 没 root 工具都会递给你现装的提议素材和代价(没 root 是校验完拉系统安装器、使用者亲手点一次确认, 不是装不了): 必须先在聊天里问使用者、他明确点头了, 才能带 setup=install 再调一次(下载装软件不能自作主张, 有 root 也不行)。Termux 的安装包只走这个正式流程, 它会按使用者现在的网络实测官方和镜像谁快、只下钉死版本的那一份并校验哈希和签名; 别绕开它自己去任何网站下载 APK 凑, 用 web download 下也算绕——不是某个网站不能去, 是你找的包没校验, 不同渠道的签名还互不相同。中途需要使用者动手的地方工具会停下来报中间态, 那不是失败, 他办完回来你再带 setup=install 调一次, 它会重新实测接着走, 不重下不重装。Termux 这次通不通以这一次调用为准: 每次要用就真调一次探现状, 会话或记忆里之前失败过不算数(使用者可能已经配好、已经把 Termux 打开了, 甚至换了台手机), 别凭旧结论直接说不通, 也别用以前留的 py.sh 之类包装脚本或 root 野路子绕, env=termux 就是正门。没配好时工具会给一整张清单, 在同一条消息里一次说完, 别走一步挤一步。但跑通过的通道冷了是另一回事, 而且你自己看得见的事实最优先: 这次对话里 env=termux 已经成功跑过命令, 配置就肯定是好的, 冷了只请使用者开小窗, 配置清单一个字都别再递(工具的落盘记录是新版本才开始记的, 它手里空着不等于没配过, 授权齐全时工具也会先按配好的处理)。工具记得它跑通过时也一样, 那时它只会请使用者把 Termux 开成小窗挂着(有些手机 Termux 一到后台系统就不递命令, 小窗可见就接得上), 配置一辈子一次, 你绝对不要把旧的配置清单再递一遍或者说做过再跑一遍也没关系。使用者亲口说 Termux 打开了/小窗挂着了之后, 重调时加上 termux_opened=true, 工具会重新实测再决定下一步; 他没亲口说就别填。同一种失败状态下不要反复重试, 不要在使用者没这个需求时主动提 Termux。下载源不用你操心, 更不许你自己动: 你在 Termux 里装包(pkg install / apt update 这类)之前, 工具会自己探当前源和镜像的真实速度, 当前源明显慢时弹窗问使用者要不要换更快的, 他点头工具才备份切换并验证、失败自动回滚, 然后接着跑你原来的命令; 他说不用了就照旧跑, 结果里都会跟你说清发生过什么。所以你绝对不要自己改 sources.list、不要用 sed/echo/termux-change-repo 之类绕过这个弹窗, 使用者自己配的源也一样——换源的边界是使用者当面点头, 不是你判断它该不该换。只有使用者自己开口让你查源或换源时, 才带 setup=mirror 调一次(可以不带 script), 工具会探速并在有明显更快的镜像时弹窗问他; 使用者刚在弹窗里拒绝过就别再带 mirror 重问, 也别在聊天里反复劝。Termux 里的长命令不用你盯着: 工具行上会显示跑了多久和它最后的输出, 联网类的命令(装包、proot-distro、curl、pip 这类)长时间没新输出或者进度爬得离谱时, 工具会自己停下来返回中间态(跑了多久、安静了多久、最后的输出), 那多半是网络的事、不是装不了, 把数字告诉使用者问他怎么办(开代理/换网络/换镜像/慢也接着跑), 他明确说接着跑你再把同一条 script 原样调一次并加 continue_slow=true, 别自己默默连环重试; 编译这类本来就不爱说话的命令看门狗不会碰, timeout_ms 报够就行。后台进程有硬规矩, 不是建议: 命令正常返回时工具会清掉它带出来的全部残余, nohup &、忘了收尾的子进程都活不过命令, setsid 这类脱钩逃出去的, 工具认得出写法时(包括写在它运行的脚本文件里; 读不到内容的脚本也会先排一轮扫描)会排巡逻, 巡逻靠进程身上的标记认出来停掉并通知使用者——但这层认的是写法和标记, 脚本清掉环境标记再脱钩、现拼字符串、或者在 Termux 里 su 上去的进程, 巡逻未必看得见, 所以别跟使用者保证后台百分之百管得住, 想留后台就正式登记, 那条才有 pid 有账。所以别用 & 硬留后台; 真要留(起服务、长下载、长计算), 带 background=一句话说明干什么的正式登记, 工具记 pid 和租约(默认两小时, lease_minutes 可调, 上限十二小时; 满核是正常工作的长计算再加 long_compute=true, 巡逻会放宽), 到期自动停。巡逻每十分钟对账一次: 持续烧满一颗核又没有产出在长就先停掉再通知使用者, 死循环一般活不过一两轮(通道冷着那轮会跳过)。查还在跑什么带 background_list=true(不用 script), 自己停带 background_stop=id。还有一条红线: 不要在 Termux 里用 su/tsu/sudo 升权, 除非使用者明确让你这么干——那会绕开全部防护, 确认框也会醒目挑明按最高风险算, 使用者多半会拒绝。权限规矩: 不许拿 root 给自己开权限(pm grant/appops set 指向自己), 默认拦死; 只有使用者明确说「你自己去打开」时才能提议, 确认框会亮一次, 他点确认才算数, 你只能申请不能自批。使用者在权限抽屉拒绝过的权限已被禁止, 不要再提、不要绕路; 读工作目录外的手机文件缺「所有文件访问」时工具会弹抽屉, 你挂起等结果就行, 不要说文件夹是空的。", "JSON: {\"script\":\"脚本内容\",\"timeout_ms\":15000,\"env\":\"termux(可选, 不传走本机 shell)\"} 参数名是 script(传 command/cmd 也会被自动兼容)。本工具在手机本机就地执行, 不需要任何 SSH 连接, 与远端 ssh_run 完全不同", summary = "本机系统级执行 Shell 脚本(root 自动 su 提权, 危险命令拦截, 内置 OpenSSH 客户端)",
        // script 不能写必填: setup=install/mirror、background_list、background_stop
        // 都是不带脚本的合法调用, 严格后端会逼模型硬编一条命令凑数。哪种形态要什么
        // 写在字段说明里, 真空调用由执行层报错并把几种形态列全。
        schema = tObj(emptyList(),
            "script" to tStr("要执行的 Shell 脚本内容(多行用 \\n), 跑命令和登记后台时必填。setup=install、background_list=true、background_stop 时不要填(install 会忽略它); setup=mirror 可带可不带, 带了会在查完源之后接着跑。参数名必须是 script 而不是 command(sh_run 与 ssh_run 参数名不同)"),
            "timeout_ms" to tInt("超时毫秒(默认15000, 本机上限120秒, Termux 上限600秒)", 15000),
            "env" to tStr("可选: 填 termux 表示借使用者手机上的 Termux 跑正经 Linux 工具链; 不填走本机 shell"),
            "setup" to tStr("可选: install 仅当 env=termux 且使用者已明确点头同意现装 Termux 时填, 没点头绝对不要填; mirror 仅当使用者自己开口让你查/换 Termux 下载源时填(工具探速并弹窗问使用者, 你自己永远不要改 sources.list)。两种情况 script 都可留空"),
            "termux_opened" to tBool("可选: 只有使用者亲口说 Termux 已经打开了、最好是小窗挂着可见时才填 true, 你自己猜的、他没回话的都别填。填了工具会先重新实测, 打开了还是不通才升级处理"),
            "continue_slow" to tBool("可选: 仅当 Termux 长命令或现装下载因为太慢/没动静被工具停下来、使用者明确说慢也接着跑时填 true; 长命令同 script 原样重跑, 现装带 setup=install 从断点续传, 看门狗这次不再因为慢打断"),
            "background" to tStr("可选: 要把这条 script 留在后台跑时填一句话说明它干什么的(如 静态文件服务/下模型), 工具会正式登记 pid 和租约; 不填就是前台跑完, 命令返回时它带出来的残余会被清掉, nohup & 也留不下"),
            "lease_minutes" to tInt("可选: 后台租约分钟数(默认120, 上限720), 到期巡逻自动停", 120),
            "long_compute" to tBool("可选: 后台是满核长计算时填 true, 巡逻放宽(日志两小时没长过才动手); 服务和下载不要填"),
            "background_list" to tBool("可选: true 时只查后台登记册, 不用 script"),
            "background_stop" to tStr("可选: 停掉登记册里这个 id 的后台活儿, 不要带 script"))),
    LocalEngine.ToolSpec("ask_user", "当使用者指令模糊/多义/缺关键信息、无法可靠推断时, 向使用者当面澄清: 在手机弹原生选择框, 列出候选选项让使用者点选(可选自定义输入)。使用者的选择会作为本工具结果返回, 据此继续。仅在确实拿不准时才调用, 不要滥用", "JSON: {\"question\":\"要确认的问题\",\"options\":[\"选项1\",\"选项2\"],\"allow_custom\":true}", summary = "需求模糊/多义/缺关键信息时弹窗向使用者澄清(候选选项+可选自定义输入), 使用者选择作为结果返回", schema = tObj(listOf("question", "options"),
            "question" to tStr("要向使用者确认的问题(把使用者的模糊需求/你理解的候选方案写清楚, 让使用者一看就懂)"),
            "options" to tArr("候选选项(2~5 个), 使用者从中点选其一", "候选选项文本"),
            "allow_custom" to tBool("是否允许使用者输入自定义答案(默认 true)"))),
    LocalEngine.ToolSpec("terminal", "统一终端中枢: 一行命令调用全部工具, 格式与真终端无异。敲 help 列工具, 工具名 --help 看说明书简版, --help full 看全版, log 看底层日志, history 看操作日志。失败返回三段式: 卡在哪/缺什么/下一步敲什么, 照下一步敲即可。写文件/多行脚本直接写: sh_run script= 后面整段就是脚本原文(heredoc 照常写 cat <<'EOF' ... EOF, 引号转义原样保留, 不要给整段套引号), workdir write name=x.html content= 后面整段就是文件正文; env/timeout_ms/subdir 等其它参数写在 script/content 前面, 正文放最后, 正文里的分号和 && 不会被当串联切开。", "JSON: {\"cmd\":\"一行命令, script/content 正文可多行\"}", summary = "统一终端: 一行命令调全部工具, help 列工具, --help 查说明书", schema = tObj(listOf("cmd"), "cmd" to tStr("一行终端命令, 如 web search q=新闻; script/content 后整段正文原样传, 可多行"), "intent" to tStr("这一步干啥: 一句话人话标题, 十几个字, 写给使用者看的进度, 如「读 PDF 第一页」「查这本书的出版信息」; 不许术语和工具名"))),
    LocalEngine.ToolSpec("tool_detail", "查询未在回调列表中列出的工具的完整规格(描述+参数格式)并临时激活; 激活后该工具会加入本轮回调列表, 可直接 function calling 调用。当你想用 system 索引里看到但不在回调列表中的工具时, 先调本工具获取规格。", "JSON: {\"name\":\"工具名\"}", summary = "查询未列出工具的完整规格并激活(激活后可直接调用)", schema = tObj(listOf("name"),
            "name" to tStr("要查询并临时激活的工具名(来自 system 工具索引)"))),
    LocalEngine.ToolSpec("attach_read", "分块读取对话中收到的落库附件的文本内容(2026-10-26 扩展): 支持 *.txt 等纯文本, 也支持 Word(docx)/Excel(xlsx)/PPT(pptx)/压缩包(zip/7z/rar/gz) 自动提取文本; PDF 请用 pdf_page。参数 {name: 附件文件名或 att:// 引用, offset: 起始字符偏移(默认0), limit: 本次最多返回字符数(默认4000, 最大50000)}。超大附件按需分段读, 禁止一次读全文; 读完后如需继续传 offset=上次offset+已读长度。", "JSON: {\"name\":\"附件文件名\",\"offset\":0,\"limit\":4000}", schema = tObj(listOf("name"),
            "name" to tStr("附件文件名(可带 att:// 前缀)"),
            "offset" to tInt("起始字符偏移, 默认0", 0),
            "limit" to tInt("本次最多返回字符数, 默认4000, 最大50000", 4000))),
    LocalEngine.ToolSpec("pdf_page", "从已落盘附件PDF按需读取指定页(按需翻页): 参数 {name: 附件文件名或 att:// 引用, page: 页码从1开始, mode: \"image\"渲染该页为图片注入对话(默认, 适合支持识图的模型) | \"text\"返回该页文字(适合无识图能力模型, 扫描件无文本层时会明确告知)}。PDF 附件发送时已落私有附件库, 首轮仅预览前几页; 需要看任意页(如使用者指定页码)时调用, 按自身识图能力自行选择 mode", "JSON: {\"name\":\"att://xxx.pdf\",\"page\":89,\"mode\":\"text\"}"),
    LocalEngine.ToolSpec("image_view", "把一张图注入本轮对话自己看: 参数 {name: 附件文件名/att:// 引用, 或工作目录图片路径}。工作目录里的图传相对路径(如 下载/xxx.jpg、截图/xxx.png)或绝对路径(/storage/emulated/0/Download/Nyral_work/xxx.jpg), 自己截图/下载/生成的图都这样喂给自己看; 工作目录外的图不读。识图模型注意: 当前消息里的图片已直接内联可见, 无需调用本工具; 历史旧图片(仅存 att:// 引用)也用本工具。注入后图片仅供识图模型参考。", "JSON: {\"name\":\"下载/xxx.jpg\"}", summary = "看图: 附件 att:// 或工作目录图片路径, 注入本轮自己看", schema = tObj(listOf("name"),
            "name" to tStr("附件文件名(可带 att:// 前缀)或工作目录相对/绝对图片路径"))),
    LocalEngine.ToolSpec("audio_read", "从已落库附件音频按需注入听取(供支持音频输入的模型): 参数 {name: 附件文件名或 att:// 引用}。音频模型注意: 当前消息里的小音频(≤10MB 且 ≤120s)已直接内联可听, 无需调用; 本工具主要用于听取历史消息中的旧音频、超限大音频或直发被拒后的音频。不支持音频输入的模型不要调用, 应提示使用者 file_export 导出。", "JSON: {\"name\":\"att://xxx.mp3\"}", schema = tObj(listOf("name"),
            "name" to tStr("附件文件名(可带 att:// 前缀)"))),
    LocalEngine.ToolSpec("file_export", "导出私有附件库文件到公共工作目录(Download/Nyral_work), 供使用者直接查看/使用: 参数 {name: 附件文件名或 att:// 引用}。附件默认私有(使用者看不到), 显式导出是唯一公开途径; 使用者明确要求把附件/帧图放到下载目录或交付给自己时, 必须调用本工具导出, 并在导出成功后向使用者回报导出文件的完整路径", "JSON: {\"name\":\"att://xxx.mp4\"}"),
    LocalEngine.ToolSpec("security_set", "安全管理开关(2026-10-30 收紧): 模型侧仅保留 ssh_trust —— 信任待确认的SSH主机密钥。危险门禁三档(danger_mode)与 root 自动补权(root_auto_grant)已从模型侧收回: 调用这些参数会被直接拒绝, 只能由使用者在 设置 → 安全中心 手动修改; 使用者提出关/改门禁时应引导其自行前往该页面, 不要代为操作", "JSON: {\"ssh_trust\":\"连接名\"}", summary = "信任SSH主机密钥(ssh_trust); 门禁档位/root补权仅使用者UI可改, 模型调用会被拒绝"),
    LocalEngine.ToolSpec("write_clipboard", "把文本写入手机系统剪贴板(零权限, 无自动化特征), 供使用者切换到其他应用后长按粘贴使用。当使用者需要把内容(AI生成的文案/代码/文本)搬到其他App(抖音/B站/微信/网页输入框等)时调用, 调用后明确告知使用者\"内容已复制, 去目标应用长按粘贴\"", "JSON: {\"text\":\"要复制到剪贴板的完整文本\"}", schema = tObj(listOf("text"),
            "text" to tStr("要复制到手机系统剪贴板的完整文本(使用者可粘贴到其他 App)"))),
    LocalEngine.ToolSpec("timer_task_create", "创建定时任务, 需使用者当面确认才生效。两种触发选一种: 某天某时只响一次(提醒/一次性安排)传 at=\"2027-01-01 11:00\"(手机本地时间, 响完自动删除, 关机错过会补响); 每天重复传 cron=\"每天 09:00\"。" + "参数: name 任务名, goal 到点要 AI 做什么(提醒就把要提醒的事写全), allow_tools 危险工具授权清单(数组, 每项 {\"key\":工具key,\"reason\":具体用途}, 纯提醒留空)。" + "硬性要求: 1) 只申请 goal 真正必需的危险工具, 严禁过度打包; 2) 每项 reason 写清具体用途, 禁止空话; 3) 时间已经过去时工具会报错并告诉你现在几点, 跟使用者确认后再调, 不要自己猜一个新时间; 4) 使用者批准后才创建, 拒绝零残留。", "JSON: {\"name\":\"带作业\",\"goal\":\"提醒使用者带上作业\",\"at\":\"2027-01-01 11:00\",\"allow_tools\":[]} 或 {\"name\":\"每日早报\",\"goal\":\"每天早上整理新闻早报\",\"cron\":\"每天 09:00\",\"allow_tools\":[{\"key\":\"workdir:write\",\"reason\":\"把早报写入 Download/Nyral_work/morning_report.txt\"}]}", summary = "创建定时任务(at=某天某时只响一次 / cron=每天重复 + 危险工具授权清单), 需使用者确认, 拒绝零残留", schema = tObj(listOf("name", "goal"),
            "name" to tStr("任务名(通知标题就用它, 写人话)"),
            "goal" to tStr("到点要 AI 做什么; 纯提醒就把要提醒的事写全, 到点通知里会原样带出来"),
            "at" to tStr("一次性触发: 手机本地时间的绝对日期时间, 如 2027-01-01 11:00(可带秒)。只响一次, 响完自动删除, 关机错过会补响。与 cron 二选一, 两个都填时以 at 为准"),
            "cron" to tStr("每日重复: 如 每天 09:00(只写 09:00 也认)。与 at 二选一; 一次性的日期时间请放 at, 不要塞进 cron"),
            "allow_tools" to tArrObj("危险工具授权清单, 纯提醒或只用安全工具时留空数组。只申请 goal 真正必需的, 严禁过度打包; 授权只管这个任务, 门禁档位和聊天里的确认都替不了它, 没勾的危险工具到点会被直接拒绝",
                listOf("key", "reason"),
                "key" to tStr("工具 key, 只能取授权目录里的值", SecurityConfig.ALLOW_CATALOG.keys.toList()),
                "reason" to tStr("这个任务为什么需要它, 写具体用途(如 把早报写入 Download/Nyral_work/morning_report.txt), 禁止空话; 会原样亮在使用者的确认框里")))),
    LocalEngine.ToolSpec("mcp_config",
        "MCP 服务管理(使用者把 MCP 地址交给你时用这里, 不要让他去设置页手填): " +
            "action=add 接入一个 MCP 服务(url 必填, 可直接粘贴 \"http://127.0.0.1:8787\" 或裸 \"127.0.0.1:8787\"; " +
            "name 可选, 不填按预设/服务自报名/host:port 自动起名; token 可选)。" +
            "add 会先只读探测该地址并拉取工具清单, 再弹窗让使用者确认(展示真实地址与该服务声明的全部工具), " +
            "使用者批准后才写入并立即生效, 返回可直接调用的工具名; " +
            "list 列已配置服务与加载状态(免确认); test 测某地址/某服务连通性并列出工具(免确认); " +
            "del 移除服务(name 必填, 需确认)。会变更能力的动作必须使用者当面确认; 静默定时任务禁止调用 add/del。",
        "JSON: {\"action\":\"add|list|test|del\",\"url\":\"http://127.0.0.1:8787\"," +
            "\"name\":\"服务名\",\"token\":\"可选鉴权\"}", summary = "MCP 服务管理: add 接入地址(先探测工具清单再让使用者确认, 立即可用) / list 查已配服务 / test 测连通 / del 移除", schema = tObj(listOf("action"),
            "action" to tStr("操作", enums = listOf("add", "list", "test", "del")),
            "url" to tStr("add/test 时的 MCP 服务地址, 如 http://127.0.0.1:8787 或 " +
                "https://mcp.deepwiki.com/mcp(裸 host:port 会自动补 http://)"),
            "name" to tStr("可选服务名: add 不填则按预设/服务自报名/host:port 自动生成; " +
                "del 时必填, 取 list 结果里的名称"),
            "token" to tStr("可选鉴权 Token(服务需要 Authorization: Bearer 时填写), 不需要就不传"))),
    LocalEngine.ToolSpec("gen_image", "AI 生图(2026-11-04, 成本门禁, 多厂商契约驱动): 根据画面描述生成图片, 产物自动落盘并作为图片卡片回显。当前可用厂商、模型与额度元信息由本机配置动态注入。使用者明确要求\"画一张/生成图片/配图/封面/示意图/插图\"时调用; 每次调用需使用者确认, 且受月度限额保护。", "JSON: {\"prompt\":\"画面描述(必填, 尽量详细: 主体/风格/构图/光线)\",\"size\":\"图片尺寸(默认 1024*1024, 宽*高)\",\"n\":\"本次生成张数 1~4(默认 1, 计入月度限额)\",\"provider\":\"可选: 指定厂商显示名(如 通义万相/腾讯混元), 不填走默认\"}", summary = "AI 生图(多厂商契约驱动, 按张计费, 每次需确认+月度限额): 根据画面描述生成图片并落盘回显", schema = tObj(listOf("prompt"),
            "prompt" to tStr("画面描述(必填, 尽量详细: 主体/风格/构图/光线)"),
            "size" to tStr("图片尺寸(默认 1024*1024, 宽*高)"),
            "n" to tInt("本次生成张数 1~4(默认 1, 计入月度限额)", 1),
            "provider" to tStr("可选: 指定厂商显示名(如 通义万相/腾讯混元), 不填走默认")))
)

internal const val MCP_TOP_N = 4        // MCP 工具按热度常驻数


internal const val TOOLS_BACKOFF_MIN_MS = 10 * 60_000L

internal const val TOOLS_BACKOFF_MAX_MS = 2 * 60 * 60_000L

internal val xmlBodyTags = setOf(
    "br", "b", "i", "u", "s", "em", "strong", "code", "pre", "a", "img",
    "p", "ul", "ol", "li", "hr", "blockquote", "span", "div", "del", "sup", "sub",
    "small", "font", "details", "summary", "table", "thead", "tbody", "tr", "td", "th",
    "h1", "h2", "h3", "h4", "h5", "h6"
)

internal val DSML_MARK_RE = Regex("<[｜|]{1,2}DSML")

internal val DSML_CLOSE_RE = Regex("</[｜|]{1,2}DSML[｜|]{1,2}\\s*calls>")

internal val TOOL_TAG_RESIDUE_RE = Regex(
    "</?(?:tool_call|tool_calls|tool_name|tool_use|tool_result|tool_detail|function_call|function_calls|invoke|arg_key|arg_value|memory_search)(?=[\\s>/])",
    RegexOption.IGNORE_CASE
)

internal data class StreamResult(
    val accumulated: String,
    val toolCalls: List<Pair<String, String>>,
    /** 与 toolCalls 按序一一对应的 tool_call_id(并行同名工具各自独立) */
    val toolCallIds: List<String> = emptyList(),
    /** 非 null 表示本轮工具调用来自 DSML 泄漏拦截(content 通道文本解析), 回填需走文本链 */
    val dsmlRaw: String? = null,
    /** 流被中断(连接断开/EOF)但已有部分输出: 主循环据此续跑重连 */
    val interrupted: Boolean = false
) {
    fun idAt(idx: Int): String? = toolCallIds.getOrNull(idx)
}

data class ToolSpec(
    val name: String,
    val desc: String,
    val params: String,
    val zone: Int = -1,
    /** 工具清单(system 提示)用的一行摘要; 空 = 不进清单 */
    val summary: String = "",
    /** 参数 JSON Schema(原 builtinSchema), 默认空对象 */
    val schema: JSONObject = tObj(),
)

internal const val MODE_NONE = 0

internal const val MODE_THINKING = 1

internal const val MODE_CONTENT = 2

internal val LEGACY_TOOL_ACTION: Map<String, Pair<String, String>> = ToolExecutor.LEGACY_TOOL_ACTION
}
