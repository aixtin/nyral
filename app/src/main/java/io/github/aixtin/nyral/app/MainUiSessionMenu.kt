package io.github.aixtin.nyral.app

import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.deleteSession
import io.github.aixtin.nyral.memory.renameSession
import io.github.aixtin.nyral.memory.setPinned
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.tasks.TimerTaskDb
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
/** 会话长按操作菜单: 置顶/取消置顶 + 重命名 + 删除 */
internal fun MainActivity.showSessionMenu(s: MemoryDb.SessionInfo) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.mui_dlg_session_ops))
    box.addView(Ui.dialogText(this, "「${s.title}」"))
    box.addView(Ui.primaryBtn(this, if (s.pinned) getString(R.string.mui_unpin) else getString(R.string.mui_pin)) {
        dlg.dismiss()
        db.setPinned(s.id, !s.pinned)
        refreshSessionList()
        Toast.makeText(this, if (s.pinned) getString(R.string.mui_toast_unpinned) else getString(R.string.mui_toast_pinned), Toast.LENGTH_SHORT).show()
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP3)
    })
    box.addView(Ui.lightBtn(this, getString(R.string.mui_rename)) {
        dlg.dismiss()
        showRenameDialog(s)
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP3)
    })
    box.addView(Ui.dangerBtn(this, getString(R.string.mui_delete_session)) {
        dlg.dismiss()
        confirmDeleteSession(s)
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP3)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.mui_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP3)
        })
    dlg.show()
}

/** 重命名会话: 输入框 + 保存 */
internal fun MainActivity.showRenameDialog(s: MemoryDb.SessionInfo) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.mui_dlg_rename))
    box.addView(Ui.fieldLabel(this, getString(R.string.mui_field_new_name)))
    val input = Ui.input(this, getString(R.string.mui_hint_input_name))
    input.setText(s.title)
    box.addView(input, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    box.addView(Ui.primaryBtn(this, getString(R.string.mui_save)) {
        val name = input.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, getString(R.string.mui_toast_name_empty), Toast.LENGTH_SHORT).show()
            return@primaryBtn
        }
        dlg.dismiss()
        db.renameSession(s.id, name)
        if (currentSessionId == s.id) currentSessionTitle = name
        refreshSessionList()
        Toast.makeText(this, getString(R.string.mui_toast_renamed), Toast.LENGTH_SHORT).show()
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(Ui.SP3)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.mui_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP3)
        })
    dlg.show()
}

/** 删除会话: 二次确认后执行 */
internal fun MainActivity.confirmDeleteSession(s: MemoryDb.SessionInfo) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.mui_delete_session))
    box.addView(Ui.dialogText(this, getString(R.string.mui_dlg_confirm_delete, s.title)))
    box.addView(Ui.dangerBtn(this, getString(R.string.mui_delete)) {
        dlg.dismiss()
        // fix(2026-11-15): 定时任务专属会话被删后 timer_tasks.session_id 会悬空, 任务照跑却把结果 update 到
        // 不存在的行(0 行受影响), 表现为"重触发后既没有原会话也没有新会话"。删除即解除绑定, 下次触发重建。
        if (s.kind == MemoryDb.KIND_TIMER) {
            TimerTaskDb(this).unbindSessionBySessionId(s.id)
            SecurityConfig.audit(this, "timer_task_session_unbind",
                getString(R.string.timer_unbound_msg, s.id), "ui_user", "timer_task")
        }
        val wasCurrent = currentSessionId == s.id
        db.deleteSession(s.id)
        if (wasCurrent) {
            // 当前打开的就是被删会话: 先断开引用再起空白会话, 避免后续消息写进悬空 id 静默丢失
            currentSessionId = null
            currentSaved = true
            startNewSession()
        }
        refreshSessionList()
        Toast.makeText(this, getString(R.string.mui_toast_deleted), Toast.LENGTH_SHORT).show()
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.mui_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP3)
        })
    dlg.show()
}
