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
 * 2026-12-03：整轮回答只发一次合成请求（VoiceSpeaker 侧已改成整篇一次送），
 * 所以这里一个 wav、一个 MediaPlayer 播完 —— 只有一个文件，没有段，也就没有段间断点。
 * 之前试过 AudioTrack 常驻写 PCM，但在这台小米上写进去了、播放头不走、听不到声，
 * 先回退到 MediaPlayer，等有真机日志再上流式。
 */
object VoiceCloud {

    private const val TAG = "NyralVoice"

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val queue = ArrayList<String>()
    private var playing = false
    private var player: MediaPlayer? = null

    @Volatile private var gen = 0

    fun speak(text: String) {
        if (text.isBlank()) return
        synchronized(queue) { queue.add(text) }
        if (!playing) {
            playing = true
            playNext()
        }
    }

    fun stop() {
        gen++
        synchronized(queue) { queue.clear() }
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

    private fun playNext() {
        val t = synchronized(queue) { if (queue.isEmpty()) null else queue.removeAt(0) }
        if (t == null) {
            playing = false
            return
        }
        val myGen = gen
        exec.execute {
            val f = fetch(t)
            main.post {
                if (myGen != gen) {
                    f?.delete()
                    return@post
                }
                if (f == null) playNext() else playFile(f, myGen)
            }
        }
    }

    private fun fetch(text: String): File? {
        val ctx = ctx() ?: return null
        val base = VoiceConfig.cloudBase(ctx).trimEnd('/')
        val key = VoiceConfig.cloudKey(ctx)
        if (key.isBlank()) {
            Log.w(TAG, "no key")
            return null
        }
        val body = JSONObject().apply {
            put("model", VoiceConfig.cloudModel(ctx))
            put("input", text)
            put("voice", VoiceConfig.cloudVoice(ctx))
            put("response_format", "wav")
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
                val f = File(ctx.cacheDir, "tts_${System.nanoTime()}.wav")
                f.writeBytes(bytes)
                Log.i(TAG, "tts ok ${bytes.size}B")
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
            Log.i(TAG, "play ${f.length()}B")
        } catch (e: Exception) {
            Log.w(TAG, "play: ${e.message}")
            f.delete()
            player = null
            if (myGen == gen) playNext()
        }
    }

    private fun ctx(): Context? = VoiceSpeaker.appContextForCloud()
}
