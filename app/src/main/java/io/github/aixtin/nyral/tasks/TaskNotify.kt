package io.github.aixtin.nyral.tasks

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.appendSessionMsgs
import io.github.aixtin.nyral.memory.saveSession
import io.github.aixtin.nyral.memory.sessionExists
import io.github.aixtin.nyral.memory.updateSession
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R


/**
 * 投递被丢弃的可见提示(fix 2026-11-15)。
 *
 * 原先"闸门拦截 / task_id 非法"两条路径只写 Log, 使用者侧只能看到那句无条件弹出的
 * 「已触发静默执行」Toast —— 于是"弹了提示但没执行"完全无法自查。这里补一条固定 id 的
 * 通知, 明确告知本次没有执行, 点击进主界面。
 */
internal fun TaskService.notifyTimerSkipped(ctx: Context, msg: String) {
    try {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = PendingIntent.getActivity(ctx, TaskService.NOTIF_SKIP_ID,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, TaskService.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(ctx.getString(R.string.notif_timer_skipped))
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(TaskService.NOTIF_SKIP_ID, notif)
    } catch (e: Exception) {
        Diag.w("TimerTask", "跳过提示失败: " + e.message)
    }
}

/**
 * 一次性提醒到点先响(2026-12-21): 闹钟一到就把任务名和要提醒的事弹出来,
 * 不等模型跑完 —— 模型那一轮可能几十秒, 提醒迟到几十秒还算提醒, 迟到两分钟就变事后诸葛。
 * 模型结果回来后用同一通知 id 更新这条, 不刷第二条。
 */
internal fun TaskService.notifyOnceDue(ctx: Context, task: TimerTaskDb.Task, late: Boolean, slotTs: Long) {
    try {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = PendingIntent.getActivity(ctx, task.id.toInt(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val whenText = if (late && slotTs > 0L) {
            ctx.getString(R.string.notif_reminder_late_when,
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(slotTs)))
        } else ""
        val notif = NotificationCompat.Builder(ctx, TaskService.CHANNEL_REMINDER_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(ctx.getString(if (late) R.string.notif_reminder_late else R.string.notif_reminder, task.name))
            .setContentText(task.goal.take(80))
            .setStyle(NotificationCompat.BigTextStyle().bigText(whenText + task.goal))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        nm.notify(TaskService.NOTIF_DONE_ID, notif)
    } catch (e: Exception) {
        Diag.w("TimerTask", "一次性提醒通知失败: " + e.message)
    }
}

/** 任务完成通知(2026-10-13): 静默执行完成后弹低重要性通知, 点击进主界面 */
internal fun TaskService.notifyTaskDone(ctx: Context, task: TimerTaskDb.Task, reply: String, catchUp: Boolean = false, manual: Boolean = false) {
    try {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val pi = PendingIntent.getActivity(ctx, task.id.toInt(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val once = TimerScheduler.isOnce(task.cronDesc) && !manual
        val notif = NotificationCompat.Builder(ctx, if (once) TaskService.CHANNEL_REMINDER_ID else TaskService.CHANNEL_ID)
            .setSmallIcon(if (once) android.R.drawable.ic_lock_idle_alarm else android.R.drawable.stat_notify_sync)
            .setContentTitle(ctx.getString(
                if (once) (if (catchUp) R.string.notif_reminder_late else R.string.notif_reminder)
                else if (manual) R.string.notif_manual_done
                else if (catchUp) R.string.notif_catchup_done else R.string.notif_timer_done, task.name))
            // 一次性的那一声到点时已经响过了, 结果回来只更新内容, 不再响第二遍
            .setOnlyAlertOnce(once)
            .setContentText(reply.take(80))
            .setStyle(NotificationCompat.BigTextStyle().bigText(reply.take(200)))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setCategory(if (once) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_STATUS)
            .build()
        nm.notify(TaskService.NOTIF_DONE_ID, notif)
    } catch (e: Exception) {
        Diag.w("TimerTask", "完成通知失败: " + e.message)
    }
}

/**
 * 任务失败告警(2026-11-14 第五批)。
 *
 * 失败原因九成是环境问题(未配 API Key、自启动/精确闹钟被关、后台被限流), 所以点击直接进
 * 「任务体检」而不是主界面 —— 让使用者一眼看到哪一项没就绪, 而不是只看到一句失败原文。
 * 固定 NOTIF_FAIL_ID: 连续失败只覆盖同一条通知, 不刷屏。
 */
internal fun TaskService.notifyTaskFailed(ctx: Context, task: TimerTaskDb.Task, msg: String, catchUp: Boolean = false) {
    try {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // requestCode 与完成通知错开(task.id vs 5000+task.id), 否则 PendingIntent 会复用同一个
        val pi = PendingIntent.getActivity(ctx, 5000 + task.id.toInt(),
            Intent(ctx, TimerHealthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(ctx, TaskService.CHANNEL_ALERT_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(ctx.getString(if (catchUp) R.string.notif_catchup_failed else R.string.notif_timer_failed, task.name))
            .setContentText(msg.take(80) + ctx.getString(R.string.notif_failed_hint))
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText(msg.take(300) + ctx.getString(R.string.notif_failed_hint_long)))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        nm.notify(TaskService.NOTIF_FAIL_ID, notif)
    } catch (e: Exception) {
        Diag.w("TimerTask", "失败告警通知发送失败: " + e.message)
    }
}

/**
 * 把本次触发与结果写入绑定会话(2026-10-13): user 消息=任务触发指令, assistant 消息=执行结果。
 * 会话列表按模式隔离, 结果只出现在绑定会话所在模式。
 */
internal fun TaskService.writeToSession(sessionId: Long, task: TimerTaskDb.Task, userMsg: String, reply: String) {
    if (sessionId <= 0L) return
    try {
        val mdb = MemoryDb(this)
        // fix(2026-11-15): 执行期间(可能长达十几分钟)使用者也可能把会话删掉, 落库前再校验一次,
        // 缺失就重建并回绑, 保证"任务跑过"一定有可见的会话与结果。
        var sid = sessionId
        if (!mdb.sessionExists(sid)) {
            val rebuilt = mdb.saveSession(task.name, emptyList(), kind = MemoryDb.KIND_TIMER)
            TimerTaskDb(this).bindSession(task.id, rebuilt)
            TimerTrace.write(this, "writeToSession 会话缺失已重建 old=" + sid + " new=" + rebuilt)
            sid = rebuilt
        }
        val nowTs = System.currentTimeMillis()
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        val dateStr = fmt.format(java.util.Date(nowTs))
        // fix(2026-11-15): 原来"读全量 -> 追加两条 -> updateSession 整段重写",
        // 几十轮的会话每次触发都要重写全部历史, 单条超长还会撞 MAX_FIELD_LEN 截断风险。
        // 改为 append 只 insert 本次两条; 返回 0 说明会话在写入瞬间已被删, 重建后再追加。
        val pair = listOf(
            MemoryDb.SessionMsg("user", userMsg, ts = nowTs, date = dateStr),
            MemoryDb.SessionMsg("assistant", reply, ts = nowTs, date = dateStr)
        )
        var written = mdb.appendSessionMsgs(sid, pair)
        if (written <= 0) {
            val rebuilt = mdb.saveSession(task.name, emptyList(), kind = MemoryDb.KIND_TIMER)
            TimerTaskDb(this).bindSession(task.id, rebuilt)
            TimerTrace.write(this, "writeToSession 追加时会话已不存在 old=" + sid + " new=" + rebuilt)
            sid = rebuilt
            written = mdb.appendSessionMsgs(sid, pair)
        }
        TimerTrace.write(this, "writeToSession append sid=" + sid + " n=" + written +
            " userLen=" + userMsg.length + " replyLen=" + reply.length)
    } catch (e: Exception) {
        Diag.w("TimerTask", "写绑定会话失败: ${e.message}")
    }
}

/**
 * fix(2026-11-20): 原实现固定 dataSync 类型, Android 15+(API35) 起 dataSync 型前台服务受
 * 6h/24h 运行配额约束, 配额到期 system_server 回调 onTimeout; 若未在该回调 5s 内真正停服,
 * 系统抛 ForegroundServiceDidNotStopInTimeException 直接杀进程。
 * 线上 Xiaomi 25102RK69C(Android 17/SDK37, 2.9.32) 复现: 崩溃前 35s 正处会话归档 + 主题索引
 * 收尾, 索引请求 HTTP 503 重试耗时叠加, 服务迟迟不停。
 * TaskService 语义是"AI 任务执行期间保活", 与 TimerKeepAliveService 同源, 一并改 specialUse
 * (无时长配额); API<34 仍走 dataSync 保持旧行为。
 */
