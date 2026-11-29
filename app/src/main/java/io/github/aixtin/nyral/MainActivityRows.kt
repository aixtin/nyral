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

/** 帧驱动打字机回调接口与全局打字机中心已抽离至 Typewriter.kt */

// 行形态稳定且创建成本高的纯文本类行进入形态池：滚出滚回复用同一 View 树，bind 只 setText
internal fun MainActivity.chatRowPoolType(row: ChatRow): Int = when (row) {
    is ChatRow.User -> if (isPoolableUserText(row.content)) ChatAdapter.PT_USER_TEXT else ChatAdapter.PT_NONE
    is ChatRow.Sys -> ChatAdapter.PT_SYS
    is ChatRow.TimeTag -> ChatAdapter.PT_NONE   // 胶囊容器形态, 不入池(池化 bind 只认 TextView)
    is ChatRow.Welcome -> ChatAdapter.PT_WELCOME
    is ChatRow.AiRich -> ChatAdapter.PT_AI_RICH
    is ChatRow.SecurityConfirm -> ChatAdapter.PT_NONE
    is ChatRow.Error -> ChatAdapter.PT_NONE   // 含重试点击监听, 不入池
    else -> ChatAdapter.PT_NONE
}

// 保守等价 bubble() 富媒体分支：含富媒体标记一律不池化（维持原重建路径），纯文本才池化
internal fun MainActivity.isPoolableUserText(content: String): Boolean =
    !content.contains("[视频:") && !content.contains("[图片]") &&
        !content.contains("[音频]") && !content.contains("[文件:")


// ===== Discord 行式布局(D2, 2026-11-29): 消息头与连续消息分组 =====
internal const val MSG_HEADER_TAG = "nyral_msg_header"

/** 是否为连续消息组首条: 上一行为时间标签或另一发送者时开新组 */
internal fun MainActivity.chatGroupStart(row: ChatRow): Boolean {
    val idx = chatRows.indexOfFirst { it.id == row.id }
    if (idx <= 0) return true
    return when (chatRows[idx - 1]) {
        is ChatRow.TimeTag -> true
        is ChatRow.User -> row !is ChatRow.User
        is ChatRow.AiRich -> row !is ChatRow.AiRich
        else -> true
    }
}

/** Discord 消息头: 发送者名 + 时间, 聊天模式缩进头像列右侧与正文对齐 */
internal fun MainActivity.chatMsgHeader(row: ChatRow): View {
    val isUser = row is ChatRow.User
    val ts = when (row) {
        is ChatRow.User -> row.ts
        is ChatRow.AiRich -> row.ts
        else -> 0L
    }
    val name = if (isUser) UserConfig.userName().ifBlank { "我" } else "Nyral"
    return LinearLayout(this).apply {
        tag = MSG_HEADER_TAG
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = if (ModeConfig.chatMode()) dp(48) else 0   // 头像40+间距8, 与正文列对齐
            topMargin = dp(Ui.SP2)
        }
        addView(TextView(this@chatMsgHeader).apply {
            text = name
            textSize = 14.5f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (isUser) Ui.TEXT else Ui.PRIMARY)
        })
        addView(TextView(this@chatMsgHeader).apply {
            text = if (ts > 0L) "  " + formatTimeTag(ts) else ""
            textSize = 11f
            setTextColor(Ui.SUB)
        })
    }
}

// 池化命中时的原地内容更新（View 树不复建，只刷新数据）
// 注意：User/Ai 行 buildRowView 返回 chatWrap 容器（含头像布局），气泡本身打了
// POOLED_BUBBLE_TAG 标记，这里 findViewWithTag 穿透容器定位 TextView 再更新
internal fun MainActivity.bindPooledView(v: View, row: ChatRow) {
    when (row) {
        is ChatRow.User -> {
            val b = v.findViewWithTag<View>(POOLED_BUBBLE_TAG)
            if (b is TextView) {
                b.text = renderUserContent(row.content)
                // D2: 行式左对齐, 宽度始终自适应(maxWidth 封顶)
                (b.layoutParams as? LinearLayout.LayoutParams)?.width = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            // D2: 消息头随行刷新(名字/时间/分组可见性)
            v.findViewWithTag<View>(MSG_HEADER_TAG)?.let { h ->
                val show = chatGroupStart(row)
                h.visibility = if (show) View.VISIBLE else View.GONE
                if (show && h is ViewGroup && h.childCount > 1) {
                    (h.getChildAt(0) as? TextView)?.text = UserConfig.userName().ifBlank { "我" }
                    (h.getChildAt(1) as? TextView)?.text = if (row.ts > 0L) "  " + formatTimeTag(row.ts) else ""
                }
            }
        }
        is ChatRow.Sys -> if (v is TextView) v.text = row.text
        is ChatRow.TimeTag -> if (v is TextView) v.text = row.text
        is ChatRow.AiRich -> if (v is LinearLayout) bindAiRichPooled(v, row)
        else -> {}
    }
}

// ===== 安全确认气泡行(2026-10-04): 红色警示头 + 工具/参数摘要 + ✔/✘ 决策按钮 =====

internal fun MainActivity.buildRowView(row: ChatRow): View = when (row) {
    is ChatRow.User -> {
        val wrap = chatWrap(bubble(row.content, isUser = true).also { it.tag = POOLED_BUBBLE_TAG }, true)
        // D2: Discord 行式——外层纵向容器承载消息头(池化形态统一, bind 时切换可见性/内容)
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(chatMsgHeader(row))
            addView(wrap)
        }
    }
    is ChatRow.AiRich -> aiBubbleWithThinking(row.thinking, row.content, row.tools, row.timeline, row.rendered, { spanned -> writeBackRendered(row.id, spanned) }, row.id) // RECALLSRC_FIX
    is ChatRow.Sys -> TextView(this).apply {
        text = row.text
        textSize = 12f
        setTextColor(SYS_TEXT)
        gravity = Gravity.CENTER
        setPadding(0, dp(Ui.SP2), 0, dp(Ui.SP2))
    }
    is ChatRow.SecurityConfirm -> aiSideRowWrap(buildSecurityRow(row))
    is ChatRow.Error -> aiSideRowWrap(buildErrorRow(row))
    is ChatRow.Welcome -> welcomeCardView()
    is ChatRow.TimeTag -> LinearLayout(this).apply {
        // 日期分组胶囊(10-30): 居中浅底小胶囊, 与气泡区分又不抢眼; 不再是一条孤零零的灰字
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP1))
        addView(TextView(this@buildRowView).apply {
            text = row.text
            textSize = 10.5f
            setTextColor(SYS_TEXT)
            letterSpacing = 0.03f
            background = rounded(dp(9), Ui.INPUT_BG)
            setPadding(dp(Ui.SP3), dp(Ui.SP1), dp(Ui.SP3), dp(Ui.SP1))
        })
    }
    is ChatRow.Streaming -> row.bubbleBox ?: View(this)
}
