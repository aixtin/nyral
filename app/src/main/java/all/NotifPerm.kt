package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 通知权限干活时再要（2026-12-22）。
 *
 * 纯聊天不问：用户就在屏幕前，通知和灵动岛都用不上。
 * 真正需要通知的是「人不在屏幕前也得知道」的时候：
 *  - 她开始调工具干活（长任务切后台靠通知/灵动岛看进度）；
 *  - 第一次创建定时任务/提醒（检查单里已有通知项，见 TimerPermCheck）；
 *  - 手动开启定时岗位保活（常驻通知）。
 * 哪个先来算哪个，全 App 只主动问一次；拒绝不再骚扰，
 * 降级只是不上岛、没完成/提醒通知，功能本身照跑，
 * 想补开去「设置 → 权限管理」。
 *
 * 话术按系统分档：灵动岛（Live Updates）安卓 16 才有且要用户手动开，
 * 安卓 17 是否默认开没真机验过；minSdk 31，大量用户在 12-15 根本没岛。
 * 所以理由主线永远是提醒到点响 + 后台任务完成/失败通知，
 * 16+ 才顺带提一句上岛，且不承诺。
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

    /**
     * 干活时机到了调用：没授权且从没问过才弹，先讲清为什么再进系统授权框。
     * 只弹这一次，点「先不用」也算问过。
     */
    @Suppress("TooGenericExceptionCaught") // 说明框/授权框弹不出来也不能拖垮干活
    fun maybeAsk(act: Activity) {
        if (granted(act) || act.isFinishing || act.isDestroyed) return
        val prefs = act.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_ASKED, false)) return
        markAsked(act)
        try {
            val (dlg, box) = Ui.dialog(act, act.getString(R.string.notif_perm_title))
            // 安卓 16(API 36)起才有灵动岛; 以下只说提醒与完成通知, 不提岛
            val bodyRes = if (Build.VERSION.SDK_INT >= 36) {
                R.string.notif_perm_body_island
            } else {
                R.string.notif_perm_body
            }
            box.addView(TextView(act).apply {
                text = act.getString(bodyRes)
                textSize = 13f
                setTextColor(Ui.SUB)
                setLineSpacing(Ui.dp(act, 3).toFloat(), 1f)
            })
            box.addView(
                Ui.primaryBtn(act, act.getString(R.string.notif_perm_go)) {
                    dlg.dismiss()
                    try {
                        act.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ)
                    } catch (e: Exception) {
                        Diag.w("NotifPerm", "请求通知权限失败: ${e.message}")
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(act, 14) }
            )
            box.addView(
                Ui.dialogCancelBtn(act, act.getString(R.string.notif_perm_later)) { dlg.dismiss() },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = Ui.dp(act, 10) }
            )
            dlg.show()
        } catch (e: Exception) {
            Diag.w("NotifPerm", "通知权限说明框失败: ${e.message}")
        }
    }
}
