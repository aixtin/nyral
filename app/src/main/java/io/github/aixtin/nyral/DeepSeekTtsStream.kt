package io.github.aixtin.nyral

import android.media.AudioTrack
import android.os.SystemClock
import io.github.aixtin.nyral.Diag as Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.touch
import io.github.aixtin.nyral.model.MS_PER_SEC
import io.github.aixtin.nyral.voice.DeepSeekTts
import io.github.aixtin.nyral.voice.VoiceState

/**
 * DeepSeek 官方 WebSocket 流式 TTS 会话（对应设计方案里的「服务器流式推送 PCM」）。
 *
 * 协议见 https://api-docs.deepseek.com/zh-cn/guides/tts/ ：
 *  - 连接 wss://api.deepseek.com/v1/tools/tts?voice_id=&format=pcm&filter_markdown=true
 *  - 鉴权 Authorization: Bearer <key>
 *  - 客户端文本帧 {"event":"text","text":"..."}，最后 {"event":"finish_text"}
 *  - 服务端二进制帧 = 24kHz / 16bit / 单声道裸 PCM；结束帧 {"event":"finish","code":"success"}
 *
 * 与旧版「切成 N 段各自合成」不同：一条回复只有一个会话、一个连续音频流，
 * 模型生成间隙由服务端在同一会话里等待，不会出现段间断线感。
 * 官方约束：服务端每 25 秒发一次 WebSocket ping（本端自动回 pong）；60 秒内没有收到文字会话结束
 * （code=input_timeout，此时已送出的文字都已念完，本类按「提前结束」通知，由调用方另开会话续念）；
 * 单会话最长 30 分钟、最多 10,000 计费字符 / 64 KiB；中途断开必须视为失败。
 */
internal class DeepSeekTtsStream(
    private val rowId: Long,
    private val voice: String,
    private val key: String,
    private val listener: Listener,
    /** 收到 PCM 帧时的旁路回调（缓存落盘用），不影响播放主链路 */
    private val onPcm: ((ByteArray) -> Unit)? = null,
) {
    internal interface Listener {
        /** finish_text 之后服务端正常合成完毕，本轮朗读结束 */
        fun onStreamFinished()

        /** 服务端因长时间没有收到文字而提前结束会话：后续文字需要另开会话续念 */
        fun onStreamEndedEarly()

        /** 连接异常断开。[audioStarted] 表示断开前是否已经出过声 */
        fun onStreamFailed(reason: String, audioStarted: Boolean)
    }

    private companion object {
        const val TAG = "NyralTtsWs"
        const val ENDPOINT = "wss://api.deepseek.com/v1/tools/tts"
        const val TAIL_DRAIN_MS = 600L
        /** 多久没有任何活动（收到帧 / 写入音频）就认定连接已死：服务端每 25s 发一次 ping，取 3 个周期 */
        const val DEAD_AFTER_SEC = 75L
        const val CHECK_INTERVAL_SEC = 25L
        const val MS_PER_SEC = 1000L
        const val CLOSE_NORMAL = 1000
        /** 24kHz / 16bit / 单声道，每秒音频的字节数，仅用于日志估算时长 */
        const val BYTES_PER_SEC = PcmTrackWriter.RATE * 2
        const val CODE_SUCCESS = "success"
        const val CODE_INPUT_TIMEOUT = "input_timeout"
    }

    // 保活与死连接检测都不能交给 OkHttp：
    //  1) pingInterval 是「客户端发 ping、等服务端回 pong」，官方服务端不回应，
    //     OkHttp 会在 2 个周期后主动断开（曾导致会话恒定在第 40 秒被掐断，朗读读一半就停）；
    //  2) WebSocket 升级完成后 OkHttp 不再对空闲读计时，readTimeout 不生效。
    // 所以这里用默认客户端，死连接由 [watchdog] 在应用层判定。
    private val client = OkHttpClient()

    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "NyralTtsWatchdog").apply { isDaemon = true }
    }
    private val watchdog = TtsStreamWatchdog(
        deadAfterMs = DEAD_AFTER_SEC * MS_PER_SEC,
        now = SystemClock::elapsedRealtime,
        onDead = { idle -> fail("no frame for " + idle / MS_PER_SEC + "s") },
    )

    private val settled = AtomicBoolean(false)
    /** 会话对象创建的时刻，仅用于日志里的会话时长 */
    private val createdAt = SystemClock.elapsedRealtime()
    @Volatile private var cancelled = false
    @Volatile private var audioStarted = false
    @Volatile private var track: AudioTrack? = null
    /** 已收到的音频字节数，收尾时写进日志，方便区分「没读完」是断了还是读完了 */
    @Volatile private var receivedBytes = 0L
    private var ws: WebSocket? = null

    fun start() {
        val url = ENDPOINT + "?voice_id=" + voice + "&format=pcm&filter_markdown=true"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer " + key)
            .build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                watchdog.touch()
                VoiceState.claim(rowId)
                val t = PcmTrackWriter.buildTrack()
                if (t == null) {
                    fail("audio track init failed")
                } else {
                    track = t
                    Log.i(TAG, "session open rowId=" + rowId)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                watchdog.touch()
                val pcm = if (cancelled || settled.get()) ByteArray(0) else bytes.toByteArray()
                if (pcm.isEmpty()) return
                receivedBytes += pcm.size
                onPcm?.invoke(pcm)
                if (!audioStarted) {
                    audioStarted = true
                    VoiceState.set(true)
                }
                val t = track
                if (t == null) {
                    fail("no audio track")
                } else if (!PcmTrackWriter.write(t, pcm, pcm.size, ::writeStalled)) {
                    fail("audio write failed")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                watchdog.touch()
                val o = try {
                    JSONObject(text)
                } catch (e: JSONException) {
                    Log.w(TAG, "bad control frame: " + e.message)
                    JSONObject()
                }
                if (cancelled || settled.get() || o.optString("event") != "finish") return
                when (val code = o.optString("code")) {
                    CODE_SUCCESS -> closeSession("finish") { listener.onStreamFinished() }
                    CODE_INPUT_TIMEOUT -> closeSession("early end code=" + code) { listener.onStreamEndedEarly() }
                    else -> fail(code + ":" + o.optString("message"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                fail(t.message ?: "ws failure")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // 服务端先发起关闭：回应 close 帧完成握手；成与败统一交给其后的 onClosed 判定
                webSocket.close(CLOSE_NORMAL, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!settled.get() && !cancelled) fail("ws closed " + code + " " + reason)
            }
        })
        timer.scheduleWithFixedDelay(
            { watchdog.check() }, CHECK_INTERVAL_SEC, CHECK_INTERVAL_SEC, TimeUnit.SECONDS
        )
    }

    /** 只送完整子句，不送 16ms 原始 delta */
    fun pushText(text: String) {
        if (cancelled || settled.get() || text.isEmpty()) return
        val body = "{\"event\":\"text\",\"text\":" + DeepSeekTts.quote(text) + "}"
        try {
            ws?.send(body)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "send: " + e.message)
            fail("text send failed")
        }
    }

    /** onDone 时发一次结束标记，服务端合成尾巴音频并下发 finish 帧 */
    fun finishText() {
        if (cancelled || settled.get()) return
        try {
            ws?.send("{\"event\":\"finish_text\"}")
            Log.i(TAG, "finish_text sent rowId=" + rowId)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "finish: " + e.message)
            fail("finish send failed")
        }
    }

    /** 使用者打断 / 切会话 / 关开关：立刻断开并清空 AudioTrack 缓冲 */
    fun cancel() {
        // 只在会话仍然活跃时记一条：排查时能分清「被新一轮打断」和「自己断掉」
        if (settled.compareAndSet(false, true)) {
            Log.i(TAG, "session cancel rowId=" + rowId + " bytes=" + receivedBytes)
        }
        cancelInternal()
    }

    private fun cancelInternal() {
        cancelled = true
        stopWatchdog()
        try {
            ws?.cancel()
        } catch (_: Exception) {
        }
        releaseTrack(naturallyEnded = false)
        VoiceState.set(false)
    }

    /** 会话已定局（完成 / 失败 / 取消）：停掉看门狗，避免线程继续空转 */
    private fun stopWatchdog() {
        watchdog.stop()
        timer.shutdownNow()
    }

    /** 写入循环每一轮都会调用：既判断会话是否已终止，也把「正在往扬声器写音频」记作连接存活的证据 */
    private fun writeStalled(): Boolean {
        watchdog.touch()
        return cancelled || settled.get()
    }

    /**
     * 会话自然定局（读完 / 服务端提前结束）后的收尾：停看门狗、发起关闭握手、
     * 等缓冲里的尾巴播完再释放 AudioTrack，最后通知监听方。
     */
    private fun closeSession(outcome: String, notify: () -> Unit) {
        if (cancelled || !settled.compareAndSet(false, true)) return
        Log.i(
            TAG, "session " + outcome + " rowId=" + rowId + " bytes=" + receivedBytes +
                " sec=" + receivedBytes / BYTES_PER_SEC
        )
        stopWatchdog()
        try {
            ws?.close(CLOSE_NORMAL, "finished")
        } catch (e: IllegalStateException) {
            Log.w(TAG, "close: " + e.message)
        }
        // AudioTrack 缓冲约 0.5s，末尾还有一段没播完，等它排空再熄灯/释放
        try {
            Thread.sleep(TAIL_DRAIN_MS)
        } catch (_: InterruptedException) {
        }
        releaseTrack(naturallyEnded = true)
        VoiceState.set(false)
        notify()
    }

    /** 释放 AudioTrack：自然结束时先把已写入的数据播完，被打断时清空缓冲立刻停 */
    private fun releaseTrack(naturallyEnded: Boolean) {
        try {
            if (naturallyEnded) track?.stop() else {
                track?.pause()
                track?.flush()
            }
            track?.release()
        } catch (_: Exception) {
        }
        track = null
    }

    private fun fail(reason: String) {
        if (cancelled || !settled.compareAndSet(false, true)) return
        // 带上已收到的音频量与会话时长：连接在结尾被重置时，靠它判断尾巴到底读没读完
        val elapsed = (SystemClock.elapsedRealtime() - createdAt) / MS_PER_SEC
        Log.w(
            TAG, "stream failed: " + reason + " audioStarted=" + audioStarted +
                " bytes=" + receivedBytes + " sec=" + receivedBytes / BYTES_PER_SEC + " elapsed=" + elapsed + "s"
        )
        cancelInternal()
        listener.onStreamFailed(reason, audioStarted)
    }
}
