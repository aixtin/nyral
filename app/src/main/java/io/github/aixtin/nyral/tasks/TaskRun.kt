package io.github.aixtin.nyral.tasks

import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.saveSession
import io.github.aixtin.nyral.memory.sessionExists
import io.github.aixtin.nyral.memory.updateSession
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.chatImpl
import io.github.aixtin.nyral.model.requestCancel
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.model.chat

/** 每轮定时任务只有一个终态获胜者；watchdog、onDone、onError 竞争后不得再互相覆盖。 */
internal class TimerRunTerminalGate {
    private val finished = AtomicBoolean(false)

    fun tryFinish(): Boolean = finished.compareAndSet(false, true)
}

/**
 * 任务静默执行(2026-10-11):
 * 构造带任务目标的历史 -> LocalEngine.chat 后台跑完整链路; 回调只落库+审计, 不碰 UI。
 * AI 忙时 LocalEngine 内部互斥返回 false, 本次跳过留待下轮; 完成后自动停前台服务。
 */
internal fun TaskService.runTimerTask(taskId: Long, catchUp: Boolean = false, manual: Boolean = false) {
    TimerTrace.write(this, "runTimerTask 进入 task=" + taskId + " catchUp=" + catchUp + " manual=" + manual)
    // 唤醒锁(2026-12-23): 闹钟响就拿, 模型跑完/失败/超时终态放; 待机期间不拿
    val wakeLock = WakeLockGate.acquire(this, "timer", WakeLockGate.TIMER_SEGMENT_MS, WakeLockGate.TIMER_MAX_MS)
    val db = TimerTaskDb(this)
    val runStartTs = System.currentTimeMillis()
    // fix(2026-11-18): 收尾对账挂载。对账此前只在冷启动(cold_start)跑,
    // 长期不开 App 的使用者 "跑了但结果不对"(空结果/失败/槽位缺失) 永远等不到对账时机。
    // 这里在每条终态路径收尾时补一次, 幂等(同槽位同 kind 去重), 只读不排闹钟不补跑。
    fun reconcileAfterRun() {
        try {
            TimerReconciler.sweepAsync(this@runTimerTask, "after_run")
        } catch (e: Exception) {
            Diag.w("TimerTask", "收尾对账失败: " + e.message)
        }
    }

    val task = db.get(taskId) ?: run { wakeLock.release("任务不存在"); TaskService.stop(this); return }
    if (!task.enabled) { wakeLock.release("任务已停用"); TaskService.stop(this); return }
    // fix(2026-11-15): 台账占位前移到"真正开跑之前"。
    // 原先只有 onDone/onError 才写 timer_runs, 执行途中被系统杀掉(Doze 回收/厂商清理/FGS 配额到期)
    // 就彻底无痕: slot 已被认领 + 无台账 + last_run 不变, 事后完全看不出"跑过但没跑完",
    // 补跑判据还把已认领当跑过 —— 这一次就永久丢了(2026-11-14 08:00 早报即此形态)。
    // fix(2026-11-15): 手动执行不占计划 slot, 台账 slot 用本次启动时刻,
    // 避免把计划 slot 的台账与手动这一轮混写(hasFinishedRun / 补跑判定会互相污染)。
    val runSlotTs = if (manual) runStartTs else task.lastSlotTs
    val once = TimerScheduler.isOnce(task.cronDesc)
    // 迟到不只看补跑标记: 闹钟被系统压了很久才投递也算, 提醒和摘要都要如实说
    val late = !manual && (catchUp || (runSlotTs > 0L && runStartTs - runSlotTs > 10 * 60 * 1000L))
    /**
     * 一次性终态收摊(2026-12-21): 只在真跑出终态时删任务行并取消闹钟。
     * 中途被杀不删 —— 台账留 ok=-1, 补跑的僵尸判据会接管重跑; 手动立即执行也不删, 那是试跑不是到点。
     * 专属会话和执行台账都留着, 使用者回头还能看见她提醒过什么。
     */
    fun finishOnce() {
        if (!once || manual) return
        try {
            db.delete(taskId)
            TimerScheduler.cancel(this@runTimerTask, taskId)
            TimerKeepAliveService.ensure(this@runTimerTask)
            TimerTrace.write(this@runTimerTask, "一次性任务终态已删除 task=" + taskId)
        } catch (e: Exception) {
            Diag.w("TimerTask", "一次性任务删除失败: " + e.message)
        }
    }
    // 到点先响, 不等模型
    if (once && !manual) notifyOnceDue(this, task, late, runSlotTs)
    val runId = db.beginRun(taskId, runSlotTs, runStartTs, catchUp)
    TimerTrace.write(this, "beginRun runId=" + runId + " slot=" + runSlotTs + " sessionId=" + task.sessionId)
    // 专属会话绑定(2026-10-13): 创建时已建会话; 旧任务(测试用)首次触发时补绑, 模式用任务固化值(旧任务默认 Agent 模式)
    var sessionId = task.sessionId
    // fix(2026-11-15): 原先只判 sessionId<=0。使用者在会话列表里把任务专属会话删掉后, timer_tasks.session_id
    // 仍指向一行已经不存在的会话, 于是整个执行期沿用这个悬空 id: writeToSession 的 updateSession 影响 0 行,
    // 表现就是"任务照跑、结果哪都没落、界面上这个任务没有会话"。这里补存在性校验, 缺失即重建并回绑。
    if (sessionId > 0L && !MemoryDb(this).sessionExists(sessionId)) {
        TimerTrace.write(this, "绑定会话已不存在 sessionId=" + sessionId + ", 重建")
        sessionId = 0L
    }
    if (sessionId <= 0L) {
        sessionId = MemoryDb(this).saveSession(task.name, emptyList(), kind = MemoryDb.KIND_TIMER)
        db.bindSession(taskId, sessionId)
        TimerTrace.write(this, "新建/重建会话 sessionId=" + sessionId)
    }
    val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date())
    // 能力预授权(2026-10-13): 解析任务白名单(逗号分隔 key), 静默执行命中即放行危险工具
    val allowTools = task.allowTools.split(',').map { SecurityConfig.normalizeAllowKey(it) }.filter { it.isNotEmpty() }.toSet()
    val history = "[当前时间]\n" + now + "\n\n" +
        (if (manual) "[投递类型]\n手动执行 —— 使用者在 App 内点「立即执行」触发, 不是定时调度, 摘要开头请标注[手动]\n\n" else "") +
        (if (late) "[投递类型]\n补跑 —— 原定 " +
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(runSlotTs)) +
            " 触发, 因关机/进程被杀/系统推迟错过了, 现在才补上。请照常执行, 摘要开头标注[补跑]并如实说明这条迟到了\n\n" else "") +
        (if (once) "[触发]\n一次性提醒(" + task.cronDesc + "), 只响这一次, 响完任务自动删除。提醒通知已经弹给使用者了, 你把要提醒的事说清就行, 别说成每天都会提醒\n\n" else "") +
        "[任务]\n" +
        "任务名: " + task.name + "\n" +
        "目标: " + task.goal + "\n" +
        "请作为 Nyral 后台静默执行该定时任务, 完成后输出简洁结果摘要, 不需要请示确认。"
    Diag.i("TimerTask", "任务执行开始: ${task.name}" + (if (manual) " (手动)" else if (catchUp) " (补跑)" else ""))
    // fix(2026-11-13): 起看门狗, 超时主动收摊, 避免前台服务被定岗线程拖住直到配额到期杀进程
    val terminalGate = TimerRunTerminalGate()
    val watchdog = Runnable {
        if (!terminalGate.tryFinish()) return@Runnable
        // 先取得唯一终态权再取消引擎；requestCancel 若同步诱发回调，回调会被终态门挡住。
        try {
            LocalEngine.requestCancel(LocalEngine.CancelReason.STALL_TIMEOUT)
        } catch (e: Throwable) {
            Diag.w("TimerTask", "超时取消引擎失败: ${e.message}")
        }
        Diag.w("TimerTask", "任务执行超时(30min), 强制停止前台服务: ${task.name}")
        // fix(2026-11-15): 超时是新的一条"跑过但没跑完"路径, 也必须留终态, 否则台账停在 ok=-1 无从判断
        try {
            db.setLastRun(taskId, System.currentTimeMillis(), "失败: 超时(30min)未返回")
            db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: 超时(30min)未返回")
            reconcileAfterRun()
            finishOnce()
        } catch (_: Exception) {
        }
        try {
            SecurityConfig.audit(this, "timer_task_timeout",
                "${task.name} 超过 30 分钟未返回, 已强制停止前台服务", "timer_task", "timer_task")
        } catch (_: Exception) {
        }
        wakeLock.release("任务超时")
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
            wakeLock.release("任务完成")
            TaskService.mainHandler.removeCallbacks(watchdog)
            TimerTrace.write(this@runTimerTask, "onDone task=" + taskId + " len=" + reply.length)
            // fix(2026-11-30): 空回复按失败收口。上游卡死(StallTimeout/读超时)经 chatImpl 走 onDone 而非 onError,
            // 空内容原样落库会: 台账记 ok=1(对账报 timer_result_empty)、会话写入空气泡、不发失败通知 ——
            // 使用者侧表现即"任务触发了但会话里什么都没有"(2026-11-30 09:00 早报实测: 09:02 建流, 09:40 读超时, len=0)。
            // 空回复对任务没有合法语义(成功摘要必有内容), 统一转失败路径: 台账记失败 + 失败通知 + 会话写失败说明。
            if (reply.isBlank()) {
                db.setLastRun(taskId, System.currentTimeMillis(), "失败: 上游超时未返回内容")
                db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: 上游超时未返回内容")
                reconcileAfterRun()
                writeToSession(sessionId, task, history, "执行失败: 上游超时未返回内容(设备休眠期间网络受限或上游无响应)。可在定时任务里点「立即执行」补跑一次。")
                SecurityConfig.audit(this@runTimerTask, "timer_task_run",
                    "${task.name} -> 失败: 空回复(上游超时未返回内容)", "alarm", "timer_task")
                Diag.w("TimerTask", "任务空回复按失败收口: ${task.name}")
                notifyTaskFailed(this@runTimerTask, task, getString(R.string.notif_timer_timeout), late)
                finishOnce()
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
            Diag.i("TimerTask", "任务执行完成: ${task.name}")
            notifyTaskDone(this@runTimerTask, task, reply, late, manual)
            finishOnce()
            // fix(2026-11-15): 收尾时顺手巡检——别让其它任务因"认领后没跑完"永久失调度
            TimerRecovery.sweepCatchUpAsync(this@runTimerTask, "定时任务收尾")
            TaskService.stop(this@runTimerTask)
        }
        override fun onError(msg: String) {
            if (!terminalGate.tryFinish()) return
            wakeLock.release("任务失败")
            TaskService.mainHandler.removeCallbacks(watchdog)
            TimerTrace.write(this@runTimerTask, "onError task=" + taskId + ": " + msg)
            db.setLastRun(taskId, System.currentTimeMillis(), "失败: $msg")
            db.finishRun(runId, taskId, runSlotTs, runStartTs, false, catchUp, "失败: $msg")
            reconcileAfterRun()
            writeToSession(sessionId, task, history, "执行失败: $msg")
            SecurityConfig.audit(this@runTimerTask, "timer_task_run",
                "${task.name} -> 失败: $msg", "alarm", "timer_task")
            Diag.w("TimerTask", "任务执行失败: ${task.name}: $msg")
            // 第五批(2026-11-14): 失败原先只写进 timer_runs 台账, 使用者在通知栏一无所知,
            // 表现就是"这个任务好像从来没跑过"。失败必须有可见通道。
            notifyTaskFailed(this@runTimerTask, task, msg, late)
            finishOnce()
            TaskService.stop(this@runTimerTask)
        }
    }
    Thread {
        // C1 修复(2026-10-20): 取消状态重置已移入 LocalEngine.chat 门卫(持锁后统一处理), 避免等待期间误清主对话取消状态; 定时任务与主对话经 chatLock 单飞互斥
        TimerTrace.write(this@runTimerTask, "chat 线程开始 task=" + taskId)
        try {
            LocalEngine.chat(this@runTimerTask, history, cb, silentMode = true, allowTools = allowTools, taskId = taskId) // 任务静默: 未授权危险工具自动拒绝不挂起, 白名单内放行; X-Nyral-Task-ID 标识任务来源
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
