package io.github.aixtin.nyral

import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.github.aixtin.nyral.app.updateInputMode
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.appendContent
import io.github.aixtin.nyral.chat.appendThinking
import io.github.aixtin.nyral.chat.collapseThinking
import io.github.aixtin.nyral.chat.contentSnapshot
import io.github.aixtin.nyral.chat.createStreamingBox
import io.github.aixtin.nyral.chat.finishContent
import io.github.aixtin.nyral.chat.forceFinishTypewriter
import io.github.aixtin.nyral.chat.hasActiveTypewriter
import io.github.aixtin.nyral.chat.missingTail
import io.github.aixtin.nyral.chat.setToolResult
import io.github.aixtin.nyral.chat.showError
import io.github.aixtin.nyral.chat.showLoading
import io.github.aixtin.nyral.chat.showThinking
import io.github.aixtin.nyral.chat.showTool
import io.github.aixtin.nyral.chat.showToolPending
import io.github.aixtin.nyral.chat.showToolProgress
import io.github.aixtin.nyral.chat.thinkingSnapshot
import io.github.aixtin.nyral.chat.timelineSnapshot
import io.github.aixtin.nyral.chat.toolsSnapshot
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.MemoryTools
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.tools.ToolExecutor
import io.github.aixtin.nyral.tools.ToolIntent
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.app.discardStreamingDraft
import io.github.aixtin.nyral.app.maybeSaveCurrent
import io.github.aixtin.nyral.app.syncStreamingDraft

/**
 * 流式 UI 桥: 从 ChatFlowController 抽出的"流式行创建 + LocalEngine 流式回调簇"。
 * 2026-10-03 行为等价搬迁, 不改任何逻辑。
 * 职责:
 *  - prepareStreamingRow: 创建 Streaming 占位行并挂载 AiBubbleHolder 气泡盒(须在 UI 协程中调用)
 *  - createCallback: 构造 LocalEngine.Callback(思考/工具/正文增量/收尾/错误全分支), epoch 用于代际校验;
 *    思考/正文增量走 16ms 合帧(2026-11-06), 收拢类事件(思考结束/工具/收尾/出错)先排空缓冲再继续
 * 回调内仍通过 activity. 访问宿主成员完成 UI 副作用与落库收尾。
 */
/** 合帧窗口(ms): 与屏幕刷新帧对齐, 高频 delta 的 UI 侧工作量按帧封顶 */
private const val FLUSH_FRAME_MS = 16L

internal class StreamUiBridge(
    private val activity: MainActivity,
    private val session: ChatSessionState,
    private val uiScope: CoroutineScope,
) {

    // ===== delta 合帧(2026-11-06): 思考/正文增量按 16ms 窗口合并后单次分发 =====
    // 高频流式下每 token 一次协程启动 + 重复 UI 副作用是弱机卡顿源; 引擎只写缓冲,
    // 主线程消费者每帧至多处理一次, token 率再高 UI 侧工作量也封顶(每秒至多 60 帧)。
    private val pendingThinking = StringBuilder()
    private val pendingContent = StringBuilder()
    private val bufLock = Any()
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var flushScheduled = false

    /** 取走并清空缓冲(思考, 正文) */
    private fun takeBuffers(): Pair<String?, String?> = synchronized(bufLock) {
        takeBuf(pendingThinking) to takeBuf(pendingContent)
    }

    private fun takeBuf(sb: StringBuilder): String? =
        if (sb.isEmpty()) null else sb.toString().also { sb.setLength(0) }

    /** 一批增量交给 holder: 正文掩码/阶段推进与旧逐 token 路径语义等价, 仅合并执行 */
    private fun dispatch(holder: AiBubbleHolder, think: String?, content: String?) {
        think?.let { holder.appendThinking(it) }
        if (content != null && !LocalEngine.cancelRequested) {
            val body = content
            // 正文块开始(首个 token): 阶段推进, 正文默认停滚(视口停留, 一键到底按钮接管)
            if (session.aiStage != ChatSessionState.AI_STAGE_CONTENT) {
                session.setAiStage(ChatSessionState.AI_STAGE_CONTENT)
                activity.updateJumpFab()
                activity.setAiTitleStage(activity.getString(R.string.ai_stage_output))   // 首个正文增量: 阶段标题切输出中
            }
            holder.appendContent(body)
            // 本轮对齐(2026-12-06 抄底): 每批增量后按唯一不变量对齐视口(不足一屏贴底跟随/满屏钉顶)
            activity.chatRec.post { activity.alignTurnToViewport() }
            // 正文阶段停滚: FAB 显隐随内容增长刷新(无滚动帧, onScrolled 兜底覆盖不到)
            if (session.aiStage == ChatSessionState.AI_STAGE_CONTENT) {
                activity.updateJumpFab()
            }
        }
        // 2026-11-06: 思考/正文任一增量后把 holder 快照同步进 messages 草稿条(纯内存, 500ms 节流)
        activity.syncStreamingDraft(holder)
    }

    private fun scheduleFlush(epoch: Long, holder: AiBubbleHolder) {
        if (flushScheduled) return
        flushScheduled = true
        uiHandler.postDelayed({
            flushScheduled = false
            if (!session.isCurrent(epoch)) return@postDelayed   // 迟到帧: 缓冲随 take 原地丢弃
            val (t, c) = takeBuffers()
            dispatch(holder, t, c)
        }, FLUSH_FRAME_MS)
    }

    /** 收拢类事件(思考结束/工具/收尾/出错)先于 16ms 帧到达时, 主线程内先排空缓冲再继续,
     *  思考尾巴字数/正文增量不丢不迟到 */
    private fun drain(holder: AiBubbleHolder, epoch: Long) {
        val (t, c) = takeBuffers()
        if (!session.isCurrent(epoch)) return
        dispatch(holder, t, c)
    }
    /** 创建流式占位行: 新增 Streaming 占位行(回收传送带末位), AiBubbleHolder 气泡盒挂到该行 item 容器 */
    fun prepareStreamingRow(holder: AiBubbleHolder) {
        activity.setAiTitleStage(activity.getString(R.string.ai_stage_connecting))   // 微信式阶段标题: 请求发出=连接中
        // 流式行: 新增 Streaming 占位行(回收传送带末位), AiBubbleHolder 气泡盒挂到该行 item 容器
        // 换布(2026-12-01): 流式行预占真实行号(与收尾静态 AiRich 同 id)——
        // 回复将落在本轮草稿位(messages.size), 收尾原地转正走同 id 变更, 不再拆行重建
        val row = ChatRow.Streaming(activity.sessionBaseSeq + activity.messages.size.toLong(), holder)
        holder.rowSeq = row.id
        session.attachStreaming(row)
        activity.chatAdapter.add(row) { activity.chatRec.post { activity.alignTurnToViewport() } }
        val box = holder.createStreamingBox()
        row.bubbleBox = box
        activity.chatAdapter.attachStreaming(activity.chatRows.size - 1)
        holder.showLoading()
    }

    /** 构造流式回调簇(思考/工具/正文/收尾/错误); epoch 用于代际校验 */
    fun createCallback(epoch: Long, holder: AiBubbleHolder): LocalEngine.Callback = object : LocalEngine.Callback {
            // 输出中阶段只报一次: 正文第一个 token 到达时切, 不随每个 token 刷岛
            @Volatile private var outputStageShown = false
            override fun onThinkingStart() {
                LogStore.i(LogStore.MAIN, "开始思考")
                activity.debugSseSink?.invoke("thinking_start", "")
                uiScope.launch {
                    if (!session.isCurrent(epoch)) return@launch
                    session.setAiStage(1)
                    activity.updateJumpFab()
                    activity.setAiTitleStage(activity.getString(R.string.ai_stage_thinking))   // 阶段标题: 思考中
                    TaskService.updateStage(activity, activity.getString(R.string.ts_stage_thinking))
                    holder.showThinking()
                }
            }
            override fun onThinkingDelta(text: String) {
                activity.debugSseSink?.invoke("thinking", text)
                synchronized(bufLock) { pendingThinking.append(text) }
                scheduleFlush(epoch, holder)
            }
            override fun onThinkingEnd() {
                activity.debugSseSink?.invoke("thinking_end", "")
                uiScope.launch {
                    if (!session.isCurrent(epoch)) return@launch
                    drain(holder, epoch)   // 先排空排队中的思考增量, 尾巴字数不丢
                    holder.collapseThinking()
                }
            }
            override fun onToolPending(name: String, bytes: Int) {
                // P2-1: 参数生成期进度, 只更新等待行文案, 不动时间线
                ChatProbe.onPending(name, bytes)
                activity.debugSseSink?.invoke("tool_pending", "$name|$bytes")
                uiScope.launch {
                    if (!session.isCurrent(epoch)) return@launch
                    holder.showToolPending(name, bytes)
                }
            }
            override fun onWaiting(elapsedSec: Int) {
                // 上游只发心跳/空帧时的进度提示(2026-11-15): 只进日志与 AI 终端,
                // 不写正文/思考区, 避免等待文案落库污染上下文
                LogStore.w(LogStore.MAIN, "上游静默等待 ${elapsedSec}s(已收字节但无有效增量)")
                activity.debugSseSink?.invoke("waiting", elapsedSec.toString())
            }
            override fun onTool(name: String, arg: String) {
                LogStore.i(LogStore.MAIN, "调用工具: $name")
                activity.debugSseSink?.invoke("tool", "$name|$arg")
                uiScope.launch {
                    if (!session.isCurrent(epoch)) return@launch
                    drain(holder, epoch)   // 工具收拢前先上屏排队中的思考/正文增量
                    session.setAiStage(2)
                    activity.updateJumpFab()
                    activity.setAiTitleStage(activity.getString(R.string.ai_stage_tool))   // 阶段标题: 调用工具中
                    outputStageShown = false
                    // 胶囊文案带意图标题+状态(2026-12-28): 切走也知道她在干哪一步
                    TaskService.updateStage(activity,
                        ToolIntent.displayTitle(name, arg) + " · " +
                            activity.getString(R.string.tool_running))
                    // 通知权限改到工具执行前阻塞问(ToolExecutor), 这里不再弹, 免得和抽屉撞车
                    holder.showTool(name, arg)
                    // 进入工具调用即表示本段思考已结束: 折叠思考区, 避免一直停在"思考中"
                    holder.collapseThinking()
                }
            }
            override fun onToolProgress(text: String) {
                // 下载速度那类一行进度: 只刷工具行状态位, 不写日志(每秒一条会淹了日志), 不落库
                activity.debugSseSink?.invoke("tool_progress", text)
                uiScope.launch { if (!session.isCurrent(epoch)) return@launch; holder.showToolProgress(text) }
            }
            override fun onToolResult(name: String, result: String) {
                LogStore.i(LogStore.MAIN, "工具结果: $name")
                activity.debugSseSink?.invoke("tool_result", "$name|$result")
                uiScope.launch { if (!session.isCurrent(epoch)) return@launch; holder.setToolResult(name, result) }
            }
            override fun onDelta(text: String) {
                // 2026-10-31: 停止后连接虽已断, 但已排队的 token 仍会到达; 取消态一律丢弃, 不渲染
                if (LocalEngine.cancelRequested) return
                Diag.i("Nyral", "onDelta len=${text.length} (M6 脱敏)")
                activity.debugSseSink?.invoke("delta", text)
                if (!outputStageShown) {
                    outputStageShown = true
                    TaskService.updateStage(activity, activity.getString(R.string.ts_stage_output))
                }
                synchronized(bufLock) { pendingContent.append(text) }
                scheduleFlush(epoch, holder)
            }
            override fun onDone(reply: String) {
                Diag.i("Nyral", "onDone len=${reply.length}")
                ChatProbe.onFinish("", LocalEngine.cancelRequested, reply)
                // 取消原因分型(2026-11-15): 使用者手点停止/切会话/上游超时此前共用"使用者停止输出",
                // 排障时无法区分"使用者点的"还是"上游卡死后自动收的"
                val reason = LocalEngine.cancelReason
                if (LocalEngine.cancelRequested) {
                    val label = when (reason) {
                        LocalEngine.CancelReason.SESSION_SWITCH -> "切会话取消进行中请求"
                        LocalEngine.CancelReason.STALL_TIMEOUT -> "上游超时自动收口"
                        else -> "使用者停止输出"
                    }
                    LogStore.w(LogStore.MAIN, "$label len=${reply.length}")
                } else {
                    LogStore.i(LogStore.MAIN, "回复完成 len=${reply.length} 会话=${activity.replySessionId}")
                }
                uiScope.launch {
                    // 代际校验(阶段2): 切会话/新请求已接管, 迟到回调直接丢弃, 不碰 holder/不写库/不动状态
                    if (!session.isCurrent(epoch)) return@launch
                    drain(holder, epoch)   // 收尾前排空合帧缓冲: 排队中的思考/正文增量先上屏
                    // 阶段标题复位(置于 drain 后: 排空可能推进阶段, 复位必须是最后一步)。
                    // 整理中(2026-11-30): 正常收尾且打字机仍在追平时先切"整理中"——内容已到齐、
                    // 正在收尾上屏, 与"模型还在吐字"的输出中区分; 取消/出错照旧直接复位
                    val tidyTitle = !LocalEngine.cancelRequested && holder.hasActiveTypewriter()
                    activity.setAiTitleStage(if (tidyTitle) activity.getString(R.string.ai_stage_tidy) else null)
                    // 2026-11-06: onStop/onDestroy 可能已落过草稿条, 先摘掉再由下面的正常路径写完整回复
                    // 本轮检索来源摘要(甲方案: 仅内存) RECALLSRC_V1
                    val roundSrc: String? = MemoryTools.takeRound().let { rs ->
                        if (rs.isEmpty()) null else {
                            val top = rs.maxOf { it.score }
                            val hasVec = rs.any { !it.keywordOnly }
                            "来源 · 本轮命中 " + rs.size + " 条记忆" +
                                (if (hasVec) "（最高相关度 " + String.format(java.util.Locale.US, "%.2f", top) + "）" else "（关键词匹配）")
                        }
                    }
                    activity.activeRecallSource = roundSrc
                    val _rsKey = (activity.messages.size - 1).coerceAtLeast(0).toLong()
                    activity.activeRecallSrcSeq = _rsKey
                    roundSrc?.let { activity.recallSourceBySeq[_rsKey] = it }
                    activity.discardStreamingDraft()
                    session.setAiStage(0)
                    activity.updateJumpFab()
                    // 阶段4 增量落库索引: 正文首条在 messages 中的位置(写回 rendered 用);
                    // 声明在最外层供 finishContent 后写回使用; 取消/无正文保持 -1 不写
                    var contentIdx = -1
                    var replyPartCount = 0   // 本轮新增 AI 行数
                    // 换布(2026-12-01): 收尾原地转正——转正行内容与时间戳, 由正常/取消分支写入
                    var gradBody: String? = null
                    var gradTs = 0L
                    if (LocalEngine.cancelRequested) {
                        // 方案B(2026-10-31 拍板): 停止保留现场。
                        // 引擎已把"跨轮累计 + 本轮已流式产出"的正文随 onDone 带回; 有内容则落库并打
                        // 〔已中断〕标记(切会话/重启可复看, 可复制, 可据此续跑), 避免"停止后内容凭空消失";
                        // 真正零输出(如刚开始就停)仍不落库, 防止每次误点停止都产生空气泡。
                        val keep = reply.trim()
                        // 标记分型: 上游超时要让使用者看出"不是我点的停止", 也提示可重试
                        val mark = if (reason == LocalEngine.CancelReason.STALL_TIMEOUT) {
                            "\n\n〔已中断：上游超时未响应〕"
                        } else {
                            "\n\n〔已中断〕"
                        }
                        if (keep.isNotEmpty()) {
                            // fix(2026-11-16): 停止/超时收口时"未换行的残余正文"是由引擎在断链后经 onDelta 补发的,
                            // 而 onDelta / dispatch 都带取消门禁(见 :163 与 :47) —— 引擎侧已把它并入 reply,
                            // UI 侧却被丢掉, 于是"落库正文有尾巴、气泡里没有", 且 rendered 快照写回后会永久缺这段。
                            // 这里按"已渲染前缀"做一次差值补写, 让气泡与落库正文一致;
                            // 前缀对不上(被表情掩码/换行归一化过)则放弃, 宁缺不错。
                            val visible = holder.contentSnapshot().trim()
                            missingTail(keep, visible)?.let { tail ->
                                Diag.i("Nyral", "收口补写未渲染尾巴 len=${tail.length}")
                                holder.appendContent(tail)
                            }
                            holder.appendContent(mark)
                            ChatProbe.noteFinish(mark.trim())
                            if (activity.replySessionId == activity.currentSessionId) {
                                val body = keep + mark
                                contentIdx = activity.messages.size
                                replyPartCount = 1
                                gradBody = body
                                gradTs = System.currentTimeMillis()
                                activity.messages.add(MemoryDb.SessionMsg("assistant", body,
                                    holder.thinkingSnapshot(), holder.toolsSnapshot(), holder.timelineSnapshot(),
                                    gradTs, model = ApiConfig.currentModelOf(ApiConfig.providerId())))
                                MemoryKeeper.push("assistant", body, activity.replySessionId, activity.messages.size - 1)
                                activity.currentSaved = false
                                // 与正常完成同路径: 立即落库, 防进程被杀丢失停止现场
                                activity.maybeSaveCurrent()
                            }
                        } else {
                            // P2-2(2026-11-07): 中断时若已补偿执行产物写入, 明确告知使用者产物已保存,
                            // 不让"(已停止)"把使用者等了几十秒的成果盖掉
                            val salvaged = holder.toolsSnapshot().contains("产物已登记")
                            // 零输出的上游超时: 写明"上游没给内容", 与使用者手点停止区分, 便于判断是否重试
                            val emptyText = when {
                                reason == LocalEngine.CancelReason.STALL_TIMEOUT ->
                                    if (salvaged) "(上游超时未响应；中断前生成的产物已保存)" else "(上游超时未响应，可重试)"
                                salvaged -> "(已停止；中断前生成的产物已保存)"
                                else -> "(已停止)"
                            }
                            holder.appendContent("\n" + emptyText)
                            ChatProbe.noteFinish(emptyText)
                        }
                        LocalEngine.cancelRequested = false
                        LocalEngine.cancelReason = LocalEngine.CancelReason.NONE
                    } else {
                        // 思考内容随回复一起持久化, 切回会话可恢复思考区
                        // 竞态防护: 回调排队期间使用者可能已切会话, 不能把回复写进新会话历史
                        if (activity.replySessionId == activity.currentSessionId) {
                            // 表情气泡已切除(2026-11-19): 回复统一单条落库; 仅剥除历史脏数据/模型残留的
                            // [表情:名] 标记, 防止裸标记上屏
                            val replyText = reply
                            replyPartCount = 1
                            contentIdx = activity.messages.size
                            val snap = Triple(holder.thinkingSnapshot(), holder.toolsSnapshot(), holder.timelineSnapshot())
                            val nowTs = System.currentTimeMillis()
                            gradBody = replyText
                            gradTs = nowTs
                            activity.messages.add(MemoryDb.SessionMsg("assistant", replyText, snap.first, snap.second, snap.third, nowTs, model = ApiConfig.currentModelOf(ApiConfig.providerId())))
                            MemoryKeeper.push("assistant", replyText, activity.replySessionId, activity.messages.size - 1)
                            activity.currentSaved = false
                            // 回复完成即时落库, 防止进程被杀丢失最后一条回复
                            activity.maybeSaveCurrent()
                            // 兜底: 引擎重试后仍无正文时给出明确提示, 避免"思考了但没输出"静默空白
                            // 仅在仍是原会话时追加, 防止切会话后提示写入新会话
                            if (reply.isBlank()) activity.appendSys(activity.getString(R.string.ma_sys_no_reply))
                        }
                    }
                    holder.finishContent()
                    // 流式行收尾: 已完成回复内容已落库至 messages, 移除 Streaming 行并重建为静态 AI 行;
                    // 不清理的话, 切模式/开会话全量重建时该行会被 buildRowsFromMessages 兜底再次塞回,
                    // 表现为"切 Agent 串消息 / 切回聊天 AI 回复变两条"(重启进程 streamingRow 归零即恢复)
                    val doneRow = session.detachStreaming()
                    // 换布(2026-12-01): 正常完成与"停止保留现场"都原地转正——同 id 换成静态 AiRich 行,
                    // 屏上气泡盒原样保留, 不再拆行全量重建、不再收尾重新定位
                    // (封顶跟随已把视口停在正确位置: 短回复贴底、长回复停在回答开头, 收尾零动作)
                    if (doneRow != null && (gradBody != null || !LocalEngine.cancelRequested)) {
                        // D26: 打字机收尾让位——等逐字追平后再移除流式行重建静态 AI 行,
                        // 避免收尾整段糊出; 等待期 activeAiHolder 保留(锚底照常), 重建时才置空;
                        // 3s 兜底防触摸冻结/异常挂起导致流式行僵住
                        fun swapDoneRow() {
                            activity.setAiTitleStage(null)   // 整理中结束: 追平/兜底超时后复位阶段标题
                            // 兜底追平(2026-12-12): 转正前把未追平的段一次推到全文并注销帧循环,
                            // 否则冻结/异常时 holder 会变成无人认领的孤儿继续空转(取证: 7594 次)
                            holder.forceFinishTypewriter()
                            if (activity.activeAiHolder === holder) activity.activeAiHolder = null
                            // 原地转正: 同 id 换成静态 AiRich 行, DiffUtil 判定同 id 变更不拆建,
                            // 屏上气泡盒(打字机已追平、状态已定格)原样保留, 视口零动作
                            val body = gradBody ?: run { activity.chatAdapter.remove(doneRow); return }
                            // 流式期间换过皮肤/宽度: 原地转正会留着旧皮肤宽度/头像结构, 整表按新布局重建
                            if (activity.rebuildChatRowsIfLayoutChanged(holder.widthAtCreate, holder.skinChatAtCreate)) return
                            activity.chatAdapter.replaceRow(doneRow, ChatRow.AiRich(
                                doneRow.id, holder.thinkingSnapshot(), body,
                                holder.toolsSnapshot(), holder.timelineSnapshot(), gradTs))
                            // 短回复补显(2026-12-01): 锚底被触摸/抽屉/键盘压缩中途打断时,
                            // 整行能放进视口的短回复尾部停在让位线下, 收尾一次贴底补显
                            activity.revealClippedShortReply()
                        }
                        if (holder.hasActiveTypewriter()) {
                            var waited = 0L
                            val poll = object : Runnable {
                                override fun run() {
                                    if (!session.isCurrent(epoch) || !holder.hasActiveTypewriter() || waited >= 3000L) {
                                        swapDoneRow()
                                        return
                                    }
                                    waited += 50L
                                    uiHandler.postDelayed(this, 50L)
                                }
                            }
                            uiHandler.postDelayed(poll, 50L)
                        } else {
                            swapDoneRow()
                        }
                    } else {
                        activity.setAiTitleStage(null)   // 无流式行可重建: 整理中(若曾切入)一并复位
                        activity.activeAiHolder = null
                    }
                    session.endRequest()
                    TaskService.stop(activity)
                    activity.updateInputMode()
                    activity.stopBtn.visibility = View.GONE
                    activity.stopBtn.isEnabled = true
                    activity.stopBtn.alpha = 1f
                }
                activity.debugSseSink?.invoke("done", reply)
                activity.debugChatDone?.invoke()
            }
            override fun onError(msg: String) {
                LogStore.e(LogStore.MAIN, "错误: $msg")
                ChatProbe.onError(msg)   // 缺陷2(2026-11-07): 错误文案进观测口, 回归可断言错误确实上屏
                val human = ErrorText.humanize(activity, msg)
                uiScope.launch {
                    if (!session.isCurrent(epoch)) return@launch
                    VoiceSpeaker.abortTurn() // 出错收尾: 掐掉流式 TTS, 错误标记不进朗读
                    drain(holder, epoch)   // 出错前排空缓冲, 已收到的增量不悬空
                    activity.setAiTitleStage(null)   // 阶段标题复位(置于 drain 后, 同 onDone)
                    activity.discardStreamingDraft()   // 2026-11-06: 出错不保留草稿, 避免半截 AI 行
                    // 2026-11-08 缺陷修复: 断流/超时/5xx 时引擎已产出半截正文, 旧实现 showError 后直接移除
                    // 流式行 —— 半截内容随行蒸发, 使用者白等一场且无从续跑。改为与"停止保留现场"同一路径:
                    // 有正文则落库+打〔已中断：原因〕标记, 错误卡只做补充说明; 真正零输出才只留错误卡。
                    val keep = holder.contentSnapshot().trim()
                    holder.showError()
                    // 错误行收尾: 移除流式行, 温和错误卡(简述+详情+重试)取代原红字系统行
                    // (卡片为独立临时行, 避免重建时流式行僵尸重复渲染)
                    val errRow = session.detachStreaming()
                    if (keep.isNotEmpty()) {
                        val mark = ErrorText.mark(activity, human)
                        ChatProbe.noteFinish(mark.trim())
                        if (activity.replySessionId == activity.currentSessionId) {
                            val body = keep + mark
                            activity.messages.add(MemoryDb.SessionMsg("assistant", body,
                                holder.thinkingSnapshot(), holder.toolsSnapshot(), holder.timelineSnapshot(),
                                System.currentTimeMillis(), model = ApiConfig.currentModelOf(ApiConfig.providerId())))
                            MemoryKeeper.push("assistant", body, activity.replySessionId, activity.messages.size - 1)
                            activity.currentSaved = false
                            activity.maybeSaveCurrent()   // 立即落库: 半截现场要能被切会话/杀进程后复看
                            // 换布(2026-12-01): 原地转正, 不再全量重建; 标记补进气泡盒与落库正文一致
                            holder.appendContent(mark)
                            // 流式期间换过皮肤/宽度: 整表重建(半截气泡按新布局重建), 不再原地转正
                            val layoutChanged = activity.rebuildChatRowsIfLayoutChanged(holder.widthAtCreate, holder.skinChatAtCreate)
                            if (!layoutChanged && errRow != null) {
                                activity.chatAdapter.replaceRow(errRow, ChatRow.AiRich(
                                    errRow.id, holder.thinkingSnapshot(), body,
                                    holder.toolsSnapshot(), holder.timelineSnapshot(),
                                    System.currentTimeMillis()))
                            } else if (!layoutChanged) {
                                activity.buildRowsFromMessages { }
                            }
                        } else if (errRow != null) {
                            activity.chatAdapter.remove(errRow)
                        }
                    } else if (errRow != null) {
                        // 零输出: 流式行让位给错误卡
                        activity.chatAdapter.remove(errRow)
                    }
                    activity.appendError(
                        human,
                        if (ErrorText.hasDetail(msg, human)) ErrorText.detailText(msg, human) else ""
                    )
                    LocalEngine.cancelRequested = false
                    LocalEngine.cancelReason = LocalEngine.CancelReason.NONE
                    session.endRequest()
                    TaskService.stop(activity)
                    activity.updateInputMode()
                    activity.stopBtn.visibility = View.GONE
                    activity.stopBtn.isEnabled = true
                    activity.stopBtn.alpha = 1f
                }
                activity.debugSseSink?.invoke("error", msg)
                activity.debugChatDone?.invoke()
            }
    }
}
