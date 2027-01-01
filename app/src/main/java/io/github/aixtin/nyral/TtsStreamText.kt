package io.github.aixtin.nyral
import io.github.aixtin.nyral.voice.OralSpeak
import io.github.aixtin.nyral.voice.TtsTextNormalizer
import io.github.aixtin.nyral.voice.VoiceSpeaker

/**
 * 朗读长度选「全文」时的兜底上限（按清理后的字数计）。
 *
 * 官方接口单次请求 / 单个会话最多 10,000 个计费字符，汉字算 2 个、英文字母数字空格算 1 个。
 * 4500 个汉字最多折合 9,000 个计费字符，给标点混排与官方口径留出余量。
 * 原来的 1500 是旧云端音色接口留下的保险值，与 DeepSeek 的额度无关。
 */
internal const val TTS_FULL_TEXT_CHARS = 4500

/** 触顶收尾时认可的断句标点（经过 OralSpeak 之后「；」已变成「。」、「：」已变成「，」） */
private val CAP_STOP_CHARS = charArrayOf('。', '！', '？', '，')

/** 触顶时的收尾位置：额度窗口内最后一个断句标点之后；窗口内一个标点都没有才硬切 */
private fun cappedCut(outgoing: CharSequence, room: Int): Int {
    val stop = outgoing.subSequence(0, room).lastIndexOfAny(CAP_STOP_CHARS)
    return if (stop < 0) room else stop + 1
}

/**
 * 流式朗读的文本累积器（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 不把 LLM 的 16ms 合帧增量原样发给 TTS：先攒到「完整子句」边界，再归一化成可朗读文本。
 * 一条回复只开一个 WebSocket 会话，增量文本进的是同一个合成上下文，
 * 从结构上避开旧版「切成 N 段各自合成」造成的段间断线感（见 654a176 / 45b9e0f）。
 * 会话中途被服务端提前结束时，调用方保留本对象另开会话续念，字数额度跨会话累计。
 *
 * 与整段朗读（VoiceSpeaker.speakText）保持同一套内容规则：
 *  - 表格行、``` 代码块不念。增量是按帧切碎的，一帧里往往只有几个字，
 *    「这一帧有没有竖线」判断不了它是不是表格，所以这里按整行状态（[openLineHasPipe] /
 *    [inCode]）跨帧记账；
 *  - 先过 [OralSpeak] 做口语化（书面连接词、冒号破折号等），再清表情与残留 Markdown；
 *  - 触到朗读长度上限时回退到断句标点处收尾，不念半句话（见 [drain]）。
 *
 * 注意 [TtsTextNormalizer.segmentTextIntoChunks] 的句界正则只认 `.!?` 和换行，
 * 中文正文里的「。！？」不会命中，所以这里单独做中文感知的边界判定。
 */
internal class TtsStreamText(
    maxChars: Int = TTS_FULL_TEXT_CHARS,
    private val minFirstChunk: Int = 24,
) {
    private companion object {
        const val MAX_PENDING = 6000
        const val WEAK_MIN_LEN = 40
        const val FORCE_LEN = 120
        const val CODE_FENCE = "```"
    }

    private val limit = maxOf(1, maxChars)
    private val pending = StringBuilder()
    private val outgoing = StringBuilder()
    private val sent = StringBuilder()
    private var started = false

    /** 当前这一行（还没见到换行）此前是否已经出现过竖线：表格行会被拆到多帧里 */
    private var openLineHasPipe = false

    /** 是否处在 ``` 代码块内部 */
    private var inCode = false

    /** 是否已经因为触顶而截断过：收尾点回退到句末之后字数可能还没到上限，但本轮不该再继续发 */
    private var capped = false

    /** 返回本批可发送的文本；null 表示还没攒够一个子句，或首块抖动闸门未放行 */
    fun onDelta(text: String): String? {
        if (text.isEmpty()) return null
        pending.append(text)
        if (pending.length > MAX_PENDING) pending.delete(0, pending.length - MAX_PENDING)
        val s = pending.toString()
        val cut = lastBoundary(s)
        if (cut > 0) {
            appendCleaned(s.substring(0, cut))
            pending.delete(0, cut)
        }
        val ready = outgoing.isNotEmpty() && (started || outgoing.length >= minFirstChunk)
        if (ready) started = true
        return if (ready) drain() else null
    }

    /** 收尾：把没到边界的尾部半句也送出去；本轮已达字数上限时返回 null */
    fun finish(): String? {
        val tail = pending.toString()
        pending.setLength(0)
        if (tail.isNotBlank()) appendCleaned(tail)
        started = true
        return drain()
    }

    fun sentText(): String = sent.toString()
    fun reachedLimit(): Boolean = capped || sent.length >= limit

    fun reset() {
        pending.setLength(0)
        outgoing.setLength(0)
        sent.setLength(0)
        started = false
        openLineHasPipe = false
        inCode = false
        capped = false
    }

    private fun appendCleaned(raw: String) {
        val kept = speakableLines(raw)
        if (kept.isEmpty()) return
        val spoken = OralSpeak.run(kept)
        val cleaned = TtsTextNormalizer.cleanMarkdownForSpeech(spoken, stripEmojis = true)
        if (cleaned.isEmpty()) return
        // cleanMarkdownForSpeech 会 trim，拼接时补一个空格，避免英文词被粘在一起
        if (outgoing.isNotEmpty() && !outgoing.last().isWhitespace()) outgoing.append(' ')
        outgoing.append(cleaned)
    }

    /**
     * 按行剔除不该朗读的内容（表格行、代码块），返回保留的行；同时维护行状态。
     * 段与段之间以换行为界：除最后一段外都是完整的行，最后一段是尚未结束的行。
     */
    private fun speakableLines(raw: String): String {
        val kept = StringBuilder()
        var start = 0
        while (start < raw.length) {
            val nl = raw.indexOf('\n', start)
            val complete = nl >= 0
            val end = if (complete) nl else raw.length
            if (keepLine(raw.substring(start, end), complete)) {
                kept.append(raw, start, end)
                if (complete) kept.append('\n')
            }
            if (!complete) break
            start = nl + 1
        }
        return kept.toString()
    }

    /** 这一行要不要念；顺带更新 [inCode] 与 [openLineHasPipe] */
    private fun keepLine(line: String, complete: Boolean): Boolean {
        val fence = line.trimStart().startsWith(CODE_FENCE)
        val table = !fence && (openLineHasPipe || line.contains('|'))
        if (fence) inCode = !inCode
        // 行没结束就先记住「这一行出现过竖线」，下一帧接着这一行时才能判断它是表格
        openLineHasPipe = table && !complete
        return !fence && !inCode && !table
    }

    /**
     * 取出额度内可发送的文本。额度不够发完整个待发内容时，回退到最后一个断句标点处收尾，
     * 并去掉结尾的逗号顿号；只有额度窗口内一个标点都没有时才硬切。
     * 收尾之后剩下的额度不足以再读完一句，所以不再继续发送——否则会又硬切出半句话。
     */
    private fun drain(): String? {
        if (capped) {
            outgoing.setLength(0)
            return null
        }
        val room = limit - sent.length
        val cappedNow = room > 0 && outgoing.length > room
        val n = when {
            room <= 0 || outgoing.isEmpty() -> 0
            !cappedNow -> outgoing.length
            else -> cappedCut(outgoing, room)
        }
        if (cappedNow) capped = true
        val raw = if (n == 0) "" else outgoing.substring(0, n)
        val piece = if (cappedNow) raw.trimEnd('，', '、', ' ') else raw
        outgoing.delete(0, n)
        sent.append(piece)
        return piece.takeIf { it.isNotBlank() }
    }

    /** 找最后一个可安全切断的边界：强标点优先，长句用逗号/顿号兜底，超长无标点硬切 */
    private fun lastBoundary(s: String): Int {
        var strong = -1
        var weak = -1
        for (i in s.indices) {
            when (s[i]) {
                '。', '！', '？', '；', '\n', '.', '!', '?' -> strong = i + 1
                '，', ',', '、', '：', ':' -> weak = i + 1
            }
        }
        return when {
            strong > 0 -> strong
            weak > 0 && s.length >= WEAK_MIN_LEN -> weak
            s.length >= FORCE_LEN -> s.length
            else -> -1
        }
    }
}
