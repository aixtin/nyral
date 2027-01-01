package io.github.aixtin.nyral.app

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import io.github.aixtin.nyral.Diag as Log
import android.graphics.SurfaceTexture
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.tools.ToolExecutor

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
        Log.w("UiKit", "renderPdfPageJpeg 失败 pageIndex=$pageIndex", e)
        null to 0
    } finally {
        try { renderer?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
    }
}
