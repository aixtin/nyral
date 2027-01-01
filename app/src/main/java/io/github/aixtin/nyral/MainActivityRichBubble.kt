package io.github.aixtin.nyral

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.aixtin.nyral.render.MarkdownContentRenderer
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.chat.BUBBLE_AI
import io.github.aixtin.nyral.chat.BUBBLE_AI_TEXT
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.StatusEvent
import io.github.aixtin.nyral.chat.THINK_TEXT
import io.github.aixtin.nyral.chat.appendContent
import io.github.aixtin.nyral.chat.attachContentView
import io.github.aixtin.nyral.chat.ensureSegContainer
import io.github.aixtin.nyral.chat.floatBubbleColor
import io.github.aixtin.nyral.chat.parseTimeline
import io.github.aixtin.nyral.chat.splitLongContent
import io.github.aixtin.nyral.chat.statusEventsOf
import io.github.aixtin.nyral.chat.statusSummaryText
import io.github.aixtin.nyral.chat.thinkingSummaryLine
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.tools.ToolIntent
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.voice.VoiceState
import io.github.aixtin.nyral.works.ArtifactCardBorderSpan
import io.github.aixtin.nyral.render.TableSegmentView
import io.github.aixtin.nyral.render.TextSegmentView
internal fun MainActivity.aiBubbleWithThinking(thinking: String, content: String, toolsJson: String = "", timelineJson: String = "", rowSeq: Long = -1L): LinearLayout { // RECALLSRC_FIX
    val container = LinearLayout(this@aiBubbleWithThinking).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false   // 气泡阴影不被容器裁剪
        // Agent 模式不要头像(仅聊天模式并排头像); 聊天模式头像由 chatWrap 负责
        // 独立气泡容器: 不包裹大气泡背景, 思考/工具/正文各自成气泡, 与流式 attach() 一致
        layoutParams = LinearLayout.LayoutParams(
            // 青春版同款(2026-12-02 宽度修复): Agent 模式固定满宽, 与流式盒一致,
            // 思考/工具行不再被短文本带窄; 聊天模式维持 WRAP_CONTENT(头像走廊)
            if (ModeConfig.chatMode()) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            width = if (ModeConfig.chatMode()) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.START
            topMargin = dp(Ui.SP2)
        }
    }
    fillAiRich(container, thinking, content, toolsJson, timelineJson, rowSeq) // RECALLSRC_FIX
    return container
}

/** AiRich 行池化绑定（09-28 第二波）：复用外层容器 View 树，先回收旧子树再原地填充 */
internal fun MainActivity.bindAiRichPooled(container: LinearLayout, row: ChatRow.AiRich) {
    recycleAiRichChildren(container)
    fillAiRich(container, row.thinking, row.content, row.tools, row.timeline, row.id) // RECALLSRC_V1

}

/** 回收 AiRich 容器子树：chatWrap 容器/分片 TextView/AI 头像各自入池，保证下次 bind 干净复用 */
internal fun MainActivity.recycleAiRichChildren(container: LinearLayout) {
    while (container.childCount > 0) {
        val child = container.getChildAt(0)
        container.removeViewAt(0)
        if (child.tag == MSG_HEADER_TAG) continue   // D2: 消息头不池化, 直接丢弃
        if (child is LinearLayout && child.orientation == LinearLayout.HORIZONTAL) {
            // chatWrap(AI 侧): [头像, content]; content 可能是分片 TextView 或状态行 col
            for (i in 0 until child.childCount) {
                val c = child.getChildAt(i)
                if (i == 0 && c is TextView) {
                    aiAvatarPool.add(c)
                } else if (c is TextView) {
                    c.text = ""   // 清占位, 防池化行复用残留文本
                    c.minimumHeight = 0   // 09-28: 清等高占位固定高度残留, 防池化行复用高度异常
                    c.setTag(MainActivity.KEY_RENDER_MD, null)   // 09-28 第五波: 清幂等 tag——text 已清空而 tag 残留时,
                    // 同内容行滚回复用会命中 bind 幂等(tag==md)跳过渲染, 上屏空白气泡(只剩思考气泡)
                    c.setOnLongClickListener(null)
                } else if (c is LinearLayout) {
                    c.removeAllViews()   // 状态行 col: 整体丢弃(行数少, 不池化)
                }
            }
            child.removeAllViews()
            aiRichWrapPool.add(child)
        } else if (child is LinearLayout) {
            child.removeAllViews()
        }
    }
}

/** AiRich 容器原地填充（原 aiBubbleWithThinking apply 体）：分片 TextView/AI 头像/chatWrap 从池取用 */

/** 历史气泡的重听小喇叭：与流式气泡底部那颗保持一致 */
internal fun MainActivity.replayIcon(body: String, rowId: Long = -1L): android.view.View =
    android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_voice_on)
        setColorFilter(BUBBLE_AI_TEXT)
        alpha = 0.55f
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        contentDescription = getString(R.string.cd_replay)
        setPadding(0, dp(2), 0, dp(4))
        layoutParams = android.widget.LinearLayout.LayoutParams(dp(22), dp(22))
        val self = this
        fun refresh(on: Boolean) {
            if (on) {
                self.alpha = 1f
                io.github.aixtin.nyral.VoicePulse.start(self, io.github.aixtin.nyral.app.Ui.PRIMARY)
            } else {
                io.github.aixtin.nyral.VoicePulse.stop(self)
                self.setImageResource(R.drawable.ic_voice_on)
                self.setColorFilter(BUBBLE_AI_TEXT)
                self.alpha = 0.55f
            }
        }
        setOnClickListener {
            // 正在念这一条时再点一下就停(与流式收尾喇叭同款, 此前历史侧只会重头再播)
            if (VoiceState.playing && VoiceState.currentRowId == rowId) {
                VoiceSpeaker.stop()
                refresh(false)
            } else {
                refresh(true)
                VoiceSpeaker.replay(body, rowId)
            }
        }
        VoiceState.observe { on -> self.post { refresh(on && rowId > 0L && VoiceState.currentRowId == rowId) } }
        // 挂上时先对一次当前状态(可能错过"开始播放"那一下)
        self.post {
            refresh(VoiceState.playing && rowId > 0L && VoiceState.currentRowId == rowId)
        }
    }

internal fun MainActivity.fillAiRich(container: LinearLayout, thinking: String, content: String, toolsJson: String, timelineJson: String, rowSeq: Long = -1L) { // RECALLSRC_V1
    // D2(2026-11-29): Discord 消息头——连续消息组首条显示 名字+时间
    (chatRows.firstOrNull { it.id == rowSeq } as? ChatRow.AiRich)?.let { hdrRow ->
        if (chatGroupStart(hdrRow)) container.addView(chatMsgHeader(hdrRow))
    }
    // 正文独立气泡(浅色背景, 不折叠), 与流式 appendContent 一致; 阶段2 分片: 超长正文按段落切多段渲染
    // 方案B(2026-10-01): 含表格的消息走块化(render/TableSegmentView), 不再走 markwon span 表格
    fun obtainSegCore(renderContent: String, rawSeg: String): View {
        val col = LinearLayout(this@fillAiRich).apply {
            orientation = LinearLayout.VERTICAL
            background = null
            // 与流式段容器(ensureSegContainer/attachContentView)同口径分模式(2026-12-22):
            // 此前历史侧恒用聊天模式内边距(顶10+margin8), 宽屏模式现场是顶2+margin2,
            // 多正文段(工具交错)时历史块间距比现场多 10dp, 看着像行距变了。
            // D31c: 聊天模式对齐量挂 paddingTop(文本段 10dp/产物卡段 6dp)
            when {
                !ModeConfig.chatMode() -> {
                    setPadding(0, dp(2), 0, dp(Ui.SP2))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(2)
                        bottomMargin = dp(Ui.SP2)
                    }
                }
                ModeConfig.actionTrack() -> {
                    setPadding(dp(Ui.SP1), dp(2), dp(Ui.SP1), dp(Ui.SP2))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(Ui.SP6)
                        topMargin = dp(2)
                        bottomMargin = dp(Ui.SP2)
                    }
                }
                else -> {
                    setPadding(0, dp(if (renderContent.contains("\uD83D\uDCE6 产物")) 6 else 10), 0, dp(Ui.SP2))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(if (renderContent.contains("\uD83D\uDCE6 产物")) 10 else 8)
                        bottomMargin = dp(Ui.SP1)
                    }
                }
            }
        }
        val core = renderCore()
        for (s in core.segments(renderContent)) {
            col.addView(core.renderSegment(this@fillAiRich, s, renderContent, false))
        }
        // 长按弹原文本(与流式路径统一, 2026-12-20): 整树挂监听——此前只到直接子段,
        // 表格的 HorizontalScrollView 不走 View 长按检测, 单元格没监听时长按表格永远不弹
        val longClick = longPressRawListener("static") {
            val _key = if (rowSeq >= 0) rowSeq - sessionBaseSeq else messages.size.toLong() - 1 // RECALLSRC_FIX
            val _rsDbg = if (rowSeq < 0 && activeRecallSrcSeq != _key) null else recallSourceBySeq[_key]
            openRawText(rawSeg, _rsDbg)
        }
        bindLongPressTree(col, longClick)
        return col
    }

    fun obtainSeg(seg: String): View? {
        val renderContent = ModeConfig.stripChatProtocolPrefix(seg)
        if (renderContent.isBlank()) return null   // 空气泡兜底(09-25): 纯协议前缀段不建视图
        // 第四批: 新渲染核心统一所有富文本段——文本段 Markwon 原地渲染 + 表格独立横滑;
        // att:// 卡与产物卡描边由 TextSegmentView 挂 ArtifactCardBorderSpan 保留
        return obtainSegCore(renderContent, seg)
    }

    fun obtainChatWrap(content: View): View {
        if (!ModeConfig.chatMode()) return content
        val row = aiRichWrapPool.removeLastOrNull() ?: LinearLayout(this@fillAiRich).apply {
            orientation = LinearLayout.HORIZONTAL
            // 禁用 baseline 对齐: 气泡与头像均为 TextView, 默认会按文字基线对齐,
            // 导致无文本头像被下推, 短气泡时头像底部超出行边界被裁剪(下边缺角)
            isBaselineAligned = false
            gravity = Gravity.START or Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.START
                // 12-07 两态对齐: 流式侧状态行/正文直接进 contentCol(无行边距), 历史侧此行
                // 原 topMargin SP2 使摘要行整体低 8dp(24px)。消息间间距由外层气泡容器
                // topMargin(SP2) 统一提供, 行内不再叠, 与流式态同口径。
                topMargin = 0
                bottomMargin = 0
            }
        }
        row.removeAllViews()
        val pooled = aiAvatarPool.removeLastOrNull()
        val avatar = pooled?.also { bindAvatar(it as TextView, isAi = true) } ?: aiAvatar()
        row.addView(avatar, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            rightMargin = dp(Ui.SP2)
        })
        row.addView(content, LinearLayout.LayoutParams(
            // 保留内容自身宽度(聊天模式下内容列=chatMaxW 走廊宽, 不能被 WRAP_CONTENT 覆盖)
            content.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }
    val contentSegs = splitLongContent(content)
    // 内联呈现(2026-12-01): 整条回复一个头像——思考行/工具行/正文段按真实顺序竖排在同一列,
    // 列整体包进单个 chatWrap; 每行点击原地展开单事件抽屉(限高 200dp 内部滚动)
    val events = statusEventsOf(timelineJson, thinking, toolsJson)
    // 正文独立段: 按 timeline content 事件精确还原交错顺序(新格式), 旧格式回退全部分片
    val timeline = parseTimeline(timelineJson)
    val col = LinearLayout(this@fillAiRich).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        layoutParams = LinearLayout.LayoutParams(
            // 聊天模式守头像走廊: 列宽=chatMaxW(w-120dp), 工具卡/思考行与正文右缘统一停在
            // 右侧头像内侧, 与使用者气泡右锚点对称;
            // Agent 模式固定满宽(2026-12-02 宽度修复, 青春版同款): 不再随思考文本收窄
            if (ModeConfig.chatMode()) chatMaxW() else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // 首行对齐: 与流式同口径——12-06 实测流式侧正文段不叠 topMargin(列首 昵称底→正文文字顶 25px,
    // 跟在摘要行后 22px), 历史侧 12dp 起步两处都多 8dp(23px)=切后台重绑后块间距变大的根因;
    // 默认起步按流式同口径: Agent 2+2=4dp; 聊天 topMargin 8dp+paddingTop 10dp=18dp(12-07 实测 54px);
    // 摘要行显式传 0 不受影响
    // force: 正文首段无论前面是否已有摘要/思考行, 都按此口径对齐
    fun addSegFirst(v: View, topGapDp: Int = if (ModeConfig.chatMode()) 18 else 4, force: Boolean = false) {
        if (col.childCount == 0 || force) {
            (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(topGapDp) - v.paddingTop
        }
        col.addView(v)
    }
    // 事件行: 按时间线顺序 think→思考行(首行摘要+N字) / tool→工具卡(青春版同款浅色圆角卡)
    // 12-05 双槽同款: 历史消息默认也收成一条摘要(高度恒定), 点摘要弹窗看全部过程
    if (events.isNotEmpty() && !ModeConfig.actionTrack()) {
        // 摘要行顶部间距由气泡容器给, 历史侧不再叠一次 12dp —— 否则比流式态多出 12dp(使用者对比图二偏大)
        // 2026-12-13: 与流式一致 —— 有消息头行就并到那一行(时间在前), 没有才退回正文上方独立一行
        val histHeader = container.findViewWithTag<View>(MSG_HEADER_TAG) as? LinearLayout
        val sumRow = buildProgressSummaryRow(this@fillAiRich, events, histHeader != null)
        if (histHeader != null) histHeader.addView(sumRow) else addSegFirst(sumRow, 0)
    }
    for (e in if (ModeConfig.actionTrack()) events else emptyList()) {
        val isThink = e.type == "think"
        if (!isThink && e.type != "tool") continue
        if (isThink) {
            // 思考行: 扁平通栏, 摘要+N字, 箭头 12dp 图标(收起指右/展开指下)
            val shell = LinearLayout(this@fillAiRich).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tv = TextView(this@fillAiRich).apply {
                textSize = 13f
                setTextColor(THINK_TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                text = thinkingSummaryLine(this@fillAiRich, e.text)
            }
            val arrow = ImageView(this@fillAiRich).apply {
                setImageResource(R.drawable.ic_chevron_up)
                setColorFilter(THINK_TEXT)
                rotation = 90f   // 收起态指右
                contentDescription = getString(R.string.cd_expand)
            }
            shell.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            shell.addView(arrow, LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                marginStart = dp(3)
            })
            shell.rowClick {
                val opened = toggleInlineDrawer(this@fillAiRich, shell, listOf(e), null)
                arrow.animate()?.rotation(if (opened) 180f else 90f)?.setDuration(200)?.start()
            }
            addSegFirst(shell)
        } else {
            // 工具卡: 青春版同款浅色圆角卡, 左「工具 · 名称」右「成功 · 耗时」绿色(耗时随时间线落库, 旧数据无 ms 只显示状态)
            val card = LinearLayout(this@fillAiRich).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = rounded(dp(Ui.R_MD), floatBubbleColor(BUBBLE_AI))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(3)
                    bottomMargin = dp(3)
                }
            }
            val title = TextView(this@fillAiRich).apply {
                textSize = 13f
                setTextColor(BUBBLE_AI_TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                text = ToolIntent.displayTitle(e.name, e.arg, e.title)
            }
            val status = TextView(this@fillAiRich).apply {
                textSize = 11f
                maxLines = 1
                // 耗时(2026-12-01): 时间线存了 ms 则与流式同款「成功 · 耗时」; 旧数据无 ms 退回纯状态
                text = when {
                    e.result.isBlank() -> getString(R.string.tool_running)
                    e.ms > 0L && toolIsError(e.result) -> getString(R.string.tool_status_failed) + toolDurationText(e.ms)
                    e.ms > 0L -> getString(R.string.tool_status_success) + toolDurationText(e.ms)
                    toolIsError(e.result) -> getString(R.string.tool_status_err)
                    else -> getString(R.string.tool_status_ok)
                }
                setTextColor(when {
                    e.result.isBlank() -> toolStatusMuted()
                    toolIsError(e.result) -> TOOL_STATUS_FAIL
                    else -> TOOL_STATUS_OK
                })
            }
            card.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(status, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            card.rowClick {
                toggleInlineDrawer(this@fillAiRich, card, listOf(e), null)
            }
            addSegFirst(card)
        }
    }
    var contentPlaced = false
    if (timeline.isNotEmpty()) {
        timeline.forEach { (type, thinkText, name, arg, result) ->
            if (type == "content" && thinkText.isNotBlank()) {
                obtainSeg(thinkText)?.let { addSegFirst(it, force = !contentPlaced); contentPlaced = true }
            }
        }
        if (!contentPlaced && content.isNotBlank()) {
            contentSegs.forEachIndexed { i, seg ->
                obtainSeg(seg)?.let { r -> addSegFirst(r, force = i == 0 && !contentPlaced); contentPlaced = true }
            }
        }
    } else if (content.isNotBlank()) {
        contentSegs.forEachIndexed { i, seg ->
            obtainSeg(seg)?.let { r -> addSegFirst(r, force = i == 0); contentPlaced = true }
        }
    }
    if (col.childCount > 0) container.addView(obtainChatWrap(col))
    // 语音重播按钮挂这里(而非 aiBubbleWithThinking): 新建与池化重绑两条路径同源,
    // 此前只在新建路径挂, bindAiRichPooled 重绑后按钮丢失
    if (content.isNotBlank()) {
        try {
            container.addView(replayIcon(content, rowSeq))
        } catch (_: Exception) {
        }
    }
}

// ===== Discord 改版第一批: 青春版渲染核心单例(注入母体 Markwon 与渲染锁) =====
private var renderCoreInst: MarkdownContentRenderer? = null
internal fun MainActivity.renderCore(): MarkdownContentRenderer =
    renderCoreInst ?: MarkdownContentRenderer(markwon, markwonRenderLock) { chatMaxW() }.also { renderCoreInst = it }

// 2026-12-13: 与流式同口径, 摘要行回到 12sp(放大到 15sp 试过, 太抢正文)
private const val HIST_SUM_SP = 12f
private const val HIST_SUM_ROW_DP = 26

/** 12-05: 历史消息的过程摘要行 —— 与流式同一套语义: 默认只占一行, 点开才看全部
 *  2026-12-13: inHeader=true 时作为消息头行的一个子 View(与时间同排), 主题色, 尾标 ›;
 *  否则保持老行为(正文上方独立一行, 撑满宽度) */
private fun buildProgressSummaryRow(act: MainActivity, events: List<StatusEvent>, inHeader: Boolean = false): View {
    val chars = events.filter { it.type == "think" }.sumOf { it.text.length }
    val tools = events.count { it.type == "tool" }
    return TextView(act).apply {
        textSize = HIST_SUM_SP
        setTextColor(if (inHeader) Ui.PRIMARY else Ui.SUB)
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        text = statusSummaryText(act, chars, tools)
        // 2026-12-13: 箭头用绘制雪佛龙(compound drawable), 字符 › 会因字体基线偏下
        compoundDrawablePadding = act.dp(3)
        setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, null, Ui.chevronRight(act, Ui.PRIMARY, 10f), null)
        setOnClickListener { showProgressHistoryDialog(act, events) }
        layoutParams = if (inHeader) LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = act.dp(6)
        } else LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, act.dp(HIST_SUM_ROW_DP))
        // 2026-12-13 修: 与流式同口径扣 150dp(时间 + 头行缩进 + 右留白), 否则整行超宽把箭头裁掉
        if (inHeader) maxWidth = (act.chatMaxW() - act.dp(150)).coerceAtLeast(act.dp(100))
    }
}

/** 12-05: 历史过程全文弹窗(纯文本, 不改变列表高度) */
private fun showProgressHistoryDialog(act: MainActivity, events: List<StatusEvent>) {
    val body = progressBodyText(act, events)   // 2026-12-09: 与流式侧同一构建, 格式/截断口径一致
    // 2026-12-07: 系统弹窗换底部只读面板(与门禁/询问共用底座)
    act.showViewerSheet(act.getString(R.string.progress_expand), body)
}
