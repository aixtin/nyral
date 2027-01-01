package io.github.aixtin.nyral.tasks

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.Diag

/**
 * 唤醒锁闸门(2026-12-23): 代码触发, 模型不碰, 使用者不手动, 不挂按钮。
 *
 * 只给短任务拿: 定时任务到点执行、下载、Termux 长命令。长待机不拿,
 * 聊天流式不拿(前台服务够用)。每把锁都带超时, 系统到点自动释放防漏放;
 * 长任务在上限内自动续锁, 超过上限不再续, 超时释放并记日志。
 * 释放幂等: 终态竞争(看门狗/onDone/onError)谁先到谁放, 后到的是空操作。
 */
@Suppress("TooGenericExceptionCaught") // 锁拿不到/续不上/放不掉都不能挡任务, 记日志照跑
internal object WakeLockGate {

    /** 定时任务: 单段 10 分钟, 续到任务看门狗上限 30 分钟为止 */
    internal const val TIMER_SEGMENT_MS = 10 * 60 * 1000L
    internal const val TIMER_MAX_MS = 30 * 60 * 1000L

    /** 下载: 单段 10 分钟, 慢下载续到 1 小时上限 */
    internal const val DOWNLOAD_SEGMENT_MS = 10 * 60 * 1000L
    internal const val DOWNLOAD_MAX_MS = 60 * 60 * 1000L

    /** Termux 命令上限 600 秒, 锁多给 1 分钟收尾 */
    internal const val TERMUX_MAX_MS = 11 * 60 * 1000L

    internal class Handle(
        private val tag: String,
        private val lock: PowerManager.WakeLock?,
        private val segmentMs: Long,
        private val maxHoldMs: Long,
        private val startedAt: Long
    ) {
        private val released = AtomicBoolean(false)
        private val handler = Handler(Looper.getMainLooper())

        private val renewOrExpire = Runnable {
            if (released.get()) return@Runnable
            val heldMs = SystemClock.elapsedRealtime() - startedAt
            if (lock?.isHeld != true) {
                // 系统已按超时释放, 而任务还没收尾: 记一笔, 不再续
                Diag.w("WakeLock", "$tag 唤醒锁已超时释放(持有 ${heldMs / 1000}s), 任务未收尾不再续锁")
                released.set(true)
                return@Runnable
            }
            if (heldMs + segmentMs > maxHoldMs) {
                // 到上限: 让当前段自然到期, 不再续
                Diag.w("WakeLock", "$tag 唤醒锁到上限 ${maxHoldMs / 1000}s, 不再续锁")
                scheduleExpireCheck(maxHoldMs - heldMs)
                return@Runnable
            }
            try {
                lock.acquire(segmentMs)
                Diag.i("WakeLock", "$tag 唤醒锁续锁(已持有 ${heldMs / 1000}s)")
            } catch (e: Exception) {
                Diag.w("WakeLock", "$tag 唤醒锁续锁失败: ${e.message}")
            }
            schedule()
        }

        private fun schedule() {
            // 提前 30 秒续, 免得两段之间出现空窗被系统睡过去
            val delay = (segmentMs - 30_000L).coerceAtLeast(1_000L)
            handler.postDelayed(renewOrExpire, delay)
        }

        private fun scheduleExpireCheck(delayMs: Long) {
            handler.postDelayed({
                if (!released.get() && lock?.isHeld != true) {
                    Diag.w("WakeLock", "$tag 唤醒锁超时自动释放(上限 ${maxHoldMs / 1000}s)")
                    released.set(true)
                }
            }, delayMs.coerceAtLeast(1_000L))
        }

        internal fun start() {
            if (lock != null && maxHoldMs > segmentMs) schedule()
            else if (lock != null) scheduleExpireCheck(segmentMs)
        }

        fun release(reason: String) {
            if (!released.compareAndSet(false, true)) return
            handler.removeCallbacks(renewOrExpire)
            val heldMs = SystemClock.elapsedRealtime() - startedAt
            try {
                if (lock?.isHeld == true) lock.release()
            } catch (e: Exception) {
                Diag.w("WakeLock", "$tag 唤醒锁释放异常: ${e.message}")
            }
            Diag.i("WakeLock", "$tag 唤醒锁释放($reason, 持有 ${heldMs / 1000}s)")
        }
    }

    /**
     * 拿锁。拿不到(无上下文/系统拒绝)返回空句柄, 任务照跑, 不因锁失败挡活。
     * segmentMs 是单段超时, maxHoldMs 是续锁上限; 上限不大于单段时只拿一段。
     */
    fun acquire(context: Context?, tag: String, segmentMs: Long, maxHoldMs: Long): Handle {
        val startedAt = SystemClock.elapsedRealtime()
        val lock = try {
            val pm = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nyral:$tag")?.apply {
                setReferenceCounted(false)
                acquire(segmentMs)
            }
        } catch (e: Exception) {
            Diag.w("WakeLock", "$tag 唤醒锁获取失败: ${e.message}")
            null
        }
        if (lock != null) {
            Diag.i("WakeLock", "$tag 唤醒锁已拿(单段 ${segmentMs / 1000}s, 上限 ${maxHoldMs / 1000}s)")
        }
        return Handle(tag, lock, segmentMs, maxHoldMs, startedAt).also { it.start() }
    }
}
