package io.github.aixtin.nyral.app

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.chat.AiBubbleHolder
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.catchUpTypewriter
import io.github.aixtin.nyral.chat.plainContent
import io.github.aixtin.nyral.chat.thinkingSnapshot
import io.github.aixtin.nyral.chat.timelineSnapshot
import io.github.aixtin.nyral.chat.toolsSnapshot
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.countSessionMessages
import io.github.aixtin.nyral.memory.listSessions
import io.github.aixtin.nyral.memory.loadSessionMessages
import io.github.aixtin.nyral.memory.loadSessionMessagesTail
import io.github.aixtin.nyral.memory.saveSession
import io.github.aixtin.nyral.memory.sessionExists
import io.github.aixtin.nyral.memory.sessionTitleOf
import io.github.aixtin.nyral.memory.touchSessionUsed
import io.github.aixtin.nyral.memory.updateSession
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.update.markdown
import io.github.aixtin.nyral.MSG_HEADER_TAG
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.appendSys
import io.github.aixtin.nyral.appendWelcomeIntro
import io.github.aixtin.nyral.buildRowsFromMessages
import io.github.aixtin.nyral.formatTimeTag
import io.github.aixtin.nyral.jumpToBottom
import io.github.aixtin.nyral.nextTempRowId
import io.github.aixtin.nyral.updateJumpFab

/** 会话域(MainActivity 扩展): 新建会话/切换会话/会话保存/会话列表刷新 —— 自 MainActivity.kt 拆出 */

    internal fun MainActivity.startNewSession() {
        // AI 正在输出时切会话: 取消引擎 + 失效代际, 防止其把未完成的回复写进新会话历史
        cancelActiveRequest(LocalEngine.CancelReason.SESSION_SWITCH)
        maybeSaveCurrent()
        messages.clear()
        sessionBaseSeq = 0
        chatRows.clear(); chatAdapter.notifyDataSetChanged()
        currentSaved = true
        currentSessionId = null
        currentSessionTitle = null
        summary?.let { appendSys(getString(R.string.ma_sys_loaded_summary)) }
        appendWelcomeIntro()
        refreshSessionList()
        closeDrawer()
    }

    internal fun MainActivity.openSession(id: Long, locateSeq: Int? = null) {
        // AI 正在输出时切会话: 取消引擎 + 失效代际, 防止其把未完成的回复写进新会话历史
        cancelActiveRequest(LocalEngine.CancelReason.SESSION_SWITCH)
        maybeSaveCurrent()
        // 超长会话内存瘦身: 消息数 > MEM_WINDOW 时仅载入最近窗口(更早消息保留 DB 供搜索/回溯, 上下文由 summary 承担)
        val total = db.countSessionMessages(id)
        val msgs = if (total > MEM_WINDOW) {
            sessionBaseSeq = total - MEM_WINDOW
            db.loadSessionMessagesTail(id, MEM_WINDOW)
        } else {
            sessionBaseSeq = 0
            db.loadSessionMessages(id)
        }
        if (msgs.isEmpty()) {
            Toast.makeText(this, R.string.toast_no_messages, Toast.LENGTH_SHORT).show()
            return
        }
        messages.clear()
        // 阶段5 池化清理: 切会话即清形态 View 池, 旧会话 View 树(含文本/rendered Spanned)不滞留复用,
        // 避免串会话内容残留与内存驻留; 会话内全量重建(头像刷新/窗口外回退)不清池, 保留复用收益
        chatAdapter.clearPool()
        // 09-28 第五波: AiRich 分片/头像/wrap 三池一并清空——切会话后池中旧会话 View 树若被新会话复用,
        // 残留 KEY_RENDER_MD tag 会命中幂等跳过渲染(内容相同时)或滞留旧会话 Spanned 引用
        aiAvatarPool.clear()
        aiRichWrapPool.clear()
        messages.addAll(msgs)
        currentSaved = true
        currentSessionId = id
        currentSessionTitle = db.sessionTitleOf(id)
        db.touchSessionUsed(id)   // 最近使用排序(2026-10-30 第三批): 打开即回到抽屉组内顶部
        // 吸底修复: 切会话重置使用者滚动标记(旧会话的"正在阅读"不应带入新会话), 新会话默认追底
        scrollUserScrolled = false
        jumpFabAutoHidden = false   // 切会话: 旧会话的按钮自动隐藏状态不带入(2026-12-07)
        activeAiHolder?.catchUpTypewriter()   // 切会话: 追平上一轮积压(2026-12-12)
        session.resetStreamUi()
        updateJumpFab()
        // 滚动时机修复: ListAdapter.submitList 为异步 diff, 滚动必须等 diff 提交后执行,
        // 否则 itemCount 仍是旧会话值→滚到错误位置/直接不滚(表现为"切会话后不在最新, 像自己滚动")
        var scrolled = false
        val scrollAfterCommit = scrollAfterCommit@{
            if (scrolled) return@scrollAfterCommit
            scrolled = true
            if (locateSeq != null) {
                // 定位到命中消息(搜索/跳转): RecyclerView 直接滚到该行 + 短暂高亮
                chatRec.post {
                    if (locateSeq < sessionBaseSeq) {
                        Toast.makeText(this, R.string.toast_loaded_far_history, Toast.LENGTH_LONG).show()
                        // 窗口外命中: 临时全量加载该会话(仅本次, 定位后恢复窗口)
                        sessionBaseSeq = 0
                        val full = db.loadSessionMessages(id)
                        messages.clear(); messages.addAll(full)
                        buildRowsFromMessages()
                        val idx = locateSeq.coerceIn(0, chatRows.lastIndex)
                        chatRec.scrollToPosition(idx)
                        chatRec.post { chatAdapter.highlightRow(chatRows.getOrNull(idx)) }
                    } else {
                        val idx = (locateSeq - sessionBaseSeq).coerceIn(0, chatRows.lastIndex)
                        chatRec.scrollToPosition(idx)
                        chatRec.post { chatAdapter.highlightRow(chatRows.getOrNull(idx)) }
                    }
                }
            } else {
                // 吸底修复: AsyncListDiffer 的 onCommitted 可能迟到(使用者切会话后已开始上翻),
                // 使用者已触摸列表就让位, 不再拉底打断阅读(不触摸则正常定位底部)
                if (!scrollUserScrolled) jumpToBottom()
            }
        }
        // 12-09 冷启动闪动根治: diff 首次布局沿用旧锚点(视口顶部)先上屏 1-2 帧, commit 后
        // jumpToBottom 才落底, 造成"欢迎页→会话顶部→底部"闪跳。submit 前给 LayoutManager
        // 挂锚底标记, 首次布局本身锚定末行, 闪帧不再产生(locateSeq 定位路径除外)。
        if (locateSeq == null) (chatRec.layoutManager as? NyralLayoutManager)?.pendingAnchorBottom = true
        buildRowsFromMessages {
            if (sessionBaseSeq > 0) {
                // 窗口化提示行插入到历史消息头部(与旧 ScrollView 行为一致: 提示在顶部), 其 diff 提交后再滚动
                chatAdapter.insert(0, ChatRow.Sys(nextTempRowId(), getString(R.string.ma_sys_window_hint, MEM_WINDOW))) { scrollAfterCommit() }
            } else {
                scrollAfterCommit()
            }
        }
        // 长气泡吸底跳跃修复: 后台预编译本会话历史 AI 消息的 markdown, 上翻浏览时 bind 直接命中缓存零解析
        refreshSessionList()
        closeDrawer()
    }

    /**
     * 流式正文兜底落库(2026-11-06)。根因: 正文只存在于 AiBubbleHolder 的 ContentBlock.text,
     * 只有 onDone 才写进 messages/DB, 中途切后台(messages 里只有使用者消息)再回来就是空壳。
     * 同一轮多次调用原地覆盖(幂等), 不产生重复 AI 行。
     */
    /**
     * 流式草稿内存同步(2026-11-06, 单一数据源): 把 AiBubbleHolder 里的正文快照写进 messages 占位条,
     * 保证"任一时刻 messages 都能表达当前屏幕内容"。纯内存更新, 500ms 节流, 不写库。
     * force=true 供 onStop/onDestroy 强制同步。
     */
    @Suppress("ReturnCount") // 早退即表示本帧无需同步，展开成嵌套反而更难读
    internal fun MainActivity.syncStreamingDraft(holder: AiBubbleHolder?, force: Boolean = false) {
        val h = holder ?: return
        if (!session.aiBusy) return
        val now = System.currentTimeMillis()
        if (!force && now - lastDraftSyncMs < DRAFT_SYNC_INTERVAL_MS) return
        lastDraftSyncMs = now
        val body = h.plainContent()
        val thinking = h.thinkingSnapshot()
        val tools = h.toolsSnapshot()
        if (body.isBlank() && thinking.isBlank() && tools.isBlank()) return
        val timeline = h.timelineSnapshot()
        val idx = streamDraftIndex
        if (idx in messages.indices && messages[idx].role == "assistant") {
            messages[idx] = MemoryDb.SessionMsg("assistant", body, thinking, tools, timeline, messages[idx].ts, model = messages[idx].model)
        } else {
            streamDraftIndex = messages.size
            messages.add(MemoryDb.SessionMsg("assistant", body, thinking, tools, timeline, now, model = ApiConfig.currentModelOf(ApiConfig.providerId())))
            // D29: 流式消息头时间对齐草稿时间戳, 防收尾重建后分钟位跳变(如 02:52->02:53)
            (session.streamingRow?.bubbleBox as? ViewGroup)?.findViewWithTag<View>(MSG_HEADER_TAG)?.let { hdr ->
                ((hdr as? ViewGroup)?.getChildAt(1) as? TextView)?.let { tv ->
                    tv.text = "  " + formatTimeTag(now)
                }
            }
        }
        currentSaved = false
    }

    /** 流式草稿落库: 先同步内存再写库(onStop/onDestroy 用), 避免切后台/重建后正文空白 */
    internal fun MainActivity.flushStreamingDraft(holder: AiBubbleHolder?) {
        syncStreamingDraft(holder, force = true)
        if (streamDraftIndex !in messages.indices) return
        maybeSaveCurrent()
        val len = messages[streamDraftIndex].content.length
        LogStore.i(LogStore.MAIN, "流式草稿落库 len=$len idx=$streamDraftIndex")
    }

    /** 收尾/出错前丢弃流式草稿: 正常路径会重新写完整回复, 不丢则出现重复 AI 行 */
    internal fun MainActivity.discardStreamingDraft() {
        val idx = streamDraftIndex
        if (idx in messages.indices && messages[idx].role == "assistant") {
            messages.removeAt(idx)
            LogStore.i(LogStore.MAIN, "丢弃流式草稿 idx=" + idx)
        }
        streamDraftIndex = -1
    }

    internal fun MainActivity.maybeSaveCurrent() {
        if (!currentSaved && messages.isNotEmpty()) {
            val title = messages.firstOrNull { it.role == "user" }?.content
                ?.replace("\n", " ")?.take(20) ?: getString(R.string.ma_unnamed_session)
            val sid = currentSessionId
            // fix(2026-11-15): 当前会话可能在别处被删掉(抽屉删除/任务会话被清), 悬空 id 下 updateSession
            // 影响 0 行, 界面看着有内容、库里一条没有。落库前校验存在性, 缺失就另起新会话承载本次内容。
            if (sid != null && db.sessionExists(sid)) {
                db.updateSession(sid, title, messages, baseSeq = sessionBaseSeq)
            } else {
                if (sid != null) LogStore.i(LogStore.MAIN, "当前会话已不存在 id=" + sid + ", 另起新会话承载本次内容")
                // 新建会话的 seq 从 0 起(内存里可能只是长会话的后半窗口), baseSeq 必须归零
                currentSessionId = db.saveSession(title, messages)
                sessionBaseSeq = 0
            }
            currentSessionTitle = title
            currentSaved = true
        }
    }

    internal fun MainActivity.refreshSessionList() {
        val act = this
        sessionList.removeAllViews()
        // 分组取数(2026-10-30 P1): 各组独立 20 条, 互不挤占; 普通组直铺, 任务进折叠组
        // 会话池合并(2026-12-14): 皮肤不再隔离会话, 列表统一取 mode=0
        val normal = db.listSessions(20, kind = MemoryDb.KIND_NORMAL)
        val timers = db.listSessions(20, kind = MemoryDb.KIND_TIMER)
        if (normal.isEmpty() && timers.isEmpty()) {
            // D8: 空态只留一个淡图标, 说明文字全删(使用者偏好: 少介绍)
            sessionList.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(64), 0, dp(64))
                addView(android.widget.ImageView(act).apply {
                    setImageResource(R.drawable.lucide_message_square)
                    imageTintList = android.content.res.ColorStateList.valueOf(Ui.SUB)
                    alpha = 0.4f
                }, LinearLayout.LayoutParams(dp(32), dp(32)))
            })
            return
        }
        // 顺序(2026-10-30 真机反馈): 两个分组头置顶, 普通会话在下——普通会话再多也顶不掉这两个入口
        addSessionGroup(getString(R.string.session_group_tasks), MemoryDb.KIND_TIMER, timers)
        normal.forEach { addSessionRow(sessionList, it) }
    }

    /** 单条会话行(标题 + 时间), D8c: 无分隔线, 圆角行, 当前会话浅灰高亮; D8d: 分组下缩进 */
    internal fun MainActivity.addSessionRow(box: LinearLayout, s: MemoryDb.SessionInfo, indent: Boolean = false) {
        val act = this
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(if (indent) 28 else 12), dp(10), dp(12), dp(10))
            if (s.id == currentSessionId) {
                // 当前会话高亮: 只留浅底, 标题用主题色(发送按钮同色), 不加描边(2026-12-11)
                background = rounded(dp(10), Ui.INPUT_BG)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(8), 0, dp(8), 0)
            }
            isClickable = true
            setOnClickListener { openSession(s.id) }
            isLongClickable = true
            setOnLongClickListener {
                showSessionMenu(s)
                true
            }
            addView(TextView(act).apply {
                text = (if (s.pinned) "📌 " else "") + s.title
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                textSize = 14f
                // 当前会话标题用主题色高亮(与发送按钮同色 Ui.PRIMARY)
                setTextColor(if (s.id == currentSessionId) Ui.PRIMARY else Ui.TEXT)
            })
            addView(TextView(act).apply {
                text = (if (s.pinned) getString(R.string.ma_pinned_prefix) else "") + fmtTime(s.updatedAt)
                textSize = 11f
                setTextColor(Ui.SUB)
                setPadding(0, dp(2), 0, 0)
            })
        })
    }

    /** 分组头 + 折叠子列表(2026-10-30 P1): 状态存内存不落盘; 空组也渲染, 避免入口消失 */
    internal fun MainActivity.addSessionGroup(title: String, kind: Int, list: List<MemoryDb.SessionInfo>) {
        val act = this
        // D8c: 空分组整组隐藏, 不再显示「0 / 暂无」占位
        if (list.isEmpty()) return
        val collapsed = kind in sessionCollapsedKinds
        val children = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        val arrow = TextView(this).apply {
            // 2026-12-13: 箭头统一成细雪佛龙(收起 ›, 展开 ⌄), 不再用实心三角
            text = if (collapsed) "\u203A" else "\u2304"
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, 0, dp(6), 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
            isClickable = true
            addView(arrow)
            addView(TextView(act).apply {
                text = title
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Ui.SUB)
            })
            addView(TextView(act).apply {
                text = "  " + list.size
                textSize = 11f
                setTextColor(Ui.SUB)
                alpha = 0.7f
            })
            setOnClickListener {
                val expand = children.visibility != View.VISIBLE
                children.visibility = if (expand) View.VISIBLE else View.GONE
                arrow.text = if (expand) "\u2304" else "\u203A"
                if (expand) sessionCollapsedKinds.remove(kind) else sessionCollapsedKinds.add(kind)
            }
        }
        sessionList.addView(header)
        sessionList.addView(children)
        list.forEach { addSessionRow(children, it, indent = true) }
    }

/** 流式草稿内存同步的最小间隔（500ms 节流） */
private const val DRAFT_SYNC_INTERVAL_MS = 500L
