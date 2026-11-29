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

/** 全局活跃 ExoPlayer 解码器硬上限(防 OOM): 内嵌气泡最多4 + 弹窗/抓帧2 = 6(旗舰档)。
 *  名额制此前只堵 videoLoopBubble 创建入口, attach 重建/弹窗预览/抓帧路径均可绕过,
 *  真机 09-19 00:40 崩溃前 10 秒连建 7 个 ExoPlayer 仅 1 个 Release, 堆 256MB 打爆。
 *  所有 ExoPlayer 创建点统一 tryAcquire/release, 超限拒绝新创建, 彻底杜绝堆积。
 *  持有者集合模型(09-19 02:30): 此前 AtomicInteger 裸计数与真实持有者脱钩——真机日志
 *  实锤 02:12:48 名额报满 3/3 但 killOldestBubblePlayer 无可踢实例(sBubblePlayers 空),
 *  计数漂移后所有创建入口被静默拦截, 全部视频黑屏直到重启。改为集合后:
 *  1) 同一持有者重复 release 幂等(集合 remove no-op), 重复 acquire 幂等, 计数不可能漂移;
 *  2) 满员拒绝时打印当前持有者清单(类名@identityHashCode), 泄漏源头一眼可见;
 *  3) 重复归还时打印调用栈, 双还路径当场抓现行 */
object ExoGate {
    private val holders = java.util.Collections.synchronizedSet(HashSet<Any>())
    /** 全局解码器硬上限(含弹窗/抓帧): 启动时按设备内存分档动态定级, 低内存告警时自动降级 */
    @Volatile var MAX = 3
    /** 列表页内嵌气泡并发上限(同屏最多同时播放数): 始终 = MAX 之下给弹窗/抓帧留 1 */
    @Volatile var INLINE_MAX = 2
    @Volatile private var lastFullLog = 0L
    /** 名额让出广播: 弹窗关闭/终结释放后由 MainActivity 挂接"对账补建", 不滚动也能自愈被踢行 */
    @Volatile var sOnGateReleased: (() -> Unit)? = null
    @Volatile private var lastReleaseNotify = 0L

    /** 按设备总内存分档定级(QQ 式按性能放宽并发): 低端 1/2、中端 2/3、高端 4/6 */
    fun initByDevice(ctx: android.content.Context) {
        val mem = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)
            ?.getMemoryInfo(mem)
        val totalGB = mem.totalMem.toFloat() / (1024f * 1024f * 1024f)
        when {
            totalGB < 4f -> { INLINE_MAX = 1; MAX = 2 }
            totalGB < 8f -> { INLINE_MAX = 2; MAX = 3 }
            else -> { INLINE_MAX = 4; MAX = 6 }   // 旗舰: 内嵌4(同屏一次展示4个视频全动) + 弹窗/抓帧2
        }
        android.util.Log.i("Nyral", "ExoGate按设备定级: 总内存=${"%.1f".format(totalGB)}GB 内嵌上限=$INLINE_MAX 全局上限=$MAX")
    }

    /** 低内存告警降级: 只降不升(避免抖动), 不杀在播, 后续新创建按更严名额执行 */
    fun downgrade(level: Int) {
        val wantInline = if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) INLINE_MAX - 1 else INLINE_MAX
        val wantMax = if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) MAX - 1 else MAX
        if (wantInline >= 1 && wantMax >= 2) {
            INLINE_MAX = wantInline
            MAX = wantMax
            android.util.Log.w("Nyral", "ExoGate低内存降级: 内嵌=$INLINE_MAX 全局=$MAX (level=$level)")
        }
    }

    fun tryAcquire(holder: Any): Boolean {
        val ok = synchronized(holders) { holders.size < MAX && holders.add(holder) }
        if (!ok) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFullLog > 3000L) {   // 限频: 满员时滚动重绑高频触发, 只留取证所需
                lastFullLog = now
                val snapshot = synchronized(holders) { holders.toList() }
                Log.w("Nyral", "ExoGate满${MAX}/${MAX} 拒绝持有者=${describe(holder)} 当前持有者=" +
                        snapshot.joinToString { describe(it) })
            }
        }
        return ok
    }
    fun release(holder: Any) {
        val removed = holders.remove(holder)
        if (!removed)
            Log.w("Nyral", "ExoGate重复归还(幂等忽略): ${describe(holder)}", Throwable("此处释放了未持有的名额——若频繁出现即泄漏/双还路径"))
        else {
            // 名额真实让出时广播(限频 500ms): MainActivity 挂对账补建, 让"弹窗关闭/被踢行"不滚动也自愈
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastReleaseNotify > 500L) {
                lastReleaseNotify = now
                sOnGateReleased?.invoke()
            }
        }
    }
    fun count(): Int = holders.size
    private fun describe(h: Any): String =
        h::class.java.simpleName + "@" + Integer.toHexString(System.identityHashCode(h))
}

/** 视频气泡并发解码上限(全局表): 同屏最多 2 个 ExoPlayer 同时硬解码, 超限暂停最早注册的,
 *  堵住"多视频气泡同时循环播放"导致的堆内存耗尽 OOM 闪退(真机 09-18 23:56 栈 MediaCodec.getBuffer 印证)。
 *  从 MainActivity 移出为公开顶层变量: 弹窗预览在名额满时可直接踢最老内嵌腾解码器。 */
val sBubblePlayers = java.util.Collections.synchronizedList(ArrayList<ExoPlayer>())

/** 内嵌气泡播放器 -> 自我终结函数(killSelf)注册表: 弹窗优先级"请让位"时走统一收口,
 *  实例释放+名额归还+视图降级三件事由播放器自己的监听器完成——此前外部直接 victim.release()
 *  + ExoGate.release(), 被踢者自己的 detach 监听之后又 release 一次 → 名额双重归还计数漂移 */
val sBubbleKillHooks = java.util.Collections.synchronizedMap(HashMap<ExoPlayer, () -> Unit>())

/** 请最老的内嵌气泡播放器让位(弹窗优先): 经其自身钩子统一终结, 返回是否成功让出 */
fun killOldestBubblePlayer(): Boolean {
    if (sBubblePlayers.isEmpty()) return false
    val victim = sBubblePlayers[0]
    val hook = sBubbleKillHooks.remove(victim) ?: return false
    try { hook() } catch (_: Throwable) {}
    return true
}

/** 危急时刻全部清退: OOM 兜底路径调用, 遍历所有内嵌视频气泡播放器统一终结 */
fun killAllBubblePlayers() {
    val all = synchronized(sBubblePlayers) { ArrayList(sBubblePlayers) }
    for (p in all) {
        val hook = sBubbleKillHooks.remove(p)
        try { hook?.invoke() } catch (_: Throwable) {}
        try { p.release() } catch (_: Throwable) {}
    }
    sBubblePlayers.clear()
    sBubbleKillHooks.clear()
}
