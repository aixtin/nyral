package io.github.aixtin.nyral.files


import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.R

/** 文件管理页动作域(扩展): 批量删除/查看/导出/删除确认 —— 自 FileListActivity.kt 拆出 */
/** 进入/退出批量删除模式 */
internal fun FileListActivity.toggleBatch() {
    batchMode = !batchMode
    selected.clear()
    refresh()
}

internal fun FileListActivity.confirmBatchDelete() {
    if (selected.isEmpty()) {
        Toast.makeText(this, getString(R.string.files_select_first), Toast.LENGTH_SHORT).show()
        return
    }
    val (dlg, box) = Ui.dialog(this, getString(R.string.files_batch_delete))
    box.addView(Ui.dialogText(this, getString(R.string.files_delete_msg_n, selected.size)))
    box.addView(Ui.dangerBtn(this, getString(R.string.files_delete_confirm)) {
        dlg.dismiss()
        var ok = 0
        for (n in selected.toList()) if (AttachmentStore.delete(this, n, "user_batch")) ok++
        Toast.makeText(this, if (ok > 0) getString(R.string.files_deleted_n, ok) else getString(R.string.files_delete_failed), Toast.LENGTH_SHORT).show()
        selected.clear()
        batchMode = false
        refresh()
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(12)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
    dlg.show()
}


/** 查看: 通过 LocalFileProvider(content://<pkg>.files/<name>) 交给系统查看器 */
internal fun FileListActivity.openAttachment(fileName: String) {
    try {
        val uri = Uri.parse("content://${packageName}.files/${Uri.encode(fileName)}")
        val it = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, AttachmentStore.mimeOf(fileName))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(it)
    } catch (e: Exception) {
        Toast.makeText(this, getString(R.string.files_open_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}

/** 导出到工作目录(显式授权暴露到公共目录的审计动作) */
internal fun FileListActivity.exportAttachment(fileName: String) {
    val f = AttachmentStore.fileOf(this, fileName)
    if (f == null) {
        Toast.makeText(this, getString(R.string.files_not_found), Toast.LENGTH_SHORT).show()
        return
    }
    val outName = displayName(fileName)
    val bytes = try { f.readBytes() } catch (e: Exception) { null }
    if (bytes == null) {
        Toast.makeText(this, getString(R.string.files_export_fail, ""), Toast.LENGTH_SHORT).show()
        return
    }
    val ok = WorkDir.write(this, outName, bytes, WorkDir.SUB_DIR_FILES)
    Toast.makeText(this, if (ok) getString(R.string.files_exported, "${WorkDir.displaySubPath(WorkDir.SUB_DIR_FILES)}$outName")
        else getString(R.string.files_export_fail, ""), Toast.LENGTH_SHORT).show()
}

/** 删除确认(附件不可恢复) */
internal fun FileListActivity.confirmDelete(fileName: String) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.files_delete_title))
    box.addView(Ui.dialogText(this, getString(R.string.files_delete_msg, displayName(fileName))))
    box.addView(Ui.dangerBtn(this, getString(R.string.files_delete_confirm)) {
        dlg.dismiss()
        val ok = AttachmentStore.delete(this, fileName)
        Toast.makeText(this, if (ok) getString(R.string.files_deleted)
            else getString(R.string.files_delete_fail), Toast.LENGTH_SHORT).show()
        refresh()
    }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(12)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
    dlg.show()
}
