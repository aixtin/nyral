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

// ---- 视频缩略图后台解码(治主线程 MMR 取帧卡顿): 绑定路径只查缓存, 未命中后台串行解码完回调刷新 ----
internal val sThumbBgExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "nyral-thumb-bg").apply { priority = Thread.MIN_PRIORITY }
}

/** 只查缓存的缩略图读取(不解码不阻塞): 供视频气泡降级展示用 */
fun peekVideoThumb(f: File): Bitmap? =
    sThumbCache.get(f.name + "|raw") ?: sThumbCache.get(f.name)

/** 主线程触发已登记的取帧刷新回调 */
internal fun fireThumbCallbacks(key: String) {
    val cbs = synchronized(sThumbCallbacks) { sThumbCallbacks.remove(key) }
    if (cbs != null) android.os.Handler(android.os.Looper.getMainLooper()).post {
        for (cb in cbs) { try { cb() } catch (_: Throwable) {} }
    }
}

/**
 * 视频缩略图后台版(绑定路径专用): 缓存命中直接返回; 未命中入后台单线程 MMR 解码,
 * 就绪后写缓存并回调刷新气泡(先渲染文件卡片占位, 不再主线程同步取帧造成滚动掉帧)。
 * MMR 失败(平台 extractor 拒绝的转发视频)自动转入既有 ExoPlayer 抓帧兜底队列(串行+冷却)。
 */
fun decodeVideoThumbnailBg(f: File, density: Float, ctx: Context): Bitmap? {
    peekVideoThumb(f)?.let { return it }
    val key = f.name
    if (sThumbInFlight.contains(key)) return null
    val failAt = sThumbFailed[key]
    if (failAt != null && android.os.SystemClock.uptimeMillis() - failAt < THUMB_FAIL_COOLDOWN_MS) return null
    sThumbInFlight.add(key)
    val req = dp(density, 200)
    sThumbBgExec.execute {
        try {
            // 磁盘缓存优先: 上次已取帧落盘(重启/切会话后内存缓存空), 读盘免重新解码, 首屏不再排队闪变
            val disk = readThumbDisk(ctx, f.name)
            if (disk != null) {
                sThumbCache.put(key + "|raw", disk)
                sThumbInFlight.remove(key)
                Log.i("UiKit", "bg thumb 磁盘命中: $key")
                fireThumbCallbacks(key)
                return@execute
            }
            val frame = mmrFrame(f)
            val scaled = if (frame != null) scaleThumbFrame(frame, req) else null
            if (scaled != null) {
                sThumbCache.put(key + "|raw", scaled)
                writeThumbDisk(ctx, f.name, scaled)
                sThumbInFlight.remove(key)
                Log.i("UiKit", "bg thumb 取帧成功: $key ${scaled.width}x${scaled.height}")
                fireThumbCallbacks(key)
                return@execute
            }
            // MMR 失败: 转入既有 Exo 抓帧兜底(须回主线程入队)
            sThumbInFlight.remove(key)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    if (!sThumbInFlight.contains(key)) {
                        sThumbInFlight.add(key)
                        enqueueThumb(ThumbJob(ctx, f, key, 0))
                        Log.i("UiKit", "bg thumb MMR失败转Exo抓帧: $key")
                    }
                } catch (t: Throwable) {
                    sThumbInFlight.remove(key)
                }
            }
        } catch (t: Throwable) {
            sThumbInFlight.remove(key)
            Log.w("UiKit", "bg thumb 异常", t)
        }
    }
    return null
}

/** 系统栈取帧失败时, 用 ExoPlayer(自带纯 Java mp4 解析) 后台异步解码首帧:
 *  ExoPlayer 用 SurfaceView 渲染到屏幕中央(该路径在全屏预览已验证能出画面), 播放到首帧后
 *  用 PixelCopy(API26+, 官方 SurfaceView 抓帧) 直接抓当前显示帧 → Bitmap 即收手(极短一闪)。
 *  (TextureView.getBitmap 不动/Oppo 合成不出帧; ImageReader 直连解码器触发 native 崩溃, 均已排除)
 *
 *  加固(重启/切会话老问题): 全局限串行取帧 + 黑帧校验 + 有限轮次延迟重试, 失败到顶稳定文件卡片 */
internal fun enqueueThumb(job: ThumbJob) {
    val start = synchronized(sThumbQueue) {
        if (sThumbInQueue.contains(job.key)) false
        else { sThumbInQueue.add(job.key); sThumbQueue.addLast(job); true }
    }
    if (start) pumpThumb()
}

internal fun pumpThumb() {
    synchronized(sThumbQueue) {
        if (sThumbRunning) return
        while (sThumbQueue.isNotEmpty()) {
            val job = sThumbQueue.pollFirst() ?: break
            sThumbInQueue.remove(job.key)
            val act = job.ctx as? android.app.Activity
            if (act == null || act.isFinishing || act.isDestroyed) {
                // 发起方已销毁(如切会话/退出): 彻底放弃该任务
                sThumbInFlight.remove(job.key)
                continue
            }
            sThumbRunning = true
            startThumbJob(job)
            return
        }
    }
}

internal fun thumbJobDone(job: ThumbJob) {
    synchronized(sThumbQueue) { sThumbRunning = false }
    pumpThumb()
}

/** 取帧成功: 写缓存 + 触发气泡刷新 */
internal fun thumbJobSuccess(job: ThumbJob, bmp: Bitmap) {
    // 双键写入: 绑定路径按 "|raw" 键查(纯帧), 此前只写 f.name 键导致抓帧成功后
    // renderUserContent 永远查不到 → 转发视频抓帧白干仍显示文件卡片
    sThumbCache.put(job.key, bmp)
    sThumbCache.put(job.key + "|raw", bmp)
    writeThumbDisk(job.ctx, job.f.name, bmp)   // 转发视频兜底帧也落盘, 重启后直接读盘
    sThumbFailed.remove(job.key)   // 成功取帧: 清失败标记, 后续直接命中缓存
    sThumbInFlight.remove(job.key)
    Log.i("UiKit", "exo thumb PixelCopy 取帧成功: " + job.key)
    val cbs = synchronized(sThumbCallbacks) { sThumbCallbacks.remove(job.key) }
    if (cbs != null) for (cb in cbs) { try { cb() } catch (_: Throwable) {} }
    thumbJobDone(job)
}

/** 取帧失败: 有限轮次延迟重试(覆盖重启首屏窗口未稳), 到顶后永久放弃并刷稳定文件卡片 */
internal fun thumbJobFail(job: ThumbJob) {
    if (job.round < 2) {
        sThumbInFlight.add(job.key)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ enqueueThumb(ThumbJob(job.ctx, job.f, job.key, job.round + 1)) }, 2500L)
        Log.w("UiKit", "exo thumb 取帧失败 调度重试${job.round + 1}: " + job.key)
        thumbJobDone(job)
    } else {
        sThumbFailed[job.key] = android.os.SystemClock.uptimeMillis()   // 记录到顶失败时刻, 进入冷却期(冷却后自动再试自愈)
        sThumbInFlight.remove(job.key)
        Log.w("UiKit", "exo thumb 取帧重试到顶放弃: " + job.key)
        // 通知已登记的气泡重渲染为稳定文件卡片, 避免一直挂在异步等待状态
        val cbs = synchronized(sThumbCallbacks) { sThumbCallbacks.remove(job.key) }
        if (cbs != null) for (cb in cbs) { try { cb() } catch (_: Throwable) {} }
        thumbJobDone(job)
    }
}

/** 无效帧(纯黑)判定: 采样 8x8 区域, >95% 像素亮度总和<24 视为黑帧 --> 丢弃重试, 防脏帧入缓存 */
internal fun isNearlyBlack(bmp: Bitmap): Boolean {
    var black = 0
    val w = bmp.width; val h = bmp.height
    for (i in 0 until 8) for (j in 0 until 8) {
        val p = try { bmp.getPixel(w * i / 8, h * j / 8) } catch (_: Throwable) { continue }
        if (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF) < 24) black++
    }
    return black >= 61
}

/** 串行执行单个取帧 job: 自建全屏 SurfaceView + ExoPlayer 渲染, PixelCopy 抓首帧 */
internal fun startThumbJob(job: ThumbJob) {
    if (!ExoGate.tryAcquire(job)) {
        // 全局解码器已满(内嵌气泡/弹窗预览占用): 放弃本次抓帧并进冷却, 避免无效重试堆积解码器
        sThumbFailed[job.key] = android.os.SystemClock.uptimeMillis()
        sThumbInFlight.remove(job.key)
        Log.w("UiKit", "exo thumb 放弃: 解码器名额已满 " + job.key)
        thumbJobDone(job)
        return
    }
    val ctx = job.ctx; val f = job.f; val key = job.key
    val root = (ctx as? android.app.Activity)?.window?.decorView as? android.view.ViewGroup
    if (root == null || android.os.Build.VERSION.SDK_INT < 26) { ExoGate.release(job); thumbJobFail(job); return }
    val done = AtomicBoolean(false)
    val main = android.os.Handler(ctx.mainLooper)
    // 自建全屏 SurfaceView + setVideoSurfaceView: SurfaceHolder 回调给出可靠 surface 就绪信号,
    // PixelCopy 从该 Surface 抓解码帧(避开 PlayerView.videoSurfaceView 解析/附着竞态)
    val sv = android.view.SurfaceView(ctx).apply {
        layoutParams = android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
    }
    val exo = ExoPlayer.Builder(ctx).build()
    exo.setVideoSurfaceView(sv)
    exo.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(f)))
    var attempts = 0
    val doGrab = arrayOfNulls<Runnable>(1)
    fun cleanup() {
        try { exo.release() } catch (_: Throwable) {}
        try { root.removeView(sv) } catch (_: Throwable) {}
        ExoGate.release(job)
    }
    fun finish(result: () -> Unit) {
        if (!done.compareAndSet(false, true)) return
        cleanup()
        result()
    }
    doGrab[0] = Runnable {
        if (done.get()) return@Runnable
        try {
            val s = try { sv.holder.surface } catch (_: Throwable) { null }
            if (s == null || !s.isValid) {
                if (attempts++ < 15) { main.postDelayed({ doGrab[0]?.run() }, 200); return@Runnable }
                finish { thumbJobFail(job) }; Log.w("UiKit", "exo thumb Surface 无效超时: $key"); return@Runnable
            }
            val bmp = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(s, bmp, object : android.view.PixelCopy.OnPixelCopyFinishedListener {
                override fun onPixelCopyFinished(copyResult: Int) {
                    if (copyResult == android.view.PixelCopy.SUCCESS) {
                        if (isNearlyBlack(bmp)) {
                            // 视频画面尚未真正渲染到 surface(黑帧), 视为无效重试, 防止脏帧永久入缓存
                            Log.w("UiKit", "exo thumb 黑帧丢弃 重试${attempts + 1}: " + f.name)
                            if (!done.get() && attempts++ < 15) main.postDelayed({ doGrab[0]?.run() }, 300)
                            else finish { thumbJobFail(job) }
                        } else {
                            finish { thumbJobSuccess(job, bmp) }
                        }
                    } else {
                        Log.w("UiKit", "exo thumb PixelCopy 失败 code=$copyResult 重试${attempts + 1}: " + f.name)
                        if (!done.get() && attempts++ < 15) main.postDelayed({ doGrab[0]?.run() }, 300)
                        else finish { thumbJobFail(job) }
                    }
                }
            }, main)
        } catch (t: Throwable) {
            Log.w("UiKit", "exo thumb PixelCopy 异常", t)
            if (!done.get() && attempts++ < 15) main.postDelayed({ doGrab[0]?.run() }, 300)
            else finish { thumbJobFail(job) }
        }
    }
    sv.holder.addCallback(object : android.view.SurfaceHolder.Callback {
        override fun surfaceCreated(h: android.view.SurfaceHolder) {
            Log.i("UiKit", "exo thumb surfaceCreated: " + f.name)
            main.postDelayed({ doGrab[0]?.run() }, 250)
        }
        override fun surfaceChanged(h: android.view.SurfaceHolder, format: Int, w: Int, height: Int) {}
        override fun surfaceDestroyed(h: android.view.SurfaceHolder) {}
    })
    exo.addListener(object : androidx.media3.common.Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            Log.i("UiKit", "exo thumb state=$state (2BUFFER 3READY 4END): " + f.name)
            if (state == androidx.media3.common.Player.STATE_READY && !done.get()) {
                main.postDelayed({ doGrab[0]?.run() }, 250)
            }
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Log.w("UiKit", "exo thumb 播放错误: " + error.errorCodeName)
        }
    })
    main.post { try { root.addView(sv) } catch (t: Throwable) { Log.w("UiKit", "exo thumb addView 异常", t); finish { thumbJobFail(job) } } }
    try {
        exo.prepare()
    } catch (t: Throwable) {
        Log.w("UiKit", "exo thumb prepare 异常", t)
        finish { thumbJobFail(job) }; return
    }
    exo.playWhenReady = true
    Log.i("UiKit", "exo thumb SurfaceView+PixelCopy 解码启动: " + f.name)
    main.postDelayed({
        finish { thumbJobFail(job) }; Log.w("UiKit", "exo thumb 取帧超时(8s): " + key)
    }, 8000)
}
