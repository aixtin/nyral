package io.github.aixtin.nyral.works

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import java.io.File
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.R

/** 底部操作条：保存 / 分享 / 复制（ArtifactViewerActivity 扩展）。 */

internal fun ArtifactViewerActivity.buildBottomBar(root: LinearLayout) {

// 底部操作条
val bar = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    setPadding(dp(12), dp(8), dp(12), dp(12))
    gravity = Gravity.CENTER
    setBackgroundColor(Ui.BG)
}
fun act(label: String, weight: Float, primary: Boolean = false, onClick: () -> Unit): Button =
    Button(this).apply {
        text = label
        textSize = 14f
        isAllCaps = false
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        setTextColor(if (primary) Color.WHITE else Ui.TEXT)
        background = Ui.rounded(if (primary) Ui.PRIMARY else Ui.INPUT_BG, 12, this@buildBottomBar)
        setPadding(dp(10), dp(11), dp(10), dp(11))
        setOnClickListener { onClick() }
    }.also { b ->
        bar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
            .apply { setMargins(dp(5), 0, dp(5), 0) })
    }

act(getString(R.string.av_save), 1f, primary = true) {
    val srcFile = AttachmentStore.fileOf(this, fileName)
    if (srcFile != null && srcFile.length() > 8 * 1024 * 1024) {
        Toast.makeText(this, getString(R.string.av_too_large_share), Toast.LENGTH_LONG).show()
        return@act
    }
    val bytes = try { srcFile?.readBytes() } catch (e: Exception) { null }
    if (bytes == null) Toast.makeText(this, getString(R.string.av_read_failed), Toast.LENGTH_SHORT).show()
    else {
        // 导出名优先用产物注册名(干净无内部前缀); 无扩展名时退回存储文件名
        val meta = ArtifactStore.metaOf(this, fileName)
        val artName = meta?.optString("artifact_name", "")?.ifBlank { null }
        val disp = if (artName != null && artName.contains(".")) artName else File(fileName).name
        val path = WorkDir.export(this, disp, bytes)
        Toast.makeText(this,
            if (path != null) getString(R.string.av_saved_to, path, disp)
            else getString(R.string.av_save_failed),
            Toast.LENGTH_LONG).show()
    }
}
act(getString(R.string.av_share), 1f) {
    val ff = AttachmentStore.fileOf(this, fileName)
    if (ff == null) { Toast.makeText(this, getString(R.string.av_not_found), Toast.LENGTH_SHORT).show(); return@act }
    val uri = android.net.Uri.parse("content://${packageName}.files/${android.net.Uri.encode(ff.name)}")
    val share = Intent(Intent.ACTION_SEND).apply {
        type = AttachmentStore.mimeOf(this@buildBottomBar, fileName)
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(share, getString(R.string.av_share_title)))
}
act(getString(R.string.av_copy), 1f) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("nyral_artifact", fileText))
    Toast.makeText(this, getString(R.string.av_copied, fileText.length), Toast.LENGTH_SHORT).show()
}
root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}
