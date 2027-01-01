package io.github.aixtin.nyral.tasks

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.github.aixtin.nyral.gate.PermGate
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.R

/**
 * 通知权限干活时再要（2026-12-22）。
 *
 * 纯聊天不问。触发点三个，哪个先来算哪个，全 App 只问一次：
 * 第一次调工具（阻塞版，模型挂起等抽屉结果）、第一次建定时任务（抽屉里含通知项）、
 * 手动开保活开关（非阻塞版）。
 * 样式改底部抽屉单项卡：只摆官方名字「通知」，允许 / 以后再说，不编说明。
 * 以后再说 = 拒绝，打禁止标记，不再弹；想补开去设置 → 权限管理。
 */
object NotifPerm {
    private const val PREF_ASKED = "notif_perm_asked"
    const val REQ = 2001

    fun granted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun markAsked(context: Context) {
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_ASKED, true).apply()
    }

    private fun asked(context: Context): Boolean =
        context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            .getBoolean(PREF_ASKED, false)

    /** 非阻塞版：保活开关处调用，弹抽屉不挡手头操作 */
    @Suppress("TooGenericExceptionCaught", "ComplexCondition") // 已开/问过/界面没了, 任一成立都不弹
    fun maybeAsk(act: Activity) {
        if (granted(act) || asked(act) || act.isFinishing || act.isDestroyed) return
        if (PermGate.isForbidden(act, "notification")) return
        markAsked(act)
        try {
            val (missing, forbidden) = PermGate.singleNeed(act, "notification")
            PermGate.show(
                act = act,
                specs = missing,
                titleFor = { act.getString(R.string.perm_drawer_task_title, it) },
                skipLabel = null,
                cancelLabel = act.getString(R.string.perm_drawer_cancel),
                forbiddenNames = forbidden.map { it.name }
            ) { }
        } catch (e: Exception) {
            Diag.w("NotifPerm", "通知权限抽屉失败: ${e.message}")
        }
    }

    /**
     * 阻塞版：第一次调工具时在工具线程调用，模型挂起等使用者在抽屉里决策。
     * 通知是保障项：使用者以后再说，工具照常跑，只是不再问。
     */
    @Suppress("ReturnCount") // 已开或问过/无前台/禁止/不缺
    fun maybeAskBlocking(context: Context) {
        if (granted(context) || asked(context)) return
        val act = (context as? Activity) ?: SecurityUi.foregroundActivity() ?: return
        if (PermGate.isForbidden(act, "notification")) return
        markAsked(act)
        val (missing, forbidden) = PermGate.singleNeed(act, "notification")
        if (missing.isEmpty()) return
        PermGate.blocking(
            context = act,
            specs = missing,
            titleFor = { act.getString(R.string.perm_drawer_task_title, it) },
            skipLabel = null,
            cancelLabel = act.getString(R.string.perm_drawer_cancel),
            forbiddenNames = forbidden.map { it.name }
        )
    }
}
