package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * 通知权限干活时再要（2026-12-22）。
 *
 * 纯聊天不问：用户就在屏幕前，通知和灵动岛都用不上。
 * 真正需要通知的是「人不在屏幕前也得知道」的时候：
 *  - 她开始调工具干活（长任务切后台靠灵动岛/前台服务通知看进度）；
 *  - 第一次创建定时任务/提醒（检查单里已有通知项，见 TimerPermCheck）；
 *  - 手动开启定时岗位保活（常驻通知）。
 * 哪个先来算哪个，全 App 只主动问一次；拒绝不再骚扰，
 * 降级只是不上岛、没完成/提醒通知，功能本身照跑，
 * 想补开去「设置 → 权限管理」。
 */
object NotifPerm {
    private const val PREF_ASKED = "notif_perm_asked"
    const val REQ = 2001

    /** 已授权或系统不需要（<13）时为 true */
    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** 记下「问过了」，检查单里点过通知项也算问过，避免换个入口再弹一次 */
    fun markAsked(context: Context) {
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_ASKED, true).apply()
    }

    @Suppress("TooGenericExceptionCaught") // 授权框弹不出来也不能拖垮干活
    /** 干活时机到了调用：没授权且从没问过才弹系统授权框，只弹这一次 */
    fun maybeAsk(act: Activity) {
        if (granted(act)) return
        val prefs = act.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_ASKED, false)) return
        markAsked(act)
        try {
            act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ)
        } catch (e: Exception) {
            Diag.w("NotifPerm", "请求通知权限失败: ${e.message}")
        }
    }
}
