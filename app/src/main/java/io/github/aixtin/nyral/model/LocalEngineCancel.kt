package io.github.aixtin.nyral.model
import io.github.aixtin.nyral.tools.ProcGuard


/** 请求停止当前 AI 输出/工具循环(软停: 断链 + 进度打断); reason 供 UI/日志区分停止来源 */
internal fun LocalEngine.requestCancel(reason: LocalEngine.CancelReason = LocalEngine.CancelReason.USER_STOP) {
    cancelReason = reason
    cancelRequested = true
    activeCall?.let { try { it.cancel() } catch (_: Throwable) {} }
    for (c in activeCalls.toList()) { try { c.cancel() } catch (_: Throwable) {} }
    // 进程级刹车: 本机脚本进程组整组终止(异步, 不阻塞 UI 线程)
    ProcGuard.killAllAsync()
}

/** 强制停止(第二击 / 兜底): 再杀一遍进程组, 已有的 UI 渲染队列由 cancelRequested 统一作废 */
internal fun LocalEngine.requestCancelHard(reason: LocalEngine.CancelReason = LocalEngine.CancelReason.USER_STOP) {
    cancelReason = reason
    cancelRequested = true
    activeCall?.let { try { it.cancel() } catch (_: Throwable) {} }
    for (c in activeCalls.toList()) { try { c.cancel() } catch (_: Throwable) {} }
    ProcGuard.killAllNow()
}

/** 可取消退避: 弱网重试的 sleep 支持被停止按钮提前打断(旧实现 Thread.sleep 不可中断, 最坏拖 4s) */
internal fun LocalEngine.sleepCancellable(ms: Long) {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        if (cancelRequested) return
        try { Thread.sleep(100) } catch (_: InterruptedException) { return }
    }
}
