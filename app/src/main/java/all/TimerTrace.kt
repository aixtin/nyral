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

/**
 * 定时任务链路落盘追踪(2026-11-15, 临时诊断)。
 * 起因: 一加/ColorOS 对 release 包的 I 级日志做了过滤, `adb logcat --pid` 看不到 TaskService 的任何
 * Log 输出, 导致"认领了 slot 却没产物、没台账"的断点无法定位。这里改写到 App 私有目录,
 * 用 `su -c cat files/timer_trace.log` 就能读到, 不受 ROM 日志策略影响。
 * 定位结束后可移除(或保留, 体积上限 128KB 自动轮转)。
 */
object TimerTrace {
fun write(ctx: Context, msg: String) {
    try {
        val f = java.io.File(ctx.filesDir, "timer_trace.log")
        if (f.exists() && f.length() > 128 * 1024) f.delete()
        val ts = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        f.appendText(ts + " " + msg + "\n")
    } catch (_: Exception) {
    }
}
}
