package io.github.aixtin.nyral
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.touch

/**
 * 流式 TTS 会话的看门狗（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * OkHttp 在 WebSocket 升级完成后不再对空闲读计时（实测 readTimeout 不生效），
 * 官方服务端又只承诺「服务端每 25 秒发一次 ping」、不回应客户端发起的 ping，
 * 所以连接是否还活着只能由应用层自己判断：一段时间内既没有收到任何帧、
 * 也没有在往扬声器写音频，就认定连接已死。
 *
 * 时钟通过 [now] 注入，生产环境传 SystemClock::elapsedRealtime，测试里直接推进时间。
 */
internal class TtsStreamWatchdog(
    private val deadAfterMs: Long,
    private val now: () -> Long,
    private val onDead: (idleMs: Long) -> Unit,
) {
    @Volatile private var lastActivityAt = now()
    @Volatile private var stopped = false

    /** 收到帧、或正在往扬声器写音频时调用：刷新存活时刻 */
    fun touch() {
        lastActivityAt = now()
    }

    /** 周期调用：空闲达到阈值则回调 [onDead]（整个生命周期只会回调一次）；已停止后不再判定 */
    fun check() {
        val idle = now() - lastActivityAt
        if (stopped || idle < deadAfterMs) return
        stopped = true
        onDead(idle)
    }

    /** 会话结束（完成 / 失败 / 取消）后调用 */
    fun stop() {
        stopped = true
    }
}
