package io.github.aixtin.nyral.settings

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.files.BackupManager
import io.github.aixtin.nyral.model.copyTo
import io.github.aixtin.nyral.R

internal fun SettingsActivity.startBackupFlow() {
    val ctx = this@startBackupFlow
    val (dlg, box) = Ui.dialog(ctx, ctx.getString(R.string.backup_title))
    box.addView(Ui.dialogText(ctx, ctx.getString(R.string.backup_hint)))
    val et1 = EditText(ctx).apply {
        hint = ctx.getString(R.string.backup_pw_hint)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        textSize = 14f
    }
    val et2 = EditText(ctx).apply {
        hint = ctx.getString(R.string.backup_pw2_hint)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        textSize = 14f
    }
    box.addView(et1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
    box.addView(et2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    box.addView(buttonRow(dlg, ctx.getString(R.string.backup_start)) {
        val p1 = et1.text.toString()
        val p2 = et2.text.toString()
        if (p1 != p2) {
            Toast.makeText(ctx, ctx.getString(R.string.backup_pw_mismatch), Toast.LENGTH_SHORT).show()
            return@buttonRow
        }
        pendingBackupPassword = p1.ifBlank { null }
        dlg.dismiss()
        val fmt = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.CHINA)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, getString(R.string.backup_file_name, fmt.format(java.util.Date())))
        }
        startActivityForResult(intent, 9101)
    })
    dlg.show()
}

internal fun SettingsActivity.startRestoreFlow() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }
    startActivityForResult(intent, 9102)
}


internal fun SettingsActivity.doBackup(uri: android.net.Uri) {
    try {
        val os = contentResolver.openOutputStream(uri) ?: throw IllegalStateException(getString(R.string.backup_cant_write))
        val r = BackupManager.backup(this, pendingBackupPassword, os)
        toastUi(r.message)
    } catch (e: Exception) {
        toastUi(getString(R.string.backup_failed, e.message))
    }
}

internal fun SettingsActivity.doRestore(uri: android.net.Uri) {
    try {
        val raw = File(cacheDir, "restore_tmp.bin")
        raw.delete()
        contentResolver.openInputStream(uri)?.use { ins -> raw.outputStream().use { ins.copyTo(it) } }
            ?: throw IllegalStateException(getString(R.string.backup_cant_read))
        restoreRawFile = raw
        when (BackupManager.archiveKind(raw)) {
            0 -> askConfirmRestore(null)
            1 -> askRestorePassword()
            else -> { toastUi(getString(R.string.backup_not_ours)); raw.delete(); restoreRawFile = null }
        }
    } catch (e: Exception) {
        toastUi(getString(R.string.backup_read_failed, e.message))
    }
}

internal fun SettingsActivity.askRestorePassword() = runOnUiThread {
    val ctx = this@askRestorePassword
    val (dlg, box) = Ui.dialog(ctx, ctx.getString(R.string.backup_pw_title))
    box.addView(Ui.dialogText(ctx, ctx.getString(R.string.backup_pw_needed)))
    val et = EditText(ctx).apply {
        hint = ctx.getString(R.string.backup_pw_hint2)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        textSize = 14f
    }
    box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
    box.addView(buttonRow(dlg, ctx.getString(R.string.btn_ok)) {
        dlg.dismiss()
        askConfirmRestore(et.text.toString())
    })
    dlg.show()
}

internal fun SettingsActivity.askConfirmRestore(password: String?) = runOnUiThread {
    val ctx = this@askConfirmRestore
    val (dlg, box) = Ui.dialog(ctx, ctx.getString(R.string.backup_confirm_title))
    box.addView(Ui.dialogText(ctx, ctx.getString(R.string.backup_restore_warn)))
    box.addView(buttonRow(dlg, ctx.getString(R.string.backup_restore_restart)) {
        dlg.dismiss()
        Thread {
            val raw = restoreRawFile
            if (raw == null || !raw.exists()) { toastUi(ctx.getString(R.string.backup_file_gone)); return@Thread }
            var zip = raw
            if (password != null) {
                val dec = File(cacheDir, "restore_dec.zip")
                if (!BackupManager.decryptToFile(raw, password, dec)) {
                    toastUi(ctx.getString(R.string.backup_pw_wrong)); return@Thread
                }
                zip = dec
            }
            if (BackupManager.manifestOf(zip) == null) {
                toastUi(if (password != null) ctx.getString(R.string.backup_pw_wrong) else ctx.getString(R.string.backup_not_ours))
                return@Thread
            }
            val tooNew = BackupManager.findTooNewDb(this@askConfirmRestore, zip)
            if (tooNew != null) {
                toastUi(ctx.getString(R.string.backup_too_new, tooNew))
                return@Thread
            }
            val r = BackupManager.restore(this@askConfirmRestore, zip)
            if (r.ok) {
                toastUi(ctx.getString(R.string.backup_done_restart))
                android.os.Handler(mainLooper).postDelayed({ BackupManager.restartApp(this@askConfirmRestore) }, 800)
            } else {
                toastUi(r.message)
            }
        }.start()
    })
    dlg.show()
}

/** 弹窗底部按钮行: 取消(灰) + 确认(主题色) */
internal fun SettingsActivity.buttonRow(dlg: android.app.Dialog, okText: String, onOk: () -> Unit): View {
    val ctx = this@buttonRow
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, 0)
    }
    row.addView(Ui.dialogCancelBtn(ctx, ctx.getString(R.string.dialog_cancel), { dlg.dismiss() }),
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
    val ok = TextView(ctx).apply {
        text = okText
        textSize = 15f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = Ui.rounded(Ui.PRIMARY, 14, ctx)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        Ui.press(this)
        setOnClickListener { onOk() }
    }
    row.addView(ok, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
    return row
}

internal fun SettingsActivity.toastUi(msg: String) = runOnUiThread {
    Toast.makeText(this@toastUi, msg, Toast.LENGTH_LONG).show()
}
