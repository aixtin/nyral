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
import io.github.aixtin.nyral.render.MarkdownContentRenderer
import io.noties.markwon.SpanFactory
import io.noties.markwon.RenderProps
import io.noties.markwon.MarkwonConfiguration
import org.commonmark.node.Code
import android.text.style.TypefaceSpan
internal fun MainActivity.aiBubbleWithThinking(thinking: String, content: String, toolsJson: String = "", timelineJson: String = "", rendered: String = "", writeback: ((Spanned) -> Unit)? = null, rowSeq: Long = -1L): LinearLayout { // RECALLSRC_FIX
    val container = LinearLayout(this@aiBubbleWithThinking).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false   // 气泡阴影不被容器裁剪
        // Agent 模式不要头像(仅聊天模式并排头像); 聊天模式头像由 chatWrap 负责
        // 独立气泡容器: 不包裹大气泡背景, 思考/工具/正文各自成气泡, 与流式 attach() 一致
        layoutParams = LinearLayout.LayoutParams(
            // 青春版同款(2026-12-02 宽度修复): Agent 模式固定满宽, 与流式盒一致,
            // 思考/工具行不再被短文本带窄; 聊天模式维持 WRAP_CONTENT(头像走廊)
            if (ModeConfig.chatMode()) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            width = if (ModeConfig.chatMode()) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT
            gravity = Gravity.START
            topMargin = dp(Ui.SP2)
        }
    }
    fillAiRich(container, thinking, content, toolsJson, timelineJson, rendered, writeback, rowSeq) // RECALLSRC_FIX
    return container
}

/** AiRich 行池化绑定（09-28 第二波）：复用外层容器 View 树，先回收旧子树再原地填充 */
internal fun MainActivity.bindAiRichPooled(container: LinearLayout, row: ChatRow.AiRich) {
    recycleAiRichChildren(container)
    fillAiRich(container, row.thinking, row.content, row.tools, row.timeline, row.rendered, null, row.id) // RECALLSRC_V1

}

/** 回收 AiRich 容器子树：chatWrap 容器/分片 TextView/AI 头像各自入池，保证下次 bind 干净复用 */
internal fun MainActivity.recycleAiRichChildren(container: LinearLayout) {
    while (container.childCount > 0) {
        val child = container.getChildAt(0)
        container.removeViewAt(0)
        if (child.tag == MSG_HEADER_TAG) continue   // D2: 消息头不池化, 直接丢弃
        if (child is LinearLayout && child.orientation == LinearLayout.HORIZONTAL) {
            // chatWrap(AI 侧): [头像, content]; content 可能是分片 TextView 或状态行 col
            for (i in 0 until child.childCount) {
                val c = child.getChildAt(i)
                if (i == 0 && c is TextView) {
                    aiAvatarPool.add(c)
                } else if (c is TextView) {
                    c.text = ""   // 清占位, 防池化行复用残留文本
                    c.minimumHeight = 0   // 09-28: 清等高占位固定高度残留, 防池化行复用高度异常
                    c.setTag(MainActivity.KEY_RENDER_MD, null)   // 09-28 第五波: 清幂等 tag——text 已清空而 tag 残留时,
                    // 同内容行滚回复用会命中 bind 幂等(tag==md)跳过渲染, 上屏空白气泡(只剩思考气泡)
                    c.setOnLongClickListener(null)
                    aiRichSegPool.add(c)
                } else if (c is LinearLayout) {
                    c.removeAllViews()   // 状态行 col: 整体丢弃(行数少, 不池化)
                }
            }
            child.removeAllViews()
            aiRichWrapPool.add(child)
        } else if (child is LinearLayout) {
            child.removeAllViews()
        }
    }
}

/** AiRich 容器原地填充（原 aiBubbleWithThinking apply 体）：分片 TextView/AI 头像/chatWrap 从池取用 */
internal fun MainActivity.fillAiRich(container: LinearLayout, thinking: String, content: String, toolsJson: String, timelineJson: String, rendered: String = "", writeback: ((Spanned) -> Unit)? = null, rowSeq: Long = -1L) { // RECALLSRC_V1
    // D2(2026-11-29): Discord 消息头——连续消息组首条显示 名字+时间
    (chatRows.firstOrNull { it.id == rowSeq } as? ChatRow.AiRich)?.let { hdrRow ->
        if (chatGroupStart(hdrRow)) container.addView(chatMsgHeader(hdrRow))
    }
    // 正文独立气泡(浅色背景, 不折叠), 与流式 appendContent 一致; 阶段2 分片: 超长正文按段落切多段渲染
    // 方案B(2026-10-01): 含表格的消息走块化(render/TableSegmentView), 不再走 markwon span 表格
    /** 历史正文 TextView 池化获取(含池复用清理) */
    fun obtainSegTv(): TextView = aiRichSegPool.removeLastOrNull() ?: TextView(this@fillAiRich).apply {
        textSize = 15f
        setLineSpacing(dp(3).toFloat(), 1f)
        includeFontPadding = false
        setTextColor(BUBBLE_AI_TEXT)
        setPadding(0, dp(10), 0, dp(Ui.SP2))   // D31c: 文本段顶 10dp 对齐头像字心(topMargin 被 chatWrap 覆盖)
        maxWidth = chatMaxW()
        background = null
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(Ui.SP2)
            bottomMargin = dp(Ui.SP1)
        }
    }
    fun obtainSegCore(renderContent: String, rawSeg: String): View {
        val col = LinearLayout(this@fillAiRich).apply {
            orientation = LinearLayout.VERTICAL
            background = null
            // D31c: 与流式一致, 对齐量挂 paddingTop(文本段 10dp/产物卡段 8dp); topMargin 只影响行距
            setPadding(0, dp(if (renderContent.contains("\uD83D\uDCE6 产物")) 6 else 10), 0, dp(Ui.SP2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(if (renderContent.contains("\uD83D\uDCE6 产物")) 10 else 8)
                bottomMargin = dp(Ui.SP1)
            }
        }
        val core = renderCore()
        for (s in core.segments(renderContent)) {
            col.addView(core.renderSegment(this@fillAiRich, s, renderContent, false))
        }
        // 长按弹原文本(与块化路径一致)
        val longClick = View.OnLongClickListener {
            if (activeAiHolder?.hasActiveTypewriter() == true) return@OnLongClickListener false
            val _key = if (rowSeq >= 0) rowSeq - sessionBaseSeq else messages.size.toLong() - 1 // RECALLSRC_FIX
            val _rsDbg = if (rowSeq < 0 && activeRecallSrcSeq != _key) null else recallSourceBySeq[_key]
            LogStore.i(LogStore.MEM, "[recallsrc] get seq=" + rowSeq + " key=" + _key + " hit=" + (_rsDbg != null) + " keys=" + recallSourceBySeq.keys.toString()) // RECALLSRC_DBG
            openRawText(rawSeg, _rsDbg)
            true
        }
        col.setOnLongClickListener(longClick)
        col.isLongClickable = true
        for (i in 0 until col.childCount) {
            col.getChildAt(i).setOnLongClickListener(longClick)
            col.getChildAt(i).isLongClickable = true
        }
        return col
    }

    fun obtainSeg(seg: String, segRendered: String = "", segWriteback: ((Spanned) -> Unit)? = null): View? {
        val renderContent = ModeConfig.stripChatProtocolPrefix(seg)
        if (renderContent.isBlank()) return null   // 空气泡兜底(09-25): 纯协议前缀段不建视图
        if (ModeConfig.chatPlainText()) {
            val tv = obtainSegTv()
            tv.setChatPlainText(renderContent)
            makeCopyable(tv) { seg }
            return tv
        }
        // 第四批: 新渲染核心统一所有富文本段——文本段 Markwon 原地渲染 + 表格独立横滑;
        // att:// 卡与产物卡描边由 TextSegmentView 挂 ArtifactCardBorderSpan 保留
        return obtainSegCore(renderContent, seg)
    }

    fun obtainChatWrap(content: View): View {
        if (!ModeConfig.chatMode()) return content
        val row = aiRichWrapPool.removeLastOrNull() ?: LinearLayout(this@fillAiRich).apply {
            orientation = LinearLayout.HORIZONTAL
            // 禁用 baseline 对齐: 气泡与头像均为 TextView, 默认会按文字基线对齐,
            // 导致无文本头像被下推, 短气泡时头像底部超出行边界被裁剪(下边缺角)
            isBaselineAligned = false
            gravity = Gravity.START or Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.START
                topMargin = dp(Ui.SP2)
                bottomMargin = 0
            }
        }
        row.removeAllViews()
        val pooled = aiAvatarPool.removeLastOrNull()
        if (pooled != null) Log.d("AVFIX", "aiAvatar POOL reuse stamp=" + AvatarConfig.avatarStamp())
        val avatar = pooled?.also { bindAvatar(it as TextView, isAi = true) } ?: aiAvatar()
        row.addView(avatar, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            rightMargin = dp(Ui.SP2)
        })
        row.addView(content, LinearLayout.LayoutParams(
            // 保留内容自身宽度(聊天模式下内容列=chatMaxW 走廊宽, 不能被 WRAP_CONTENT 覆盖)
            content.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }
    val contentSegs = splitLongContent(content)
    // 内联呈现(2026-12-01): 整条回复一个头像——思考行/工具行/正文段按真实顺序竖排在同一列,
    // 列整体包进单个 chatWrap; 每行点击原地展开单事件抽屉(限高 200dp 内部滚动)
    val events = statusEventsOf(timelineJson, thinking, toolsJson)
    // 正文独立段: 按 timeline content 事件精确还原交错顺序(新格式), 旧格式回退全部分片
    val timeline = parseTimeline(timelineJson)
    // rendered 快照只读直出(写回链路 2026-12-02 已下线), 仅适用"单段渲染"(timeline content 事件<=1 条 且 content 未分段);
    // 多段时整条 rendered 的 span 区间与单段文本不匹配, 强制走现场渲染(与现状一致, 防纯文本降级)
    val contentEvts = timeline.count { it[0] == "content" }
    val singleSeg = contentEvts <= 1 && contentSegs.size <= 1

    val segRendered = if (singleSeg) rendered else ""
    val segWriteback = if (singleSeg) writeback else null
    val col = LinearLayout(this@fillAiRich).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        layoutParams = LinearLayout.LayoutParams(
            // 聊天模式守头像走廊: 列宽=chatMaxW(w-120dp), 工具卡/思考行与正文右缘统一停在
            // 右侧头像内侧, 与用户气泡右锚点对称;
            // Agent 模式固定满宽(2026-12-02 宽度修复, 青春版同款): 不再随思考文本收窄
            if (ModeConfig.chatMode()) chatMaxW() else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    // 首行对齐(2026-12-02): 列首行顶部内容起点统一 12dp——与流式三点行/思考行/正文换装同口径,
    // 收尾原地转正(不重建)与稍后重绑(重建)都不跳
    fun addSegFirst(v: View) {
        if (col.childCount == 0) {
            (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(12) - v.paddingTop
        }
        col.addView(v)
    }
    // 事件行: 按时间线顺序 think→思考行(首行摘要+N字) / tool→工具卡(青春版同款浅色圆角卡)
    for (e in events) {
        val isThink = e.type == "think"
        if (!isThink && e.type != "tool") continue
        if (isThink) {
            // 思考行: 扁平通栏, 摘要+N字, 箭头 12dp 图标(收起指右/展开指下)
            val shell = LinearLayout(this@fillAiRich).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tv = TextView(this@fillAiRich).apply {
                textSize = 13f
                setTextColor(THINK_TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                text = thinkingSummaryLine(e.text)
            }
            val arrow = ImageView(this@fillAiRich).apply {
                setImageResource(R.drawable.ic_chevron_up)
                setColorFilter(THINK_TEXT)
                rotation = 90f   // 收起态指右
                contentDescription = getString(R.string.cd_expand)
            }
            shell.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            shell.addView(arrow, LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                marginStart = dp(3)
            })
            shell.setOnClickListener {
                val opened = toggleInlineDrawer(this@fillAiRich, shell, listOf(e), null)
                arrow.animate()?.rotation(if (opened) 180f else 90f)?.setDuration(200)?.start()
            }
            addSegFirst(shell)
        } else {
            // 工具卡: 青春版同款浅色圆角卡, 左「工具 · 名称」右「成功 · 耗时」绿色(耗时随时间线落库, 旧数据无 ms 只显示状态)
            val card = LinearLayout(this@fillAiRich).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = rounded(dp(10), floatBubbleColor(BUBBLE_AI))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(3)
                    bottomMargin = dp(3)
                }
            }
            val title = TextView(this@fillAiRich).apply {
                textSize = 13f
                setTextColor(BUBBLE_AI_TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                text = getString(R.string.tool_title, e.name)
            }
            val status = TextView(this@fillAiRich).apply {
                textSize = 11f
                maxLines = 1
                // 耗时(2026-12-01): 时间线存了 ms 则与流式同款「成功 · 耗时」; 旧数据无 ms 退回纯状态
                text = when {
                    e.result.isBlank() -> getString(R.string.tool_running)
                    e.ms > 0L && toolIsError(e.result) -> "失败 · " + toolDurationText(e.ms)
                    e.ms > 0L -> "成功 · " + toolDurationText(e.ms)
                    toolIsError(e.result) -> "失败"
                    else -> "成功"
                }
                setTextColor(when {
                    e.result.isBlank() -> toolStatusMuted()
                    toolIsError(e.result) -> TOOL_STATUS_FAIL
                    else -> TOOL_STATUS_OK
                })
            }
            card.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(status, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
            card.setOnClickListener {
                toggleInlineDrawer(this@fillAiRich, card, listOf(e), null)
            }
            addSegFirst(card)
        }
    }
    var contentPlaced = false
    if (timeline.isNotEmpty()) {
        timeline.forEach { (type, thinkText, name, arg, result) ->
            if (type == "content" && thinkText.isNotBlank()) {
                obtainSeg(thinkText, segRendered, segWriteback)?.let { addSegFirst(it); contentPlaced = true }
            }
        }
        if (!contentPlaced && content.isNotBlank()) {
            contentSegs.forEach { obtainSeg(it, segRendered, segWriteback)?.let { r -> addSegFirst(r); contentPlaced = true } }
        }
    } else if (content.isNotBlank()) {
        contentSegs.forEach { obtainSeg(it, segRendered, segWriteback)?.let { r -> addSegFirst(r); contentPlaced = true } }
    }
    if (col.childCount > 0) container.addView(obtainChatWrap(col))
}

// ===== Discord 改版第一批: 青春版渲染核心单例(注入母体 Markwon 与渲染锁) =====
private var renderCoreInst: MarkdownContentRenderer? = null
internal fun MainActivity.renderCore(): MarkdownContentRenderer =
    renderCoreInst ?: MarkdownContentRenderer(markwon, markwonRenderLock) { chatMaxW() }.also { renderCoreInst = it }
