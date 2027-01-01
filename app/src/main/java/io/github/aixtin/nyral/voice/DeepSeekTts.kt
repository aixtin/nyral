package io.github.aixtin.nyral.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import io.github.aixtin.nyral.Diag as Log
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.DeepSeekTtsStream
import io.github.aixtin.nyral.PcmTrackWriter

private const val STREAM_TAG = "NyralDS"

/**
 * DeepSeek 官方 TTS 整段入口（POST /v1/tools/tts，format=pcm）。
 * 返回 24kHz / 16bit / 单声道裸 PCM；HTTP 响应本身即流式音频，这里边收边写入 AudioTrack。
 * 「LLM 边生成边播」走 [DeepSeekTtsStream]（WebSocket 增量文本），本类只负责整段文本的一次合成。
 */
object DeepSeekTts {

    private const val TAG = "NyralDS"
    private const val ENDPOINT = "https://api.deepseek.com/v1/tools/tts"
    private const val RATE = 24000

    private val PLAY_LOCK = Any()
    // 播放态与行号认领统一放在 VoiceState：系统 TTS 与 DeepSeek 共用同一份状态，
    // 否则切到系统引擎时顶栏/气泡没人上报，波形永远不亮

    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var track: AudioTrack? = null

    fun available(ctx: Context): Boolean = VoiceConfig.deepseekKey(ctx).isNotEmpty()

    /** 流式朗读的轮次缓存：按 rowId+音色 命名（同一条回复的重听零请求），与整段缓存放同一目录共用清理 */
    fun streamCacheFile(ctx: Context, rowId: Long, voice: String): java.io.File {
        val dir = java.io.File(ctx.cacheDir, "tts")
        if (!dir.exists()) dir.mkdirs()
        val vh = java.security.MessageDigest.getInstance("SHA-1")
            .digest(voice.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format("%02x", it) }.take(8)
        return java.io.File(dir, "s_" + rowId + "_" + vh + ".pcm")
    }

    /** 重听缓存命中：直接播本地 PCM，不发任何请求。返回是否命中 */
    fun playStreamCache(ctx: Context, rowId: Long, voice: String, onEnd: (() -> Unit)? = null): Boolean {
        val f = streamCacheFile(ctx, rowId, voice)
        if (!f.exists() || f.length() <= 0L) return false
        Log.i(TAG, "stream cache hit bytes=" + f.length())
        cancelled = false
        VoiceState.claim(rowId)
        worker = Thread {
            try {
                VoiceState.set(true)
                playPcm(f.readBytes())
            } catch (e: Exception) {
                Log.w(TAG, "playStreamCache: " + e.message)
            } finally {
                try {
                    track?.pause()
                    track?.flush()
                } catch (_: Exception) {}
                VoiceState.set(false)
                onEnd?.invoke()
            }
        }.also { it.start() }
        return true
    }

    /**
     * 整段合成并播放。[onEnd] 在播放结束（读完 / 出错 / 被新的合成打断）时于后台线程回调一次，
     * 且只回调一次，用于交还音频焦点等收尾。
     */
    fun speak(ctx: Context, text: String, rowId: Long = 0L, onEnd: (() -> Unit)? = null) {
        stop()
        val key = VoiceConfig.deepseekKey(ctx)
        if (key.isEmpty()) {
            onEnd?.invoke()
            return
        }
        val voice = VoiceConfig.deepseekVoice(ctx)
        cancelled = false
        VoiceState.claim(rowId)
        worker = Thread {
            try {
                run(ctx, key, voice, text)
            } catch (e: Exception) {
                Log.w(TAG, "speak: " + e.message)
            } finally {
                try {
                    track?.pause()
                    track?.flush()
                } catch (_: Exception) {}
                // 用形参而不是字段：被新的合成打断时，旧线程回调的是旧的那一次，不会重复触发新的
                onEnd?.invoke()
            }
        }.also { it.start() }
    }

    fun stop() {
        cancelled = true
        VoiceState.set(false)
        val old = worker
        worker = null
        old?.interrupt()
        if (old != null && old !== Thread.currentThread()) {
            try {
                old.join(400)
            } catch (_: Exception) {
            }
        }
        try {
            track?.pause()
            track?.flush()
        } catch (_: Exception) {}
    }

    fun release() {
        stop()
        try {
            track?.release()
        } catch (_: Exception) {}
        track = null
    }


    /** 缓存文件：按 文本+音色 的指纹命名，重听直接读文件，不再调接口 */
    /** 缓存封顶：念过的音频不清理会一直涨（24k/16bit 单声道每秒约 48KB） */
    /** 流式缓存入库后触发清理（trimCache 为私有实现，此处开放给 VoiceSpeaker 调用） */
    fun trimCachePublic(ctx: Context) = trimCache(ctx)

    private fun trimCache(ctx: Context) {
        try {
            val dir = java.io.File(ctx.cacheDir, "tts")
            val files = dir.listFiles() ?: return
            var total = files.sumOf { it.length() }
            if (total <= 150L * 1024 * 1024) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= 120L * 1024 * 1024) break
                total -= f.length()
                f.delete()
            }
            Log.i(TAG, "cache trimmed to " + total)
        } catch (_: Exception) {
        }
    }

    private fun cacheFile(ctx: Context, voice: String, text: String): java.io.File {
        val dir = java.io.File(ctx.cacheDir, "tts")
        if (!dir.exists()) dir.mkdirs()
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val raw = md.digest((voice + "|" + text).toByteArray(Charsets.UTF_8))
        val name = raw.joinToString("") { String.format("%02x", it) }.take(32) + ".pcm"
        return java.io.File(dir, name)
    }

    private fun run(ctx: Context, key: String, voice: String, text: String) {
        val cached = cacheFile(ctx, voice, text)
        if (cached.exists() && cached.length() > 0) {
            Log.i(TAG, "cache hit bytes=" + cached.length() + " chars=" + text.length)
            VoiceState.set(true)
            try {
                playPcm(cached.readBytes())
            } finally {
                VoiceState.set(false)
            }
            return
        }
        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + key)
            setRequestProperty("Content-Type", "application/json")
        }
        val body = "{\"text\":" + quote(text) +
            ",\"voice_id\":\"" + voice + "\",\"format\":\"pcm\",\"filter_markdown\":true}"
        // 2026-12-13 阶段0：官方响应本来就是「边合成边流式返回」的 PCM，
        // 不再全量收进内存再播；边读边写 AudioTrack，首个音频帧到就出声。
        // 缓存写临时文件，只有正常收完且未取消才原子改名，避免半截文件被当成成功缓存。
        val tmp = java.io.File(cached.absolutePath + ".tmp")
        var completed = false
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            Log.i(TAG, "http=" + code + " chars=" + text.length)
            if (code != 200) {
                Log.w(TAG, "error: " + httpErrorBody(conn).take(200))
                return
            }
            val t = ensureTrack() ?: return
            try {
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
            } catch (e: IllegalStateException) {
                Log.w(TAG, "play: " + e.message)
            }
            val input: InputStream = conn.inputStream
            val total = streamHttpPcm(t, input, tmp) { cancelled }
            input.close()
            if (cancelled || total == 0L) return
            completed = true
            Log.i(TAG, "streamed bytes=" + total + " sec=" + (total / 48000.0))
            if (tmp.renameTo(cached)) {
                trimCache(ctx)
            } else {
                Log.w(TAG, "cache rename failed")
                tmp.delete()
            }
            Thread.sleep(400)
        } finally {
            finishRequest(conn, tmp, completed)
        }
    }

    /** 把一段完整 PCM 写进 AudioTrack */
    private fun playPcm(pcm: ByteArray) {
        synchronized(PLAY_LOCK) {
        val t = ensureTrack() ?: return
        try {
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
        } catch (e: Exception) {
            Log.w(TAG, "play: " + e.message)
        }
        var off = 0
        var stall = 0
        while (off < pcm.size && !cancelled) {
            val w = t.write(pcm, off, minOf(8192, pcm.size - off), AudioTrack.WRITE_BLOCKING)
            if (w > 0) {
                off += w
                stall = 0
            } else {
                if (++stall > 50) break
                try {
                    Thread.sleep(10)
                } catch (_: Exception) {
                }
            }
        }
        Log.i(TAG, "played bytes=" + off + "/" + pcm.size)
        }
    }

    private fun ensureTrack(): AudioTrack? {
        track?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
        try {
            val min = AudioTrack.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min * 4, RATE))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            t.play()
            track = t
            Log.i(TAG, "track ready rate=" + RATE + " buf=" + maxOf(min * 4, RATE))
            return t
        } catch (e: Exception) {
            Log.w(TAG, "track: " + e.message)
            return null
        }
    }

    /** JSON 字符串转义：流式 WS 会话也复用同一份实现 */
    internal fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(' ') else sb.append(c)
            }
        }
        return sb.append("\"").toString()
    }
}

/** 非 200 时读取错误体，避免把异常分支留在主流程里抬高圈复杂度 */
private fun httpErrorBody(conn: HttpURLConnection): String {
    return try {
        (conn.errorStream ?: conn.inputStream).bufferedReader().readText()
    } catch (_: Exception) {
        ""
    }
}

/** 收尾：未完成的临时缓存不保留，熄灯并断开连接 */
private fun finishRequest(conn: HttpURLConnection, tmp: java.io.File, completed: Boolean) {
    if (!completed) {
        try { tmp.delete() } catch (_: Exception) {}
    }
    try { VoiceState.set(false) } catch (_: Exception) {}
    conn.disconnect()
}

/**
 * 把 HTTP 响应的 PCM 边读边写 AudioTrack，同时落临时缓存文件。
 * 返回实际写入字节数，0 表示被取消或写入失败（此时临时文件会被调用方删掉）。
 * 抽成顶层函数，让 [DeepSeekTts.run] 的圈复杂度与嵌套深度保持在阈值内。
 */
private fun streamHttpPcm(
    t: AudioTrack,
    input: InputStream,
    tmp: java.io.File,
    cancelled: () -> Boolean,
): Long {
    val buf = ByteArray(PcmTrackWriter.CHUNK)
    var total = 0L
    var ok = true
    var started = false
    java.io.FileOutputStream(tmp).use { out ->
        while (!cancelled() && ok) {
            val n = try {
                input.read(buf)
            } catch (e: java.io.IOException) {
                Log.w(STREAM_TAG, "read: " + e.message)
                ok = false
                0
            }
            if (n <= 0) break
            if (!started) {
                started = true
                VoiceState.set(true) // 首个音频帧到才点亮气泡喇叭
            }
            out.write(buf, 0, n)
            ok = PcmTrackWriter.write(t, buf, n, cancelled)
            total += n
        }
    }
    return if (ok && !cancelled()) total else 0L
}
