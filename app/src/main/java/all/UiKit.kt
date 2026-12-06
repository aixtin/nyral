package io.github.aixtin.nyral

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.TextPaint
import android.widget.Toast
// Media3: 系统 MMR/extractor 拒绝的转发视频, 用 ExoPlayer(自带纯 Java mp4 解析)离屏 TextureView 渲染取帧生成气泡缩略图
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.app.Activity
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 纯工具函数集: 从 MainActivity 拆出, 无 Activity/this 依赖 */

/** 时间戳格式化 */
fun fmtTime(ts: Long): String {
    val sdf = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
    return sdf.format(java.util.Date(ts))
}

/** 时长格式化: ms -> "mm:ss"(微信语音样式) */
fun fmtDuration(ms: Long): String {
    val totalSec = (ms + 500) / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return if (m > 0) "%d:%02d".format(m, s) else "%d″".format(s)
}

/** 音频文件时长(ms), 失败返回 0 */
fun audioDurationMs(file: File): Long {
    return try {
        val r = MediaMetadataRetriever()
        r.setDataSource(file.absolutePath)
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        r.release()
        ms
    } catch (e: Exception) { 0L }
}

/** PCM16 单声道 → WAV(RIFF little-endian) 封装
 *  注意: 不能用 writeInt(Integer.reverseBytes(x)) 组合, 写 16 位时 reverseBytes 结果被截断成 0,
 *  导致 format/blockAlign 等字段损坏, 服务端解码崩溃返回 500; 这里手工按 little-endian 逐字节写 */
fun toWav(pcm: ByteArray, sampleRate: Int): ByteArray {
    val byteRate = sampleRate * 2
    val baos = ByteArrayOutputStream()
    val d = java.io.DataOutputStream(baos)
    fun i32(v: Int) { d.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())) }
    fun i16(v: Int) { d.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())) }
    d.writeBytes("RIFF"); i32(pcm.size + 36); d.writeBytes("WAVE")
    d.writeBytes("fmt "); i32(16)
    i16(1); i16(1)
    i32(sampleRate); i32(byteRate)
    i16(2); i16(16)
    d.writeBytes("data"); i32(pcm.size)
    d.write(pcm)
    d.flush()
    return baos.toByteArray()
}

/** 文件卡片类型角标文案: 按 mime 与文件名扩展名判定 */
fun badgeOf(mime: String, fileName: String): String {
    val n = fileName.lowercase()
    return when {
        mime.startsWith("image/") -> "IMG"
        mime.startsWith("video/") -> "VID"
        mime.startsWith("audio/") -> "AUD"
        n.endsWith(".pdf") -> "PDF"
        n.endsWith(".doc") || n.endsWith(".docx") -> "DOC"
        n.endsWith(".xls") || n.endsWith(".xlsx") || n.endsWith(".csv") -> "XLS"
        n.endsWith(".ppt") || n.endsWith(".pptx") -> "PPT"
        n.endsWith(".md") || n.endsWith(".markdown") -> "MD"
        n.endsWith(".txt") || n.endsWith(".log") -> "TXT"
        n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z")
        || n.endsWith(".tar") || n.endsWith(".gz") || n.endsWith(".tgz") -> "ZIP"
        else -> "FILE"
    }
}

/** 将位图裁剪为圆角 (图片气泡贴边后四角不露出直角), 输入位图会被回收 */
fun roundedBitmap(src: Bitmap, radius: Int): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    c.drawRoundRect(
        RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()),
        radius.toFloat(), radius.toFloat(), p)
    p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    c.drawBitmap(src, 0f, 0f, p)
    if (src !== out) src.recycle()
    return out
}

/** 圆角背景 Drawable：缓存 ConstantState 模板，每次返回独立 mutate 副本；
 *  根治多 View 共享同一实例 setBounds 互踩圆角、动画 setColor 污染同 key 缓存变色。 */
private val sRoundedCache = object : android.util.LruCache<String, android.graphics.drawable.Drawable.ConstantState>(96) {
    override fun sizeOf(key: String, value: android.graphics.drawable.Drawable.ConstantState): Int = 1
}
fun rounded(radius: Int, color: Int): GradientDrawable {
    val k = radius.toString() + "_" + color
    var tpl = sRoundedCache.get(k)
    if (tpl == null) {
        val g = GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
        }
        tpl = g.constantState
        sRoundedCache.put(k, tpl)
    }
    return tpl.newDrawable().mutate() as GradientDrawable
}

/** 只有描边、无底色的圆角矩形 */
fun outline(radius: Int, color: Int, width: Int = 1): GradientDrawable = GradientDrawable().apply {
    setColor(Color.TRANSPARENT)
    cornerRadius = radius.toFloat()
    setStroke(width, color)
}

/** 玻璃底控件: 主题表面 72% 填充 + 1dp 描边, 底栏全透明压在壁纸上时仍能保证图标可读 */
fun glass(radius: Int, strokeWidth: Int = 1, strokeColor: Int = Ui.STROKE): GradientDrawable =
    GradientDrawable().apply {
        setColor((Ui.SURFACE and 0x00FFFFFF) or (0xB8 shl 24))
        cornerRadius = radius.toFloat()
        setStroke(strokeWidth, strokeColor)
    }

/** 文件卡片文件名省略参考宽度(px): 首条参照文件名(参考文件名示例.md) 的渲染宽度。
 *  短文件名(小于该宽)直接自适应气泡; 超长文件名在渲染时手动中间省略到该宽度(保留开头与后缀)。 */
fun fileCardNameMaxWidth(scaledDensity: Float): Int {
    val fp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * scaledDensity
    }
    return fp.measureText("参考文件名示例.md").toInt()
}

/** 附件图片采样解码为气泡缩略图(最长边 ~200dp), 失败返回 null */
fun decodeAttachmentBitmap(f: File, density: Float): Bitmap? {
    // 09-28 滑动丝滑：走 BitmapLoader 统一缩略图缓存——上翻历史重复 bind 同一附件时
    // 不再主线程反复 decodeFile（此前每次滚动重绑都整图采样解码，掉帧尖峰）
    return BitmapLoader.cachedSampled(f.absolutePath, "att_" + f.absolutePath, dp(density, 200))
}

/** dp -> px (UiKit 内部图标/解码函数用), 避免依赖 Activity.dp() */
internal fun dp(density: Float, v: Int): Int = (v * density).toInt()

/** 打开持久化附件: 通过本地 FileProvider(content://) 让系统查看器/分享 (Office 等 App 内无法预览的类型) */
fun openAttachmentExternal(context: Context, fileName: String) {
    try {
        val f = AttachmentStore.fileOf(context, fileName)
        if (f == null) {
            Toast.makeText(context, context.getString(R.string.mp_file_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val mime = AttachmentStore.mimeOf(context, fileName)
        val uri = Uri.parse("content://${context.packageName}.files/${Uri.encode(f.name)}")
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(view)
        } catch (e: Exception) {
            // 无对应查看器: 退化为分享
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(share, context.getString(R.string.uk_share_attach)))
        }
    } catch (e: Exception) {
        Toast.makeText(context, context.getString(R.string.uk_open_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}

/** Token 数量格式化: 亿/万/k 分级 */
fun formatTokens(v: Long): String {
    // 中文用 亿/万 分级, 其他语言按 k/M/B 国际惯例(阈值不同, 不能只翻后缀)
    val zh = java.util.Locale.getDefault().language == "zh"
    return if (zh) {
        if (v >= 100_000_000L) String.format("%.1f", v / 100_000_000.0) + " 亿"
        else if (v >= 10000) String.format("%.1f", v / 10000.0) + " 万"
        else if (v >= 1000) String.format("%.1f", v / 1000.0) + "k"
        else v.toString()
    } else {
        if (v >= 1_000_000_000L) String.format("%.1f", v / 1_000_000_000.0) + "B"
        else if (v >= 1_000_000L) String.format("%.1f", v / 1_000_000.0) + "M"
        else if (v >= 1000) String.format("%.1f", v / 1000.0) + "k"
        else v.toString()
    }
}

/** 关键词高亮: 命中片段裁剪到关键词附近(前后各 ~60 字符), Spannable 黄色底标出全部命中 */
fun highlightKeyword(text: String, kw: String): SpannableString {
    val flat = text.replace("\n", " ").trim()
    val idx = flat.indexOf(kw, ignoreCase = true)
    if (idx < 0) return SpannableString(flat)
    val start = (idx - 60).coerceAtLeast(0)
    val end = (idx + kw.length + 60).coerceAtMost(flat.length)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < flat.length) "…" else ""
    val body = prefix + flat.substring(start, end) + suffix
    val ss = SpannableString(body)
    val base = prefix.length + (idx - start)
    var from = base
    while (from >= base && from + kw.length <= body.length) {
        val find = body.indexOf(kw, from, ignoreCase = true)
        if (find < 0) break
        ss.setSpan(BackgroundColorSpan(Color.parseColor("#FFE9A8")),
            find, find + kw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        from = find + kw.length
    }
    return ss
}
