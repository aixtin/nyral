package io.github.aixtin.nyral

import android.app.Activity
import android.app.Dialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch


/**
 * 附件预览层：从 MainActivity 拆分。
 * 全屏媒体(图/视频)预览、PDF 分页预览、文本预览、音频预览与原图解码。
 * 全部以 Activity 扩展函数承载，块内互调复用隐式 receiver，仅解码线程池块内自持。
 */

/** 预览块专用后台线程池（大图解码 / PDF 单页渲染） */
internal val previewIo = Executors.newSingleThreadExecutor()
internal val mediaUi = CoroutineScope(SupervisorJob() + Dispatchers.Main)

internal fun Context.dp(v: Int): Int = (resources.displayMetrics.density * v).toInt()

/** 读取视频文件实际宽高(px); 转发/异常视频可能取不到, 返回 null 由调用方兜底 16:9 */
internal fun videoSizeOf(act: Activity, fn: String): Pair<Int, Int>? {
    return try {
        val f = AttachmentStore.fileOf(act, fn) ?: return null
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
        val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
        try { r.release() } catch (_: Exception) {}
        if (w != null && h != null && w > 0 && h > 0) Pair(w, h) else null
    } catch (e: Exception) { null }
}

/** 读取图片文件实际宽高(px, 仅解码 bounds 不解码像素); 异常图片返回 null 由调用方兜底 */
internal fun imageSizeOf(act: Activity, fn: String): Pair<Int, Int>? {
    return try {
        val f = AttachmentStore.fileOf(act, fn) ?: return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) Pair(opts.outWidth, opts.outHeight) else null
    } catch (e: Exception) { null }
}

/** 附件入口分发: 按 mime 选择媒体/PDF/文本/音频预览或系统外部打开 */
fun Activity.openAttachmentPreview(files: List<String>, startIndex: Int) {
    val act: Activity = this
    val idx = if (startIndex in files.indices) startIndex else 0
    val file = files[idx]
    val f = AttachmentStore.fileOf(act, file)
    if (f == null) {
        Toast.makeText(act, getString(R.string.mp_file_missing), Toast.LENGTH_SHORT).show()
        return
    }
    val mime = AttachmentStore.mimeOf(act, file)
    if (ArtifactStore.metaOf(act, file) != null) {
        startActivity(android.content.Intent(act, ArtifactViewerActivity::class.java).putExtra("file_name", file))
        return
    }
    when {
        mime.startsWith("image/") || mime.startsWith("video/") -> {
            // 同一条消息的图片/视频: 全屏左右滑动切换浏览
            val media = files.filter { fn ->
                val ff = AttachmentStore.fileOf(act, fn)
                ff != null && AttachmentStore.mimeOf(act, fn).let { it.startsWith("image/") || it.startsWith("video/") }
            }
            val mi = media.indexOf(file).coerceAtLeast(0)
            showMediaPreviewDialog(media, mi)
        }
        mime == "application/pdf" -> showPdfPreviewDialog(file)
        mime.startsWith("text/") -> showTextPreviewDialog(file)
        mime.startsWith("audio/") -> showAudioPreviewDialog(file)
        else -> openAttachmentExternal(act, file)
    }
}

/** 全屏媒体预览: 同消息多图/视频左右滑动切换; 图片单击关闭/双击缩放, 视频自动播放当前页 */

/** 保存当前附件到系统相册: 图片→Pictures/Nyral, 视频→Movies/Nyral; Android10+ RELATIVE_PATH 免权限, 同名去重覆盖 */
internal fun saveToGallery(act: Activity, fn: String): String {
    val f = AttachmentStore.fileOf(act, fn) ?: return act.getString(R.string.mp_file_missing)
    val mime = AttachmentStore.mimeOf(act, fn)
    val isVideo = mime.startsWith("video/")
    val relDir = (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Nyral"
    return try {
        if (Build.VERSION.SDK_INT >= 29) {
            val collection = if (isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                             else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // 同名去重: 已存在则复用该条目覆盖内容, 避免重复保存堆积副本
            var uri = act.contentResolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf(relDir, f.name), null
            )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
            if (uri == null) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                uri = act.contentResolver.insert(collection, values) ?: return act.getString(R.string.mp_save_fail)
                act.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                    ?: return act.getString(R.string.mp_save_fail)
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                act.contentResolver.update(uri, values, null, null)
            } else {
                act.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                    ?: return act.getString(R.string.mp_save_fail)
            }
        } else {
            val base = Environment.getExternalStoragePublicDirectory(
                if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES)
            val target = File(base, "Nyral/${f.name}")
            target.parentFile?.mkdirs()
            f.copyTo(target, overwrite = true)
            act.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(target)))
        }
        act.getString(R.string.mp_saved)
    } catch (e: Exception) {
        act.getString(R.string.mp_save_fail) + " " + (e.message ?: "")
    }
}

/** 分享当前附件: content:// FileProvider 暴露私有文件走系统分享 */
internal fun shareAttachment(act: Activity, fn: String) {
    val f = AttachmentStore.fileOf(act, fn) ?: return
    val mime = AttachmentStore.mimeOf(act, fn)
    val uri = Uri.parse("content://${act.packageName}.files/${Uri.encode(f.name)}")
    val share = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try { act.startActivity(Intent.createChooser(share, act.getString(R.string.mp_share))) }
    catch (e: Exception) { Toast.makeText(act, act.getString(R.string.mp_save_fail) + " " + (e.message ?: ""), Toast.LENGTH_SHORT).show() }
}
