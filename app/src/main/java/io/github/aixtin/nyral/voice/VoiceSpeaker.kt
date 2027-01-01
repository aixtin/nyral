package io.github.aixtin.nyral.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.github.aixtin.nyral.Diag as Log
import java.util.Locale
import io.github.aixtin.nyral.browser.Engine
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.DeepSeekTtsStream
import io.github.aixtin.nyral.TTS_FULL_TEXT_CHARS
import io.github.aixtin.nyral.TtsStreamText

/**
 * 回复朗读引擎（第一版：系统 TextToSpeech）。
 *
 * 设计移植自 Google AI Edge Gallery 的语音管线（Apache 2.0，
 * https://github.com/google-ai-edge/gallery）：
 *   流式 delta → 缓冲 → 按句切块 → 归一化 → 逐句入队朗读
 * 文本归一化见 [TtsTextNormalizer]（原样搬运，保留 Apache 头）。
 *
 * 与 Gallery 的差异：
 *  1. 去掉 Hilt/Flow/Optional，改成单例 + 直接回调，贴合本项目风格；
 *  2. 引擎选择改为「默认引擎 + 逐个已安装引擎」回退——国内 ROM 常常没有默认 TTS，
 *     但小米等厂商会自带一个 synth 服务（com.xiaomi.mibrain.speech），
 *     不指定包名初始化必然 status=-1。
 */
object VoiceSpeaker {

    private const val TAG = "NyralVoice"
    private const val MAX_BUFFER = 6000
    /** 一轮回复里最多续念几次：正常停顿续念不花额外代价，上限只用于兜住极端的反复断线 */
    private const val MAX_STREAM_RESUMES = 8

    private var appCtx: Context? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var initFailed = false
    private var rateApplied = -1f
    private var seq = 0
    /** 已入队还没播完的句子数：系统引擎靠它决定什么时候熄灯 */
    private val inflight = java.util.concurrent.atomic.AtomicInteger(0)
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private var focusRequest: android.media.AudioFocusRequest? = null

    /**
     * 音频焦点(2026-12-05): 之前完全不申请焦点, 念着的时候切到抖音, 两路声音直接叠在一起。
     * 现在出声前拿 AUDIOFOCUS_GAIN_TRANSIENT, 别人要播时会回调 LOSS, 立刻停。
     */
    private val focusListener = android.media.AudioManager.OnAudioFocusChangeListener { change ->
        if (change == android.media.AudioManager.AUDIOFOCUS_LOSS ||
            change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) {
            Log.i(TAG, "audio focus loss=$change, stop")
            stop()
        }
    }

    private var engineNames: List<String?> = emptyList()
    private var engineTry = 0

    private val buf = StringBuilder()
    private var inCode = false

    // ===== 流式朗读（阶段1）=====
    /** 当前活跃的 WS 会话；finishText 后仍保留引用，直到结束回调才能取消尾段播放 */
    @Volatile private var stream: DeepSeekTtsStream? = null
    /** 本轮流式已终止（读完 / 被打断 / 不可续念的失败），不再起新会话、也不再批量补念 */
    private var streamAborted = false
    /** 本轮累积器：从 newTurn 活到本轮结束，跨多个会话累计字数并保留表格/代码块的行状态 */
    private var streamText = TtsStreamText()

    /** 流式会话代际：每开新会话或停止时 +1；旧会话迟到的收尾回调据此作废，不会误清新会话的状态 */
    private var streamGen = 0

    /** 本轮是否走流式引擎：首个正文增量时确定，之后不再回头（避免中途改设置导致两条链路各拿半截文本） */
    private var streamMode = false

    /** 本轮是否已经开过流式会话：开过之后会话若提前结束，要等攒出完整句子再续开，不为一帧空白去连 */
    private var streamOpened = false

    /** 本轮已经续念（额外开会话）的次数 */
    private var streamResumes = 0

    /** 本轮正文是否已经全部送完（finish_text 已发）：之后连接再断也没有文字可续念，按本轮结束处理 */
    private var finishTextSent = false

    /** 整段朗读的代际：每次发起合成时 +1，旧合成迟到的结束回调据此作废，不会误还新一次合成的音频焦点 */
    private var speakGen = 0

    // ===== 流式轮次缓存（重听零请求）=====
    /** 本轮流式音频的临时落盘文件与写入句柄：跨续念会话追加，轮次定局时改名入库 */
    private var cacheTmp: java.io.File? = null
    private var cacheOut: java.io.FileOutputStream? = null
    /** 缓存入库后的最终路径（settleStream 定局时无 rowId/voice 上下文，提前记下） */
    private var cacheFinal: java.io.File? = null

    /** 不实现 Listener 接口，避免改变本 object 的静态检查签名 */
    private fun streamListener(gen: Int): DeepSeekTtsStream.Listener =
        object : DeepSeekTtsStream.Listener {
            override fun onStreamFinished() {
                ui.post { settleStream(gen, resumable = false) }
            }

            override fun onStreamEndedEarly() {
                ui.post {
                    // 官方 60 秒没收到文字会结束会话（典型场景：回复中途调用工具）。这一轮还没读完，
                    // 后面的文字到了另开会话接着念；已经念过的不重念，不会重复出声和计费
                    settleStream(gen, resumable = !finishTextSent && canResume())
                }
            }

            override fun onStreamFailed(reason: String, audioStarted: Boolean) {
                ui.post {
                    Log.w(TAG, "tts stream failed: " + reason + " audioStarted=" + audioStarted)
                    // 出过声说明合成链路本身是通的，中途断开多为偶发，值得续念；
                    // 从未出声多半是鉴权、限流或断网，续念只会反复失败，交给气泡上的重听按钮
                    settleStream(gen, resumable = !finishTextSent && audioStarted && canResume())
                }
            }
        }

    private fun canResume(): Boolean = streamResumes < MAX_STREAM_RESUMES

    /**
     * 流式会话收尾（读完 / 提前结束 / 失败），只处理仍属于当前代际的会话。
     * 无论哪种结束都要交还音频焦点：否则被朗读暂停的音乐在朗读结束后不会自己恢复。
     * [resumable] 为 true 表示本轮正文还没读完：保留累积器，等后续文字到了另开会话续念。
     * 不可续念的失败不自动重合成（避免重复计费/重复出声），气泡上的重听按钮走整段链路。
     */
    private fun settleStream(gen: Int, resumable: Boolean) {
        if (gen != streamGen) return
        stream = null
        VoiceState.set(false)
        abandonFocus()
        if (resumable) {
            Log.i(TAG, "stream ended early, will resume when more text arrives")
            return
        }
        streamAborted = true
        streamText.reset()
        buf.setLength(0)
        commitCache()
    }

    /** 轮次定局：临时缓存改名入库（空文件直接弃置），供重听零请求命中 */
    private fun commitCache() {
        try {
            cacheOut?.close()
        } catch (_: Exception) {
        }
        cacheOut = null
        val tmp = cacheTmp
        cacheTmp = null
        val final = cacheFinal
        cacheFinal = null
        if (tmp == null || final == null) return
        if (tmp.exists() && tmp.length() > 0L) {
            if (tmp.renameTo(final)) {
                Log.i(TAG, "stream cache saved bytes=" + final.length())
                appCtx?.let { DeepSeekTts.trimCachePublic(it) }
            } else {
                Log.w(TAG, "stream cache rename failed")
                tmp.delete()
            }
        } else {
            tmp.delete()
        }
    }

    /** 轮次作废（打断/出错/新轮开始）：丢弃未定局的临时缓存 */
    private fun abortCache() {
        try {
            cacheOut?.close()
        } catch (_: Exception) {
        }
        cacheOut = null
        cacheTmp?.delete()
        cacheTmp = null
        cacheFinal = null
    }

    /** 引擎还在初始化时先攒着，ready 后一次性补播（否则第一句必丢） */
    private val pending = ArrayList<Pair<String, Long>>()

    /** Application 启动时调用一次，只存 Context，不建引擎 */
    fun attach(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    /** 新回合开始：打断上一段朗读，清空缓冲 */
    fun newTurn() {
        tableAnnounced = false
        noticePending = false
        stop()
        streamAborted = false
        streamMode = false
        streamOpened = false
        streamResumes = 0
        finishTextSent = false
        streamText = TtsStreamText(maxChars = spokenLimit())
    }

    /** 流式正文增量：走流式引擎时边生成边送 TTS；否则只缓冲到收尾批量合成 */
    fun feed(delta: String, rowId: Long = 0L) {
        val ctx = appCtx ?: return
        if (delta.isEmpty() || streamAborted || !VoiceConfig.enabled(ctx)) return
        if (streamMode || shouldUseStream(ctx)) {
            streamMode = true
            feedStream(delta, rowId, ctx)
        } else {
            feedBatch(delta)
        }
    }

    /**
     * 流式链路。本轮首个正文增量就开会话（握手约 0.3s，和攒首句并行）；
     * 会话被提前结束之后，要等攒出完整句子才续开，不为一帧空白去连。
     */
    private fun feedStream(delta: String, rowId: Long, ctx: Context) {
        // 表格行与代码块由累积器按整行状态跳过；逐帧过滤会把不含竖线的单元格漏进朗读
        val piece = streamText.onDelta(sanitizeDelta(delta))
        val active = when {
            stream != null -> stream
            piece == null && streamOpened -> null
            else -> startStream(ctx, rowId)
        }
        if (piece != null) active?.pushText(piece)
    }

    /** 批量链路：只缓冲，整篇收完再合成，表格/标题之间的模型生成时间不变成朗读空档 */
    private fun feedBatch(delta: String) {
        val clean = batchDelta(delta) ?: return
        buf.append(clean)
        if (buf.length > MAX_BUFFER) buf.delete(0, buf.length - MAX_BUFFER)
    }

    /** 批量引擎的逐帧过滤：去掉表格行与协议标签，返回可朗读文本 */
    private fun batchDelta(delta: String): String? {
        // 表格在流式里会被切成半行（前一块是「| 维度 | A.」，后一块是「设备端离线 | B.」），
        // 光靠整行匹配拦不住。含竖线的行一律不念：正常中文正文几乎不会出现 |。
        val noTable = if (delta.contains('|')) {
            delta.split("\n").filter { !it.contains('|') }.joinToString("\n")
        } else delta
        val clean = if (noTable.isBlank()) "" else sanitizeDelta(noTable)
        return clean.takeIf { it.isNotEmpty() }
    }

    /** 本回合正文结束：流式链路把尾巴送出去并通知服务端收尾；批量引擎把剩余半句念掉 */
    fun finishTurn(rowId: Long = 0L) {
        if (streamMode) {
            finishStream(stream, rowId)
        } else if (!streamAborted && appCtx?.let { VoiceConfig.enabled(it) } == true) {
            drain(force = true, rowId = rowId)
        }
    }

    private fun finishStream(active: DeepSeekTtsStream?, rowId: Long) {
        val ctx = appCtx
        if (streamAborted || ctx == null) return
        val tail = streamText.finish()
        val s = when {
            active != null -> active
            tail.isNullOrEmpty() -> null
            // 上一个会话已被服务端提前结束，正文还有尾巴：补开一个会话念完
            else -> startStream(ctx, rowId)
        }
        if (!tail.isNullOrEmpty()) s?.pushText(tail)
        // 已送字数 + 是否触顶 + 续念次数：排查「读一半就停」时，先分清是朗读长度上限还是会话异常
        val sentLen = streamText.sentText().length
        Log.i(
            TAG, "stream text done sent=" + sentLen + " limitHit=" + streamText.reachedLimit() +
                " resumes=" + streamResumes
        )
        s?.finishText()
        if (s != null) finishTextSent = true
        buf.setLength(0)
        inCode = false
    }

    /** 停止朗读并清空状态（使用者打断 / 切会话 / 关闭开关） */
    fun stop() {
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "stop: ${e.message}")
        }
        try {
            DeepSeekTts.stop()
        } catch (_: Exception) {
        }
        try {
            stream?.cancel()
        } catch (_: Exception) {
        }
        stream = null
        streamGen++
        streamAborted = true
        streamText.reset()
        abortCache()
        buf.setLength(0)
        inCode = false
        inflight.set(0)
        VoiceState.set(false)
        abandonFocus()
    }

    /** 本轮异常收尾（onError）：掐掉流式 TTS，错误标记不进朗读，气泡重听按钮仍可用 */
    fun abortTurn() {
        try {
            stream?.cancel()
        } catch (_: Exception) {
        }
        stream = null
        streamGen++
        streamAborted = true
        streamText.reset()
        abortCache()
        buf.setLength(0)
        inCode = false
        VoiceState.set(false)
        abandonFocus()
    }

    // ===== 流式内部 =====

    private fun shouldUseStream(ctx: Context): Boolean =
        VoiceConfig.streamTts(ctx) &&
            VoiceConfig.ttsEngine(ctx) == "deepseek" &&
            DeepSeekTts.available(ctx)

    /**
     * 开一条新的 WS 会话。本轮首个正文增量时调用；之后只在会话被服务端提前结束、又有新句子时调用（续念）。
     * 续念沿用同一个累积器：字数额度跨会话累计，表格/代码块的行状态也不会断。
     */
    private fun startStream(ctx: Context, rowId: Long): DeepSeekTtsStream {
        if (streamOpened) streamResumes++
        streamOpened = true
        requestFocus()
        if (cacheTmp == null) {
            val final = DeepSeekTts.streamCacheFile(ctx, rowId, VoiceConfig.deepseekVoice(ctx))
            cacheFinal = final
            cacheTmp = java.io.File(final.absolutePath + ".tmp")
            cacheOut = try {
                java.io.FileOutputStream(cacheTmp)
            } catch (_: Exception) {
                cacheTmp = null
                cacheFinal = null
                null
            }
        }
        val out = cacheOut
        val s = DeepSeekTtsStream(
            rowId, VoiceConfig.deepseekVoice(ctx), VoiceConfig.deepseekKey(ctx), streamListener(++streamGen),
            onPcm = out?.let { o ->
                { bytes ->
                    try {
                        o.write(bytes)
                    } catch (_: Exception) {
                    }
                }
            }
        )
        stream = s
        s.start()
        Log.i(TAG, "stream start rowId=" + rowId + " resumes=" + streamResumes)
        return s
    }

    /** 朗读长度：设置里的 0 表示全文，受官方单次额度限制，兜底 [TTS_FULL_TEXT_CHARS] */
    private fun spokenLimit(): Int {
        val limit = appCtx?.let { VoiceConfig.readLimit(it) } ?: 0
        return if (limit <= 0) TTS_FULL_TEXT_CHARS else limit
    }

    /** 整段朗读结束（读完 / 出错 / 被打断）：交还音频焦点。只处理仍是当前代际的那一次 */
    private fun settleSpeak(gen: Int) {
        if (gen != speakGen) return
        abandonFocus()
    }

    /** 关闭开关时调用：停声音并释放引擎 */
    fun release() {
        stop()
        try {
            tts?.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "shutdown: ${e.message}")
        }
        tts = null
        ready = false
        initFailed = false
        rateApplied = -1f
        engineNames = emptyList()
        engineTry = 0
    }

    // ===== 内部 =====

    /** 去掉可能漏过来的协议标签（<tool_call> 等），避免被念出来 */
    private fun sanitizeDelta(raw: String): String =
        raw.replace(Regex("<[a-zA-Z_/][^>\\n]{0,40}>"), " ")

    private fun drain(force: Boolean, rowId: Long = 0L) {
        if (buf.isEmpty()) return

        // 1) 代码块整体跳过：流式下 ``` 可能被切成半截，末尾两个反引号先留在缓冲里
        while (true) {
            val s = buf.toString()
            val idx = s.indexOf("```")
            if (idx < 0) break
            if (!inCode) {
                speakText(s.substring(0, idx), rowId)
                inCode = true
            } else {
                inCode = false
            }
            buf.delete(0, idx + 3)
        }
        if (!inCode && buf.length >= 2 && buf.endsWith("``")) {
            val keep = buf.substring(buf.length - 2)
            buf.setLength(buf.length - 2)
            drainText(force, rowId)
            buf.append(keep)
            return
        }
        if (inCode) {
            if (buf.length > 16) buf.delete(0, buf.length - 16)
            return
        }
        drainText(force, rowId)
    }

    private fun drainText(force: Boolean, rowId: Long = 0L) {
        val text = buf.toString()
        if (text.isBlank()) {
            if (force) buf.setLength(0)
            return
        }
        if (force) {
            // 整篇一次合成：一个 wav、一次播放，段与段之间不会再有“断线又接上”
            speakText(text, rowId)
            buf.setLength(0)
            return
        }
        val chunks = TtsTextNormalizer.segmentTextIntoChunks(text, includeIncompleteTail = false)
        if (chunks.isEmpty()) return
        var consumed = 0
        for (c in chunks) {
            speakText(c.cleanSpokenText, rowId)
            consumed = c.endIndex
        }
        if (consumed > 0 && consumed <= buf.length) buf.delete(0, consumed)
        if (force) buf.setLength(0)
    }

    @Volatile private var tableAnnounced = false
    @Volatile private var noticePending = false

    private fun speakText(raw: String, rowId: Long = 0L) {
        var t = OralSpeak.run(raw).trim()
        // 中断/超时的系统状态串不是给人听的内容，念出来只剩噪音
        t = t.replace(Regex("[（(]已停止[^）)\n]*[）)]"), "").replace(Regex("[（(]上游超时[^）)\n]*[）)]"), "").trim()
        // 表格不念；流式分块会把同一张表切成很多段，所以每轮只提醒一次，
        // 且不单独念——单独成句会在标题和正文之间硬插一刀，听着就是断掉
        if (t.isEmpty()) return
        // 朗读长度：选「简短 / 一段」时长文只读开头（聊长文时全念完要几分钟，听的人早跑了）；
        // 选「全文」时受官方单次额度限制，兜底 TTS_FULL_TEXT_CHARS
        val limit = spokenLimit()
        if (t.length > limit) {
            var cut = t.substring(0, limit)
            val stop = cut.lastIndexOfAny(charArrayOf('。', '，', '！', '？', '\n'))
            if (stop > limit / 2) cut = cut.substring(0, stop)
            t = cut.trimEnd('，', '、', ' ')
        }
        // 出声前拿一次音频焦点, 别的 App 抢焦点时自动停
        requestFocus()
        // DeepSeek 官方 TTS：配了 key 且引擎选 deepseek 时优先
        val dsCtx = appCtx
        if (dsCtx != null && VoiceConfig.ttsEngine(dsCtx) == "deepseek" && DeepSeekTts.available(dsCtx)) {
            Log.i(TAG, "deepseek speak len=" + t.length)
            // 播完交还音频焦点：整段链路此前一直占着，被朗读暂停的音乐在朗读结束后不会自己恢复
            val gen = ++speakGen
            DeepSeekTts.speak(dsCtx, t, rowId) { ui.post { settleSpeak(gen) } }
            return
        }
        val engine = ensureEngine() ?: return
        VoiceState.claim(rowId)
        if (!ready) {
            Log.w(TAG, "engine not ready, queue: ${t.take(16)}")
            if (pending.size < 8) pending.add(t to rowId)
            return
        }
        val r = VoiceConfig.rate(appCtx ?: return)
        if (r != rateApplied) {
            engine.setSpeechRate(r)
            rateApplied = r
        }
        speakPieces(engine, t)
    }


    /** 统一的入队发声：分句 + 指定音乐流，避免引擎 30 秒超时与窄带通路 */
    private fun speakPieces(engine: TextToSpeech, text: String) {
        val params = android.os.Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
        }
        val pieces = splitForEngine(text)
        Log.i(TAG, "speak len=" + text.length + " pieces=" + pieces.size + " head=" + text.take(24).replace("\n", " "))
        for (piece in pieces) {
            seq++
            val c = engine.speak(piece, TextToSpeech.QUEUE_ADD, params, "nyral-" + seq)
            if (c != TextToSpeech.SUCCESS) Log.w(TAG, "speak failed code=" + c)
        }
    }

    /** 一句结束：队列清空才熄灯。留 260ms 迟滞，系统引擎换句的缝隙不至于闪一下 */
    private fun settle() {
        if (inflight.decrementAndGet() > 0) return
        inflight.set(0)
        ui.postDelayed({
            if (inflight.get() == 0) {
                VoiceState.set(false)
                abandonFocus()
            }
        }, 260)
    }

    /** 按句切块，单块不超过 48 字；只在标点处断，不切碎语义 */
    private fun splitForEngine(text: String): List<String> {
        if (text.length <= 48) return listOf(text)
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            val boundary = ch == 0x3002.toChar() || ch == 0xFF01.toChar() || ch == 0xFF1F.toChar() ||
                ch == 0xFF1B.toChar() || ch == 0x0A.toChar() || (ch == 0xFF0C.toChar() && sb.length >= 32)
            if (boundary) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                sb.setLength(0)
            }
        }
        val rest = sb.toString().trim()
        if (rest.isNotEmpty()) out.add(rest)
        return if (out.isEmpty()) listOf(text) else out
    }

    /** 重听：不受自动朗读开关约束，整篇重播。
     *  DeepSeek 引擎走流式会话一次念完(2026-12-15)：整段合成接口已失效(200 空响应)，
     *  与自动朗读统一走 WS 流式；系统引擎照旧走 speakText。 */
    fun replay(raw: String, rowId: Long = 0L) {
        if (raw.isBlank()) return
        stop()
        val ctx = appCtx ?: return
        if (shouldUseStream(ctx)) {
            // 缓存命中直接播本地音频，零请求零计费
            val voice = VoiceConfig.deepseekVoice(ctx)
            val gen = ++speakGen
            if (DeepSeekTts.playStreamCache(ctx, rowId, voice) { ui.post { settleSpeak(gen) } }) return
            streamAborted = false
            streamMode = true
            streamOpened = false
            streamResumes = 0
            finishTextSent = false
            streamText = TtsStreamText(maxChars = spokenLimit())
            val piece = streamText.onDelta(sanitizeDelta(raw))
            val s = startStream(ctx, rowId)
            piece?.let { s.pushText(it) }
            streamText.finish()?.let { s.pushText(it) }
            s.finishText()
            finishTextSent = true
            return
        }
        speakText(raw, rowId)
    }

    private fun requestFocus(): Boolean {
        val ctx = appCtx
        val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        var ok = false
        if (ctx != null && am != null) {
            try {
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = android.media.AudioFocusRequest.Builder(
                    android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                focusRequest = req
                ok = am.requestAudioFocus(req) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } catch (e: Exception) {
                Log.w(TAG, "requestFocus: ${e.message}")
            }
        }
        return ok
    }

    private fun abandonFocus() {
        val ctx = appCtx ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        try {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } catch (e: Exception) {
            Log.w(TAG, "abandonFocus: ${e.message}")
        }
        focusRequest = null
    }

    private fun ensureEngine(): TextToSpeech? {
        tts?.let { return it }
        if (initFailed) return null
        val ctx = appCtx ?: return null
        if (engineNames.isEmpty()) {
            val names = ArrayList<String?>()
            names.add(null) // 系统默认引擎
            try {
                // 枚举已安装的 TTS synth 服务（TextToSpeech.getEngines 在部分 SDK 桩里不可用，
                // 直接查 TTS_SERVICE 意图更稳）
                val pm = ctx.packageManager
                @Suppress("DEPRECATION")
                val list = pm.queryIntentServices(
                    android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0
                )
                for (ri in list) {
                    val pkg = ri.serviceInfo?.packageName ?: continue
                    if (!names.contains(pkg)) names.add(pkg)
                }
            } catch (ex: Exception) {
                Log.w(TAG, "enum engines: ${ex.message}")
            }
            engineNames = names
            engineTry = 0
        }
        startEngine(engineTry)
        return tts
    }

    private fun startEngine(idx: Int) {
        val ctx = appCtx ?: return
        if (idx >= engineNames.size) {
            initFailed = true
            Log.w(TAG, "no usable tts engine, tried=$engineNames")
            return
        }
        val name = engineNames[idx]
        var inst: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS && pickChineseVoice(inst ?: tts)) {
                ready = true
                rateApplied = -1f
                Log.i(TAG, "tts ready engine=${name ?: "default"}")
                // 补播初始化期间攒下的句子
                if (pending.isNotEmpty()) {
                    val queued = ArrayList(pending)
                    pending.clear()
                    val e = (inst ?: tts)
                    if (e != null) {
                        val r = VoiceConfig.rate(appCtx ?: return@OnInitListener)
                        e.setSpeechRate(r)
                        rateApplied = r
                        for ((q, rid) in queued) {
                            VoiceState.claim(rid)
                            // 走统一入口，避免绕过 DeepSeek 分支直接拿系统引擎补播
                            speakText(q, rid)
                        }
                    }
                }
            } else {
                Log.w(TAG, "engine ${name ?: "default"} failed status=$status")
                try {
                    (inst ?: tts)?.shutdown()
                } catch (e: Exception) {
                    // ignore
                }
                if (tts === inst || inst == null) tts = null
                ready = false
                engineTry = idx + 1
                startEngine(engineTry)
            }
        }
        inst = try {
            if (name == null) TextToSpeech(ctx, listener) else TextToSpeech(ctx, listener, name)
        } catch (e: Exception) {
            Log.w(TAG, "create ${name ?: "default"}: ${e.message}")
            null
        }
        tts = inst
        try {
            inst?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    Log.i(TAG, "speak start $utteranceId")
                    inflight.incrementAndGet()
                    VoiceState.set(true)
                }
                override fun onDone(utteranceId: String?) {
                    Log.i(TAG, "speak done ")
                    settle()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    Log.w(TAG, "utterance error $utteranceId")
                    settle()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    Log.w(TAG, "utterance error $utteranceId code=$errorCode")
                    settle()
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    Log.w(TAG, "speak stopped  interrupted=" + interrupted)
                    settle()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "listener: ${e.message}")
        }
        if (inst == null) {
            engineTry = idx + 1
            startEngine(engineTry)
        }
    }

    /** 打印中文音色清单，并在配置指定时切换到对应音色 */
    private fun logAndPickVoice(e: TextToSpeech) {
        try {
            val all = e.voices ?: return
            val zh = all.filter { it.locale.language == "zh" }
            Log.i(TAG, "sys voices total=" + all.size + " zh=" + zh.size)
            for (v in zh) {
                Log.i(TAG, "  voice " + v.name + " [" + v.locale.toLanguageTag() + "]" +
                    (if (v.isNetworkConnectionRequired) " net" else "") +
                    " q=" + v.quality)
            }
            val want = appCtx?.let { VoiceConfig.ttsVoice(it) } ?: ""
            if (want.isNotEmpty()) {
                val hit = zh.firstOrNull { it.name == want } ?: all.firstOrNull { it.name == want }
                if (hit != null) {
                    val ok = e.setVoice(hit)
                    Log.i(TAG, "setVoice " + want + " -> " + ok)
                } else Log.w(TAG, "voice not found: " + want)
            }
        } catch (ex: Exception) {
            Log.w(TAG, "voices: " + ex.message)
        }
    }

    private fun pickChineseVoice(engine: TextToSpeech?): Boolean {
        val e = engine ?: return false
        val candidates = listOf(Locale.SIMPLIFIED_CHINESE, Locale.CHINA, Locale.getDefault())
        for (loc in candidates) {
            val r = try {
                e.setLanguage(loc)
            } catch (ex: Exception) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (r == TextToSpeech.LANG_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                r == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
            ) {
                logAndPickVoice(e)
                return true
            }
        }
        return false
    }
}
