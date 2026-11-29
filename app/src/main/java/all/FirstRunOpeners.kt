package io.github.aixtin.nyral

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

/** 厂商权限页跳转（FirstRunSetupActivity 扩展）。 */

/** 厂商自启动管理页无统一 API, 按机型依次尝试; 全部不可用则退回应用详情页(2026-11-12) */
internal fun FirstRunSetupActivity.openAutoStart() {
    val candidates = listOf(
        ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
        ComponentName("com.transsion.phonemaster", "com.transsion.phonemaster.ui.autostart.AutoStartActivity")
    )
    for (c in candidates) {
        val i = Intent().apply {
            component = c
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (packageManager.resolveActivity(i, 0) == null) continue
        try {
            startActivity(i)
            Toast.makeText(this, getString(R.string.keepalive_toast_auto), Toast.LENGTH_LONG).show()
            return
        } catch (_: Exception) {
        }
    }
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        Toast.makeText(this, getString(R.string.keepalive_toast_fallback), Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        Toast.makeText(this, getString(R.string.keepalive_toast_fail), Toast.LENGTH_LONG).show()
    }
}

internal fun FirstRunSetupActivity.openOverlay() {
    try {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    } catch (e: Exception) {
        try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        catch (e2: Exception) { Toast.makeText(this, getString(R.string.perm_21), Toast.LENGTH_LONG).show() }
    }
}

internal fun FirstRunSetupActivity.openAllFiles() {
    try {
        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
    } catch (e: Exception) {
        try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        catch (e2: Exception) { Toast.makeText(this, getString(R.string.perm_22), Toast.LENGTH_LONG).show() }
    }
}

internal fun FirstRunSetupActivity.openUnknownSources() {
    try {
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    } catch (e: Exception) {
        try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
        catch (e2: Exception) { Toast.makeText(this, getString(R.string.perm_23), Toast.LENGTH_LONG).show() }
    }
}


