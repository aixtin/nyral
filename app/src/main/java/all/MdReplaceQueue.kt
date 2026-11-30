package io.github.aixtin.nyral

import android.util.Log

/** 渲染替换挂起队列(第四批保留空转): 旧渲染缓存域(setMarkdownCached 异步替换)退役后,
 *  队列恒空; 滚动 IDLE 冲洗与超时冲洗入口保留, 语义不变(空队列 no-op) */
internal fun MainActivity.flushPendingMdReplacements() {
    if (pendingMdReplacements.isEmpty() || sScrolling) return
    val n = minOf(FLUSH_BATCH, pendingMdReplacements.size)
    val pend = ArrayList<Runnable>(n)
    repeat(n) { pend.add(pendingMdReplacements.removeAt(0)) }
    for (r in pend) r.run()
    if (pendingMdReplacements.isNotEmpty()) {
        chatRec.post { flushPendingMdReplacements() }
    }
}

internal fun MainActivity.schedulePendingFlush() {
    if (pendingFlushScheduled) return
    pendingFlushScheduled = true
    chatRec.postDelayed({
        pendingFlushScheduled = false
        if (!sScrolling && pendingMdReplacements.isNotEmpty()) {
            Log.d("DRIFTDBG", "flush-pending timeout n=" + pendingMdReplacements.size)
            flushPendingMdReplacements()
        }
    }, 1500)
}

/** 贴底恢复(09-27): 替换完成瞬间高度已稳定, 若用户曾上翻且此刻真贴底, 主动恢复自动追底 */
internal fun MainActivity.tryResumeBottomIfTrueBottom() {
    if (scrollUserScrolled && !chatRec.canScrollVertically(1)) {
        chatRec.postOnAnimation {
            if (mdRenderPending.get() == 0 && !chatRec.canScrollVertically(1)) {
                scrollUserScrolled = false
                activeAiHolder?.resumeTypewriter()
                updateJumpFab()
            }
        }
    }
}

/** 高度漂移补偿(第四批保留 no-op): 旧缓存域的逐帧补偿已无替换场景, 保留入口防外部引用 */
internal fun MainActivity.watchHeightDrift(tv: android.widget.TextView) {
    driftPreDraws.remove(tv)?.let { chatRec.viewTreeObserver.removeOnPreDrawListener(it) }
    driftAttaches.remove(tv)?.let { tv.removeOnAttachStateChangeListener(it) }
}
