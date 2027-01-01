package io.github.aixtin.nyral.tasks

import android.app.Activity
import io.github.aixtin.nyral.gate.PermGate
import io.github.aixtin.nyral.R

/**
 * 定时任务权限抽屉（2026-12-22 重新设计）：按任务内容算缺项，底部抽屉格子去授权。
 * 手动创建走这里（只有保障项，内容还没填）；聊天创建走 ToolInteractive 的阻塞版，
 * 模型挂起等结果，不许模型传话。
 */
object TimerPermCheck {

    /** 手动新建任务前弹抽屉；取消任务则不进编辑器，跳过/全开继续 */
    fun maybeShow(act: Activity, onProceed: () -> Unit) {
        val (missing, forbidden) = PermGate.timerNeeds(act, goal = "")
        if (missing.isEmpty()) {
            onProceed()
            return
        }
        PermGate.show(
            act = act,
            specs = missing,
            titleFor = { n -> act.getString(R.string.perm_drawer_reminder_title, n) },
            skipLabel = act.getString(R.string.perm_drawer_skip_create),
            cancelLabel = act.getString(R.string.perm_drawer_cancel_task),
            forbiddenNames = forbidden.map { it.name }
        ) { outcome ->
            if (outcome.kind != PermGate.Kind.CANCELLED) onProceed()
        }
    }
}
