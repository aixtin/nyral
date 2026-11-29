package io.github.aixtin.nyral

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

act("保存", 1f, primary = true) {
    val srcFile = AttachmentStore.fileOf(this, fileName)
    if (srcFile != null && srcFile.length() > 8 * 1024 * 1024) {
        Toast.makeText(this, "文件过大，请用分享", Toast.LENGTH_LONG).show()
        return@act
    }
    val bytes = try { srcFile?.readBytes() } catch (e: Exception) { null }
    if (bytes == null) Toast.makeText(this, "读取失败", Toast.LENGTH_SHORT).show()
    else {
        // 导出名优先用产物注册名(干净无内部前缀); 无扩展名时退回存储文件名
        val meta = ArtifactStore.metaOf(this, fileName)
        val artName = meta?.optString("artifact_name", "")?.ifBlank { null }
        val disp = if (artName != null && artName.contains(".")) artName else File(fileName).name
        val path = WorkDir.export(this, disp, bytes)
        Toast.makeText(this,
            if (path != null) "已保存到 $path$disp"
            else "保存失败",
            Toast.LENGTH_LONG).show()
    }
}
act("分享", 1f) {
    val ff = AttachmentStore.fileOf(this, fileName)
    if (ff == null) { Toast.makeText(this, "产物文件不存在", Toast.LENGTH_SHORT).show(); return@act }
    val uri = android.net.Uri.parse("content://${packageName}.files/${android.net.Uri.encode(ff.name)}")
    val share = Intent(Intent.ACTION_SEND).apply {
        type = AttachmentStore.mimeOf(this@buildBottomBar, fileName)
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(share, "分享产物"))
}
act("复制内容", 1f) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("nyral_artifact", fileText))
    Toast.makeText(this, "内容已复制(${fileText.length} 字符)", Toast.LENGTH_SHORT).show()
}
root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}
