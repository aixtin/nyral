package io.github.aixtin.nyral

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File

/**
 * 端侧 TTS：Kokoro 82M（MediaPipe tasks-audio 1.2.3）。
 *
 * 2026-12-03 首版。接口来自 tasks-audio：
 *   TextToSpeech.create(TextToSpeechOptions(BaseOptions, voiceId, locale, rate, bucket, cacheDir))
 *   tts.synthesizeStream(text): Flow<AudioChunk{ samples: FloatArray, sampleRateHz, isFinal }>
 * PCM 是 float32(-1..1)，写 AudioTrack 前转成 16bit。
 */
object KokoroTts {

    private const val TAG = "NyralKokoro"
    private const val MODEL = "models/kokoro.litertlm"

    private var tts: TextToSpeech? = null
    private var track: AudioTrack? = null
    private var rate = 24000
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @Volatile private var gen = 0

    fun available(ctx: Context): Boolean = File(ctx.filesDir, MODEL).exists()

    private fun engine(ctx: Context): TextToSpeech? {
        tts?.let { return it }
        val f = File(ctx.filesDir, MODEL)
        if (!f.exists()) {
            Log.w(TAG, "model missing: ${f.absolutePath}")
            return null
        }
        return try {
            val opts = TextToSpeechOptions(
                BaseOptions.builder().setModelAssetPath(f.absolutePath).build(),
                VoiceConfig.kokoroVoice(ctx),
                "zh-CN",
                VoiceConfig.rate(ctx),
                0,
                ctx.cacheDir.absolutePath
            )
            val t = TextToSpeech.create(opts)
            tts = t
            val zh = t.listVoices().filter { it.locale.startsWith("zh") }
            Log.i(TAG, "zh voices: " + zh.joinToString { it.voiceId })
            Log.i(TAG, "voice count=" + t.listVoices().size + " zh=" + zh.size)
            t
        } catch (e: Throwable) {
            Log.w(TAG, "create failed: ${e.message}")
            null
        }
    }

    fun speak(ctx: Context, text: String) {
        val t = engine(ctx) ?: return
        stop()
        val myGen = gen
        job = scope.launch {
            try {
                Log.i(TAG, "synthesize ${text.length} chars")
                t.synthesizeStream(text).collect { chunk ->
                    if (myGen != gen) return@collect
                    val samples = chunk.samples
                    if (samples.isEmpty()) return@collect
                    rate = chunk.sampleRateHz
                    val tr = ensureTrack(rate) ?: return@collect
                    val pcm = ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                    var off = 0
                    while (off < pcm.size) {
                        val w = tr.write(pcm, off, pcm.size - off)
                        if (w < 0) {
                            Log.w(TAG, "write=$w")
                            return@collect
                        }
                        off += w
                    }
                    if (chunk.isFinal) Log.i(TAG, "chunk final ${chunk.chunkIndex} rate=$rate")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "synth: ${e.message}")
            }
        }
    }

    fun stop() {
        gen++
        job?.cancel()
        job = null
        try {
            tts?.cancel()
        } catch (e: Exception) {
            // ignore
        }
        try {
            track?.pause()
            track?.flush()
            track?.play()
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun ensureTrack(sampleRate: Int): AudioTrack? {
        track?.let { return it }
        return try {
            val min = AudioTrack.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val buf = maxOf(min * 2, sampleRate)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(buf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            t.play()
            track = t
            Log.i(TAG, "track ready rate=$sampleRate buf=$buf")
            t
        } catch (e: Exception) {
            Log.w(TAG, "track: ${e.message}")
            null
        }
    }

    fun release() {
        stop()
        try {
            tts?.close()
        } catch (e: Exception) {
            // ignore
        }
        tts = null
        try {
            track?.release()
        } catch (e: Exception) {
            // ignore
        }
        track = null
        scope.cancel()
    }
}
