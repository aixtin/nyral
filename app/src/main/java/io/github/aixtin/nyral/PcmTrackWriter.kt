package io.github.aixtin.nyral

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import io.github.aixtin.nyral.Diag as Log
import io.github.aixtin.nyral.voice.DeepSeekTts

/**
 * 24kHz / 16bit / 单声道裸 PCM 的 AudioTrack 写入与构建。
 *
 * 整段朗读（[DeepSeekTts]）与 WebSocket 流式朗读（[DeepSeekTtsStream]）共用同一份实现，
 * 避免两处「边收边播」逻辑各自漂移。WRITE_NON_BLOCKING 会把上游读取节流到实时播放速度，
 * 所以网络/WS 帧不会无限制堆进内存。
 */
internal object PcmTrackWriter {
    const val RATE = 24000
    const val CHUNK = 8192

    private const val TAG = "NyralPcm"
    private const val MAX_STALL = 400
    private const val STALL_SLEEP_MS = 5L
    private const val BUFFER_MULTIPLIER = 4

    /** 把一块 PCM 写进 AudioTrack；返回 false 表示写失败或已被取消 */
    fun write(
        t: AudioTrack,
        data: ByteArray,
        len: Int,
        cancelled: () -> Boolean,
    ): Boolean {
        var off = 0
        var stall = 0
        var ok = true
        while (off < len && !cancelled() && ok) {
            val w = try {
                t.write(data, off, minOf(CHUNK, len - off), AudioTrack.WRITE_NON_BLOCKING)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "write: " + e.message)
                ok = false
                0
            }
            when {
                w > 0 -> {
                    off += w
                    stall = 0
                }
                w < 0 -> {
                    Log.w(TAG, "write error=" + w)
                    ok = false
                }
                ++stall > MAX_STALL -> ok = false
                else -> {
                    try {
                        Thread.sleep(STALL_SLEEP_MS)
                    } catch (_: InterruptedException) {
                        ok = false
                    }
                }
            }
        }
        return ok && !cancelled() && off == len
    }

    /** 新建一个 MODE_STREAM 的 AudioTrack 并起播；失败返回 null */
    fun buildTrack(): AudioTrack? {
        return try {
            val min = AudioTrack.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val buf = maxOf(min * BUFFER_MULTIPLIER, RATE)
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
                .setBufferSizeInBytes(buf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            t.play()
            Log.i(TAG, "track ready rate=" + RATE + " buf=" + buf)
            t
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "track: " + e.message)
            null
        } catch (e: IllegalStateException) {
            Log.w(TAG, "track play: " + e.message)
            null
        }
    }
}
