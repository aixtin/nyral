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
/** 用户气泡渲染: [图片](att://file) 直接内嵌缩略图(点击打开原图); 其他附件保持蓝色链接, 其余文本原样 */
internal fun MainActivity.renderUserContent(content: String): CharSequence {
    // 媒体卡片(span)可用宽: 须落在行容器内容宽内(chatRec 左右各 12dp padding)。
    // Agent 模式 chatMaxW()=全屏宽, 直接用作 span 宽会比 TextView 实际可测宽(屏宽-24dp)大 24dp,
    // 图片/视频缩略图右缘被 TextView 裁成直角(内嵌播放器路径则用显式宽, 越出方向相反在左侧)
    val mediaW = if (ModeConfig.chatMode()) chatMaxW() else (chatMaxW() - dp(24)).coerceAtLeast(dp(120))
    val sb = SpannableStringBuilder(content)
    try {
        val re = Regex("\\[(.+?)\\]\\(att://([^)]+)\\)")
        // 同一条消息的全部附件(保持原文顺序), 供点击后 App 内弹窗预览/左右滑动切换
        val allFiles = re.findAll(content).map { it.groupValues[2] }.toList()
        // 倒序遍历: 文件卡片/音频分支会 sb.replace 改变长度, 正序会让后续附件的 start/end(基于原始 content)失效错乱
        val matches = re.findAll(content).toList()
        for (m in matches.asReversed()) {
            val mark = m.groupValues[1]          // 占位标记文本, 如 [音频] / [文件:xxx.pdf]
            val file = m.groupValues[2]
            val start = m.range.first
            val end = m.range.last + 1
            val f = AttachmentStore.fileOf(this, file)
            val mime = if (f != null) AttachmentStore.mimeOf(this, file) else ""
            val bmp = if (f != null && mime.startsWith("image/"))
                decodeAttachmentBitmap(f, resources.displayMetrics.density) else null
            // 视频: 取首帧缩略图(纯帧, 不带三角), 像图片一样内嵌气泡; 取帧失败回退文件卡片。
            // 后台版: 只查缓存, 未命中入后台线程 MMR 解码+回调刷新——此前主线程同步取帧
            // 20~100ms/个, 滚动绑定路径掉帧(09-19 用户反馈"卡顿依旧"主因之二)
            val vtb = if (f != null && mime.startsWith("video/"))
                decodeVideoThumbnailBg(f, resources.displayMetrics.density, this) else null
            if (mark.startsWith("表情:") && f != null) {
                // 表情库项混合场景(表情与文字同一条气泡, 极少): 微信式 96dp 小图内嵌
                val es = dp(96)
                if (mime.startsWith("video/") || file.lowercase().endsWith(".mp4")) {
                    val eBmp = peekVideoThumb(f)
                    if (eBmp == null) decodeVideoThumbnailBg(f, resources.displayMetrics.density, this@renderUserContent)
                    if (eBmp != null) {
                        val d = BitmapDrawable(resources, roundedBitmap(centerCropBitmap(eBmp, es, es), 0))
                        d.setBounds(0, 0, es, es)
                        sb.setSpan(BubbleImageSpan(d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(object : ClickableSpan() {
                            override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                } else {
                    val eBmp = try { decodeAttachmentBitmap(f, resources.displayMetrics.density) } catch (e: Exception) { null }
                    if (eBmp != null) {
                        val d = BitmapDrawable(resources, roundedBitmap(centerCropBitmap(eBmp, es, es), 0))
                        d.setBounds(0, 0, es, es)
                        sb.setSpan(BubbleImageSpan(d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(object : ClickableSpan() {
                            override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            } else if (bmp != null) {
                // 图片: 等比缩放到气泡可用宽内再圆角化, 替换为缩略图, 同时保留点击打开原图。
                // 修超宽大图(如 4096x2304)采样后仍 > 气泡可用宽时, span 按原宽绘制右侧被
                // TextView maxWidth 直切 -> 右上/右下圆角整块丢失; 先缩到 <= 可用宽杜绝裁剪
                val imgTw = mediaW
                val sc = (imgTw.toFloat() / bmp.width).coerceAtMost(1f)
                val dw = (bmp.width * sc).toInt().coerceAtLeast(1)
                val dh = (bmp.height * sc).toInt().coerceAtLeast(1)
                val src = if (dw == bmp.width && dh == bmp.height) bmp.copy(Bitmap.Config.ARGB_8888, true)
                          else Bitmap.createScaledBitmap(bmp, dw, dh, true)
                val rb = roundedBitmap(src, dp(14))
                val d = BitmapDrawable(resources, rb)
                d.setBounds(0, 0, rb.width, rb.height)
                sb.setSpan(BubbleImageSpan(d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (vtb != null) {
                // 视频: 首帧缩略图(带播放三角) 像图片一样内嵌气泡, 点击进入 App 内视频预览
                // 统一 16:9 全宽卡片(与 videoLoopBubble 内嵌播放器同尺寸策略): 名额满/大视频降级路径
                // 若按 200dp 自然尺寸渲染, 竖屏视频会变成窄条小气泡(用户 09-19 反馈), 故 center-crop 到全宽卡片
                val tw = mediaW
                val th = (tw * 9 / 16).coerceAtMost(dp(340)).coerceAtLeast(dp(60))
                // 纯画面卡片, 不叠加播放三角(用户 09-19 反馈"播放按钮能不能去掉"):
                // 内嵌播放器本就无按钮, 缩略图保持一致观感, 点击气泡进全屏预览
                val rb = roundedBitmap(centerCropBitmap(vtb, tw, th), dp(14))
                val d = BitmapDrawable(resources, rb)
                d.setBounds(0, 0, rb.width, rb.height)
                sb.setSpan(BubbleImageSpan(d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (f != null && mime.startsWith("video/") && isThumbPending(file)) {
                // 取帧进行中: 先渲染 16:9 深色占位(与缩略图同尺寸同圆角), 避免"文件卡片(矮)→16:9缩略图"
                // 整行高度突变导致 重启/切会话/积压消息涌入 时整屏反复跳动闪烁(09-19 用户反馈首屏闪烁);
                // 取帧完成回调重建文本时只换画面不跳高度, 视觉平滑无闪烁
                val tw = mediaW
                val th = (tw * 9 / 16).coerceAtMost(dp(340)).coerceAtLeast(dp(60))
                val ph = android.graphics.Bitmap.createBitmap(tw, th, android.graphics.Bitmap.Config.ARGB_8888)
                ph.eraseColor(0xFF101318.toInt())
                val rb = roundedBitmap(ph, dp(14))
                if (rb !== ph) ph.recycle()
                val d = BitmapDrawable(resources, rb)
                d.setBounds(0, 0, rb.width, rb.height)
                sb.setSpan(BubbleImageSpan(d), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (f != null && mark == "音频") {
                // 仅本地录音(语音气泡): 播放/暂停按钮 + 时长, 点击切换; 状态由全局 playingFileName 决定
                val durMs = audioDurationMs(f)
                val playing = file == playingFileName && audioPlayer?.isPlaying == true
                val icon = "\uFFFC"
                val wave = "\uFFFC"
                val label = "$icon  $wave  ${fmtDuration(durMs)}  "
                sb.replace(start, end, label)
                val s2 = start
                val e2 = start + label.length
                sb.setSpan(PlayPauseIconSpan(dp(22), playing), s2, s2 + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(WaveSpan(waveState, playing, resources.displayMetrics.density), s2 + 3, s2 + 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // 整段点击切换播放/暂停 (由 bubble 的 setOnClickListener 处理, 不用 ClickableSpan)
            } else {
                // 文件/视频/上传音频: 渲染为文件卡片 = 类型角标 + 文件名, 整段点击打开附件
                var disp = mark.removePrefix("文件:").removePrefix("视频:")
                    .ifBlank { file }
                // 超出参考文件名宽度时, 手动中间省略(保留开头与扩展名后缀), 气泡保持自适应
                val fp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 15f * resources.displayMetrics.scaledDensity
                }
                val nameMaxW = fileCardNameMaxWidth(resources.displayMetrics.scaledDensity)
                if (fp.measureText(disp) > nameMaxW.toFloat()) {
                    disp = TextUtils.ellipsize(disp, fp, nameMaxW.toFloat(), TextUtils.TruncateAt.MIDDLE).toString()
                }
                val badge = badgeOf(mime, file)
                val replace = "\uFFFC  $disp"
                sb.replace(start, end, replace)
                sb.setSpan(BadgeSpan(badge, resources.displayMetrics.density), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { this@renderUserContent.openAttachmentPreview(allFiles, allFiles.indexOf(file)) }
                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.isUnderlineText = false
                        ds.color = BUBBLE_USER_TEXT
                    }
                }, start, start + replace.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    } catch (e: Exception) {
        // 渲染失败退化为纯文本
    }
    return sb
}

/** 视频缩略图 center-crop 到目标卡片尺寸(全宽 16:9 语义, ZOOM 等比填满裁掉溢出) */
internal fun MainActivity.centerCropBitmap(src: android.graphics.Bitmap, tw: Int, th: Int): android.graphics.Bitmap {
    val sw = src.width.toFloat()
    val sh = src.height.toFloat()
    val scale = maxOf(tw / sw, th / sh)
    val m = android.graphics.Matrix()
    m.postScale(scale, scale)
    val tmp = android.graphics.Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    val x = ((tmp.width - tw) / 2f).toInt().coerceAtLeast(0)
    val y = ((tmp.height - th) / 2f).toInt().coerceAtLeast(0)
    val out = android.graphics.Bitmap.createBitmap(tmp, x, y, tw, th)
    if (tmp !== src) tmp.recycle()
    return out
}
