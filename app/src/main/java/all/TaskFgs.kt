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

internal fun TaskService.fgsType(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    } else {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }

internal fun TaskService.startForegroundCompat(stage: String? = null) {
    val text = stage ?: TaskService.lastStage ?: getString(R.string.ts_content)
    TaskService.lastStage = text
    try {
        val notif = TaskService.buildNotification(this, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ 前台服务必须带类型; targetSdk 34 下 Android 14 强制校验
            startForeground(TaskService.NOTIF_ID, notif.build(), fgsType())
        } else {
            startForeground(TaskService.NOTIF_ID, notif.build())
        }
    } catch (e: Exception) {
        // 兜底: 个别 ROM 类型/权限异常时降级为无类型前台服务, 避免崩溃
        try {
            startForeground(TaskService.NOTIF_ID, TaskService.buildNotification(this, text).build())
        } catch (e2: Exception) {
            android.util.Log.e("TaskService", "startForeground 失败: ${e2.message}")
        }
    }
}

internal fun TaskService.createChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(TaskService.CHANNEL_ID, getString(R.string.ts_channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.description = getString(R.string.ts_channel_desc)
        nm.createNotificationChannel(channel)
        // 失败告警渠道: 定时任务失败时唯一的可见通道, 用 DEFAULT 才有提示音与横幅
        val alert = NotificationChannel(TaskService.CHANNEL_ALERT_ID, "定时任务失败告警", NotificationManager.IMPORTANCE_DEFAULT)
        alert.description = "定时任务执行失败时提醒, 点击可直达定时岗位体检页排查"
        nm.createNotificationChannel(alert)
    }
}


internal fun TaskService.destroyAll() {
    TaskService.state = TaskService.Companion.State.IDLE
    TaskService.instance = null
    // 阶段文案属于单轮任务, 清掉避免下一轮先显示上一轮的阶段
    TaskService.lastStage = null
    // 任务结束由外部显式 stopService, 这里只需移除前台标记
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
    } else {
        @Suppress("DEPRECATION")
        stopForeground(true)
    }
    // fix(2026-11-14): 兜底 cancel 原先被误嵌在 else 分支内, API>=24 时永不执行,
    // Live Updates 提升(promoted)后的通知会残留在通知中心
    try {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(TaskService.NOTIF_ID)
    } catch (_: Exception) {
    }
    ServiceNotifGroup.unregister(this)
}

internal fun TaskService.handleFgsTimeout(startId: Int) {
    android.util.Log.w("TaskService", "onTimeout: dataSync 前台配额到期, 主动停止服务 startId=$startId")
    try {
        SecurityConfig.audit(this, "fgs_timeout", "dataSync 前台配额到期, 服务主动停止(startId=$startId)", "system", "service")
    } catch (_: Exception) {
    }
    try {
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
    } catch (_: Exception) {
    }
    // fix(2026-11-20): 原为 stopSelf(startId), 仅当该 startId 是最后一次请求时才真正停服;
    // 收尾阶段若又有新的 startService 进来, 服务继续存活, 系统 5s 后照样抛 DidNotStopInTime。
    // 配额已到一律无条件停服, 剩余收尾交给看门狗与下次闹钟。
    TaskService.state = TaskService.Companion.State.IDLE
    stopSelf()
}
