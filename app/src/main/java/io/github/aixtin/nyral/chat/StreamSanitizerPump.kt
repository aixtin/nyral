package io.github.aixtin.nyral.chat
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.model.xmlTagsClosed

/** StreamSanitizer 主循环: 字符级泵送/吞块/上屏缓冲(扩展函数, 状态在主类)。 */

internal fun StreamSanitizer.pump(final: Boolean) {
    while (true) {
        if (suppressOneNewline && buf.isNotEmpty()) {
            if (buf[0] == '\n') buf.deleteCharAt(0)
            suppressOneNewline = false
        }
        if (blockActive) {
            pumpBlock(final)
            if (blockActive) return
            continue
        }
        if (inFence) {
            val close = buf.indexOf("```")
            if (close >= 0) {
                out.append(buf, 0, close + 3)
                buf.delete(0, close + 3)
                inFence = false
                continue
            }
            if (final) {
                out.append(buf); buf.setLength(0)
                return
            }
            val keep = trailingBackticks()
            if (buf.length > keep) {
                out.append(buf, 0, buf.length - keep)
                buf.delete(0, buf.length - keep)
            }
            return
        }

        // 批次 C: 方括号壳([tool_call])不带 '<', 只找 '<' 会把它整段当正文放行,
        // 必须把 '[' 也作为候选切点, 由 classify 决定吞还是放行。
        val ltRaw = buf.indexOf("<")
        val brRaw = buf.indexOf("[")
        val lt = when {
            ltRaw < 0 -> brRaw
            brRaw < 0 -> ltRaw
            else -> minOf(ltRaw, brRaw)
        }
        val fence = buf.indexOf("```")
        if (fence >= 0 && (lt < 0 || fence < lt)) {
            val atLineStart = fence == 0 || buf[fence - 1] == '\n'
            out.append(buf, 0, fence + 3)
            buf.delete(0, fence + 3)
            if (atLineStart) inFence = true
            continue
        }
        if (lt < 0) {
            if (final) {
                out.append(buf); buf.setLength(0)
                return
            }
            val keep = trailingBackticks()
            if (buf.length > keep) {
                out.append(buf, 0, buf.length - keep)
                buf.delete(0, buf.length - keep)
            }
            return
        }
        // '<' 之前的都是干净正文
        if (lt > 0) {
            out.append(buf, 0, lt)
            buf.delete(0, lt)
        }
        when (classify(final)) {
            Cls.NEED_MORE -> {
                // 硬滞后上限: 判定不出又囤太久(正文里塞了奇怪的开括号), 按正文放行,
                // 否则整条流会被一个孤立的 '[' 卡住
                if (buf.length > StreamSanitizer.LAG_HARD) { out.append(buf[0]); buf.deleteCharAt(0); continue }
                return
            }
            Cls.PLAIN -> { out.append(buf[0]); buf.deleteCharAt(0) }
            Cls.SHELL -> {
                // 孤立闭合壳(</xxx> 或 [/xxx]): 只吞标签本身, 不开启块 —— 否则块没有闭合条件,
                // 会把后面的正常正文一路吞到 EOF(批次D-1 真机存量数据实测)。
                if (buf.startsWith("</") || buf.startsWith("[/")) {
                    val closeAt = buf.indexOf(if (buf.startsWith("</")) '>' else ']')
                    if (closeAt < 0) return
                    val tag = buf.substring(0, closeAt + 1)
                    buf.delete(0, closeAt + 1)
                    suppressOneNewline = true
                    emit(Delta.LeakDropped("orphan-close", tag.take(256), false))
                    continue
                }
                startBlock()
            }
        }
    }
}

private fun StreamSanitizer.pumpBlock(final: Boolean) {
    var i = 0
    while (i < buf.length) {
        val c = buf[i]
        blockBuf.append(c)
        i++
        if (c == '>' || c == '}' || c == '\n') {
            if (blockLooksComplete(blockBuf)) {
                buf.delete(0, i)
                finishBlock(forced = false)
                return
            }
        }
        if (blockBuf.length >= StreamSanitizer.MAX_BLOCK) {
            buf.delete(0, i)
            finishBlock(forced = true)
            return
        }
    }
    buf.setLength(0)
    if (final) finishBlock(forced = true)
}

// ================= 判定 =================

private fun StreamSanitizer.startBlock() {
    blockActive = true
    blockBuf.setLength(0)
    flushOut()
}

/**
 * 结算当前块。
 * @param forced 是否因 EOF/断链/超长而强制结算(此时块可能不完整)
 * @param abort  断链收口(不产生 NeedRetry)
 */
internal fun StreamSanitizer.finishBlock(forced: Boolean, abort: Boolean = false) {
    val raw = blockBuf.toString()
    blockActive = false
    blockBuf.setLength(0)
    suppressOneNewline = true
    // 批次 C(2026-11-19): 只有"自然闭合"的块才允许产出 ToolCall。
    // 之前 XML 缓冲分流时, 半截块靠 xmlTagsClosed 判定不完整才被丢弃; 收敛到净化器后
    // 若仍对 forced(EOF/断链/超长)块直接 parseBlock, 半截 <invoke name="sh_run"><parameter ...>id;uname -a
    // 会被解析成 sh_run|{} 真去执行(参数全丢), 实测弹出工具确认框 —— 这是比泄漏更严重的问题。
    val complete = blockLooksComplete(raw)
    val parsed = if (complete) parseBlock(raw) else null
    when {
        parsed != null -> emit(Delta.ToolCall(parsed.first, parsed.second))
        // 只吞到一个壳前缀(如收流后被掐断的 "[/"): 既没形成标签也没形成 JSON, 属残渣, 不必重试
        !raw.contains('>') && !raw.contains(']') && !raw.contains('{') -> Unit
        abort -> emit(Delta.LeakDropped("abort-residue", raw.take(256), false))
        forced -> emit(Delta.NeedRetry("leak-block-truncated"))
        else -> emit(Delta.LeakDropped("unparsable", raw.take(256), true))
    }
    flushOut()
}

internal fun StreamSanitizer.flushOut() {
    if (out.isEmpty()) return
    val text = out.toString()
    out.setLength(0)
    emit(Delta.Content(text))
}

private fun StreamSanitizer.trailingBackticks(): Int {
    var n = 0
    var i = buf.length - 1
    while (i >= 0 && buf[i] == '`' && n < 3) { n++; i-- }
    return n
}

// ================= 泄漏块解析(离线职责, 不参与上屏判定) =================
