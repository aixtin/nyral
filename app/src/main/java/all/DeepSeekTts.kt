package io.github.aixtin.nyral

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * DeepSeek 官方 TTS（POST /v1/tools/tts，format=pcm）。
 * 返回 24kHz / 16bit / 单声道裸 PCM，边合成边下发，直接流式写入 AudioTrack。
 */
object DeepSeekTts {

    private const val TAG = "NyralDS"
    private const val ENDPOINT = "https://api.deepseek.com/v1/tools/tts"
    private const val RATE = 24000

    private val PLAY_LOCK = Any()
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(Boolean) -> Unit>()
    /** 正在朗读的行号：气泡靠它认领（整数比较，不依赖文本是否一字不差） */
    @Volatile var currentRowId: Long = 0L
    @Volatile var playing: Boolean = false
        private set

    /** 订阅播放态变化（true=正在放，false=结束/被打断） */
    fun observe(l: (Boolean) -> Unit) {
        listeners.add(l)
    }

    private fun setPlaying(v: Boolean) {
        playing = v
        for (l in listeners) {
            try {
                l(v)
            } catch (_: Exception) {
            }
        }
    }

    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var track: AudioTrack? = null

    fun available(ctx: Context): Boolean = VoiceConfig.deepseekKey(ctx).isNotEmpty()

    fun speak(ctx: Context, text: String, rowId: Long = 0L) {
        stop()
        val key = VoiceConfig.deepseekKey(ctx)
        if (key.isEmpty()) return
        val voice = VoiceConfig.deepseekVoice(ctx)
        cancelled = false
        currentRowId = rowId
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
            }
        }.also { it.start() }
    }

    fun stop() {
        cancelled = true
        setPlaying(false)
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
            setPlaying(true)
            try {
                playPcm(cached.readBytes())
            } finally {
                setPlaying(false)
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
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            Log.i(TAG, "http=" + code + " chars=" + text.length)
            if (code != 200) {
                val err = try {
                    (conn.errorStream ?: conn.inputStream).bufferedReader().readText()
                } catch (_: Exception) {
                    ""
                }
                Log.w(TAG, "error: " + err.take(200))
                return
            }
            val input: InputStream = conn.inputStream
            // 先把整段 PCM 收完再播：接口秒回，流式写入反而容易被 AudioTrack 阻塞卡死
            val buf = ByteArray(8192)
            val acc = java.io.ByteArrayOutputStream()
            while (!cancelled) {
                val n = input.read(buf)
                if (n <= 0) break
                acc.write(buf, 0, n)
            }
            input.close()
            val pcm = acc.toByteArray()
            Log.i(TAG, "downloaded bytes=" + pcm.size + " sec=" + (pcm.size / 48000.0))
            if (pcm.isEmpty() || cancelled) return
            try {
                cached.writeBytes(pcm)
                trimCache(ctx)
            } catch (e: Exception) {
                Log.w(TAG, "cache write: " + e.message)
            }
            setPlaying(true) // 网络分支也要点亮气泡喇叭，否则自动朗读一直不亮
            try {
                playPcm(pcm)
            } finally {
                setPlaying(false)
            }
            Thread.sleep(400)
        } finally {
            conn.disconnect()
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

    private fun quote(s: String): String {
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
