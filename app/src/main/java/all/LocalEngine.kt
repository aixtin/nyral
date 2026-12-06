package io.github.aixtin.nyral


import android.content.Context
import android.util.Base64
import android.util.Log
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

    // 请求级断线自动重连: 模型请求因网络中断零输出时自动重发(共 3 次尝试, 指数退避), 无需用户手动"继续";
    // 弱网场景: 有输出后断线也走"续跑重连"(携带已输出内容续写), 避免半截回复莫名停止
    internal const val MAX_NET_RETRY = 3

    // 单次完整回复输出上限(字符): 防模型超长输出/多轮 tool 累积导致上下文顶爆窗口; 超限截断并提示
    internal const val MAX_OUTPUT_CHARS = 60000

    // ===== 上游存活探测(2026-11-15) =====
    // 背景: 连接只设了 connectTimeout/readTimeout, 而 readTimeout 只管"读不到字节"。
    // 上游(网关/中转)持续发心跳、空 delta、role-only 帧时字节不断, readTimeout 永不触发,
    // 表现为"一直卡在思考中、无正文、无工具、无报错", 用户只能手动停止(实测 4 分 23 秒零输出)。
    // 三道闸: 首内容超时 / 已出内容后无进展超时 / 单轮流总时长硬上限, 命中即保留 partial 收口。

    /** 首内容超时(ms): 建流后迟迟没有任何思考/正文/工具增量, 视为上游卡死 */
    internal const val FIRST_CONTENT_TIMEOUT_MS = 90_000L

    /** 无进展超时(ms): 已收到过增量后又长期静默(只剩心跳), 视为上游卡死 */
    internal const val STALL_TIMEOUT_MS = 120_000L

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

    @Volatile
    var cancelRequested = false

    /** 取消原因(2026-11-15): 与 cancelRequested 同步置位, 供 UI 与日志区分"用户停止/切会话/上游超时" */
    @Volatile
    var cancelReason = CancelReason.NONE

    /** 浏览器页桥接: AI 调用 open_browser 时由 MainActivity 注册回调打开全屏浏览器页(需主线程执行) */
    @Volatile
    var onOpenBrowser: ((url: String?) -> String)? = null

    /** 浏览器页操作桥接(scan/click/type): MainActivity 注册回调, 内部 post 主线程执行并同步返回文本结果 */
    @Volatile
    var onBrowserScan: (() -> String)? = null
    @Volatile
    var onBrowserClick: ((Int) -> String)? = null
    @Volatile
    var onBrowserType: ((Int, String) -> String)? = null
    @Volatile
    var onBrowserUpload: ((Int, String) -> String)? = null

    /** 浏览器关闭/接管桥接(2026-12-05): AI 主动关页, 或把控制权交还用户点验证码 */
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

    /** 澄清询问桥接: AI 调用 ask_user 时由 MainActivity 注册回调, 主线程弹原生选择框等待用户点选(阻塞 work 线程同步返回用户选择) */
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
         *  仅用于告知用户"还在等上游", 不得写正文/思考区(避免污染落库内容) */
        fun onWaiting(elapsedSec: Int) {}
        fun onTool(name: String, arg: String)  // 正在执行工具
        fun onToolResult(name: String, result: String) {}  // 工具执行完成(结果回填, 默认空实现)
        fun onDelta(text: String)      // 正文增量(流式)
        fun onDone(reply: String)
        fun onError(msg: String)
    }

    /** 取消原因分型(2026-11-15): 用户手点停止 / 切会话 / 上游超时自动收口 走同一取消出口,
     *  旧实现三者共用"用户停止输出"文案, 日志与气泡提示无法区分, 排查时会把超时误判成用户操作。 */
    enum class CancelReason { NONE, USER_STOP, SESSION_SWITCH, STALL_TIMEOUT }

    /** 上游卡死收口: 与用户取消一样保留 partial, 但原因记为 STALL_TIMEOUT(气泡提示"上游超时未响应") */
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
     * 用户侧表现为"AI 突然不会用工具"), 且只有切换 provider 才恢复。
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

    internal fun streamOnce(
        context: Context,
        messages: JSONArray,
        cb: Callback,
        answerGate: () -> String?,
        injectedTools: MutableSet<String>,
        hotLoaded: Set<String>,
        forceNoTools: Boolean = false,
        taskId: Long = 0L
    ): StreamResult {
        val body = JSONObject()
        body.put("model", ApiConfig.model())
        body.put("messages", messages)
        body.put("temperature", 0.3)
        body.put("stream", true)
        // 原生 function calling: 请求携带 tools(模型支持时); probe 失败过则降级纯文本
        val useTools = !toolsDegradedNow() && !forceNoTools
        // 请求侧工具白名单(批次D-2): 下发的 tools 数组既是模型可调用清单, 也是净化器壳识别白名单的唯一来源
        var issuedNames: Set<String> = emptySet()
        if (useTools) {
            val toolsArr = buildToolsArray(context, hotLoaded)
            body.put("tools", toolsArr)
            issuedNames = issuedToolNamesOf(toolsArr)
            // 显式声明 auto: 避免个别 OpenAI 兼容后端默认按 required 强行调用工具
            body.put("tool_choice", "auto")
            android.util.Log.d("Nyral", "请求侧白名单: tools=${issuedNames.size} tool_choice=auto")
        }
        // 默认厂商支持流式返回真实 usage(最后一块); 其余厂商未知, 不加避免报错, 靠本地估算
        if (ApiConfig.providerId() == "deepseek") {
            body.put("stream_options", JSONObject().put("include_usage", true))
        }
        // 思考强度: 六档按当前供应商/模型映射厂商参数; 不支持/自动 时返回 null 不传
        ApiConfig.thinkingEffortParams(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.thinkingEffortOf(ApiConfig.providerId()))?.let { params ->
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
            .url(ApiConfig.chatUrl())
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        when (ApiConfig.authTypeOf(ApiConfig.providerId())) {
            "x-api-key" -> reqBuilder.header("x-api-key", ApiConfig.apiKey())
            "header" -> reqBuilder.header(ApiConfig.authHeaderOf(ApiConfig.providerId()), ApiConfig.apiKey())
            else -> reqBuilder.header("Authorization", "Bearer ${ApiConfig.apiKey()}")
        }
        // 定时岗位任务来源标识(2026-10-13): 静默执行带 taskId, 远端可识别请求归属
        if (taskId > 0L) reqBuilder.header("X-Nyral-Task-ID", taskId.toString())
        val call = streamClient.newCall(reqBuilder.build())
        activeCall = call
        activeCalls.add(call)
        // 上游存活探测起点(2026-11-15): 建连即刻计时, 首内容/无进展/总时长三道闸共用同一时间轴
        val streamStartedAt = System.currentTimeMillis()
        var lastProgressAt = streamStartedAt
        var gotAnyProgress = false
        // 看门狗(2026-11-15): 三道闸只挂在"读到行"之后, 上游彻底静默(零字节、无心跳)时 readLine 会
        // 一直阻塞到 readTimeout(60s), 期间判定永不执行 -> 用户侧仍是"卡在思考中"。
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
        val restartOut = ArrayList<String>()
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
        // 再被转成 RetryableException 静默重连一次 => 用户侧实测 120s+ 无任何提示, 这才是"卡住"的真身。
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
                android.util.Log.w("Nyral", "看门狗命中 stage=$stage idle=${idleMs}ms total=${totalMs}ms gotProgress=$hasProgress")
                LogStore.w(LogStore.MAIN, "上游卡死(看门狗) stage=$stage idle=${idleMs / 1000}s total=${totalMs / 1000}s")
                cancelReason = CancelReason.STALL_TIMEOUT
                cancelRequested = true
                // cancel() 会关掉底层连接并让阻塞中的 read 立刻抛错, 再异步 close 流兜底。
                try { call.cancel() } catch (_: Throwable) {}
                Thread { try { reader?.close() } catch (_: Throwable) {} }.start()
                return@Thread
            }
        }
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
                markToolsUnsupported()
                android.util.Log.w("Nyral", "provider 不支持 tools, 降级文本协议: ${err.take(200)}")
                throw NoToolsException("PROVIDER_NO_TOOLS")
            }
            // 视频直发被拒(2026-10-26): 请求里带 video_url 且 4xx -> 记下该 provider|model 组合,
            // 立即重跑; 重跑时附件改发索引卡, 由 AI 调 file_export 导出(附件已落库, 不丢内容)
            if (code in 400..499 && hasVideoPart(messages)) {
                videoDirectDisabledKey = ApiConfig.providerId() + "|" + ApiConfig.model()
                android.util.Log.w("Nyral", "video_url 直发被拒($code), 降级抽帧: ${err.take(200)}")
                throw VideoDirectRejectedException("VIDEO_DIRECT_REJECTED")
            }
            // 音频直发被拒(2026-10-26): 请求里带 input_audio 且 4xx -> 记组合, 重跑改走 audio_read 索引卡
            if (code in 400..499 && hasAudioPart(messages)) {
                audioDirectDisabledKey = ApiConfig.providerId() + "|" + ApiConfig.model()
                android.util.Log.w("Nyral", "input_audio 直发被拒($code), 降级 audio_read: ${err.take(200)}")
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
        val sanitizer = StreamSanitizer(useTools) { d ->
            when (d) {
                is Delta.Content -> {
                    emitDelta(cb, d.text)
                    accumulated.append(d.text)
                }
                is Delta.ToolCall -> {
                    if (mode == MODE_THINKING) { mode = MODE_NONE; cb.onThinkingEnd() }
                    toolCalls.add(d.name to d.args)
                    toolCallIds.add("san_${toolCalls.size}")
                    android.util.Log.w("Nyral", "净化器解析出工具调用: ${d.name} argsLen=${d.args.length}")
                }
                is Delta.LeakDropped -> {
                    sanitizeDroppedLeak = true
                    android.util.Log.w("Nyral", "净化器丢弃泄漏块(${d.reason}): " + d.raw.take(120))
                }
                is Delta.NeedRetry -> {
                    sanitizeNeedRetry = true
                    android.util.Log.w("Nyral", "净化器判定泄漏块截断需重试: " + d.reason)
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
                android.util.Log.e("Nyral", "sanitizer feed failed: $t")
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
            if (cancelRequested) throw CancelWithPartial(accumulated.toString())
            val rd = reader ?: break
            val line = rd.readLine()
            if (line == null) { eofAborted = true; break }
            android.util.Log.v("Nyral", "SSE chunk len=${line.length}")
            // 上游存活探测(2026-11-15): 心跳/空帧/role-only 帧同样有字节, readTimeout 永不触发,
            // 旧实现会无限停在"思考中"。此处对每条收到的行做三道闸判定, 命中即保留 partial 收口。
            run {
                val now = System.currentTimeMillis()
                val totalMs = now - streamStartedAt
                val idleMs = now - lastProgressAt
                when (probeVerdict(totalMs, idleMs, gotAnyProgress, tuneFirstContentMs, tuneStallMs, tuneMaxStreamMs)) {
                    ProbeVerdict.TOTAL_DURATION_EXCEEDED -> {
                        android.util.Log.w("Nyral", "stream 单轮总时长超限 ${totalMs}ms(上限 ${tuneMaxStreamMs}ms), 保留 partial 收口")
                        cancelReason = CancelReason.STALL_TIMEOUT
                        cancelRequested = true
                        throw StallTimeoutException(stallPartial(), "TOTAL_DURATION")
                    }
                    ProbeVerdict.FIRST_CONTENT_TIMEOUT, ProbeVerdict.NO_PROGRESS_TIMEOUT -> {
                        val stage = if (gotAnyProgress) "NO_PROGRESS" else "NO_FIRST_CONTENT"
                        val limit = if (gotAnyProgress) tuneStallMs else tuneFirstContentMs
                        android.util.Log.w("Nyral", "stream 上游卡死 stage=$stage idle=${idleMs}ms limit=${limit}ms")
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
                // 原生 function calling: delta.tool_calls 增量(分片 arguments)
                if (delta != null && !delta.isNull("tool_calls")) {
                    markProgress()
                    val calls = delta.getJSONArray("tool_calls")
                    for (i in 0 until calls.length()) {
                        val c = calls.getJSONObject(i)
                        val idx = c.optInt("index", i)
                        val fn = c.optJSONObject("function")
                        nativeAcc.onDelta(
                            idx,
                            if (c.isNull("id")) null else c.optString("id"),
                            if (fn == null || fn.isNull("name")) null else fn.optString("name"),
                            if (fn == null || fn.isNull("arguments")) null else fn.optString("arguments"),
                        )
                    }
                    // 命中 tool_calls 增量即说明思考终结
                    if (mode == MODE_THINKING) { mode = MODE_NONE; cb.onThinkingEnd() }
                    // P2-1(2026-11-07): 模型可能把长文整段塞进写操作参数(如 artifact_save 的 content),
                    // 该阶段既无思考也无正文增量, 用户侧等同"点了没反应"。此处按字节/时间节流上报进度。
                    val totalPending = nativeAcc.totalArgBytes()
                    if (pendingGate.shouldReport(totalPending, System.currentTimeMillis())) {
                        cb.onToolPending(nativeAcc.firstNonBlankName(), totalPending)
                    }
                    continue
                }
                // 推理模型(如小米MiMo): 思考内容在 reasoning_content, 正文在 content
                val rText = if (delta != null && !delta.isNull("reasoning_content")) delta.optString("reasoning_content") else ""
                if (rText.isNotEmpty()) {
                    android.util.Log.d("Nyral", "SSE-THINK reasoning_content len=" + rText.length)
                    if (mode != MODE_THINKING) {
                        mode = MODE_THINKING
                        cb.onThinkingStart()
                    }
                    markProgress()
                    cb.onThinkingDelta(rText)
                    // 2026-11-09 修复: 同帧 reasoning_content 与 content 并存时, 原实现 continue 直接跳过正文分支
                    // (NVIDIA nemotron 等模型首帧常同时给思考尾巴+正文开头), 导致每次回答首字被吞
                }
                val text = if (delta != null && !delta.isNull("content")) delta.optString("content") else ""
                if (text.isEmpty()) continue
                markProgress()
                android.util.Log.d("Nyral", "SSE-CONTENT len=" + text.length + " head=" + text.take(60).replace("\n", " "))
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
                        val stop = processRow(row, mode, cb, { m -> mode = m }, answerGate, restartOut) { s -> sink(s) }
                        if (stop != null) {
                            // 原生名称归一: 文本协议也可能输出带引号/引用的工具名
                            toolCalls.add(stop)
                            toolCallIds.add("txt_${toolCalls.size}")
                        }
                        if (restartOut.isNotEmpty() || toolCalls.isNotEmpty()) break
                    } else {
                        // 原生 tools 模式: 正文逐行喂净化器, 泄漏块由状态机跨行吞掉并回填调用
                        if (row.startsWith("思考:") || row.startsWith("思考：")) {
                            android.util.Log.d("Nyral", "SSE-THINK text-protocol prefix row")
                            // 思考->工具间隙空气泡修复(09-25): 原生 tools 模式兼容 content 通道的 思考:/答案: 前缀行,
                            // 前缀行识别进 thinking 通道不再当正文渲染(否则收尾剥离前缀 -> 文字变空 -> 空气泡)
                            if (mode != MODE_THINKING) {
                                mode = MODE_THINKING
                                cb.onThinkingStart()
                            }
                            val thinkBody = row.substring(3).trim()
                            if (thinkBody.isNotEmpty()) cb.onThinkingDelta(thinkBody)
                            continue
                        }
                        if (row.startsWith("答案:") || row.startsWith("答案：")) {
                            if (mode == MODE_THINKING) cb.onThinkingEnd()
                            mode = MODE_CONTENT
                            val t = row.substring(3).trim()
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
                if (restartOut.isNotEmpty()) break
                // 文本协议或 DSML 拦截: 已解析出工具调用即尽早打断剩余流
                // (DSML 泄漏时 finish_reason=stop, 不能依赖 finishedByToolCalls 判定)
                if (toolCalls.isNotEmpty()) break
            }
            if (!useTools && (toolCalls.isNotEmpty() || restartOut.isNotEmpty())) break
            if (useTools && finishedByToolCalls && nativeAcc.isNotEmpty()) break
        }
        } catch (e: SocketException) {
            aborted = true
            android.util.Log.w("Nyral", "SSE connection aborted: ${e.message}")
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
            android.util.Log.w("Nyral", "SSE read error: ${e.message}")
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
            android.util.Log.w("Nyral", "SSE EOF without [DONE] (connection closed by server/gateway)")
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
                    val stop = processRow(tail.trimEnd(), mode, cb, { m -> mode = m }, answerGate, restartOut) { s -> sink(s) }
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
        android.util.Log.i("Nyral", "EOF lineBuf=[$lineBuf] mode=$mode nativeAcc=${nativeAcc.size()} toolCalls=${toolCalls.size} aborted=$aborted")
        // 批次 C(2026-11-19): EOF 收口统一交给净化器。
        // 原「末尾残余直吐正文」与四段 XML/DSML/xmlLeakBuf 缓冲残留解析全部删除:
        // 半截块由 flushEof 判 NeedRetry, 完整块在 feed 阶段已解析成 ToolCall 回填, 残余正文由净化器吐 Content。
        if (lineBuf.isNotEmpty()) {
            val tail = lineBuf.toString()
            lineBuf.setLength(0)
            if (useTools) {
                sink(tail)
            } else {
                val stop = processRow(tail.trimEnd(), mode, cb, { m -> mode = m }, answerGate, restartOut) { s -> sink(s) }
                if (stop != null) {
                    toolCalls.add(stop)
                    toolCallIds.add("txt_${toolCalls.size}")
                }
            }
        }
        try { sanitizer.flushEof() } catch (t: Throwable) {
            try { android.util.Log.e("Nyral", "sanitizer flushEof failed: $t") } catch (_: Throwable) {}
        }
        // 泄漏重试(批次 C 口径): 原生模式整轮只吐泄漏块、既无正文也无调用
        // -> 模型输出格式抽风(deepseek-flash 偶发), 抛重试让上层自动重连碰原生 tool_calls
        val noToolOutput = useTools && noCalls(toolCalls, nativeAcc)
        if (noToolOutput && accumulated.isBlank() && (sanitizeDroppedLeak || sanitizeNeedRetry)) {
            android.util.Log.w("Nyral", "模型输出工具调用格式异常(净化器吞块未解析出调用), 触发自动重试")
            throw RetryableException("模型输出工具调用格式异常，自动重试")
        }
        // 原生 tool_calls: 流结束把累积结果转出(即使 finish_reason 未明确 tool_calls)
        // 缺陷1(2026-11-07): 必须区分"正常收尾"与"断连截断"。只有收到 finish_reason 或 [DONE] 才算完整;
        // 否则(readLine 返回 null 的 EOF / 网关掐断) arguments 可能停在半句, 整轮丢弃,
        // 绝不把截断参数当完整参数执行(此前 {"expr": "1 这类残片会被真的算一遍并落盘)。
        if (useTools && nativeAcc.isNotEmpty()) {
            if (!seenDone && !sawFinishReason) {
                android.util.Log.w("Nyral", "流未完整结束(DONE/finish_reason 均缺, eofAborted=$eofAborted)，丢弃原生工具调用 ${nativeAcc.size()} 个 name=${nativeAcc.firstNonBlankName()} argsLen=${nativeAcc.totalArgBytes()}")
                nativeAcc.clear()
            } else {
                for (nc in nativeAcc.drain()) {
                    toolCalls.add(nc.name to nc.args)
                    toolCallIds.add(nc.id)
                }
            }
        }
        android.util.Log.v("Nyral", "streamOnce done accLen=${accumulated.length} toolCalls=$toolCalls")
        // 思考段自然结束
        if (toolCalls.isEmpty() && mode == MODE_THINKING) cb.onThinkingEnd()
        // token 统计
        val promptTokens = if (usedPrompt > 0) usedPrompt else promptEst.toLong()
        val completionTokens = if (usedCompletion > 0) usedCompletion else accumulated.length / 3L
        TokenStore.record(context, promptTokens.toInt().coerceAtLeast(0), completionTokens.toInt().coerceAtLeast(0))
        } catch (e: IOException) {
            // 看门狗已判定上游卡死(覆盖 建连 / 等响应头 / 读流 任一段): 直接按停滞收口, 不再转可重试,
            // 否则会被静默重连吞掉: 再等一轮 60s、用户侧仍无任何提示(2026-11-15 实测 120s+ 不收口)
            if (cancelReason == CancelReason.STALL_TIMEOUT) {
                android.util.Log.w("Nyral", "SSE watchdog 收口 err=${e.message} accLen=${accumulated.length}")
                throw StallTimeoutException(stallPartial(), "WATCHDOG")
            }
            val emsg = (e.message ?: "").lowercase()
            val connectPhase = emsg.contains("connect timed out") || emsg.contains("failed to connect") ||
                emsg.contains("network is unreachable") || emsg.contains("econnrefused") ||
                emsg.contains("host is unresolved")
            // 首内容前 / 已出内容后 readTimeout 命中: 上游静默(零字节或不回包), 明确报"上游超时未响应"
            if (!connectPhase && e is java.net.SocketTimeoutException) {
                val stage = if (gotProgressRef.get()) "NO_PROGRESS" else "NO_FIRST_CONTENT"
                android.util.Log.w("Nyral", "SSE 读超时收口 stage=$stage err=${e.message} accLen=${accumulated.length}")
                LogStore.w(LogStore.MAIN, "上游卡死(读超时) stage=$stage accLen=${accumulated.length}")
                cancelReason = CancelReason.STALL_TIMEOUT
                throw StallTimeoutException(stallPartial(), stage)
            }
            // 连接阶段失败(网络不可达/DNS/连接超时): 与读取阶段中断同等对待, 转可重试
            android.util.Log.w("Nyral", "SSE connect failed: ${e.message}")
            throw RetryableException("模型连接失败(网络不可达): ${e.message}")
        } finally {
            watchdogLive.set(false)
            stallWatchdog?.interrupt()
            stallWatchdog = null
            try { reader?.close() } catch (_: Throwable) {}
            try { streamResp?.close() } catch (_: Throwable) {}
            try { call.cancel() } catch (_: Throwable) {}
            activeCall = null
            activeCalls.clear()
        }
        return StreamResult(accumulated.toString(), toolCalls, restartOut.firstOrNull(), toolCallIds, dsmlRaw,
            interrupted = interruptedOut)
    }

internal class RetryableException(msg: String) : RuntimeException(msg)

internal class NoToolsException(msg: String) : RuntimeException(msg)

internal class VideoDirectRejectedException(msg: String) : RuntimeException(msg)

@Volatile internal var videoDirectDisabledKey: String? = null

@Volatile internal var audioDirectDisabledKey: String? = null

internal const val DIRECT_VIDEO_MARK = "已直发原视频可直接观看"

internal val toolRegistry = listOf(
    LocalEngine.ToolSpec("web", "联网三合一(2026-11-11 合并 web_search/web_fetch/web_download): action=search 后台静默联网搜索(Bing), 结果仅供AI参考阅读, 用户看不到页面(用户想看搜索结果页/网页请改用 browser(action=open)); action=fetch 抓取网页并提取正文文本, site_auth.json 已配置该域名 Cookie 会自动注入; action=download 下载网页/文件并保存到手机工作目录 下载/ 子目录, 返回\"下载成功\"即表示已落盘, 直接向用户报告结果, 不要再调 workdir 重复验证。三级搜索策略(重要): 1) 一般搜索默认先用 web(action=search) 后台静默快查(不打断用户界面), 拿到标题+摘要直接汇报, 用户没要求看页面就不要开浏览器展示页; 2) 仅当用户明确要「看页面/看结果页/进某站」, 或 web(action=search) 无有效结果、需要登录态、卡验证码/登录墙时, 才升级调用 browser(action=open) 打开全屏浏览器页(用户可见); 3) 浏览器页内遇到验证码/登录墙: 不要硬点, 停下提示用户点底部「接管」按钮手动完成(输验证码/登录), 用户再点「交还 AI」后你可继续 browser 的 scan/click/type 等操作; 用户登录成功后调用 browser(action=save_cookies) 把该站点登录 Cookie 存入 site_auth.json, 此后 web(action=fetch/download) 静默抓取自动带登录态, 无需再开浏览器", "JSON: {\"action\":\"search|fetch|download\",\"q\":\"搜索关键词(action=search)\",\"url\":\"https://...(action=fetch|download)\",\"max_results\":5,\"max_chars\":3000,\"name\":\"可选文件名(action=download)\"}"),
    LocalEngine.ToolSpec("browser", "全屏浏览器控制(在用户手机上打开可见浏览器页): action=open 打开URL/搜索词(用户要求搜索/查资料/看网页时优先用), scan 读可操作元素清单(带索引), text 读整页文字, scroll 滚动(delta 像素正下负上), click 点击第N元素(index), type 向输入框输入文本(index+text), upload 上传工作目录文件到文件选择框(index+local), clear_cache 清缓存刷新(full=true 连登录Cookie一起清), save_cookies 把当前登录Cookie存入site_auth(site 可选域名)。页面遇验证码/登录墙时提示用户点\"接管\"手动完成。", "JSON: {\"action\":\"open|scan|text|scroll|click|type|upload|clear_cache|save_cookies\",...}"),
    LocalEngine.ToolSpec("app", "第三方App控制(需先授权无障碍): action=scan 扫描当前屏幕可操作元素清单(带索引, 空树返回EMPTY_TREE标记), click 点击第N元素(index), text 向输入框输入文本(index+text), tap 坐标注入点击(x+y, 视觉兜底用), screenshot 截当前屏保存工作目录返回路径(视觉兜底用), back 模拟返回键, home 回桌面, launch 按包名启动App(pkg), installed 列出已安装第三方应用", "JSON: {\"action\":\"scan|click|text|tap|screenshot|back|home|launch|installed\",...}"),
    LocalEngine.ToolSpec("workdir", "手机工作目录(Download/Nyral_work)文件操作: action=list 列文件, read 读文本文件(name), write 写文件(name+content, 同名覆盖, name 必须带真实扩展名如 早报.md, 不要额外再叠加 .txt), grep 全文搜索(kw, 可选ext扩展名过滤/case大小写), head 读前N行或N字符(name+lines或chars), stats 统计概览", "JSON: {\"action\":\"list|read|write|grep|head|stats\",...}"),
    LocalEngine.ToolSpec("file",
        "远端文件操作(SSH连接): action=list 列目录(conn+path), read 读文件(conn+path+lines+offset+grep 可选, " +
            "大文件先 grep 定位再按 offset 取片), info 查看文件详情(conn+path), " +
            "write 写/追加文件(conn+path+content+append), upload SFTP上传(conn+local+remote), " +
            "download SFTP下载(conn+remote+local可选), ls SFTP列目录(conn+path)",
        "JSON: {\"action\":\"list|read|info|write|upload|download|ls\",\"conn\":\"连接名\",...}"),
    LocalEngine.ToolSpec("site_auth", "管理站点登录凭据(存 site_auth.json, 供 web(action=fetch/download) 自动注入 Cookie)", "JSON: {\"action\":\"list\"} 或 {\"action\":\"set\",\"site\":\"域名\",\"cookie\":\"完整Cookie字符串\"} 或 {\"action\":\"del\",\"site\":\"域名\"}"),
    LocalEngine.ToolSpec("linux_exec",
        "本机 Linux 沙盒执行命令(proot + Alpine, 毫秒级启动, 不需要任何 SSH)。" +
            "用于一次性小活 —— 装包(apk add / npm i / pip install, 联网已通)、写脚本、抓数据、转格式、跑临时服务。" +
            "每次调用起独立进程, shell 变量不保留, 但文件持久(装在 /usr 下的东西下次还在); " +
            "工作区 /workspace 与 App 私有目录互通, 放这里的东西能跨次使用、也能被 file 工具读到。" +
            "常驻服务、需要公网 IP、需要与生产环境一致的长任务不要用它, 走 ssh_run",
        "JSON: {\"command\":\"shell 命令(支持管道/重定向)\",\"timeout\":60}"),
    LocalEngine.ToolSpec("get_time", "获取当前日期时间", "无参数"),
    LocalEngine.ToolSpec("calc", "数学计算", "JSON: {\"expr\":\"表达式\"} 如 {\"expr\":\"17*23\"}"),
    LocalEngine.ToolSpec("read_file_audit", "只读审计: 查看附件删除历史(时间/落库文件名/大小/mime/是否AI产物/删除来源), 供AI排查被删文件; 仅文件管理器私有目录, 用户不可删", "JSON: {\"limit\":50}"),
    LocalEngine.ToolSpec("memory_search", "语义检索本地记忆", "JSON: {\"query\":\"查询内容\"}"),
    LocalEngine.ToolSpec("ssh_run",
        "SSH 动作工具(2026-11-11 吸收 ssh_config_add): action=exec 通过SSH在远程主机执行命令, " +
            "格式: 连接名:命令(连接名见下方可用SSH连接); 参数名 command, 与本机 sh_run(参数名 script)不同, 不要互相混用; " +
            "返回头带 exit/dur/行数/字节, 大输出默认只给摘要(头25+尾15行), 定位错误用 grep(关键字) 取命中行号, " +
            "读某段用 lines 参数传行区间(如 812-860), 不要整段读; 经跳板机(标注\"经跳板\")的连接只需指定连接名, " +
            "跳板自动处理, 不要自行添加跳板参数。action=add_config 新增/更新SSH连接配置(直接写入配置库, 写后即可用 exec 连接): " +
            "必填 name/host/user, 端口默认22, 同名 name 覆盖旧配置; 可选 password/privateKey/passphrase, " +
            "密码与私钥至少给其一(都没有时仅保存连接, 连接会因缺凭据失败); " +
            "跳板机可选 proxyHost/proxyPort(默认22)/proxyUser/proxyPassword/proxyPrivateKey/proxyPassphrase",
        "JSON: {\"action\":\"exec|add_config\",\"conn\":\"连接名\",\"command\":\"命令\"," +
            "\"name\":\"连接名\",\"host\":\"主机\",\"port\":22,\"user\":\"用户\"}"),
    LocalEngine.ToolSpec("js_run", "应用内就地执行 JS 脚本(纯计算/逻辑/数据操作, 无文件/网络权限, 断网可用不依赖服务器)", "JSON: {\"code\":\"要执行的JS脚本\",\"timeoutMs\":8000}"),
    LocalEngine.ToolSpec("sh_run", "本机系统级执行 Shell 脚本(就地, 断网可用): 设备已 root 则 su -c 提权执行, 未 root 降级普通 sh 执行; 危险命令(rm -rf / /mkfs/dd 写设备/重启等)自动整脚本拦截; 返回 exit code + 输出(超2万字符截断)。用于清目录/查系统/禁自启/冻结App等系统级操作", "JSON: {\"script\":\"脚本内容\",\"timeout_ms\":15000} 参数名是 script(传 command/cmd 也会被自动兼容)。本工具在手机本机就地执行, 不需要任何 SSH 连接, 与远端 ssh_run 完全不同"),
    LocalEngine.ToolSpec("ask_user", "当用户指令模糊/多义/缺关键信息、无法可靠推断时, 向用户当面澄清: 在手机弹原生选择框, 列出候选选项让用户点选(可选自定义输入)。用户的选择会作为本工具结果返回, 据此继续。仅在确实拿不准时才调用, 不要滥用", "JSON: {\"question\":\"要确认的问题\",\"options\":[\"选项1\",\"选项2\"],\"allow_custom\":true}"),
    LocalEngine.ToolSpec("tool_detail", "查询未在回调列表中列出的工具的完整规格(描述+参数格式)并临时激活; 激活后该工具会加入本轮回调列表, 可直接 function calling 调用。当你想用 system 索引里看到但不在回调列表中的工具时, 先调本工具获取规格。", "JSON: {\"name\":\"工具名\"}"),
    LocalEngine.ToolSpec("attach_read", "分块读取对话中收到的落库附件的文本内容(2026-10-26 扩展): 支持 *.txt 等纯文本, 也支持 Word(docx)/Excel(xlsx)/PPT(pptx)/压缩包(zip/7z/rar/gz) 自动提取文本; PDF 请用 pdf_page。参数 {name: 附件文件名或 att:// 引用, offset: 起始字符偏移(默认0), limit: 本次最多返回字符数(默认4000, 最大50000)}。超大附件按需分段读, 禁止一次读全文; 读完后如需继续传 offset=上次offset+已读长度。", "JSON: {\"name\":\"附件文件名\",\"offset\":0,\"limit\":4000}"),
    LocalEngine.ToolSpec("pdf_page", "从已落盘附件PDF按需读取指定页(按需翻页): 参数 {name: 附件文件名或 att:// 引用, page: 页码从1开始, mode: \"image\"渲染该页为图片注入对话(默认, 适合支持识图的模型) | \"text\"返回该页文字(适合无识图能力模型, 扫描件无文本层时会明确告知)}。PDF 附件发送时已落私有附件库, 首轮仅预览前几页; 需要看任意页(如用户指定页码)时调用, 按自身识图能力自行选择 mode", "JSON: {\"name\":\"att://xxx.pdf\",\"page\":89,\"mode\":\"text\"}"),
    LocalEngine.ToolSpec("image_view", "从已落库附件图片按需注入查看: 参数 {name: 附件文件名或 att:// 引用}。识图模型注意: 当前消息里的图片已直接内联可见, 无需调用本工具; 本工具主要用于查看历史消息中的旧图片(历史仅存 att:// 引用不发字节)。注入后图片仅供识图模型参考。", "JSON: {\"name\":\"att://xxx.jpg\"}"),
    LocalEngine.ToolSpec("audio_read", "从已落库附件音频按需注入听取(供支持音频输入的模型): 参数 {name: 附件文件名或 att:// 引用}。音频模型注意: 当前消息里的小音频(≤10MB 且 ≤120s)已直接内联可听, 无需调用; 本工具主要用于听取历史消息中的旧音频、超限大音频或直发被拒后的音频。不支持音频输入的模型不要调用, 应提示用户 file_export 导出。", "JSON: {\"name\":\"att://xxx.mp3\"}"),
    LocalEngine.ToolSpec("file_export", "导出私有附件库文件到公共工作目录(Download/Nyral_work), 供用户直接查看/使用: 参数 {name: 附件文件名或 att:// 引用}。附件默认私有(用户看不到), 显式导出是唯一公开途径; 用户明确要求把附件/帧图放到下载目录或交付给自己时, 必须调用本工具导出, 并在导出成功后向用户回报导出文件的完整路径", "JSON: {\"name\":\"att://xxx.mp4\"}"),
    LocalEngine.ToolSpec("security_set", "安全管理开关(2026-10-30 收紧): 模型侧仅保留 ssh_trust —— 信任待确认的SSH主机密钥。危险门禁三档(danger_mode)与 root 自动补权(root_auto_grant)已从模型侧收回: 调用这些参数会被直接拒绝, 只能由用户在 设置 → 安全中心 手动修改; 用户提出关/改门禁时应引导其自行前往该页面, 不要代为操作", "JSON: {\"ssh_trust\":\"连接名\"}"),
    LocalEngine.ToolSpec("write_clipboard", "把文本写入手机系统剪贴板(零权限, 无自动化特征), 供用户切换到其他应用后长按粘贴使用。当用户需要把内容(AI生成的文案/代码/文本)搬到其他App(抖音/B站/微信/网页输入框等)时调用, 调用后明确告知用户\"内容已复制, 去目标应用长按粘贴\"", "JSON: {\"text\":\"要复制到剪贴板的完整文本\"}"),
    LocalEngine.ToolSpec("artifact", "产物登记通道(2026-11-11 合并 artifact_save/artifact_save_bin; 2026-11-19 增加 kind=file): kind=text 交付纯文本成品(代码/HTML/SVG/Markdown/PDF源码), kind=binary 交付二进制成品(图片/音频/压缩包, data 为 Base64, 上限跟随设置里的上传上限, 默认 20MB), kind=file 直接把设备本地已存在的文件登记为成品(path 传绝对路径, 不占上下文, 视频/大图/PDF/音频优先用这个)。成品全文/字节不要贴在回复里。必须调用场景: 用户要完整代码文件/可运行的HTML网页/成品文档/SVG, 或连续代码超过30行, 或要求保存/导出/交付文件, 或要你把已下载/已生成到手机里的文件发给他。不要滥用: 简短代码片段/解释性示例/纯思路讨论不登记。content/data/path 三选一(kind=text 用 content, kind=binary 用 data, kind=file 用 path); content 必须是产物文件本身正文, 不要把工具调用指令/JSON包装/解释文字混进 content。同名再登记自动覆盖升版, 历史卡片展示最新版。登记成功后必须立即在回复中单独一行原样输出 [产物:文件名](att://返回的引用) 展示卡片, 不要重复贴全文, 也不要改成让用户去文件管理器找路径", "JSON: {\"name\":\"产物文件名(带扩展名)\",\"kind\":\"text|binary|file\",\"content\":\"kind=text 的正文\",\"data\":\"kind=binary 的Base64\",\"path\":\"kind=file 的本地绝对路径\"}"),
LocalEngine.ToolSpec("timer_task_create", "创建定时岗位任务(2026-10-14 严格key校验): 用户要求\"定时/每天/循环/自动执行某任务\"时调用, 需用户当面确认才生效。参数: name 任务名, goal 任务目标(要 AI 做什么), cron 触发时间(格式 \"每天 HH:mm\" 如 \"每天 09:00\"), allow_tools 危险工具授权清单(数组, 每项 {\"key\":工具key,\"reason\":具体用途})。硬性要求: 1) 先分析 goal 判断完成任务真正需要哪些危险工具, 只申请必需项, 严禁过度打包; 2) 每个授权项必须写清具体用途 reason(如 workdir:write -> \"写入早报文件 Download/Nyral_work/xxx.txt\"), 禁止空话(如\"需要执行命令\"); 3) 用户批准后任务才创建并预授权, 拒绝则零残留; 4) 任务执行后若发现还需其它工具, 不要直接静默使用, 返回提示用户补充授权。", "JSON: {\"name\":\"每日早报\",\"goal\":\"每天早上整理新闻早报\",\"cron\":\"每天 09:00\",\"allow_tools\":[{\"key\":\"workdir:write\",\"reason\":\"把整理好的早报写入工作目录 Download/Nyral_work/morning_report.txt\"}]}"),
    LocalEngine.ToolSpec("gen_image", "AI 生图(2026-11-04, 成本门禁, 多厂商契约驱动): 根据画面描述生成图片, 产物自动落盘并作为图片卡片回显。当前可用厂商、模型与额度元信息由本机配置动态注入。用户明确要求\"画一张/生成图片/配图/封面/示意图/插图\"时调用; 每次调用需用户确认, 且受月度限额保护。", "JSON: {\"prompt\":\"画面描述(必填, 尽量详细: 主体/风格/构图/光线)\",\"size\":\"图片尺寸(默认 1024*1024, 长*宽)\",\"n\":\"本次生成张数 1~4(默认 1, 计入月度限额)\",\"provider\":\"可选: 指定厂商显示名(如 通义万相/腾讯混元), 不填走默认\"}")
)

@Suppress("UnusedPrivateProperty") // 跨文件被 LocalEngineTools 使用
internal val toolIndex: Map<String, String> = mapOf(
    "web" to "联网三合一: search 后台静默联网检索, fetch 抓网页正文, download 下载文件到工作目录",
    "browser" to "全屏浏览器控制(用户可见): open 打开网页/搜索词, scan 扫元素, text 读文字, scroll 滚动, click 点击, type 输入, upload 上传文件, clear_cache 清缓存, save_cookies 存登录Cookie",
    "app" to "第三方App控制: scan 扫屏幕元素(空树EMPTY_TREE), click 点击, text 输入, tap 坐标点击(x+y), screenshot 截图, back 返回, home 桌面, launch 启动App, installed 查已装",
    "workdir" to "手机工作目录文件: list 列文件, read 读, write 写, grep 搜索, head 读前N行, stats 统计",
    "file" to "远端文件(SSH): list 列目录, read 读, info 详情, write 写, upload 上传, download 下载, ls 列目录",
    "site_auth" to "管理站点登录 Cookie(site_auth.json)",
    "get_time" to "获取当前日期时间",
    "linux_exec" to "本机 Linux 沙盒执行命令(proot+Alpine): 装包/写脚本/抓数据, 不需要SSH",
    "linux_env" to "本机 Linux 沙盒环境: status 查看 / reset 重建",
    "calc" to "数学计算",
    "memory_search" to "语义检索本地记忆",
    "read_file_audit" to "只读: 附件删除审计历史(时间/落库名/大小/mime/是否AI产物/来源), 排查被删文件",
    "ssh_run" to "SSH 远程执行命令",
    "artifact" to "产物登记: kind=text 文本成品 / kind=binary 二进制成品, 以卡片交付用户",
    "js_run" to "应用内就地执行 JS 脚本(纯计算/逻辑/数据操作, 断网可用)",
    "sh_run" to "本机系统级执行 Shell 脚本(root 自动 su 提权, 危险命令拦截)",
    "ask_user" to "需求模糊/多义/缺关键信息时弹窗向用户澄清(候选选项+可选自定义输入), 用户选择作为结果返回",
    "tool_detail" to "查询未列出工具的完整规格并激活(激活后可直接调用)",
    "security_set" to "信任SSH主机密钥(ssh_trust); 门禁档位/root补权仅用户UI可改, 模型调用会被拒绝",
    "timer_task_create" to "创建定时岗位任务(name/goal/cron + 危险工具授权清单[每项必须给具体用途]), 需用户确认, 拒绝零残留",
    "gen_image" to "AI 生图(多厂商契约驱动, 按张计费, 每次需确认+月度限额): 根据画面描述生成图片并落盘回显"
)

internal const val TOOL_DETAIL = "tool_detail"

internal const val BUILTIN_TOP_N = 13   // 内置工具常驻数(含 tool_detail 本身); 白名单12 + tool_detail = 13, 冷门工具走 tool_detail 按需激活

internal const val MCP_TOP_N = 4        // MCP 工具按热度常驻数

internal val TOOL_WHITELIST = setOf(
    "browser", "app", "workdir", "file", "web", "ssh_run", "memory_search",
    "sh_run", "js_run", "ask_user", "attach_read", "artifact"
)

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
    val restartWith: String? = null,
    /** 与 toolCalls 按序一一对应的 tool_call_id(并行同名工具各自独立) */
    val toolCallIds: List<String> = emptyList(),
    /** 非 null 表示本轮工具调用来自 DSML 泄漏拦截(content 通道文本解析), 回填需走文本链 */
    val dsmlRaw: String? = null,
    /** 流被中断(连接断开/EOF)但已有部分输出: 主循环据此续跑重连 */
    val interrupted: Boolean = false
) {
    fun idAt(idx: Int): String? = toolCallIds.getOrNull(idx)
}

data class ToolSpec(val name: String, val desc: String, val params: String, val zone: Int = -1)

internal const val MODE_NONE = 0

internal const val MODE_THINKING = 1

internal const val MODE_CONTENT = 2

internal val LEGACY_TOOL_ACTION: Map<String, Pair<String, String>> = ToolExecutor.LEGACY_TOOL_ACTION
}
