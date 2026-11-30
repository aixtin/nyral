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

/** 首帧取帧多策略重试: 部分平台/容器对 OPTION_CLOSEST_SYNC 兼容性差取帧失败, 依次换参数; 全失败返回 null */
internal fun retrieveFrameRetry(mmr: MediaMetadataRetriever, f: File): Bitmap? {
    val attempts = arrayOf(
        longArrayOf(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC.toLong()),
        longArrayOf(0L, MediaMetadataRetriever.OPTION_CLOSEST.toLong()),
        longArrayOf(1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC.toLong()),
        longArrayOf(5_000L, MediaMetadataRetriever.OPTION_CLOSEST.toLong())
    )
    var err: Throwable? = null
    for (a in attempts) {
        try {
            val b = mmr.getFrameAtTime(a[0], a[1].toInt())
            if (b != null) return b
        } catch (t: Throwable) { err = t }
    }
    Log.w("UiKit", "retrieveFrameRetry: 取帧全失败 path=" + f.absolutePath, err)
    return null
}

/** MediaExtractor + MediaCodec 取帧(绕过 MediaMetadataRetriever seek bug)
 *  原理: 直接调 extractor.seekTo(最近关键帧) → decoder → SurfaceTexture, 逐帧前进直到目标时间, 再 PixelCopy 拷帧
 *  MediaTek c2.mtk.avc.decoder 在部分机型上 MMR 内部 seek 完全失效(无论调用几次都返回首帧),
 *  必须自己走 extractor + decoder 链路; 纯 Google/MediaCodec 原生实现, 无三方依赖
 */
internal fun videoFrameMc(f: File, timeMs: Long): Bitmap? {
    val targetUs = timeMs.coerceAtLeast(0L) * 1_000L
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    var surface: Surface? = null
    var surfaceTexture: SurfaceTexture? = null
    var bitmapOut: Bitmap? = null
    try {
        extractor.setDataSource(f.absolutePath)
        val vIdx = (0 until extractor.trackCount).firstOrNull { i ->
            extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: return null
        extractor.selectTrack(vIdx)
        val format = extractor.getTrackFormat(vIdx)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)

        // 用 SurfaceTexture 接收 decoder 输出, 再 PixelCopy 拷到普通 Bitmap
        // 不用 ImageReader.getPlanes(): MTK 机型上 NewDirectByteBuffer 会 native abort
        val st = SurfaceTexture(0)
        st.setDefaultBufferSize(width, height)
        surfaceTexture = st
        val sf = Surface(st)
        surface = sf

        val dec = MediaCodec.createDecoderByType(mime)
        decoder = dec
        dec.configure(format, sf, null, 0)
        dec.start()
        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        val outputInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var decodedCount = 0
        var guard = 0
        val ht = HandlerThread("pcopy").apply { start() }
        val h = Handler(ht.looper)
        while (guard++ < 1000) {
            if (!inputDone) {
                val inIdx = dec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = dec.getInputBuffer(inIdx) ?: continue
                    val sz = extractor.readSampleData(buf, 0)
                    if (sz < 0) {
                        dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = dec.dequeueOutputBuffer(outputInfo, 10_000)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (inputDone) break
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {}
                outIdx >= 0 -> {
                    decodedCount++
                    if (outputInfo.presentationTimeUs >= targetUs) {
                        // 渲染到 Surface
                        dec.releaseOutputBuffer(outIdx, true)
                        // 等 Surface 收到帧
                        Thread.sleep(40)
                        // PixelCopy 从 Surface 拷到普通 ARGB_8888 Bitmap
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        val latch = java.util.concurrent.CountDownLatch(1)
                        var ok = false
                        try {
                            android.view.PixelCopy.request(sf, bmp, { r: Int -> ok = (r == android.view.PixelCopy.SUCCESS); latch.countDown() }, h)
                            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        } catch (e: Throwable) { Log.w("UiKit", "videoFrameMc: PixelCopy err: ${e.message}") }
                        if (ok) bitmapOut = bmp else bmp.recycle()
                        break
                    } else {
                        dec.releaseOutputBuffer(outIdx, false)
                    }
                    if (outputInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
        ht.quitSafely()
        if (bitmapOut != null) {
            // 帧质量守卫(2026-10-26): MediaCodec 偶尔解出全黑/占位/超小帧, 下游 ToolExecutor 会把它
            // 压缩成 JPEG 塞进 image_url, mimo 等 API 报 400 "invalid base64 data"
            val w = bitmapOut.width; val h = bitmapOut.height
            if (w < 4 || h < 4) {
                Log.w("UiKit", "videoFrameMc: frame too small ${w}x${h} @${timeMs}ms, drop")
                bitmapOut.recycle(); bitmapOut = null
            } else {
                // 抽 10 个像素点, 如果全相同说明是占位帧(HardwareBuffer 未正确渲染)
                val pixels = IntArray(10)
                val xs = intArrayOf(0, w/4, w/2, w*3/4, w-1, 0, w-1, w/2, w/4, w*3/4)
                val ys = intArrayOf(0, h/4, h/2, h*3/4, h-1, h/2, h/2, 0, h-1, h-1)
                for (i in pixels.indices) pixels[i] = bitmapOut.getPixel(xs[i], ys[i])
                val allSame = pixels.all { it == pixels[0] }
                // 全黑 (0xFF000000) 或全透明 (0x00000000) 都是无效帧
                val c = pixels[0]
                val solidBlack = (c.toLong() == 0xFF000000L)
                val solidTransparent = (c == 0)
                if (allSame && (solidBlack || solidTransparent)) {
                    Log.w("UiKit", "videoFrameMc: solid placeholder frame @${timeMs}ms, drop")
                    bitmapOut.recycle(); bitmapOut = null
                }
            }
        }
        if (bitmapOut == null && decodedCount > 0) Log.w("UiKit", "videoFrameMc: no valid frame after $decodedCount decoded for ${timeMs}ms")
    } catch (e: Throwable) {
        Log.w("UiKit", "videoFrameMc exception: ${e.message}", e)
    } finally {
        try { decoder?.stop() } catch (_: Throwable) {}
        try { decoder?.release() } catch (_: Throwable) {}
        try { surface?.release() } catch (_: Throwable) {}
        try { surfaceTexture?.release() } catch (_: Throwable) {}
        try { extractor.release() } catch (_: Throwable) {}
    }
    return bitmapOut
}

/** 指定时间点取帧(video_frame 工具用): 直接走 MediaExtractor+MediaCodec 绕过 MMR seek bug */
fun videoFrameAt(f: File, timeMs: Long): Bitmap? {
    return videoFrameMc(f, timeMs)
}

/** 视频时长(ms), 失败返回 0 */
fun videoDurationMs(f: File): Long {
    return try {
        val mmr = MediaMetadataRetriever()
        try {
            val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            try { mmr.setDataSource(pfd.fileDescriptor) } finally { pfd.close() }
        } catch (t: Throwable) {
            mmr.setDataSource(f.absolutePath)
        }
        val d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        mmr.release()
        d
    } catch (e: Exception) { 0L }
}

/** 自动采样点: 0s / 30% / 60% / 95% 处, 去重升序; 时长未知时兜底 0/1s/2s */
fun autoFrameTimes(durationMs: Long): List<Long> {
    if (durationMs <= 0L) return listOf(0L, 1_000L, 2_000L)
    return listOf(
        0L,
        (durationMs * 0.3).toLong(),
        (durationMs * 0.6).toLong(),
        (durationMs * 0.95).toLong()
    ).distinct().sorted()
}

/** 多帧采样: 逐帧新建 MediaMetadataRetriever, 直接用路径 setDataSource 确保 retriever 能 seek
 * 旧实现三大坑:
 *  1. 共用 retriever 循环 getFrameAtTime -> Android 某些编解码器上第二次起永远返回首帧(AOSP issue)
 *  2. 共用一个 ParcelFileDescriptor -> fd seek 互相干扰, retriever 读到上一次的位置
 *  3. 用 FileDescriptor 模式 setDataSource -> Android 某些机型 retriever 不支持对不可 seek 的 fd 做时间 seek
 *     (文件流 fd 在 retriever 内部可能被当作 forward-only stream 处理, getFrameAtTime 直接返回首帧)
 *  4. 0L/1_000L 兜底掩盖 seek 失败, 让多帧路径看起来永远同一张图
 */
fun videoFramesAt(f: File, times: List<Long>): List<Bitmap?> {
    return try {
        val out = ArrayList<Bitmap?>(times.size)
        for (t in times) {
            out.add(videoFrameAt(f, t))
        }
        out
    } catch (e: Exception) { emptyList() }
}

/** PDF 总页数(轻量, 仅打开拿 pageCount): 失败返回 0 */
fun pdfPageCount(f: File): Int {
    var pfd: android.os.ParcelFileDescriptor? = null
    var renderer: android.graphics.pdf.PdfRenderer? = null
    return try {
        pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = android.graphics.pdf.PdfRenderer(pfd)
        renderer.pageCount
    } catch (e: Exception) {
        0
    } finally {
        try { renderer?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
    }
}

/** PDF 指定页渲染为 JPEG(pdf_page 工具/发送预览用): FileDescriptor 直连 PdfRenderer, 返回 (JPEG字节, 总页数); 失败返回 (null, 0) */
fun renderPdfPageJpeg(f: File, pageIndex: Int, maxSide: Int = 2048): Pair<ByteArray?, Int> {
    var pfd: android.os.ParcelFileDescriptor? = null
    var renderer: android.graphics.pdf.PdfRenderer? = null
    return try {
        pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = android.graphics.pdf.PdfRenderer(pfd)
        val total = renderer.pageCount
        if (pageIndex < 0 || pageIndex >= total) {
            null to total
        } else {
            val page = renderer.openPage(pageIndex)
            try {
                val w = page.width
                val h = page.height
                val scale = if (maxOf(w, h) > maxSide) maxSide.toFloat() / maxOf(w, h) else 1f
                val bmp = Bitmap.createBitmap(
                    (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                if (out.size() > 3 * 1024 * 1024) {
                    out.reset()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 68, out)
                }
                val bytes = out.toByteArray()
                bmp.recycle()
                bytes to total
            } finally {
                try { page.close() } catch (e: Exception) { }
            }
        }
    } catch (e: Exception) {
        android.util.Log.w("UiKit", "renderPdfPageJpeg 失败 pageIndex=$pageIndex", e)
        null to 0
    } finally {
        try { renderer?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
    }
}

/** 无重编码 remux 到 cache: 部分解码栈拒绝原文件(视频/容器兼容性问题), 用 MediaExtractor+MediaMuxer 原样重写容器后可正常播放; 失败返回 null */
fun remuxToCache(ctx: Context, src: File): File? {
    try {
        val dir = File(ctx.cacheDir, "remux")
        if (!dir.exists()) dir.mkdirs()
        val dst = File(dir, src.name.replace(":", "_").replace("/", "_").replace("\\", "_") + ".remux.mp4")
        if (dst.exists()) dst.delete()

        val ex = MediaExtractor()
        try {
            // 用 FileDescriptor 直连文件层, 规避 Android 16 对含全角/emoji 字符的裸路径解析成 content:// 失败的问题
            val pfd = android.os.ParcelFileDescriptor.open(src, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                ex.setDataSource(pfd.fileDescriptor, 0, -1)
            } finally {
                pfd.close()
            }
        } catch (t: Throwable) {
            ex.release()
            Log.w("UiKit", "remux: setDataSource 失败", t)
            return null
        }
        val tc = ex.trackCount
        var vIdx = -1
        for (i in 0 until tc) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            Log.w("UiKit", "remux: track[$i] mime=" + mime)
            if (mime.startsWith("video/")) { vIdx = i; break }
        }
        if (vIdx < 0) {
            Log.w("UiKit", "remux: 未找到 video track, trackCount=" + tc)
            ex.release()
            return null
        }
        ex.selectTrack(vIdx)
        Log.w("UiKit", "remux: selected video track=$vIdx, 开始 mux")

        val muxer = try {
            MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (t: Throwable) {
            ex.release()
            Log.w("UiKit", "remux: MediaMuxer 创建失败", t)
            return null
        }
        try {
            val outTrack = muxer.addTrack(ex.getTrackFormat(vIdx))
            muxer.start()
            val buf = java.nio.ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var n = 0
            while (true) {
                val sz = ex.readSampleData(buf, 0)
                if (sz < 0) break
                info.offset = 0
                info.size = sz
                info.presentationTimeUs = ex.sampleTime
                info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buf, info)
                ex.advance()
                n++
            }
            muxer.stop()
            Log.w("UiKit", "remux 完成 samples=" + n + " dst=" + dst.absolutePath)
        } finally {
            try { muxer.release() } catch (_: Throwable) {}
            ex.release()
        }
        return if (dst.length() > 0) dst else null
    } catch (t: Throwable) {
        Log.w("UiKit", "remux 异常", t)
        return null
    }
}
