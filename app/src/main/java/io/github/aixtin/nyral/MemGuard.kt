package io.github.aixtin.nyral

import java.lang.ref.WeakReference

/**
 * 内存压力统一收口(2026-11-22, 一加 PJX110 / 2.13.0 Java 堆 OOM 崩溃修复)。
 *
 * 现场: ExoPlayer:Playback 线程 OOM, MediaCodec_loop 因 pending 异常 SIGABRT,
 * tombstone 记 "could not create MediaCodec.BufferInfo object",
 * logcat: growth limit 268435456, free 253KB。
 *
 * 病根不在播放器: 渲染缓存只按条目数限制(mdCache 512 条, 长文 Spanned 单条数十 KB),
 * 长会话把堆吃干; 播放器只是堆满后第一个分配失败的线程。
 *
 * 本类职责: 让 Application 级未捕获异常处理器在 OOM 发生时先回收可再生缓存,
 * 再尝试写崩溃现场 —— 否则 StringWriter/日志分配会二次 OOM, 现场被 try 整块吞掉。
 * 用 WeakReference 持 Activity: 缓存挂在 Activity 上, 强引用会把 Activity 钉死不回收。
 */
object MemGuard {
    @Volatile private var actRef: WeakReference<MainActivity>? = null

    fun attach(act: MainActivity) {
        actRef = WeakReference(act)
    }

    fun detach(act: MainActivity) {
        if (actRef?.get() === act) actRef = null
    }

    /** 危急回收: 清空所有可再生缓存 + 停掉内嵌视频解码实例。必须在 OOM 分支的记录动作之前调用。 */
    fun trimAll() {
        val act = actRef?.get()
        if (act != null) {
            try { act.trimCachesNow() } catch (_: Throwable) {}
        }
        try { killAllBubblePlayers() } catch (_: Throwable) {}
    }
}
