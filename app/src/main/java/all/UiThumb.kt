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

// ---- 视频异步取帧缓存与回调(系统栈取帧失败时的 ExoPlayer 兜底) ----
internal val sThumbCache = object : android.util.LruCache<String, Bitmap>(32 * 1024 * 1024) {
    // 按位图真实字节计内存上限(默认 32MB), 超限自动淘汰最久未用, 防止会话历史视频累积导致缓存无界增长
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}
/** QQ 式滚动暂停标志: 列表滚动中 true(不创建内嵌播放器/不入队取帧), 由 MainActivity 滚动监听维护 */
@Volatile var sScrolling = false
/** 批量加载窗口标志: 切会话/重启/全量重建提交后、首帧布局完成前为 true,
 *  videoLoopBubble 入口在此窗口内一律返回 null 走缩略图, 避免"整屏大量视频行同一帧
 *  同步 inflate+prepare 硬解码"导致首屏闪烁卡顿; 布局稳定后由重建路径主动释放并对账补建 */
@Volatile var sBatchLoad = false
internal val sThumbInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
internal val sThumbCallbacks = java.util.Collections.synchronizedMap(HashMap<String, MutableList<() -> Unit>>())
// 取帧串行管线: 全局同一时刻仅跑一个 ExoPlayer 取帧任务, 消除重启/切会话时多条全屏 SurfaceView 叠加竞争
/** 取帧重试到顶的失败标记: key -> 失败时刻(uptimeMillis); 冷却期内拦截自动重试, 冷却后下一次渲染自动再试(取回即自愈) */
internal val sThumbFailed = java.util.concurrent.ConcurrentHashMap<String, Long>()
internal const val THUMB_FAIL_COOLDOWN_MS = 20_000L
internal val sThumbQueue = java.util.ArrayDeque<ThumbJob>()
internal val sThumbInQueue = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
@kotlin.jvm.Volatile internal var sThumbRunning = false
internal class ThumbJob(val ctx: Context, val f: File, val key: String, val round: Int)

// ---- 缩略图磁盘缓存(持久化): 取帧成功落盘 JPEG, 重启/切会话后读盘免重新解码 ----
internal fun thumbDiskDir(ctx: Context): File =
    File(ctx.cacheDir, "vthumb").apply { if (!exists()) mkdirs() }

internal fun thumbDiskName(key: String): String {
    // 附件文件名直接作盘名(File.getName 无路径分隔符); 统一去 "|raw" 语义后缀
    val base = if (key.endsWith("|raw")) key.dropLast(4) else key
    return base + ".jpg"
}

/** 后台线程调用: 读磁盘缩略图(纯帧); 无命中返回 null */
internal fun readThumbDisk(ctx: Context, key: String): Bitmap? {
    return try {
        val f = File(thumbDiskDir(ctx), thumbDiskName(key))
        if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    } catch (t: Throwable) { null }
}

/** 后台线程调用: 纯帧 JPEG 落盘(先写 .tmp 再 rename, 防中断半文件); 超量清理最旧一半 */
internal fun writeThumbDisk(ctx: Context, key: String, bmp: Bitmap) {
    try {
        val dir = thumbDiskDir(ctx)
        val f = File(dir, thumbDiskName(key))
        val tmp = File(dir, f.name + ".tmp")
        val os = java.io.FileOutputStream(tmp)
        try { bmp.compress(Bitmap.CompressFormat.JPEG, 85, os) } finally { os.close() }
        if (tmp.length() > 0 && tmp.renameTo(f)) {
            // 粗放防膨胀: 缓存文件超 600 个删最旧一半(缓存可再生, 不必精确 LRU)
            val all = dir.listFiles()?.filter { it.name.endsWith(".jpg") } ?: emptyList()
            if (all.size > 600) {
                all.sortedBy { it.lastModified() }.take(all.size / 2).forEach { try { it.delete() } catch (_: Throwable) {} }
            }
        }
    } catch (t: Throwable) { }
}

/** 视频缩略图是否仍在异步取帧中(气泡渲染时可登记刷新回调) */
fun isThumbPending(fname: String): Boolean = sThumbInFlight.contains(fname)

/** 注册取帧完成后的刷新回调(key=附件文件名), 取到帧后在主线程执行 cb */
fun registerThumbRefresh(fname: String, cb: () -> Unit) {
    sThumbCallbacks.getOrPut(fname) { mutableListOf() }.add(cb)
}

/**
 * 纯 Java MediaExtractor 只读视频轨道真实宽高(不解码/不抓帧/无 SurfaceView),
 * 用于"临时取不到缩略图"时给内嵌循环播放气泡一个贴近真实比例的尺寸框, 避免死板 4:3。
 * 失败返回 null 由调用方 16:9 兜底。
 */
fun videoDimensionsFast(f: File): Pair<Int, Int>? {
    return try {
        var w = 0; var h = 0
        val ex = MediaExtractor()
        try {
            val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            try { ex.setDataSource(pfd.fileDescriptor, 0, -1) } finally { pfd.close() }
        } catch (t: Throwable) {
            ex.setDataSource(f.absolutePath)
        }
        val n = ex.trackCount
        for (i in 0 until n) {
            val fmt = ex.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                w = fmt.getInteger(MediaFormat.KEY_WIDTH)
                h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                break
            }
        }
        ex.release()
        if (w > 0 && h > 0) Pair(w, h) else null
    } catch (t: Throwable) { null }
}

/**
 * 视频首帧缩略图(最长边 ~200dp) + 居中半透明播放三角, 作为视频气泡; 取帧/解码失败返回 null。
 * @param allowGrab false 时禁用底部 ExoPlayer 全屏抓帧兜底: 系统快路径失败直接返回 null,
 *        由调用方用固定宽高兜底 —— 仅用于"该视频本就可直接播放、只是取不到缩略图"的场景
 *        (内嵌循环播放气泡已用真实播放器渲染, 抓帧会真机全屏闪放视频 + 抢占合成层/解码器,
 *        反而把气泡顶成黑块消失), 避免无谓的侵入式抓帧。
 */
fun decodeVideoThumbnail(f: File, density: Float, ctx: Context, allowGrab: Boolean = true, withPlayButton: Boolean = true): Bitmap? {
    return try {
        val cacheKey = if (withPlayButton) f.name else f.name + "|raw"
        sThumbCache.get(cacheKey)?.let { return it }
        val req = dp(density, 200)
        // 快路径: 系统 MediaMetadataRetriever(普通视频毫秒级), 抽出独立函数供后台线程复用
        var frame: Bitmap? = mmrFrame(f)
        // 兜底: 系统栈被拒(平台 extractor 拒绝的转发视频) → ExoPlayer 异步取帧(自带纯 Java mp4 解析):
        // 非阻塞, 先返回 null 渲染文件卡片, 取到帧后回调刷新当前气泡为缩略图
        if (frame == null) {
            if (!allowGrab) return null   // 该调用方不需要全屏抓帧: 直接放弃, 由调用方 16:9 兜底
            // 滚动中不入队取帧(避免滑动过程批量占 ExoGate 抓帧, 松手刷新后自动补取)
            if (sScrolling) return null
            val key = f.name
            try {
                Log.i("UiKit", "DT A 进入ExoPlayer兜底 inflight=" + sThumbInFlight.contains(key) + " cache=" + (sThumbCache.get(key) != null) + " failed=" + sThumbFailed.containsKey(key))
                if (sThumbInFlight.contains(key)) return null
                // 失败到顶后进入冷却期: 冷却期内稳定文件卡片不重复自动取帧(避免无效风暴);
                // 冷却结束后的下一次渲染(滚动/重进/回前台)自动重新取帧, 取回即恢复缩略图自愈
                val failAt = sThumbFailed[key]
                if (failAt != null && android.os.SystemClock.uptimeMillis() - failAt < THUMB_FAIL_COOLDOWN_MS) return null
                sThumbFailed.remove(key)
                sThumbInFlight.add(key)
                enqueueThumb(ThumbJob(ctx, f, key, 0))
                Log.i("UiKit", "DT B 视频取帧入队返回")
            } catch (t: Throwable) {
                Log.w("UiKit", "DT C 视频取帧入队异常", t)
                sThumbInFlight.remove(key)
            }
        }
        val src = frame ?: return null
        // 从帧直接缩放而非采样: 帧是已解码的完整位图(抽出独立函数供后台线程复用)
        val scaled = scaleThumbFrame(src, req) ?: return null
        if (!withPlayButton) {
            // 纯帧输出(调用方自行统一画固定大小播放三角): 避免与 UiKit 自带三角叠加成"大套小"
            sThumbCache.put(cacheKey, scaled)
            return scaled
        }
        // 叠加播放三角: 半透明黑圆底 + 白色右三角
        val out = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(scaled, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG))
        if (scaled !== out) scaled.recycle()
        val cx = out.width / 2f
        val cy = out.height / 2f
        val r = minOf(out.width, out.height) * 0.18f
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
        c.drawCircle(cx, cy, r, bg)
        val tri = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val s = r * 0.55f
        val path = Path().apply {
            moveTo(cx - s * 0.4f, cy - s)
            lineTo(cx - s * 0.4f, cy + s)
            lineTo(cx + s * 0.9f, cy)
            close()
        }
        c.drawPath(path, tri)
        // 缓存最终输出(缩放+播放三角后的活位图)而非完整帧: 完整帧随后被 recycle,
        // 缓存命中返回已回收 Bitmap 会让恢复渲染拿到完整分辨率(触发视频气泡意外撑满屏)
        sThumbCache.put(cacheKey, out)
        out
    } catch (e: Exception) { null }
}

/** MMR 快路径取首帧(独立函数, 主线程同步/后台异步共用); 失败返回 null */
internal fun mmrFrame(f: File): Bitmap? {
    var mmr: MediaMetadataRetriever? = null
    return try {
        mmr = MediaMetadataRetriever()
        // 优先 FileDescriptor 直连文件层(规避裸路径 content:// 误解析), 失败回退绝对路径
        try {
            val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            try { mmr.setDataSource(pfd.fileDescriptor) } finally { pfd.close() }
        } catch (t: Throwable) {
            mmr.setDataSource(f.absolutePath)
        }
        retrieveFrameRetry(mmr, f)
    } catch (t: Throwable) { null } finally { try { mmr?.release() } catch (_: Throwable) {} }
}

/** 已解码帧缩放到最长边 req(独立函数供同步/后台共用); 无效尺寸返回 null */
internal fun scaleThumbFrame(src: Bitmap, req: Int): Bitmap? {
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0) return null
    val scale = minOf(1f, req.toFloat() / maxOf(w, h))
    return if (scale < 1f) {
        val scaled = Bitmap.createScaledBitmap(src, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true)
        if (scaled !== src) src.recycle()
        scaled
    } else src
}
