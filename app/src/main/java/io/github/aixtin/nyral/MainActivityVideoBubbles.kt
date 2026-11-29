package io.github.aixtin.nyral

import android.graphics.Outline
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.animation.ValueAnimator
import android.view.animation.OvershootInterpolator
import android.view.animation.DecelerateInterpolator
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.os.Handler
import android.view.LayoutInflater
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.MediaController
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.widget.SeekBar
import android.widget.VideoView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.ImageView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonSpansFactory
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.core.MarkwonTheme
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.Link
import io.noties.markwon.core.CoreProps
import org.commonmark.node.IndentedCodeBlock
import io.noties.markwon.SpanFactory
import io.noties.markwon.RenderProps
import io.noties.markwon.MarkwonConfiguration
import org.commonmark.node.Code
import android.text.style.TypefaceSpan
/** QQ 式统一对账(替换原错峰补建): 滚动停止后以"当前可见行"为唯一真相,
 *  1) 名额重排——可见纯视频行按 position 顺序, 前 INLINE_MAX 个获得播放权(已有则保留续播,
 *     没有则待补建); 超出配额的行即使持有旧播放器也统一 killSelf 让位(否则旧行占坑导致
 *     新行捡剩, 播放顺序乱跳 135/24, 真机 09-19 反馈);
 *  2) 杀离屏——不在可见行的活跃播放器统一 killSelf, 名额立即归还;
 *  3) 按序补建——有播放权的空缺行按顺序 notify, 由入口按配额串行创建。
 *  名额只发可见行, 预取/复用池 attach 的行不再有资格, 根治"离屏行抢走可见行播放权"打架 */
internal fun MainActivity.reconcileVideoBubbles(rv: RecyclerView) {
    // 滑动中一律不做对账(QQ 式): 名额让出广播/滚动停止前都可能触发本函数,
    // 若在此续播/补建会把滑动中已暂停的视频复活, 打断暂停(真机 09-19 滑动中视频复播反馈);
    // 滑动停止时 onScrollStateChanged 会统一调一次对账, 不丢补建
    if (sScrolling) return
    val lm = rv.layoutManager as? LinearLayoutManager ?: return
    val first = lm.findFirstVisibleItemPosition()
    // 尾部扩展(2026-09-20): 批量重建后首帧布局锚点未就绪时 findLastVisible 可能不含最新两条,
    // 仅当可见区已接近列表末尾时扩展到末尾覆盖它们; 屏幕外行会被下方中心检测区天然过滤, 不会误建
    val lastVis = lm.findLastVisibleItemPosition()
    val last = if (lastVis >= chatRows.lastIndex - 2) chatRows.lastIndex else lastVis
    if (first < 0 || last < first) return
    android.util.Log.d("ReconcileV", "trigger first=$first last=$last lastVis=$lastVis count=${chatRows.size} sScrolling=$sScrolling sBatchLoad=$sBatchLoad players=${sBubblePlayers.size} gate=${ExoGate.INLINE_MAX}")
    // 中心检测区跟随真实 UI 边界: 顶栏底部 → 底栏顶部(标题栏/输入栏锚定),
    // 标题栏多高遮多高、输入栏多高遮多高, 手机/平板/折叠屏/键盘弹起均自适应;
    // 不再用固定屏幕比例(比例制在平板等大屏会遮掉本可播放区域, 09-19 用户确认改锚定)
    val rvLoc = IntArray(2).also { rv.getLocationInWindow(it) }
    val tLoc = IntArray(2).also { titleBar.getLocationInWindow(it) }
    val iLoc = IntArray(2).also { inputBar.getLocationInWindow(it) }
    val detectTop = (tLoc[1] + titleBar.height - rvLoc[1]).toFloat().coerceAtLeast(0f)
    val detectBottom = (iLoc[1] - rvLoc[1]).toFloat().coerceAtLeast(0f)
    if (detectBottom <= detectTop) return   // 布局异常(顶栏压到底栏)时不对账, 避免区间倒挂
    // 收集候选行(按 position 顺序)及其持有的活跃播放器
    val visibleRows = ArrayList<Pair<Int, ExoPlayer?>>()
    for (pos in first..last) {
        val row = chatRows.getOrNull(pos)
        if (row !is ChatRow.User || !isPureVideoMsg(row.content)) continue
        val vh = rv.findViewHolderForAdapterPosition(pos)
        if (vh == null) { android.util.Log.d("ReconcileV", "cand pos=$pos vh=null"); continue }
        val iv = vh.itemView
        val ivLoc = IntArray(2).also { iv.getLocationInWindow(it) }
        val centerY = ivLoc[1] + iv.height / 2f - rvLoc[1]
        val pass = centerY >= detectTop && centerY <= detectBottom
        android.util.Log.d("ReconcileV", "cand pos=$pos center=$centerY top=$detectTop bottom=$detectBottom pass=$pass")
        if (!pass) continue   // 边缘行不参与名额分配
        visibleRows.add(pos to activePlayerOf(iv))
    }
    // 1) 名额重排: 前 INLINE_MAX 个可见行获得播放权, 其余一律让位
    val keepExos = HashSet<ExoPlayer>()
    val pendingRows = ArrayList<Int>()
    var budget = ExoGate.INLINE_MAX
    for ((pos, exo) in visibleRows) {
        if (budget > 0) {
            if (exo != null) keepExos.add(exo) else pendingRows.add(pos)
            budget--
        }
        // 超出配额的行: 有播放器也会在下面统一被杀(不在 keepExos), 空行保持缩略图不补建
    }
    // 2) 杀离屏 + 杀超配额: 不在 keepExos 的活跃播放器统一终结(名额立即归还, 经统一收口)
    for (p in sBubblePlayers.toList()) {
        if (p !in keepExos) sBubbleKillHooks[p]?.invoke()
    }
    // 3) 续播可见(原地恢复, 不重建不闪变)
    for (p in keepExos) { try { p.play() } catch (_: Exception) {} }
    // 4) 按序补建(错峰逐行, 每行间隔 120ms): 同帧 notify 多行 → 下一帧同步 bind 建多个
    //    ExoPlayer prepare 硬解码, 首屏/切会话大量视频行时明显卡顿; 错峰后逐个建, 观感平滑
    if (pendingRows.isNotEmpty()) {
        android.util.Log.d("ReconcileV", "pending=$pendingRows")
        var delay = 0L
        for (pos in pendingRows) {
            rv.postDelayed({
                if (sScrolling) return@postDelayed   // post 异步: 执行时可能已重新开始滑动, 同样短路
                if (sBubblePlayers.size >= ExoGate.INLINE_MAX) return@postDelayed
                val row = chatRows.getOrNull(pos)
                if (row !is ChatRow.User || !isPureVideoMsg(row.content)) return@postDelayed
                val vh = rv.findViewHolderForAdapterPosition(pos) ?: return@postDelayed
                if (hasActivePlayerView(vh.itemView)) return@postDelayed
                chatAdapter.notifyItemChanged(pos)
            }, delay)
            delay += 120L
        }
    }
}




internal fun MainActivity.videoLoopBubble(content: String, isUser: Boolean, maxW: Int): View? {
    if (!isUser) return null
    // 仅纯视频附件消息: 去掉附件占位后无其余文本, 且不足两个附件
    val re = Regex("""\[.+?\]\(att://([^)]+)\)""")
    val marks = Regex("""\[.+?\]\(att://[^)]+\)""").findAll(content).toList()
    if (marks.size != 1) return null
    if (content.replace(Regex("""\[.+?\]\(att://[^)]+\)"""), "").trim().isNotEmpty()) return null
    if (!marks[0].value.startsWith("[视频:")) return null
    val file = re.find(content)?.groupValues?.get(1) ?: return null
    val f = AttachmentStore.fileOf(this, file)
    if (f == null || !f.exists() || f.length() <= 0L) return null
    // 超大视频/前端直传长视频不内嵌(解码耗电), 走原缩略图+点击进弹窗(弹窗内已 loop)
    if (f.length() > 60L * 1024 * 1024) return null
    if (!AttachmentStore.mimeOf(this, file).startsWith("video/")) return null
    // 内嵌尺寸: 优先"立即可用"的首帧缩略图宽高(与纯视频缩略图一致), 兜底 16:9 估算; 不超过气泡 maxW 与屏高上限。
    // 关键: 必须 allowGrab=false —— 本气泡已内嵌真实循环播放器, 不需要抓帧缩略图; 若临时取不到缩略图,
    // 绝不触发全屏 ExoPlayer 抓帧(系统取帧失败的转发视频/GIF 转码片走该兜底时, 会在真机全屏闪放视频、
    // 抢占合成层与硬件解码器, 把正在循环播放的气泡渲染顶掉, 表现为 Gif/视频气泡黑块或整体消失, 即本故障根因)
    // 统一横向卡片(用户确认): 宽度撑满可用宽(userMaxW), 高度按 16:9 封顶 maxH,
    // PlayerView ZOOM 等比填满裁掉溢出 —— 横屏 16:9 零裁剪完整显示; 竖屏/方形只露中间段,
    // 点击气泡进全屏弹窗看完整视频。此前切换会话后撑满屏是缩略图缓存返回已回收完整帧的
    // 偶然副作用, 现已固化为有意设计, 切不切换会话观感相同。
    val maxH = dp(340)
    var w = maxW
    var h = (w * 9 / 16).coerceAtMost(maxH)
    w = w.coerceAtLeast(dp(80))
    h = h.coerceAtLeast(dp(60))
    // 名额制: 同屏活跃解码数按设备内存动态定级(ExoGate.INLINE_MAX 低端1/中端2/高端3);
    // 已满直接返回 null 走首帧缩略图渲染(renderUserContent 纯视频分支),
    // 不创建 ExoPlayer, 堵住大量视频消息同时 inflate 时全部 prepare 拉起硬解码打爆堆
    // (真机 09-19 00:08: 启动 8 秒连建 7 个 ExoPlayer 全硬解码, 堆 256MB 打满 native 崩溃)
    if (sBubblePlayers.size >= ExoGate.INLINE_MAX) return null
    // QQ 式滚动暂停: 滑动中不创建播放器, 走缩略图降级(vtb 分支); 滚动停止 notify 刷新后重建自动播放
    if (sScrolling) return null
    // 批量加载窗口: 切会话/重启全量重建提交后首帧布局完成前不创建播放器, 全部走缩略图,
    // 避免"大量视频行同一帧同步 inflate+prepare 硬解码"整屏闪烁卡顿(09-19 用户反馈首屏闪烁);
    // 布局稳定后由 buildRowsFromMessages 主动释放标志并对账补建, 静止首屏也能自动播放
    if (sBatchLoad) return null
    // 全局解码器硬上限(内嵌2 + 弹窗/抓帧1): 弹窗预览/抓帧占满时也拒绝创建, 不因绕过气泡名额堆积 OOM
    // gateToken: 本气泡视图的名额持有者令牌——创建/attach重建/回屏复用同一令牌, detach/终结让出;
    // ExoGate 持有者集合按令牌记账, 双还/双领幂等, 杜绝裸计数漂移导致的全局假满黑屏
    val gateToken = Any()
    if (!ExoGate.tryAcquire(gateToken)) return null
    lateinit var exo: ExoPlayer
    try {
        exo = ExoPlayer.Builder(this@videoLoopBubble).build()
        exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
        // 循环播放: 播放完一次自动重播(loop), 静音自动播放(与动图无声语义一致), 点击气泡进全屏弹窗
        exo.repeatMode = ExoPlayer.REPEAT_MODE_ALL
        exo.volume = 0f
        exo.prepare()
    } catch (e: Exception) {
        // lateinit 未初始化(建 ExoPlayer 即抛)时 exo.release() 抛 UninitializedPropertyAccessException, 一并吞掉
        try { exo.release() } catch (_: Exception) {}
        ExoGate.release(gateToken)
        return null
    }
    // 注册活跃表(入口已保证 size<2, 注册后最多 2 个, 无需再 while 限流)
    sBubblePlayers.remove(exo)
    sBubblePlayers.add(exo)
    // 修复多视频气泡画面串扰(下条竖屏画面"穿越"到上条横屏气泡): PlayerView 默认 surface_view
    // 独立合成层, 列表多实例 Z 序错乱互相穿透; 改用 XML 指定 surface_type=texture_view
    // (参与 View 树绘制), resize_mode=zoom 由 PlayerView 内部等比填满裁剪(无黑边, 统一 16:9 卡片)
    val pv = LayoutInflater.from(this).inflate(R.layout.video_bubble_view, null) as PlayerView
    pv.player = exo
    pv.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
    // 延时释放/统一终结: 创建或 detach 后 10s 未确认上屏即 killSelf, 防 ExoPlayer 实例堆积 OOM
    var releasePending = true   // 创建即武装看门狗(见 apply 尾部): 预取行可能从未上屏就被重绑
    var gateReleased = false   // 全局解码名额是否已让出: detach 立即让出, attach 认领, 防重复 release
    var exoReleased = false   // 超时释放标记: attach 回来时若已释放则重建播放器, 避免对已 release 实例 play 黑屏
    var dead = false   // 当前实例已终结(killSelf 收口过): detach 等后续回调直接跳过, 防双重归还名额
    val releaseHandler = Handler(Looper.getMainLooper())
    val frame = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(w, h).apply {
            topMargin = dp(Ui.SP2)
            gravity = if (isUser) Gravity.END else Gravity.START
        }
        // 圆角气泡: 背景套圆角 + clipToOutline 裁剪内嵌播放画面, 与图片/缩略图气泡圆角体系一致
        // 视频气泡悬浮模式始终不透明: 打 NO_FLOAT_TAG 让悬浮动画收集背景时跳过本帧
        background = rounded(dp(14), if (isUser) BUBBLE_USER else BUBBLE_AI)
        tag = NO_FLOAT_TAG
        clipToOutline = true
        addView(pv)
        // 点击整块进全屏弹窗预览(弹窗内同样循环播放)
        setOnClickListener { this@videoLoopBubble.openAttachmentPreview(listOf(file), 0) }

        // 视图降级: 播放器终结但视图仍在屏(被弹窗优先级让位踢掉/名额不足)时,
        // 换成缩略图卡片(无缓存则深色占位并触发后台取帧), 杜绝黑屏冻帧
        fun degradeToThumb() {
            val bmp = peekVideoThumb(f)
            if (bmp == null) decodeVideoThumbnailBg(f, resources.displayMetrics.density, this@videoLoopBubble)
            val iv = android.widget.ImageView(this@videoLoopBubble).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                if (bmp != null) setImageBitmap(bmp) else setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
            removeAllViews()
            addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        // 统一终结(实例+名额+视图三者一处收口): 看门狗超时/弹窗让位(killOldestBubblePlayer)
        // 都走这里; 此前外部踢人直接 victim.release()+ExoGate.release(), 被踢者自己的
        // detach 监听之后再 release 一次 → 名额双重归还, ExoGate 计数漂移后 MAX=3 形同虚设
        fun killSelf() {
            if (dead) return
            dead = true
            releasePending = false
            releaseHandler.removeCallbacksAndMessages(null)
            sBubbleKillHooks.remove(exo)
            sBubblePlayers.remove(exo)
            try { exo.release() } catch (_: Exception) {}
            // 摘掉已释放实例: 否则离屏未降级的空壳仍持死角播放器, 会被补播复核误判为"已在播"
            try { pv.player = null } catch (_: Exception) {}
            if (!gateReleased) { gateReleased = true; ExoGate.release(gateToken) }
            exoReleased = true
            if (isAttachedToWindow) degradeToThumb()   // 仍在屏: 降级防黑屏; 已离屏则等 attach 重建
        }

        val watchdog = Runnable { if (releasePending) killSelf() }

        // 生命周期: 创建/detach 后 10s 内 attach 回来取消看门狗继续播; 超时统一 killSelf 终结,
        // attach 回来走重建; 堵住"每气泡 new ExoPlayer 不释放"实例堆积 OOM(09-18 23:35 崩溃栈印证)
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                // 10s 内回来(含创建后首次上屏): 取消看门狗
                if (releasePending) {
                    releasePending = false
                    releaseHandler.removeCallbacksAndMessages(null)
                }
                if (exoReleased) {
                    // 实例已终结(超时/让位): 统一降级缩略图, 不在此抢名额重建——
                    // 补建统一由对账(reconcileVideoBubbles)按"可见性+配额"驱动, 根治离屏行抢名额打架;
                    // 关键: 绝不能留"空 PlayerView"在屏——对账复核会误判为已在播而永久跳过,
                    // 表现为视频黑屏, 只有切会话/重启才恢复(真机 09-19 02:50 复现)
                    degradeToThumb()
                    return@onViewAttachedToWindow
                } else {
                    // 回到可视(10s 内): 滚动/翻页 detach 时已立即让出全局解码名额,
                    // 此处重新认领; 认领失败(被其它行/弹窗抢走)则统一终结降级, 等补播
                    if (gateReleased) {
                        if (!ExoGate.tryAcquire(gateToken)) {
                            killSelf()
                            return@onViewAttachedToWindow
                        }
                        gateReleased = false
                    }
                    sBubblePlayers.remove(exo)
                    sBubblePlayers.add(exo)
                    sBubbleKillHooks[exo] = { killSelf() }   // detach 时已摘钩子, 回屏重新挂
                }
                // 滚动中保持暂停(松手统一恢复), 静止时直接续播
                if (!sScrolling) try { exo.play() } catch (_: Exception) {}
            }
            override fun onViewDetachedFromWindow(v: View) {
                if (dead) return   // 已终结: 名额/实例均已收口
                try { exo.pause() } catch (_: Exception) {}
                sBubblePlayers.remove(exo)   // 暂停即让出气泡名额
                sBubbleKillHooks.remove(exo)   // 钩子只挂"在屏"实例, 防离屏闭包滞留整棵视图
                // 立即让出全局解码名额(pause 后不再占用解码器), 否则滚动期 detach 的实例
                // 占着 ExoGate 直到 10s 超时才释放, 松手后新行 tryAcquire 失败 = "概率不播"
                if (!gateReleased) {
                    gateReleased = true
                    ExoGate.release(gateToken)
                }
                releasePending = true
                releaseHandler.postDelayed(watchdog, 10_000L)
            }
        })
        // 创建即武装看门狗 + 挂终结钩子: 预取(prefetch)绑定的行可能从未上屏就被重绑——
        // onBindViewHolder 的 removeAllViews 对从未 attach 过的视图不触发 onViewDetachedFromWindow,
        // 旧看门狗只挂在 detach 上永远不响 → 实例与名额永久泄漏(越滚越漏, 后续视频全灭)
        releasePending = true
        releaseHandler.postDelayed(watchdog, 10_000L)
        sBubbleKillHooks[exo] = { killSelf() }
    }
    return frame
}
