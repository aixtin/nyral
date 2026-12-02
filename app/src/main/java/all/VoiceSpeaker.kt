package io.github.aixtin.nyral

import android.content.Context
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

    private var engineNames: List<String?> = emptyList()
    private var engineTry = 0

    private val buf = StringBuilder()
    private var inCode = false

    /** 引擎还在初始化时先攒着，ready 后一次性补播（否则第一句必丢） */
    private val pending = ArrayList<String>()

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
        if (delta.contains('|') && !tableAnnounced) {
            tableAnnounced = true
            noticePending = true
        }
        val noTable = if (delta.contains('|')) {
            delta.split("\n").filter { !it.contains('|') }.joinToString("\n")
        } else delta
        if (noTable.isBlank()) return
        buf.append(sanitizeDelta(noTable))
        if (buf.length > MAX_BUFFER) buf.delete(0, buf.length - MAX_BUFFER)
        drain(force = false)
    }

    /** 本回合正文结束：把剩余半句也念掉 */
    fun finishTurn() {
        val ctx = appCtx ?: return
        if (!VoiceConfig.enabled(ctx)) return
        drain(force = true)
    }

    /** 停止朗读并清空状态（用户打断 / 切会话 / 关闭开关） */
    fun stop() {
        VoiceCloud.stop()
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "stop: ${e.message}")
        }
        buf.setLength(0)
        inCode = false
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

    private fun drain(force: Boolean) {
        if (buf.isEmpty()) return

        // 1) 代码块整体跳过：流式下 ``` 可能被切成半截，末尾两个反引号先留在缓冲里
        while (true) {
            val s = buf.toString()
            val idx = s.indexOf("```")
            if (idx < 0) break
            if (!inCode) {
                speakText(s.substring(0, idx))
                inCode = true
            } else {
                inCode = false
            }
            buf.delete(0, idx + 3)
        }
        if (!inCode && buf.length >= 2 && buf.endsWith("``")) {
            val keep = buf.substring(buf.length - 2)
            buf.setLength(buf.length - 2)
            drainText(force)
            buf.append(keep)
            return
        }
        if (inCode) {
            if (buf.length > 16) buf.delete(0, buf.length - 16)
            return
        }
        drainText(force)
    }

    private fun drainText(force: Boolean) {
        val text = buf.toString()
        if (text.isBlank()) {
            if (force) buf.setLength(0)
            return
        }
        val chunks = TtsTextNormalizer.segmentTextIntoChunks(text, includeIncompleteTail = force)
        if (chunks.isEmpty()) return
        var consumed = 0
        for (c in chunks) {
            speakText(c.cleanSpokenText)
            consumed = c.endIndex
        }
        if (consumed > 0 && consumed <= buf.length) buf.delete(0, consumed)
        if (force) buf.setLength(0)
    }

    @Volatile private var tableAnnounced = false
    @Volatile private var noticePending = false

    private fun speakText(raw: String) {
        var t = OralSpeak.run(raw).trim()
        // 表格不念；流式分块会把同一张表切成很多段，所以每轮只提醒一次，
        // 且不单独念——单独成句会在标题和正文之间硬插一刀，听着就是断掉
        if (!tableAnnounced && OralSpeak.containsTable(raw)) {
            tableAnnounced = true
            noticePending = true
        }
        if (t.isEmpty()) return
        if (noticePending) {
            t = "表格我放在屏幕上了。" + t
            noticePending = false
        }
        // 长文只读开头：聊长文时全念完要几分钟，听的人早跑了
        val limit = VoiceConfig.readLimit(appCtx ?: return)
        if (limit > 0 && t.length > limit) {
            var cut = t.substring(0, limit)
            val stop = cut.lastIndexOfAny(charArrayOf('。', '，', '！', '？', '\n'))
            if (stop > limit / 2) cut = cut.substring(0, stop)
            t = cut.trimEnd('，', '、', ' ') + "。剩下的写在屏幕上。"
        }
        // 云端优先：填了 key 且选了云端引擎，就走 /v1/audio/speech
        val c = appCtx
        if (c != null && VoiceConfig.engine(c) == "cloud" && VoiceConfig.cloudKey(c).isNotBlank()) {
            Log.i(TAG, "cloud speak: " + t.take(12))
            VoiceCloud.speak(t)
            return
        }
        val engine = ensureEngine() ?: return
        if (!ready) {
            Log.w(TAG, "engine not ready, queue: ${t.take(16)}")
            if (pending.size < 8) pending.add(t)
            return
        }
        val r = VoiceConfig.rate(appCtx ?: return)
        if (r != rateApplied) {
            engine.setSpeechRate(r)
            rateApplied = r
        }
        seq++
        val code = engine.speak(t, TextToSpeech.QUEUE_ADD, null, "nyral-$seq")
        if (code != TextToSpeech.SUCCESS) Log.w(TAG, "speak failed code=$code")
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
                        for (q in queued) {
                            seq++
                            e.speak(q, TextToSpeech.QUEUE_ADD, null, "nyral-$seq")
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
                }
                override fun onDone(utteranceId: String?) {}
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    Log.w(TAG, "utterance error $utteranceId")
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    Log.w(TAG, "utterance error $utteranceId code=$errorCode")
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {}
            })
        } catch (e: Exception) {
            Log.w(TAG, "listener: ${e.message}")
        }
        if (inst == null) {
            engineTry = idx + 1
            startEngine(engineTry)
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
                return true
            }
        }
        return false
    }
}
