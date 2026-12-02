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
 * 2026-12-03 首版：硅基流动 CosyVoice2，逐句下载 mp3 → MediaPlayer 顺序播放。
 * 之所以不用系统 TTS 的队列：云端每句要 0.5~1.5s，串行播放才能保证不断句、不重叠。
 */
object VoiceCloud {

    private const val TAG = "NyralVoice"

    private val exec = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val pending = ArrayList<String>()
    private var playing = false
    private var player: MediaPlayer? = null
    @Volatile private var gen = 0

    fun speak(text: String) {
        if (text.isBlank()) return
        synchronized(pending) { pending.add(text) }
        if (!playing) startNext()
    }

    fun stop() {
        gen++
        synchronized(pending) { pending.clear() }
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

    private fun startNext() {
        val text = synchronized(pending) {
            if (pending.isEmpty()) null else pending.removeAt(0)
        }
        if (text == null) {
            playing = false
            return
        }
        playing = true
        val myGen = gen
        exec.execute {
            val f = fetch(text)
            main.post {
                if (myGen != gen) {
                    f?.delete()
                    return@post
                }
                if (f == null) startNext() else playFile(f, myGen)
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
                Log.i(TAG, "tts ok ${bytes.size}B")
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
                    startNext()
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
                if (myGen == gen) startNext()
                true
            }
            mp.prepare()
            Log.i(TAG, "play ${f.length()}B")
            mp.setPlaybackParams(mp.playbackParams.setSpeed(VoiceConfig.rate(ctx() ?: return)))
            mp.start()
            player = mp
        } catch (e: Exception) {
            Log.w(TAG, "play: ${e.message}")
            f.delete()
            player = null
            if (myGen == gen) startNext()
        }
    }

    private fun ctx(): Context? = VoiceSpeaker.appContextForCloud()
}
