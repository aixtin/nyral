package io.github.aixtin.nyral.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.videoLoopBubble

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
