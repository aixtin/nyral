package io.github.aixtin.nyral

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 云端 TTS（OpenAI 兼容 /v1/audio/speech）。
 *
 * 2026-12-03 首版：逐句下载 mp3 → MediaPlayer 顺序播放。
 * 2026-12-03 二版：边播边预取下一句。之前是「播完才去合成」，每句之间空 0.7~1s，
 * 听感就是信号不好、字咬不清。现在下一句在当前句播放时就已经下好了。
 */
object VoiceCloud {

    private const val TAG = "NyralVoice"

    private val net = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val queue = ArrayList<String>()
    private val lock = Any()

    private var playing = false
    private var player: MediaPlayer? = null

    /** 预取结果：下一次要播的文本与已下好的文件 */
    private var nextText: String? = null
    private var nextFile: File? = null
    private var fetching = false

    @Volatile private var gen = 0

    fun speak(text: String) {
        if (text.isBlank()) return
        synchronized(queue) { queue.add(text) }
        if (!playing) startLoop()
    }

    fun stop() {
        gen++
        synchronized(queue) { queue.clear() }
        synchronized(lock) {
            nextFile?.delete()
            nextFile = null
            nextText = null
            fetching = false
        }
        playing = false
        main.post {
            try {
                player?.release()
            } catch (e: Exception) {
                Log.w(TAG, "release: ${e.message}")
            }
            player = null
        }
    }

    private fun startLoop() {
        if (playing) return
        playing = true
        playNext()
    }

    private fun playNext() {
        val t = synchronized(queue) { if (queue.isEmpty()) null else queue.removeAt(0) }
        if (t == null) {
            playing = false
            synchronized(lock) {
                nextFile?.delete()
                nextFile = null
                nextText = null
            }
            return
        }
        val myGen = gen

        // 已经预取好了就直接播，省掉这一句的等待
        val ready = synchronized(lock) {
            if (nextText == t) {
                val f = nextFile
                nextFile = null
                nextText = null
                f
            } else null
        }
        if (ready != null) {
            playFile(ready, myGen)
            prefetch()
            return
        }

        net.execute {
            val f = fetch(t)
            main.post {
                if (myGen != gen) {
                    f?.delete()
                    return@post
                }
                if (f == null) playNext() else playFile(f, myGen)
            }
        }
        prefetch()
    }

    /** 播放/下载的同时，把队列里下一句先合成好 */
    private fun prefetch() {
        var text: String? = null
        synchronized(lock) {
            if (fetching || nextFile != null) return
            synchronized(queue) {
                if (queue.isNotEmpty()) text = queue[0]
            }
            if (text != null) fetching = true
        }
        val t = text ?: return
        val myGen = gen
        net.execute {
            val f = fetch(t)
            synchronized(lock) {
                if (myGen == gen && f != null) {
                    nextText = t
                    nextFile = f
                } else {
                    f?.delete()
                }
                fetching = false
            }
        }
    }

    private fun fetch(text: String): File? {
        val ctx = ctx() ?: return null
        val base = VoiceConfig.cloudBase(ctx).trimEnd('/')
        val key = VoiceConfig.cloudKey(ctx)
        if (key.isBlank()) return null
        val body = JSONObject().apply {
            put("model", VoiceConfig.cloudModel(ctx))
            put("input", text)
            put("voice", VoiceConfig.cloudVoice(ctx))
            put("response_format", "mp3")
            put("speed", VoiceConfig.rate(ctx).toDouble())
        }.toString()
        val req = Request.Builder()
            .url("$base/audio/speech")
            .addHeader("Authorization", "Bearer $key")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "tts http ${resp.code}: ${resp.body?.string()?.take(120)}")
                    return null
                }
                val bytes = resp.body?.bytes() ?: return null
                val f = File(ctx.cacheDir, "tts_${System.nanoTime()}.mp3")
                f.writeBytes(bytes)
                f
            }
        } catch (e: Exception) {
            Log.w(TAG, "tts fetch: ${e.message}")
            null
        }
    }

    private fun playFile(f: File, myGen: Int) {
        if (myGen != gen) {
            f.delete()
            return
        }
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener {
                it.release()
                f.delete()
                if (myGen == gen) {
                    player = null
                    playNext()
                }
            }
            mp.setOnErrorListener { p, what, extra ->
                Log.w(TAG, "player error $what/$extra")
                try {
                    p.release()
                } catch (e: Exception) {
                    // ignore
                }
                f.delete()
                player = null
                if (myGen == gen) playNext()
                true
            }
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            Log.w(TAG, "play: ${e.message}")
            f.delete()
            player = null
            if (myGen == gen) playNext()
        }
    }

    private fun ctx(): Context? = VoiceSpeaker.appContextForCloud()
}
