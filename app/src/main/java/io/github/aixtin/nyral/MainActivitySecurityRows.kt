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
internal fun MainActivity.buildSecurityRow(row: ChatRow.SecurityConfirm): View {
    val maxW = chatMaxW()
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
        background = Ui.rounded(0xFFFDF0F0.toInt(), 14, this@buildSecurityRow)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP1); bottomMargin = dp(Ui.SP1)
        }
    }
    // 头部: 红色三角警示 + 标题 + 状态徽标
    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    head.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_warn_triangle)
        setColorFilter(0xFFD32F2F.toInt())
        layoutParams = LinearLayout.LayoutParams(dp(Ui.SP4), dp(Ui.SP4)).apply { rightMargin = dp(Ui.SP2) }
    })
    head.addView(TextView(this).apply {
        text = row.title ?: getString(R.string.security_confirm_title)
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xFFD32F2F.toInt())
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    head.addView(securityStatusBadge(row.status))
    box.addView(head)
    // 工具名(tool_exec 壳显示工具; 泛化壳只展示结构化正文, 不喧宾夺主)
    if (row.template == "tool_exec") {
        box.addView(TextView(this).apply {
            text = getString(R.string.security_tool, row.tool)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF1A1A1A.toInt())
            setPadding(0, dp(Ui.SP2), 0, 0)
        })
    }
    // 参数摘要/结构化正文: 泛化壳优先展示 body(如 task_create 的任务概要+权限清单)
    val argText = when {
        row.template != "tool_exec" && !row.body.isNullOrBlank() -> row.body!!
        else -> (row.display ?: row.arg).trim().ifBlank { getString(R.string.sheet_no_args) }
    }
    box.addView(TextView(this).apply {
        text = if (argText.length > 600) argText.take(600) + "…" else argText
        textSize = 12f
        setTextColor(0xFF666666.toInt())
        maxLines = if (row.template == "tool_exec") 4 else 18
        setPadding(0, dp(2), 0, 0)
    })
    // 决策按钮(PENDING 才显示)
    if (row.status == "PENDING") {
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(Ui.SP3), 0, 0)
        }
        btnRow.addView(TextView(this).apply {
            text = row.rejectLabel.ifBlank { getString(R.string.req_reject) }
            textSize = 14f
            setTextColor(0xFFD32F2F.toInt())
            gravity = Gravity.CENTER
            background = Ui.rounded(0xFFFFE3E3.toInt(), 10, this@buildSecurityRow)
            setPadding(dp(Ui.SP4), dp(Ui.SP2), dp(Ui.SP4), dp(Ui.SP2))
            Ui.press(this)
            setOnClickListener { SecurityUi.decide(this@buildSecurityRow, row.requestId, false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(Ui.SP2)
        })
        btnRow.addView(TextView(this).apply {
            text = row.allowLabel.ifBlank { getString(R.string.req_allow) }
            textSize = 14f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            background = Ui.rounded(0xFF2E8B57.toInt(), 10, this@buildSecurityRow)
            setPadding(dp(Ui.SP4), dp(Ui.SP2), dp(Ui.SP4), dp(Ui.SP2))
            Ui.press(this)
            setOnClickListener { SecurityUi.decide(this@buildSecurityRow, row.requestId, true) }
        })
        box.addView(btnRow)
    }
    return box
}

/** 温和错误卡(2026-10-29): 流式出错不再红字直弹——软红圆角卡(图标+简述+详情)+重试按钮;
 *  重试复用最后一条用户消息重发 AI 轮次(不重复落库/不重复渲染用户气泡) */
internal fun MainActivity.buildErrorRow(row: ChatRow.Error): View {
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3), dp(Ui.SP3))
        background = Ui.rounded(Ui.DANGER_LIGHT, 14, this@buildErrorRow)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP1); bottomMargin = dp(Ui.SP1)
        }
    }
    box.addView(errorCardHead())
    // 两层文案(2026-11-08): 主文案说人话(怎么办), 原始报文收进折叠区按需查看
    if (row.msg.isNotBlank()) box.addView(errorCardMessage(row.msg))
    if (row.detail.isNotBlank()) addErrorDetailBlock(box, row.detail)
    box.addView(errorCardActions(row))
    return box
}

/** 错误卡标题行: 警示图标 + 固定标题 */
internal fun MainActivity.errorCardHead(): View {
    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    head.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_skull_error)
        // 吉祥物批次④: 彩色骷髅(白脸深X眼+青汗滴), 不再染警示红
        layoutParams = LinearLayout.LayoutParams(dp(Ui.SP4), dp(Ui.SP4)).apply { rightMargin = dp(Ui.SP2) }
    })
    head.addView(TextView(this).apply {
        text = getString(R.string.ma_error_card_title)
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
    })
    return head
}

/** 错误卡主文案(人话原因) */
internal fun MainActivity.errorCardMessage(msg: String): View = TextView(this).apply {
    text = msg
    textSize = 13f
    setTextColor(Ui.TEXT)
    maxWidth = chatMaxW() - dp(24)
    setPadding(0, dp(Ui.SP1), 0, 0)
}

/** 错误卡折叠区: 「查看详情」开关 + 等宽原始报文 */
internal fun MainActivity.addErrorDetailBlock(box: LinearLayout, detail: String) {
    val detailTv = TextView(this).apply {
        text = detail
        textSize = 11f
        typeface = Typeface.MONOSPACE
        setTextColor(0xFF777777.toInt())
        maxWidth = chatMaxW() - dp(24)
        setTextIsSelectable(true)
        setPadding(0, dp(Ui.SP1), 0, 0)
        visibility = View.GONE
    }
    val toggle = TextView(this).apply {
        text = getString(R.string.ma_error_detail_show)
        textSize = 12f
        setTextColor(Ui.PRIMARY)
        setPadding(0, dp(Ui.SP1), 0, 0)
        Ui.press(this)
        setOnClickListener {
            val show = detailTv.visibility != View.VISIBLE
            detailTv.visibility = if (show) View.VISIBLE else View.GONE
            text = getString(if (show) R.string.ma_error_detail_hide else R.string.ma_error_detail_show)
        }
    }
    box.addView(toggle)
    box.addView(detailTv)
}

/** 错误卡操作区(重试) */
internal fun MainActivity.errorCardActions(row: ChatRow.Error): View {
    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(Ui.SP2), 0, 0)
    }
    btnRow.addView(TextView(this).apply {
        text = getString(R.string.ma_error_retry)
        textSize = 13f
        setTextColor(android.graphics.Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        background = Ui.rounded(Ui.PRIMARY, 14, this@errorCardActions)
        setPadding(dp(Ui.SP4), dp(Ui.SP2), dp(Ui.SP4), dp(Ui.SP2))
        Ui.press(this)
        setOnClickListener {
            // 重试成功发起才摘卡; 未能发起(正忙/末条非用户消息)保留卡片
            if (chatFlow.retryLast()) chatAdapter.remove(row)
        }
    })
    return btnRow
}

/** AI 侧无头像行包装(聊天模式): 与普通 AI 气泡左缘对齐(头像40dp+间距8dp占位), Agent 模式直出 */
internal fun MainActivity.aiSideRowWrap(v: View): View {
    if (!ModeConfig.chatMode()) return v
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        gravity = Gravity.START or Gravity.TOP
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.START
        }
        addView(View(this@aiSideRowWrap).apply { layoutParams = LinearLayout.LayoutParams(dp(48), 0) })
        addView(v)
    }
}

internal fun MainActivity.securityStatusBadge(status: String): TextView = TextView(this).apply {
    val (txt, color, bg) = when (status) {
        "PENDING" -> Triple(getString(R.string.st_pending), 0xFFB26A00.toInt(), 0xFFFFF3D6.toInt())
        "ALLOWED" -> Triple(getString(R.string.st_allowed), 0xFF2E8B57.toInt(), 0xFFE3F2E5.toInt())
        "REJECTED" -> Triple(getString(R.string.st_rejected), 0xFFD32F2F.toInt(), 0xFFFFE3E3.toInt())
        "TIMEOUT" -> Triple(getString(R.string.st_timeout), 0xFFD32F2F.toInt(), 0xFFFFE3E3.toInt())
        else -> Triple(status, 0xFF666666.toInt(), 0xFFEEEEEE.toInt())
    }
    text = txt
    textSize = 11f
    setTextColor(color)
    setPadding(dp(Ui.SP2), dp(2), dp(Ui.SP2), dp(2))
    background = Ui.rounded(bg, 8, this@securityStatusBadge)
}

/** 安全确认队列同步(2026-10-04): 全量重建 SecurityConfirm 行(移除旧行, 按 FIFO 重建), 并控制微暗遮罩 */
internal fun MainActivity.syncSecurityRows(list: List<SecurityUi.PendingRequest>) {
    chatRows.removeAll { it is ChatRow.SecurityConfirm }
    list.forEach { req ->
        chatRows.add(ChatRow.SecurityConfirm(
            rowId = nextTempRowId(),
            requestId = req.requestId,
            tool = req.tool,
            arg = req.arg,
            display = req.display,
            status = req.status,
            risk = req.risk.name,
            template = req.template,
            title = req.title,
            body = req.body,
            allowLabel = req.allowLabel,
            rejectLabel = req.rejectLabel
        ))
    }
    // 2026-12-06 门禁改版: 确认动作移到底部滑出面板, 聊天流不再插确认卡(决策留痕统一走审计页)
    chatAdapter.submit(chatRows.toList())
    syncSecuritySheet(list)
}
