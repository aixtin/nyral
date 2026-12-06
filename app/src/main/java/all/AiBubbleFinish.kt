package io.github.aixtin.nyral

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
/**
 * 阶段3 pending 抑制文件/产品卡: AI 流式打字期间(消息未完成, isLoading 态)不展示卡片标记的裸文本,
 * 避免用户看到 "[文件:xxx" 这类半截 markdown 或 "[文件:xxx](att://..)" 原文;
 * 完成(onDone→finishTypeRender)后用完整原文 markdown 渲染真实卡片。
 * 仅作用于打字显示(shownLen 前缀), 不改动累积原文 b.text, 完成后渲染不受影响。
 */
internal fun AiBubbleHolder.suppressCards(raw: String): String {
    if (raw.isEmpty()) return raw
    var s = raw
    // 完整附件标记 -> 轻量占位(不打字机逐字显示 markdown 原文)
    s = s.replace(Regex("""\[文件:[^\]]*\]\(att://[^)]*\)"""), "\uD83D\uDCCE 附件")
    s = s.replace(Regex("""\[视频:[^\]]*\]\(att://[^)]*\)"""), "\uD83D\uDCCE 视频")
    s = s.replace(Regex("""\[图片\]\(att://[^)]*\)"""), "\uD83D\uDDBC\uFE0F 图片")
    s = s.replace(Regex("""\[音频\]\(att://[^)]*\)"""), "\uD83C\uDFA4 音频")
    s = s.replace(Regex("""\[产物:[^\]]*\]\(att://[^)]*\)"""), "\uD83D\uDCE6 产物")
    // 完整 markdown 图片/产品图 -> 占位(URL 尚在流式中或已完整均不展开)
    s = s.replace(Regex("""!\[[^\]]*\]\([^)]*\)"""), "\uD83D\uDDBC\uFE0F 图片")
    // 半截未闭合标记(如 "[文件:" / "[文件:xxx" / "![图片](url") -> 隐藏, 避免显示半成品
    s = s.replace(Regex("""\[(?:文件|视频|图片|音频|产物)[^\]\n]*$"""), "")
    s = s.replace(Regex("""!\[[^\]\n]*$"""), "")
    s = s.replace(Regex("""\[[^\]\n]*\(att://[^)]*$"""), "")
    // 产物卡变体兜底(2026-11-02): 历史快照回灌/模型仿写可能产出 [📦 产物 · x](att://..) 变体,
    // canonical 正则罩不住 -> 打字期间同样只给占位, 不露原文(修复"重启后先见原文再变卡片")
    s = s.replace(Regex("""\[\uD83D\uDCE6[^\]\n]*\]\(att://[^)]*\)"""), "\uD83D\uDCE6 产物")
    s = s.replace(Regex("""\[[^\]\n]*产物[^\]\n]*\]\(att://[^)]*\)"""), "\uD83D\uDCE6 产物")
    s = s.replace(Regex("""\[\uD83D\uDCE6[^\]\n]*$"""), "")
    return s
}

/** 聊天模式兜底: 把模型手滑输出的 Markdown 标记剥成纯文本(软约束失效时的硬兜底)。
 *  仅处理成对/行首的常见 MD 标记, 不误伤正常文本(2*3、外贸价 10-5 等不配对星号不受影响)。 */
internal fun AiBubbleHolder.stripMarkdownForChat(raw: String): String {
    var s = raw.ifBlank { return raw }
    // 代码块: 去掉围栏行, 保留内容
    s = s.replace(Regex("(?s)```[^\\r\\n]*\\r?\\n?(.*?)```"), "$1")
    // 行内代码: `x` -> x
    s = s.replace(Regex("`([^`]+)`"), "$1")
    // 粗斜体/加粗/斜体: ***x*** -> x, **x** -> x, *x* -> x
    s = s.replace(Regex("\\*\\*\\*(.+?)\\*\\*\\*"), "$1")
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("\\*(.+?)\\*"), "$1")
    // 删除线: ~~x~~ -> x
    s = s.replace(Regex("~~(.+?)~~"), "$1")
    // 图片/链接: ![alt](url) -> alt, [text](url) -> text
    s = s.replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    s = s.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
    // 标题: 行首 # -> 去掉
    s = s.replace(Regex("(?m)^\\s*#{1,6}\\s*"), "")
    // 引用: 行首 > -> 去掉
    s = s.replace(Regex("(?m)^\\s*>+\\s*"), "")
    // 无序/有序列表: 行首 - * + 或 1. -> 去掉标记
    s = s.replace(Regex("(?m)^\\s*(?:[-*+]|\\d{1,3}\\.)\\s+"), "")
    // 表格分隔行(|---|---|)整行去掉; 竖线 -> 空格, 并清理行尾多余空格
    s = s.replace(Regex("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$"), "")
    s = s.replace("|", " ")
    s = s.replace(Regex("(?m)[ \\t]+$"), "")
    // 协议前缀(全半角)剥离: 正文不应残留 思考/答案/TOOL 前缀(原生tools分支不做行级剥离, 此处渲染兜底)
    // 思考/TOOL 行整体剔除(思考已由thinking区承载), 答案行仅去前缀保留正文
    s = s.replace(Regex("(?m)^\\s*思考\\s*[:：].*\\r?\\n?"), "")
        .replace(Regex("(?m)^\\s*TOOL\\s*[:：].*\\r?\\n?"), "")
        .replace(Regex("(?m)^\\s*答案\\s*[:：]\\s*"), "")
    // 压缩多余空行, 保留段落分隔
    s = s.replace(Regex("\\n{3,}"), "\n\n").trim()
    return s
}

internal fun AiBubbleHolder.finishContent() {
    VoiceSpeaker.finishTurn(rowSeq)
    waitStage = ""   // 收尾: 等待计时结束
    waitStartMs = 0L
    done = true
    stopLoading()
    if (contentBlocks.isEmpty() && toolBlocks.isEmpty() && thinkingBlocks.isEmpty()) {
        addLine("(无内容)", BUBBLE_AI_TEXT, italic = false)
        return
    }
    sealStatusSummary()   // 收尾定格: 状态行定格为"💭 已思考X字 · 🔧 N个工具"
    freezeProgress()      // 12-05: 收尾收敛, 只留摘要行
    // 未封段的正文章节在此一并收尾(整体完成不再追加)
    activeContent?.let {
        it.done = true
        // 打字机活跃的段由指针追平后自行终切; 未激活(异常兜底)才在此直接终切
        if (!it.typeActive && !ModeConfig.chatPlainText() && it.text.isNotBlank()) {
            segFinal(it)
        }
    }
    activeContent = null
    // 弱机防 ANR(2026-10-27): 收尾显现不再单帧循环全部块——每帧最多 2 段、间隔 40ms 错开;
    // 第四批: 段式段已在屏(segFinal 上屏)直接跳过, 未上屏段现场建容器段式收尾
    var idx = 0
    val revealStep = object : Runnable {
        override fun run() {
            var n = 0
            while (idx < contentBlocks.size && n < 2) {
                val b = contentBlocks[idx++]
                n++
                if (b.revealed) continue   // 段式段已在屏
                b.done = true
                if (!ModeConfig.chatPlainText() && b.text.isNotBlank()) {
                    ensureSegContainer(b)?.let { segFinal(b) }
                } else {
                    finishTypeRender(b)
                    b.revealed = true
                }
            }
            if (idx < contentBlocks.size) uiHandler.postDelayed(this, 40)
        }
    }
    revealStep.run()
    attachReplayRow()
}

/** 收尾定格: 停轮播藏计数, 状态行定格为摘要(可点击展开时间线);
 *  无思考且无工具(纯正文)则整行移除 */
internal fun AiBubbleHolder.sealStatusSummary() {
    statusSealed = true
    cancelCarousel()
    if (ModeConfig.actionTrack()) return   // 行动轨道常显, 不折叠为摘要(方案A)
    val thinkChars = thinkingBlocks.sumOf { it.count }
    val tools = toolBlocks.size
    if (thinkChars <= 0 && tools <= 0) {
        removeStatusRow()
        return
    }
    statusCounter?.visibility = View.GONE
    // 2026-10-25 用户确认: 输出正文时不回退/不转换为"已思考X字",
    // 保留"调用了什么工具、思考了什么"的展示, 正文输出后正常定格
    // 定格 = 保留轮播最后片段(思考尾部摘要/工具名), 仅停轮播隐藏计数; 片段为空才兜底摘要文案
    val cur = (statusSwitcher?.currentView as? TextView)?.text?.toString()
    if (cur.isNullOrBlank()) {
        lastSnippet = statusSummaryText(host, thinkChars, tools)
        statusSwitcher?.setText(lastSnippet)
    }
}

internal fun AiBubbleHolder.removeStatusRow() {
    cancelCarousel()
    if (ModeConfig.actionTrack()) return   // 行动轨道随消息保留(方案A)
    statusWrap?.let { w -> (w.parent as? ViewGroup)?.removeView(w) }
    statusWrap = null
    statusCol = null
    statusSwitcher = null
    statusCounter = null
    statusArrow = null
    timelineView = null
    statusExpanded = false
    lastSnippet = null
    lastThinkChars = 0
}

/**
 * 当前已收到的正文全文(含打字机尚未显示的部分)。
 * 2026-11-06: 正文原本只活在 ContentBlock.text 内存态, onDone 前不落库,
 * 切后台/Activity 重建后 messages 里没有它 → 回来正文空白。此方法供兜底落库与幂等重建使用。
 */
internal fun AiBubbleHolder.plainContent(): String =
    contentBlocks.joinToString("\n\n") { it.text.toString().trimEnd() }.trim()

/** 取全部思考块全文(供持久化到会话历史, 切回会话时恢复思考区) */
internal fun AiBubbleHolder.thinkingSnapshot(): String =
    thinkingBlocks.joinToString("\n\n") { it.text.toString() }

/** 取工具调用序列(供持久化到会话历史, 切回会话时恢复工具行), JSON 数组, 每条含 name/arg/result */
internal fun AiBubbleHolder.toolsSnapshot(): String {
    if (toolBlocks.isEmpty()) return ""
    val sb = StringBuilder("[")
    toolBlocks.forEachIndexed { i, b ->
        if (i > 0) sb.append(',')
        sb.append('{')
            .append("\"name\":").append(jsonEscape(b.name))
            .append(",\"arg\":").append(jsonEscape(b.arg))
            .append(",\"result\":").append(jsonEscape(b.result ?: ""))
            .append('}')
    }
    sb.append(']')
    return sb.toString()
}

/**
 * 取思考/工具/正文交错时间线(供持久化到会话历史, 切回会话时恢复交替顺序), JSON 数组:
 * [{"type":"think","text":...},{"type":"tool","name":...,"arg":...,"result":...},{"type":"content"}, ...]
 */
internal fun AiBubbleHolder.timelineSnapshot(): String {
    if (timelineEvents.isEmpty()) return ""
    val sb = StringBuilder("[")
    timelineEvents.forEachIndexed { i, e ->
        if (i > 0) sb.append(',')
        when (e) {
            is AiBubbleHolder.ThinkingBlock -> sb.append('{')
                .append("\"type\":\"think\"")
                .append(",\"text\":").append(jsonEscape(e.text.toString()))
                .append('}')
            is AiBubbleHolder.ToolBlock -> {
                sb.append('{')
                    .append("\"type\":\"tool\"")
                    .append(",\"name\":").append(jsonEscape(e.name))
                    .append(",\"arg\":").append(jsonEscape(e.arg))
                    .append(",\"result\":").append(jsonEscape(e.result ?: ""))
                // 耗时落库(2026-12-01): 已回填结果的工具卡随时间线存 ms, 历史恢复显示「成功 · 耗时」;
                // 运行中(result=null)不存, 防止把半程耗时当最终值
                if (e.result != null) {
                    val ms = if (e.durationMs > 0) e.durationMs
                             else if (e.startMs > 0L) System.currentTimeMillis() - e.startMs
                             else 0L
                    if (ms > 0L) sb.append(",\"ms\":").append(ms)
                }
                sb.append('}')
            }
            is AiBubbleHolder.ContentBlock -> if (e.text.isNotBlank()) sb.append('{')   // 空白段不持久化(09-24 空气泡修复)
                .append("\"type\":\"content\"")
                .append(",\"text\":").append(jsonEscape(e.text.toString()))
                .append('}')
        }
    }
    sb.append(']')
    return sb.toString()
}

internal fun AiBubbleHolder.jsonEscape(s: String): String {
    val sb = StringBuilder("\"")
    for (ch in s) {
        when (ch) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
        }
    }
    sb.append('"')
    return sb.toString()
}

/** 出错清理(2026-10-29 温和化): 停活动指示/停逐字, 不再气泡内红字——错误卡由 MainActivity 成行展示 */
internal fun AiBubbleHolder.showError() {
    waitStage = ""   // 错误: 等待计时结束
    waitStartMs = 0L
    removeStatus()
    stopLoading()
    removeStatusRow()   // 出错: 状态行(轮播/计数)整体移除, 不再残留活动指示
    contentBlocks.forEach { it.typeActive = false }   // 出错即停打
    TypewriterCenter.unregister(this)
    removeBodyDots()   // 三点占位一并撤掉, 流式行随后整体移除
    done = true
}

internal fun AiBubbleHolder.removeStatus() {
    statusView?.let { bubbleBox?.removeView(it) }
    statusView = null
}

internal fun AiBubbleHolder.addLine(text: String, color: Int, italic: Boolean, selectable: Boolean = true): TextView {
    val tv = TextView(host).apply {
        this.text = text
        textSize = Ui.FS_BASE
        setTextColor(color)
        if (italic) setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.ITALIC))
        setPadding(0, host.dp(2), 0, host.dp(2))
        // 自适应上限: 与正文气泡同一基准(Agent=全屏 / 聊天=chatMaxW)
        maxWidth = host.chatMaxW()
    }
    addChatBubble(tv)   // 内联呈现: 走挂载路由(聊天模式进单头像列)
    // 交互行(点击展开/收起)不能 textIsSelectable: 该模式下首次点击会被文本选择机制吞掉, 需点两次才响应
    if (selectable) host.makeCopyable(tv)
    return tv
}

/** 回答气泡底部的小喇叭：重播本条回复（走缓存，不重复计费） */
internal fun AiBubbleHolder.attachReplayRow() {
    val box = bubbleBox ?: return
    val body = contentBlocks.joinToString("\n") { it.text }
    if (body.isBlank()) return
    val d = box.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt() + 0
    val tv = android.widget.ImageView(box.context).apply {
        setImageResource(R.drawable.ic_voice_on)
        setColorFilter(BUBBLE_AI_TEXT)
        alpha = 0.55f
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        contentDescription = box.context.getString(R.string.cd_replay)
        setPadding(0, dp(2), 0, dp(4))
        layoutParams = android.widget.LinearLayout.LayoutParams(dp(22), dp(22))
        val self = this
        fun refresh(on: Boolean) {
            if (on) {
                self.alpha = 1f
                io.github.aixtin.nyral.VoicePulse.start(self, io.github.aixtin.nyral.Ui.PRIMARY)
            } else {
                io.github.aixtin.nyral.VoicePulse.stop(self)
                self.setImageResource(R.drawable.ic_voice_on)
                self.setColorFilter(BUBBLE_AI_TEXT)
                self.alpha = 0.55f
            }
        }
        setOnClickListener {
            // 正在念这一条时再点一下就停(以前无论点几次都只是重播, 变灰也只是状态闪了一下)
            if (VoiceState.playing && VoiceState.currentRowId == rowSeq) {
                VoiceSpeaker.stop()
                refresh(false)
            } else {
                refresh(true)
                VoiceSpeaker.replay(body, rowSeq)
            }
        }
        VoiceState.observe { on ->
            self.post { refresh(on && rowSeq > 0L && VoiceState.currentRowId == rowSeq) }
        }
        // 喇叭是收尾才挂上的，可能错过“开始播放”那一下；挂上时先对一次当前状态
        self.post {
            refresh(VoiceState.playing && rowSeq > 0L && VoiceState.currentRowId == rowSeq)
        }
    }
    box.addView(tv)
}
