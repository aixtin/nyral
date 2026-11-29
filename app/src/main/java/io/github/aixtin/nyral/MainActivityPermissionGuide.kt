package io.github.aixtin.nyral

import android.content.Context

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.os.Build
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
// ========== 首启权限引导 ==========
/** 首次进入时一次性收取该要的权限; 只触发一次, 已收齐后不再打扰 */
internal fun MainActivity.runFirstRunPermissionGuide() {
    if (isFinishing || isDestroyed) return
    val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    if (prefs.getBoolean("first_run_perms_done", false)) return
    // 1) 运行时权限: 通知(Android 13+)/麦克风 合并一次弹出
    val need = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        need += Manifest.permission.POST_NOTIFICATIONS
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        need += Manifest.permission.RECORD_AUDIO
    if (need.isNotEmpty()) {
        firstRunGuideState = 1
        try {
            requestPermissions(need.toTypedArray(), REQ_GUIDE_PERMS)
            return
        } catch (e: Exception) {
            firstRunGuideState = 0
        }
    }
    // 2) 特殊权限依次引导(无需申请的自动跳过)
    startNextSpecialPermission()
}

/** 按 悬浮窗->所有文件->安装未知来源 顺序, 逐个唤起未授权项的系统设置页; 全部满足后收尾 */
internal fun MainActivity.startNextSpecialPermission() {
    if (isFinishing || isDestroyed) return
    // 2.1 悬浮窗(API 23+)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
        firstRunGuideState = 2
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) { firstRunGuideState = 0 }
        return
    }
    // 2.2 所有文件访问权限(API 30+)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
        firstRunGuideState = 3
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) { firstRunGuideState = 0 }
        return
    }
    // 2.3 安装未知来源(API 26+, 用于 APP 内自更新安装)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
        firstRunGuideState = 4
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        } catch (e: Exception) { firstRunGuideState = 0 }
        return
    }
    // 全部满足/跳过: 收尾, 永不再引导
    firstRunGuideState = 0
    getSharedPreferences("app_prefs", Context.MODE_PRIVATE).edit().putBoolean("first_run_perms_done", true).apply()
}
