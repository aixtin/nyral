package io.github.aixtin.nyral

import android.util.Base64
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.onSend
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.catchUpTypewriter
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.MemoryTools
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.doSave
import io.github.aixtin.nyral.model.requestCancel
import io.github.aixtin.nyral.tasks.NotifPerm
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.tools.TerminalExec
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.app.maybeSaveCurrent
import io.github.aixtin.nyral.model.chat

/**
 * 会话流控制器: 从 MainActivity 抽出的"发送 -> 渲染 -> LocalEngine 流式回调 -> 收尾"编排。
 * 2026-10-03 行为等价搬迁, 不改任何逻辑; 持有宿主 MainActivity 引用访问其 internal 成员
 * 完成 UI 副作用与落库, 后续可继续拆分回调簇/UI 桥。
 */
internal class ChatFlowController(
    private val activity: MainActivity,
    private val session: ChatSessionState,
    private val uiScope: CoroutineScope,
    private val executor: Executor,
) {
    internal fun doSend(attachments: List<LocalEngine.Attachment>) {
        val text = activity.input.text.toString().trim()
        Diag.i("Nyral", "onSend textLen=${text.length} aiBusy=${session.aiBusy} attachments=${attachments.size} (M6 脱敏)")
        MemoryTools.beginRound() // RECALLSRC_V1
        TerminalExec.newRound() // 终端只留本轮(2026-12-25)
        if (text.isEmpty() && attachments.isEmpty()) return
        VoiceSpeaker.newTurn()
        if (session.aiBusy) {
            Toast.makeText(activity, R.string.toast_ai_typing, Toast.LENGTH_SHORT).show()
            return
        }
        // 会话维度 Token 统计: 引擎 record 时读取
        TokenStore.currentSessionId = activity.currentSessionId
        // 发起新请求前清掉可能残留的取消标记(如切会话时 requestCancel 但引擎未在跑)
        LocalEngine.cancelRequested = false
        // 立即占住 AI 忙碌态: 附件路径走后台异步, 若不提前置位, 使用者快速连发时第二个请求会穿透检查
        session.markBusy()   // 占住 AI 忙碌态(防连发穿透); 代际推进在 continueSend
        LogStore.i(LogStore.MAIN, "发送消息 len=${text.length} 附件=${attachments.size} 会话=${activity.currentSessionId}")
        // 前置轻量 UI 清理: 清空输入与附件预览(与耗时逻辑无关, 先做保证手感)
        activity.input.setText("")
        activity.pendingAttachments.clear()
        activity.attachPreviewRow.removeAllViews()
        activity.attachPreviewWrap.visibility = View.GONE
        // fix6: 发送后自动收起键盘(使用者提议): 流式追底期间键盘高度全程稳定, 消除收回竞态
        // fix7: 原这里有"发送后主动弹回键盘"逻辑, 与收键盘意图相反造成"缩一下又弹出像重启", 已删
        // 收起时必须 clearFocus, 否则焦点残留时 IME 会在 layout 变化后自动弹回
        if (!activity.voiceMode) {
            activity.input.post {
                val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(activity.input.windowToken, 0)
                if (activity.input.isFocused) activity.input.clearFocus()
            }
        }
        // 前台服务保活: 尽早启动(主线程此刻最空闲), 避免后续附件落盘/历史构建等重活
        // 阻塞主线程导致 startForegroundService 后约5s内未 startForeground, 触发
        // ForegroundServiceDidNotStartInTimeException 闪退。
        // 通知权限不在发送时要(2026-12-22): 纯聊天用不上, 没授权只是不上灵动岛,
        // 服务照跑; 真正干活(调工具)时由 NotifPerm 问一次。
        try {
            TaskService.start(activity)
        } catch (e: Exception) {
            LogStore.e(LogStore.MAIN, "前台服务启动失败: ${e.message}")
        }
        // 附件落盘持久化(私有目录)移入后台线程: Base64 解码+写盘在大文件下很耗时,
        // 若留在主线程会阻塞 Service 的 startForeground 处理, 是闪退主因之一
        val doSave = {
            // 显示文本: 附件落盘后转可点击占位标记, 无文本时仅显示附件标记
            // 显示气泡: 附件与文字拆成两条独立气泡(图片/附件一条, 说明文字一条), 无文字时仅一条附件气泡
            val dispList = if (attachments.isEmpty()) listOf(text) else {
                // PDF 扫描件页图(pdfSourceName 非空)仅作发送附件, 不参与气泡显示, 避免多图网格"一通到底"
                val showAtts = attachments.filter { it.pdfSourceName == null }
                val marks = showAtts.map { a ->
                    val fileName = try {
                        // 已落库附件(stored): base64 为空, 直接以落库引用 key 做 att:// 链接, 不重复落盘
                        if (a.stored) a.name
                        else AttachmentStore.save(activity, a.name, a.mime, Base64.decode(a.base64, Base64.NO_WRAP))
                    } catch (e: Exception) {
                        null
                    }
                    val link = if (fileName != null) "(att://$fileName)" else ""
                    // 落库附件取 meta 原名(文件名含时间戳/UUID 前缀), 非落库直接用原名
                    val dispName = if (a.stored) AttachmentStore.displayName(activity, a.name) else a.name
                    when {
                        a.mime.startsWith("image/") -> "[图片]$link"
                        a.isVoice -> "[音频]$link"                       // 本地录音: 保留语音气泡形态
                        a.mime.startsWith("audio/") -> "[文件:$dispName]$link"  // 上传音频文件: 按文件卡片展示
                        a.mime.startsWith("video/") -> "[视频:$dispName]$link"
                        else -> "[文件:$dispName]$link"
                    }
                }
                // 每个附件独立成一张卡片气泡(含纯图片多图: 已废弃 3 列网格合并)
                val bubbles = marks
                if (text.isEmpty()) bubbles else bubbles + listOf(text)
            }
            dispList
        }
        // 无附件: 直接主线程走完; 有附件: 后台线程落盘后回主线程继续, 避免大附件阻塞主线程
        if (attachments.isEmpty()) {
            continueSend(text, listOf(text), attachments)
        } else {
            executor.execute {
                val dispList = doSave()
                uiScope.launch { continueSend(text, dispList, attachments) }
            }
        }
    }

    /**
     * doSend 的后半段: 渲染气泡 + 落库 + 构建历史 + 发起 AI 请求。
     * 拆出来以支持"附件后台落盘后回主线程继续"这一流程。
     */
    private fun continueSend(text: String, dispList: List<String>, attachments: List<LocalEngine.Attachment>) {
        // 09-24 追底回填: 发送即重置使用者接管——上翻阅读旧消息的状态不带入新回复, 本轮流式恢复追底;
        // 发送后使用者再上滑, RV onTouch(ACTION_DOWN)重新置位, 守卫即恢复生效
        activity.scrollUserScrolled = false
        activity.activeAiHolder?.catchUpTypewriter()   // 发送: 追平上一轮积压(2026-12-12)
        for (d in dispList) {
            activity.appendUser(d)
            activity.messages.add(MemoryDb.SessionMsg("user", d, "", "", "", System.currentTimeMillis()))
            MemoryKeeper.push("user", d, activity.currentSessionId, activity.messages.size - 1)
        }
        activity.currentSaved = false
        // 即时落库: 不依赖 onStop 兜底, 防止发送后进程被杀(force-stop/划掉后台)导致最后一条消息丢失
        activity.maybeSaveCurrent()

        // 文档类附件本地解析文本: 预算闸门(定稿六.1): 估算 token = 字符数/3, 单轮 ≤2000 直进, 超限走索引卡
        // 直进路径保留原字符级兜底(activity.MAX_ATTACH_TEXT / activity.MAX_DOC_TOTAL); 超预算路径全文落盘, history 只放索引卡
        val ATT_BUDGET = 2000
        val docParts = ArrayList<String>()
        var docTotal = 0
        val docAtts = attachments.filter { !(it.text ?: "").isBlank() }
        val estTokens = docAtts.sumOf { (it.text?.length ?: 0) / 3 }
        if (estTokens <= ATT_BUDGET) {
            for (a in docAtts) {
                val t = a.text ?: ""
                val part = if (t.length > activity.MAX_ATTACH_TEXT) {
                    "[附件 ${a.name} 本地解析文本(已截断, 原件${t.length}字符)]\n${t.take(activity.MAX_ATTACH_TEXT)}"
                } else {
                    "[附件 ${a.name} 本地解析文本]\n$t"
                }
                if (docTotal + part.length > activity.MAX_DOC_TOTAL) {
                    docParts.add("[附件及其他] (已超总量上限, 其余内容跳过)")
                    break
                }
                docTotal += part.length
                docParts.add(part)
            }
        } else {
            // 超预算: 全文落盘 attachments/*.txt, history 只放索引卡(约300字预览), 需细节时调 attach_read 分块读取
            for (a in docAtts) {
                val t = a.text ?: ""
                val txtFile = try {
                    AttachmentStore.save(activity, a.name + ".txt", "text/plain", t.toByteArray(Charsets.UTF_8))
                } catch (e: Exception) { null }
                val loc = if (txtFile != null) "att://$txtFile" else "落盘失败"
                docParts.add("[附件 ${a.name} | ${a.mime} | 解析文本${t.length}字符 | 全文已落盘, 需要细节时调 attach_read 按 offset/limit 分块读取 | 存储 $loc]\n[摘要预览]\n${t.take(300)}")
            }
        }
        val docTexts = docParts.joinToString("\n")
        val history = if (docTexts.isBlank()) activity.buildHistory() else activity.buildHistory() + "\n$docTexts\n"
        val epoch = session.beginRequest()   // 占忙+推进代际: 上一轮迟到回调(若存在)全部失效
        activity.replySessionId = activity.currentSessionId  // 快照: 回调回来时若已切会话, 拒绝写入
        activity.micBtn.visibility = View.GONE
        activity.sendBtn.visibility = View.GONE
        activity.stopBtn.visibility = View.VISIBLE
        activity.stopBtn.isEnabled = true
        activity.stopBtn.alpha = 1f
        executor.execute {
            val holder = AiBubbleHolder(activity)
            activity.activeAiHolder = holder
            activity.streamDraftIndex = -1   // 2026-11-06: 新一轮请求清掉上一轮草稿下标
            val streamUi = StreamUiBridge(activity, session, uiScope)
            uiScope.launch { streamUi.prepareStreamingRow(holder) }
            LocalEngine.chat(activity, history, streamUi.createCallback(epoch, holder), attachments)
        }
    }

    /**
     * 出错重试(2026-10-29 温和错误卡): 复用最后一条使用者消息重发 AI 轮次——
     * 使用者气泡/落库在首次发送已完成, 此处只重建历史+流式行+引擎请求;
     * 附件解析文本(docTexts)未随 messages 持久化, 重试不携带(原附件 att:// 引用仍在历史里)。
     * 返回 false 表示正忙或末条非使用者消息(调用方保留错误卡)。
     */
    internal fun retryLast(): Boolean {
        if (session.aiBusy) return false
        if (activity.messages.lastOrNull()?.role != "user") return false
        LogStore.i(LogStore.MAIN, "出错重试: 重发最后一轮 会话=${activity.currentSessionId}")
        TokenStore.currentSessionId = activity.currentSessionId
        LocalEngine.cancelRequested = false
        session.markBusy()
        activity.scrollUserScrolled = false
        try { TaskService.start(activity) } catch (e: Exception) { LogStore.e(LogStore.MAIN, "前台服务启动失败: ${e.message}") }
        val history = activity.buildHistory()
        val epoch = session.beginRequest()   // 占忙+推进代际: 上一轮迟到回调(若存在)全部失效
        activity.replySessionId = activity.currentSessionId
        activity.micBtn.visibility = View.GONE
        activity.sendBtn.visibility = View.GONE
        activity.stopBtn.visibility = View.VISIBLE
        activity.stopBtn.isEnabled = true
        activity.stopBtn.alpha = 1f
        executor.execute {
            val holder = AiBubbleHolder(activity)
            activity.activeAiHolder = holder
            activity.streamDraftIndex = -1   // 2026-11-06: 新一轮请求清掉上一轮草稿下标
            val streamUi = StreamUiBridge(activity, session, uiScope)
            uiScope.launch { streamUi.prepareStreamingRow(holder) }
            LocalEngine.chat(activity, history, streamUi.createCallback(epoch, holder), emptyList())
        }
        return true
    }

    /**
     * 调试服务入口: 由 DebugServer(/v1/chat) 调用, 走与真实发送一致的完整链路
     * (渲染气泡 -> 落库 -> 构建历史 -> LocalEngine 工具循环 -> SSE 事件转发)。
     * 必须在主线程调用。返回 false 表示 AI 正忙, 请求被拒绝。
     */
    internal fun submitDebugChat(text: String, attachments: List<LocalEngine.Attachment> = emptyList(), onDone: () -> Unit): Boolean {
        if (session.aiBusy) return false
        activity.debugChatDone = onDone
        TokenStore.currentSessionId = activity.currentSessionId
        LocalEngine.cancelRequested = false
        session.markBusy()
        if (attachments.isEmpty()) {
            continueSend(text, listOf(text), attachments)
        } else {
            // 附件落盘与气泡文本生成: 与 doSend 同规格(2026-10-19 sinkfix),
            // 否则 content 无 att:// 引用, 后续处理扫不到图
            executor.execute {
                val dispList = try {
                    val showAtts = attachments.filter { it.pdfSourceName == null }
                    val marks = showAtts.map { a ->
                        val fileName = try {
                            if (a.stored) a.name
                            else AttachmentStore.save(activity, a.name, a.mime, Base64.decode(a.base64, Base64.NO_WRAP))
                        } catch (e: Exception) { null }
                        val link = if (fileName != null) "(att://$fileName)" else ""
                        val dispName = if (a.stored) AttachmentStore.displayName(activity, a.name) else a.name
                        when {
                            a.mime.startsWith("image/") -> "[图片]$link"
                            a.isVoice -> "[音频]$link"
                            a.mime.startsWith("audio/") -> "[文件:$dispName]$link"
                            a.mime.startsWith("video/") -> "[视频:$dispName]$link"
                            else -> "[文件:$dispName]$link"
                        }
                    }
                    if (text.isEmpty()) marks else marks + listOf(text)
                } catch (e: Exception) { listOf(text) }
                uiScope.launch { continueSend(text, dispList, attachments) }
            }
        }
        return true
    }}
