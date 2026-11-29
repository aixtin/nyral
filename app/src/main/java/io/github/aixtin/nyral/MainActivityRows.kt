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
    is ChatRow.Ai -> if (!row.content.contains("att://"))
        ChatAdapter.PT_AI_TEXT else ChatAdapter.PT_NONE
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

// 池化命中时的原地内容更新（View 树不复建，只刷新数据）
// 注意：User/Ai 行 buildRowView 返回 chatWrap 容器（含头像布局），气泡本身打了
// POOLED_BUBBLE_TAG 标记，这里 findViewWithTag 穿透容器定位 TextView 再更新
internal fun MainActivity.bindPooledView(v: View, row: ChatRow) {
    when (row) {
        is ChatRow.User -> {
            val b = v.findViewWithTag<View>(POOLED_BUBBLE_TAG)
            if (b is TextView) {
                b.text = renderUserContent(row.content)
                val userMaxW = if (ModeConfig.chatMode()) chatMaxW()
                else (chatMaxW() - dp(24)).coerceAtLeast(dp(120))
                (b.layoutParams as? LinearLayout.LayoutParams)?.width =
                    if (row.content.length > 60) userMaxW else ViewGroup.LayoutParams.WRAP_CONTENT
            }
        }
        is ChatRow.Ai -> {
            val b = v.findViewWithTag<View>(POOLED_BUBBLE_TAG)
            if (b is TextView) {
                if (ModeConfig.chatPlainText()) b.setChatPlainText(row.content.trim())
                else setMarkdownCached(b, ModeConfig.stripChatProtocolPrefix(row.content.trim()), row.rendered, writeback = { spanned -> writeBackRendered(row.id, spanned) })
            }
        }
        is ChatRow.Sys -> if (v is TextView) v.text = row.text
        is ChatRow.TimeTag -> if (v is TextView) v.text = row.text
        is ChatRow.AiRich -> if (v is LinearLayout) bindAiRichPooled(v, row)
        else -> {}
    }
}

// ===== 安全确认气泡行(2026-10-04): 红色警示头 + 工具/参数摘要 + ✔/✘ 决策按钮 =====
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
        text = row.title ?: "安全确认"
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
            text = "工具: ${row.tool}"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF1A1A1A.toInt())
            setPadding(0, dp(Ui.SP2), 0, 0)
        })
    }
    // 参数摘要/结构化正文: 泛化壳优先展示 body(如 task_create 的任务概要+权限清单)
    val argText = when {
        row.template != "tool_exec" && !row.body.isNullOrBlank() -> row.body!!
        else -> (row.display ?: row.arg).trim().ifBlank { "(无参数)" }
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
            text = row.rejectLabel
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
            text = row.allowLabel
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
        setImageResource(R.drawable.ic_warn_triangle)
        setColorFilter(Ui.DANGER)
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
        "PENDING" -> Triple("待确认", 0xFFB26A00.toInt(), 0xFFFFF3D6.toInt())
        "ALLOWED" -> Triple("已允许", 0xFF2E8B57.toInt(), 0xFFE3F2E5.toInt())
        "REJECTED" -> Triple("已拒绝", 0xFFD32F2F.toInt(), 0xFFFFE3E3.toInt())
        "TIMEOUT" -> Triple("超时拒绝", 0xFFD32F2F.toInt(), 0xFFFFE3E3.toInt())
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
    if (chatRows.isNotEmpty()) chatAdapter.submit(chatRows.toList())
    securityDimOrNull()?.visibility = if (list.any { it.status == "PENDING" }) View.VISIBLE else View.GONE
    if (list.isNotEmpty()) scrollToBottom()
}

internal fun MainActivity.buildRowView(row: ChatRow): View = when (row) {
    is ChatRow.User -> chatWrap(bubble(row.content, isUser = true).also { it.tag = POOLED_BUBBLE_TAG }, true)
    is ChatRow.Ai -> chatWrap(bubble(row.content, isUser = false, rendered = row.rendered, writeback = { spanned -> writeBackRendered(row.id, spanned) }).also { it.tag = POOLED_BUBBLE_TAG }, false)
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

/** 按当前 messages 重建 chatRows 并整体提交给 RecyclerView(会话打开/头像刷新/窗口外回退共用) */
internal fun MainActivity.buildRowsFromMessages(onCommitted: (() -> Unit)? = null) {
    chatRows.clear()
    var lastTs = 0L
    var msgIdx = 0
    var mi = -1
    for (m in messages) {
        mi++
        // 2026-11-06: 草稿条与屏上 Streaming 行同源, 同时渲染会出现两遍; 有流式行时跳过草稿条
        if (mi == streamDraftIndex && session.streamingRow != null) { msgIdx++; continue }
        // 阶段4 sanitizeMessages: 丢弃全空消息(防 DB 残留空白行污染界面)
        if (m.content.isBlank() && m.thinking.isBlank() && m.tools.isBlank()) { msgIdx++; continue }
        // 阶段4 时间标签: 首条消息或距上条消息 >=30 分钟时插入分组标签(纯展示层, 不动数据);
        // rowId 用消息时间戳 ms, 与运行期 appendUser 公式一致, 重建后 DiffUtil 视为同一行不闪跳
        if (lastTs == 0L || m.ts - lastTs >= TIME_TAG_GAP) {
            chatRows.add(ChatRow.TimeTag(m.ts, formatTimeTag(m.ts)))
        }
        lastTs = m.ts
        // 稳定 id: 与运行期 appendUser 的 sessionBaseSeq+messages.size 公式一致,
        // 重建后 DiffUtil 视为同一行(仅内容变化), 不再"删除+新增"导致滚动闪跳
        chatRows.add(
            when {
                m.role == "user" -> ChatRow.User(sessionBaseSeq + msgIdx.toLong(), m.content)
                m.thinking.isNotBlank() || m.tools.isNotBlank() || m.timeline.isNotBlank() ->
                    ChatRow.AiRich(sessionBaseSeq + msgIdx.toLong(), m.thinking, m.content, m.tools, m.timeline, m.rendered)
                else -> if (containsTableSyntax(ModeConfig.stripChatProtocolPrefix(m.content)))
                    // 方案B(2026-10-01): 无 thinking/tools 的纯正文消息若含表格, 路由到 AiRich 走块化渲染
                    ChatRow.AiRich(sessionBaseSeq + msgIdx.toLong(), "", m.content, "", "", m.rendered)
                else ChatRow.Ai(sessionBaseSeq + msgIdx.toLong(), m.content, m.rendered)
            })
        msgIdx++
    }
    // 阶段2 兜底: 全量重建(窗口外回退/配置变更/返回前台)时追加流式行到末尾不丢失气泡盒;
    // 2026-11-06: 条件由 aiBusy 放宽为 streamingRow != null —— 重建瞬间 aiBusy 可能已被
    // 其他路径归还, 旧条件会让流式行整条消失; 收尾时 detachStreaming() 已置 null, 不会产生僵尸行
    session.streamingRow?.let { if (it !in chatRows) chatRows.add(it) }
    chatAdapter.submit(chatRows.toList()) {
        onCommitted?.invoke()
        // 批量加载窗口: 全量重建提交后置窗口, 首帧布局(bind)期间抑制内嵌播放器创建,
        // 全部走缩略图, 避免"大量视频行同一帧同步 inflate+prepare 硬解码"整屏闪烁卡顿;
        // 布局完成(再等一帧)后释放窗口并主动对账补建, 静止首屏也能自动播放
        sBatchLoad = true
        chatRec.post {          // 帧1: diff 提交后的首帧布局+bind(窗口仍生效, 不建播放器)
            chatRec.post {      // 帧2: 布局完成, 释放窗口并补建一次
                sBatchLoad = false
                reconcileVideoBubbles(chatRec)
                            // 兜底(2026-09-20): 帧2 对账时 RV 锚点/ViewHolder 可能未就绪(scrollToPosition
                // 锚点在下一布局帧才生效), 尾部最新两条可能不在可见范围而漏补建; 延迟再对账一次
                // 覆盖, 幂等安全: 已播放行走续播不重复重建, 无变化则空跑
                chatRec.postDelayed({
                    if (sScrolling) return@postDelayed
                    reconcileVideoBubbles(chatRec)
                                }, 300)
            }
        }
    }
}

/** 运行期新行临时 id: 负数递减, 与 DB 全局 seq(历史行 id=sessionBaseSeq+i)不冲突 */
internal var tempRowSeq = 0L
internal fun MainActivity.nextTempRowId(): Long { tempRowSeq--; return tempRowSeq }

/** 阶段4 时间标签分组阈值: 消息间隔 >=30 分钟视为新时间段, 插入时间标签 */
internal val TIME_TAG_GAP = 30L * 60L * 1000L

/** 阶段4 时间标签文案: 当天只显 HH:mm, 跨天补日期 */
internal fun MainActivity.formatTimeTag(ts: Long): String {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val now = java.util.Calendar.getInstance()
    val sameDay = c.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) && c.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(ts)
    if (sameDay) return "今天 " + hm
    val yesterday = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -1) }
    val isYesterday = c.get(java.util.Calendar.YEAR) == yesterday.get(java.util.Calendar.YEAR) &&
        c.get(java.util.Calendar.DAY_OF_YEAR) == yesterday.get(java.util.Calendar.DAY_OF_YEAR)
    if (isYesterday) return "昨天 " + hm
    return java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(ts)
}
