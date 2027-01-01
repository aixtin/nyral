package io.github.aixtin.nyral
import io.github.aixtin.nyral.app.killAllBubblePlayers

/**
 * 内存压力统一收口(2026-11-22, 一加 PJX110 / 2.13.0 Java 堆 OOM 崩溃修复)。
 *
 * 现场: ExoPlayer:Playback 线程 OOM, MediaCodec_loop 因 pending 异常 SIGABRT,
 * tombstone 记 "could not create MediaCodec.BufferInfo object",
 * logcat: growth limit 268435456, free 253KB。
 *
 * 本类职责: 让 Application 级未捕获异常处理器在 OOM 发生时先回收可再生资源,
 * 再尝试写崩溃现场 —— 否则 StringWriter/日志分配会二次 OOM, 现场被 try 整块吞掉。
 * (渲染换血第五批: 旧渲染缓存域退役, 危急回收只剩内嵌视频解码实例停用)
 */
object MemGuard {
    /** 危急回收: 停掉内嵌视频解码实例。必须在 OOM 分支的记录动作之前调用。 */
    fun trimAll() {
        try { killAllBubblePlayers() } catch (_: Throwable) {}
    }
}
