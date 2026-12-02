package io.github.aixtin.nyral

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 云端 TTS —— 直接往 AudioTrack 里写 PCM 的流式实现。
 *
 * 参考豆包 15.7.0 的 com.larus.audioplayer.impl.stream.AudioStreamPlayer：
 * 常驻一个 AudioTrack（MODE_STREAM），边收 HTTP 边 write，段与段之间不关设备，
 * 所以不会出现「线断了又接上」。MediaPlayer 那套（每段 new + release）已废弃。
 */
object VoiceCloud {

    private const val TAG = "NyralVoice"
    private const val SAMPLE_RATE = 24000
    private const val CHUNK = 4096

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val queue = LinkedBlockingQueue<String>()
    private val worker = Executors.newSingleThreadExecutor()
    private var workerStarted = false

    private var track: AudioTrack? = null
    @Volatile private var gen = 0
    @Volatile private var idleSince = 0L

    fun speak(text: String) {
        if (text.isBlank()) return
        val myGen = gen
        queue.offer(text)
        ensureWorker()
        Log.i(TAG, "queue speak(${text.length}) gen=$myGen")
    }

    fun stop() {
        gen++
        queue.clear()
        worker.execute {
            pauseAndFlush()
        }
    }

    @Synchronized
    private fun ensureWorker() {
        if (workerStarted) return
        workerStarted = true
        worker.execute {
            while (true) {
                val text = try {
                    queue.poll(2, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    null
                }
                if (text == null) {
                    // 空闲：保留设备一小会儿，之后释放，避免长期占着音频焦点
                    if (System.currentTimeMillis() - idleSince > 5000) releaseTrack()
                    continue
                }
                idleSince = System.currentTimeMillis()
                val myGen = gen
                playOne(text, myGen)
                idleSince = System.currentTimeMillis()
            }
        }
    }

    private fun playOne(text: String, myGen: Int) {
        val ctx = ctx() ?: return
        val base = VoiceConfig.cloudBase(ctx).trimEnd('/')
        val key = VoiceConfig.cloudKey(ctx)
        if (key.isBlank()) {
            Log.w(TAG, "no key")
            return
        }
        val body = JSONObject().apply {
            put("model", VoiceConfig.cloudModel(ctx))
            put("input", text)
            put("voice", VoiceConfig.cloudVoice(ctx))
            put("response_format", "pcm")
            put("speed", VoiceConfig.rate(ctx).toDouble())
        }.toString()
        val req = Request.Builder()
            .url("$base/audio/speech")
            .addHeader("Authorization", "Bearer $key")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

        var bytes = 0L
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "tts http ${resp.code}: ${resp.body?.string()?.take(120)}")
                    return
                }
                val input: InputStream = resp.body?.byteStream() ?: return
                val t = ensureTrack() ?: return
                val buf = ByteArray(CHUNK)
                while (true) {
                    if (myGen != gen) return
                    val n = input.read(buf)
                    if (n <= 0) break
                    // AudioTrack 阻塞写：缓冲满了会等，等的过程就是正常的播放节奏
                    var off = 0
                    while (off < n) {
                        val w = t.write(buf, off, n - off)
                        if (w < 0) {
                            Log.w(TAG, "write err $w")
                            return
                        }
                        off += w
                    }
                    bytes += n
                }
            }
            Log.i(TAG, "played ${bytes / 2} samples")
        } catch (e: Exception) {
            Log.w(TAG, "tts stream: ${e.message}")
        }
    }

    @Synchronized
    private fun ensureTrack(): AudioTrack? {
        track?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
        releaseTrack()
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            // 1 秒缓冲 + 最小值：给网络抖动留余量，欠载也不至于卡死
            val bufSize = maxOf(minBuf * 2, SAMPLE_RATE * 2)
            val t = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
                bufSize,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            t.play()
            track = t
            Log.i(TAG, "AudioTrack ready buf=$bufSize min=$minBuf")
            t
        } catch (e: Exception) {
            Log.w(TAG, "track: ${e.message}")
            null
        }
    }

    private fun pauseAndFlush() {
        try {
            track?.pause()
            track?.flush()
            track?.play()
        } catch (e: Exception) {
            Log.w(TAG, "pause: ${e.message}")
        }
    }

    @Synchronized
    private fun releaseTrack() {
        try {
            track?.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            track?.release()
        } catch (e: Exception) {
            // ignore
        }
        track = null
    }

    private fun ctx(): Context? = VoiceSpeaker.appContextForCloud()
}
