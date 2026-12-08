package io.github.aixtin.nyral

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

/** 每轮定时任务只有一个终态获胜者；watchdog、onDone、onError 竞争后不得再互相覆盖。 */
internal class TimerRunTerminalGate {
    private val finished = AtomicBoolean(false)

    fun tryFinish(): Boolean = finished.compareAndSet(false, true)
}

/**
 * 定时岗位静默执行(2026-10-11):
 * 构造带任务目标的历史 -> LocalEngine.chat 后台跑完整链路; 回调只落库+审计, 不碰 UI。
 * AI 忙时 LocalEngine 内部互斥返回 false, 本次跳过留待下轮; 完成后自动停前台服务。
 */
internal fun TaskService.runTimerTask(taskId: Long, catchUp: Boolean = false, manual: Boolean = false) {
    TimerTrace.write(this, "runTimerTask 进入 task=" + taskId + " catchUp=" + catchUp + " manual=" + manual)
    val db = TimerTaskDb(this)
    val runStartTs = System.currentTimeMillis()
    // fix(2026-11-18): 收尾对账挂载。对账此前只在冷启动(cold_start)跑,
    // 长期不开 App 的用户 "跑了但结果不对"(空结果/失败/槽位缺失) 永远等不到对账时机。
    // 这里在每条终态路径收尾时补一次, 幂等(同槽位同 kind 去重), 只读不排闹钟不补跑。
    fun reconcileAfterRun() {
        try {
            TimerReconciler.sweepAsync(this@runTimerTask, "after_run")
        } catch (e: Exception) {
            android.util.Log.w("TimerTask", "收尾对账失败: " + e.message)
        }
    }

    val task = db.get(taskId) ?: run { TaskService.stop(this); return }
    if (!task.enabled) { TaskService.stop(this); return }
    // fix(2026-11-15): 台账占位前移到"真正开跑之前"。
    // 原先只有 onDone/onError 才写 timer_runs, 执行途中被系统杀掉(Doze 回收/厂商清理/FGS 配额到期)
    // 就彻底无痕: slot 已被认领 + 无台账 + last_run 不变, 事后完全看不出"跑过但没跑完",
    // 补跑判据还把已认领当跑过 —— 这一次就永久丢了(2026-11-14 08:00 早报即此形态)。
    // fix(2026-11-15): 手动执行不占计划 slot, 台账 slot 用本次启动时刻,
    // 避免把计划 slot 的台账与手动这一轮混写(hasFinishedRun / 补跑判定会互相污染)。
    val runSlotTs = if (manual) runStartTs else task.lastSlotTs
    val runId = db.beginRun(taskId, runSlotTs, runStartTs, catchUp)
    TimerTrace.write(this, "beginRun runId=" + runId + " slot=" + runSlotTs + " sessionId=" + task.sessionId)
    // 专属会话绑定(2026-10-13): 创建时已建会话; 旧任务(测试用)首次触发时补绑, 模式用任务固化值(旧任务默认 Agent 模式)
    var sessionId = task.sessionId
    // fix(2026-11-15): 原先只判 sessionId<=0。用户在会话列表里把任务专属会话删掉后, timer_tasks.session_id
    // 仍指向一行已经不存在的会话, 于是整个执行期沿用这个悬空 id: writeToSession 的 updateSession 影响 0 行,
    // 表现就是"任务照跑、结果哪都没落、界面上这个任务没有会话"。这里补存在性校验, 缺失即重建并回绑。
    if (sessionId > 0L && !MemoryDb(this).sessionExists(sessionId)) {
        TimerTrace.write(this, "绑定会话已不存在 sessionId=" + sessionId + ", 重建")
        sessionId = 0L
    }
    if (sessionId <= 0L) {
        sessionId = MemoryDb(this).saveSession(task.name, emptyList(), task.mode, MemoryDb.KIND_TIMER)
        db.bindSession(taskId, sessionId)
        TimerTrace.write(this, "新建/重建会话 sessionId=" + sessionId)
    }
    val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date())
    // 能力预授权(2026-10-13): 解析任务白名单(逗号分隔 key), 静默执行命中即放行危险工具
    val allowTools = task.allowTools.split(',').map { SecurityConfig.normalizeAllowKey(it) }.filter { it.isNotEmpty() }.toSet()
    val history = "[当前时间]\n" + now + "\n\n" +
        (if (manual) "[投递类型]\n手动执行 —— 用户在 App 内点「立即执行」触发, 不是定时调度, 摘要开头请标注[手动]\n\n" else "") +
        (if (catchUp) "[投递类型]\n补跑 —— 该任务上一次定时触发因设备关机/进程被杀等原因被错过, 本次是对那一次的补执行, 请照常执行并在摘要开头标注[补跑]\n\n" else "") +
        "[定时岗位任务]\n" +
        "任务名: " + task.name + "\n" +
        "目标: " + task.goal + "\n" +
        "请作为 Nyral 后台静默执行该定时任务, 完成后输出简洁结果摘要, 不需要请示确认。"
    android.util.Log.i("TimerTask", "定时岗位执行开始: ${task.name}" + (if (manual) " (手动)" else if (catchUp) " (补跑)" else ""))
    // fix(2026-11-13): 起看门狗, 超时主动收摊, 避免前台服务被定岗线程拖住直到配额到期杀进程
    val terminalGate = TimerRunTerminalGate()
    val watchdog = Runnable {
        if (!terminalGate.tryFinish()) return@Runnable
        // 先取得唯一终态权再取消引擎；requestCancel 若同步诱发回调，回调会被终态门挡住。
        try {
            LocalEngine.requestCancel(LocalEngine.CancelReason.STALL_TIMEOUT)
        } catch (e: Throwable) {
            android.util.Log.w("TimerTask", "超时取消引擎失败: ${e.message}")
        }
        android.util.Log.w("TimerTask", "定时岗位执行超时(30min), 强制停止前台服务: ${task.name}")
        // fix(2026-11-15): 超时是新的一条"跑过但没跑完"路径, 也必须留终态, 否则台账停在 ok=-1 无从判断
        try {
            db.setLastRun(taskId, System.currentTimeMillis(), "失败: 超时(30min)未返回")
            db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: 超时(30min)未返回")
            reconcileAfterRun()
        } catch (_: Exception) {
        }
        try {
            SecurityConfig.audit(this, "timer_task_timeout",
                "${task.name} 超过 30 分钟未返回, 已强制停止前台服务", "timer_task", "timer_task")
        } catch (_: Exception) {
        }
        TaskService.stop(this)
    }
    TaskService.mainHandler.postDelayed(watchdog, TaskService.TIMER_TASK_WATCHDOG_MS)
    // 2026-10-11 fix: LocalEngine 网络请求必须在后台线程执行(主线程会抛 NetworkOnMainThreadException)
    val cb = object : LocalEngine.Callback {
        override fun onThinkingStart() {}
        override fun onThinkingDelta(text: String) {}
        override fun onThinkingEnd() {}
        override fun onTool(name: String, arg: String) {}
        override fun onDelta(text: String) {}
        override fun onDone(reply: String) {
            if (!terminalGate.tryFinish()) return
            TaskService.mainHandler.removeCallbacks(watchdog)
            TimerTrace.write(this@runTimerTask, "onDone task=" + taskId + " len=" + reply.length)
            // fix(2026-11-30): 空回复按失败收口。上游卡死(StallTimeout/读超时)经 chatImpl 走 onDone 而非 onError,
            // 空内容原样落库会: 台账记 ok=1(对账报 timer_result_empty)、会话写入空气泡、不发失败通知 ——
            // 用户侧表现即"任务触发了但会话里什么都没有"(2026-11-30 09:00 早报实测: 09:02 建流, 09:40 读超时, len=0)。
            // 空回复对定时岗位没有合法语义(成功摘要必有内容), 统一转失败路径: 台账记失败 + 失败通知 + 会话写失败说明。
            if (reply.isBlank()) {
                db.setLastRun(taskId, System.currentTimeMillis(), "失败: 上游超时未返回内容")
                db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: 上游超时未返回内容")
                reconcileAfterRun()
                writeToSession(sessionId, task, history, "执行失败: 上游超时未返回内容(设备休眠期间网络受限或上游无响应)。可在定时任务里点「立即执行」补跑一次。")
                SecurityConfig.audit(this@runTimerTask, "timer_task_run",
                    "${task.name} -> 失败: 空回复(上游超时未返回内容)", "alarm", "timer_task")
                android.util.Log.w("TimerTask", "定时岗位空回复按失败收口: ${task.name}")
                notifyTaskFailed(this@runTimerTask, task, "上游超时未返回内容", catchUp)
                TimerRecovery.sweepCatchUpAsync(this@runTimerTask, "定时任务收尾")
                TaskService.stop(this@runTimerTask)
                return
            }
            db.setLastRun(taskId, System.currentTimeMillis(), reply.take(500))
            // 第四批(2026-11-14): 台账留痕, slot 直接取任务行上已认领的值, 不重算
            // fix(2026-11-15): 改成收尾 beginRun 落的占位行, 避免同一轮出现"占位行 + 终态行"两条
            db.finishRun(runId, taskId, runSlotTs, runStartTs, true, catchUp, reply.take(300))
            reconcileAfterRun()
            writeToSession(sessionId, task, history, reply)
            SecurityConfig.audit(this@runTimerTask, "timer_task_run",
                "${task.name} -> ${reply.take(120)}", "alarm", "timer_task")
            android.util.Log.i("TimerTask", "定时岗位执行完成: ${task.name}")
            notifyTaskDone(this@runTimerTask, task, reply, catchUp, manual)
            // fix(2026-11-15): 收尾时顺手巡检——别让其它任务因"认领后没跑完"永久失调度
            TimerRecovery.sweepCatchUpAsync(this@runTimerTask, "定时任务收尾")
            TaskService.stop(this@runTimerTask)
        }
        override fun onError(msg: String) {
            if (!terminalGate.tryFinish()) return
            TaskService.mainHandler.removeCallbacks(watchdog)
            TimerTrace.write(this@runTimerTask, "onError task=" + taskId + ": " + msg)
            db.setLastRun(taskId, System.currentTimeMillis(), "失败: $msg")
            db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: $msg")
            reconcileAfterRun()
            writeToSession(sessionId, task, history, "执行失败: $msg")
            SecurityConfig.audit(this@runTimerTask, "timer_task_run",
                "${task.name} -> 失败: $msg", "alarm", "timer_task")
            android.util.Log.w("TimerTask", "定时岗位执行失败: ${task.name}: $msg")
            // 第五批(2026-11-14): 失败原先只写进 timer_runs 台账, 用户在通知栏一无所知,
            // 表现就是"这个任务好像从来没跑过"。失败必须有可见通道。
            notifyTaskFailed(this@runTimerTask, task, msg, catchUp)
            TaskService.stop(this@runTimerTask)
        }
    }
    Thread {
        // C1 修复(2026-10-20): 取消状态重置已移入 LocalEngine.chat 门卫(持锁后统一处理), 避免等待期间误清主对话取消状态; 定时任务与主对话经 chatLock 单飞互斥
        TimerTrace.write(this@runTimerTask, "chat 线程开始 task=" + taskId)
        try {
            LocalEngine.chat(this@runTimerTask, history, cb, silentMode = true, allowTools = allowTools, taskId = taskId) // 定时岗位静默: 未授权危险工具自动拒绝不挂起, 白名单内放行; X-Nyral-Task-ID 标识任务来源
            TimerTrace.write(this@runTimerTask, "chat 返回(未抛异常) task=" + taskId)
        } catch (e: Throwable) {
            // fix(2026-11-15): 原先 chat 抛出的异常会直接打死这个线程, 既不落台账也不回调,
            // 服务留在前台等 30 分钟看门狗 —— 外部看就是"认领了但没跑完且长时间无声"。这里兜住。
            TimerTrace.write(this@runTimerTask, "chat 抛异常 task=" + taskId + ": " + e)
            try { cb.onError("执行异常: " + (e.message ?: e.javaClass.simpleName)) } catch (_: Exception) {
            }
        }
    }.start()
}
