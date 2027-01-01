package io.github.aixtin.nyral.chat

import android.graphics.Typeface
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.update.markdown
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.freezeProgress
import io.github.aixtin.nyral.makeCopyable
import io.github.aixtin.nyral.replayIcon
/**
 * 阶段3 pending 抑制文件/产品卡: AI 流式打字期间(消息未完成, isLoading 态)不展示卡片标记的裸文本,
 * 避免使用者看到 "[文件:xxx" 这类半截 markdown 或 "[文件:xxx](att://..)" 原文;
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

internal fun AiBubbleHolder.finishContent() {
    VoiceSpeaker.finishTurn(rowSeq)
    done = true
    stopLoading()
    if (contentBlocks.isEmpty() && toolBlocks.isEmpty() && thinkingBlocks.isEmpty()) {
        addLine("(无内容)", BUBBLE_AI_TEXT, italic = false)
        return
    }
    if (contentBlocks.isEmpty() && toolBlocks.isEmpty() && thinkingBlocks.isNotEmpty()) {
        // 空正文占位(2026-12-09): 重试后仍只思考无正文, 明确提示不再静默
        addLine("(这轮只输出了思考, 没有正文)", THINK_TEXT, italic = true)
    }
    freezeProgress()      // 12-05: 收尾收敛, 只留摘要行
    // 未封段的正文章节在此一并收尾(整体完成不再追加)
    activeContent?.let {
        it.done = true
        // 打字机活跃的段由指针追平后自行终切; 未激活(异常兜底)才在此直接终切
        if (!it.typeActive && it.text.isNotBlank()) {
            segFinal(it)
        }
    }
    activeContent = null
    // 兜底: 帧循环可能已退出(冻结期间被 unregister/异常), 收尾追平必须跑完, 否则正文停在不可见态
    if (contentBlocks.any { it.typeActive && !it.typeFinishedRender }) TypewriterCenter.register(this)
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
                // 12-09: 打字机活跃段交给逐帧追平(收尾按限速曲线揭示), 不整段糊出 ——
                // 旧逻辑在此 segFinal 整段瞬间上屏, 正是"首行慢打、其余闪现"的根因(日志取证 23:19)
                if (b.typeActive && !b.typeFinishedRender) {
                    continue
                }
                if (b.text.isNotBlank()) {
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

/** 强制收尾(2026-12-12 抄底): 流式行转正前把还没追平的段一次性推到全文并注销帧循环。
 *  旧版转正只置空 activeAiHolder, holder 仍挂在 TypewriterCenter 里继续空转——被冻结时
 *  永远等不到解冻, 它就成了无人认领的孤儿(真机取证: 单例空转 7594 次, 跨近两小时)。 */
internal fun AiBubbleHolder.forceFinishTypewriter() {
    for (b in contentBlocks) {
        if (b.typeFinishedRender) continue
        b.shownLen = b.text.length
        b.done = true
        if (b.segApplier != null && b.text.isNotBlank()) {
            segFinal(b)
        } else {
            finishTypeRender(b)
            b.revealed = true
        }
    }
    TypewriterCenter.unregister(this)
}

/** 出错清理(2026-10-29 温和化): 停活动指示/停逐字, 不再气泡内红字——错误卡由 MainActivity 成行展示 */
internal fun AiBubbleHolder.showError() {
    stopLoading()
    contentBlocks.forEach { it.typeActive = false }   // 出错即停打
    TypewriterCenter.unregister(this)
    removeBodyDots()   // 三点占位一并撤掉, 流式行随后整体移除
    done = true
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
            .append(",\"title\":").append(jsonEscape(b.title))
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
                    .append(",\"title\":").append(jsonEscape(e.title))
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

/** 回答气泡底部的小喇叭：重播本条回复（走缓存，不重复计费）。
 *  2026-12-07: 与历史侧 replayIcon 合并为单实现——此前两份拷贝行为漂移
 *  (历史侧缺"播放中再点停止"与挂载时状态对齐) */
internal fun AiBubbleHolder.attachReplayRow() {
    val box = bubbleBox ?: return
    val body = contentBlocks.joinToString("\n") { it.text }
    if (body.isBlank()) return
    box.addView(host.replayIcon(body, rowSeq))
}
