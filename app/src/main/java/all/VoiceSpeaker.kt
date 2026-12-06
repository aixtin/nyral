package io.github.aixtin.nyral

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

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

    /** 引擎还在初始化时先攒着，ready 后一次性补播（否则第一句必丢） */
    private val pending = ArrayList<Pair<String, Long>>()

    internal fun appContextForCloud(): Context? = appCtx

    /** Application 启动时调用一次，只存 Context，不建引擎 */
    fun attach(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    /** 新回合开始：打断上一段朗读，清空缓冲 */
    fun newTurn() {
        tableAnnounced = false
        noticePending = false
        stop()
    }

    /** 流式正文增量：缓冲并按整句投喂 */
    fun feed(delta: String) {
        val ctx = appCtx ?: return
        if (delta.isEmpty()) return
        if (!VoiceConfig.enabled(ctx)) return

        // 表格在流式里会被切成半行（前一块是「| 维度 | A.」，后一块是「设备端离线 | B.」），
        // 光靠整行匹配拦不住。含竖线的行一律不念：正常中文正文几乎不会出现 |。
        val noTable = if (delta.contains('|')) {
            delta.split("\n").filter { !it.contains('|') }.joinToString("\n")
        } else delta
        if (noTable.isBlank()) return
        buf.append(sanitizeDelta(noTable))
        if (buf.length > MAX_BUFFER) buf.delete(0, buf.length - MAX_BUFFER)
        // 不在流式过程中切片：表格、标题这类内容之间隔着模型的生成时间，
        // 提前切出去就会变成“读一半干等三四秒”。整篇收完再一次性合成。
    }

    /** 本回合正文结束：把剩余半句也念掉 */
    fun finishTurn(rowId: Long = 0L) {
        val ctx = appCtx ?: return
        if (!VoiceConfig.enabled(ctx)) return
        drain(force = true, rowId = rowId)
    }

    /** 停止朗读并清空状态（用户打断 / 切会话 / 关闭开关） */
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
        buf.setLength(0)
        inCode = false
        inflight.set(0)
        VoiceState.set(false)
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
        // 长文只读开头：聊长文时全念完要几分钟，听的人早跑了
        // 0 = 全文；接口单次输入有上限，兜底 1500 字
        var limit = VoiceConfig.readLimit(appCtx ?: return)
        if (limit <= 0) limit = 1500
        if (limit > 0 && t.length > limit) {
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
            DeepSeekTts.speak(dsCtx, t, rowId)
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

    /** 重听：不受自动朗读开关约束，整篇重播（有缓存则零成本） */
    fun replay(raw: String, rowId: Long = 0L) {
        if (raw.isBlank()) return
        speakText(raw, rowId)
    }

    private fun requestFocus(): Boolean {
        val ctx = appCtx
        val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        var ok = false
        if (ctx != null && am != null) {
            try {
                ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
                    am.requestAudioFocus(req) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(
                        focusListener,
                        android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                    ) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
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
