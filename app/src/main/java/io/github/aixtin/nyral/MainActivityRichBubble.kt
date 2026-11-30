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
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            width = ViewGroup.LayoutParams.WRAP_CONTENT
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
    fillAiRich(container, row.thinking, row.content, row.tools, row.timeline, row.rendered, { spanned -> writeBackRendered(row.id, spanned) }, row.id) // RECALLSRC_V1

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
                    c.text = ""   // 清占位, 防 setMarkdownCached 命中校验误判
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
    // 方案B(2026-10-01): 含表格的消息走块化(独立 MdTableView), 不再走 markwon span 表格
    /** 历史正文 TextView 池化获取(含池复用清理) */
    fun obtainSegTv(): TextView = aiRichSegPool.removeLastOrNull() ?: TextView(this@fillAiRich).apply {
        textSize = 15f
        setLineSpacing(dp(3).toFloat(), 1f)
        includeFontPadding = false
        setTextColor(BUBBLE_AI_TEXT)
        setPadding(0, dp(Ui.SP2), 0, dp(Ui.SP2))   // D2: Discord 行式, 正文无底色收紧内边距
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
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(Ui.SP2)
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
        if (renderContent.contains("\uD83D\uDCE6 产物")) {
            // 产物卡回退: ArtifactCardBorderSpan 只在旧 Markwon span 路径, 含产物卡的消息整条走旧路径
            val tv = obtainSegTv()
            // 先设基础字号再渲染 Markdown, 保证 HeadingSpan 的倍率基于正确 textSize 生效
            setMarkdownCached(tv, renderContent, segRendered, segWriteback)
            makeCopyable(tv) { seg }
            return tv
        }
        // Discord 改版第一批: 新渲染核心(青春版搬入)——文本段 Markwon 原地渲染 + 表格独立横滑;
        // att:// 卡由母体 Markwon 的 AttLinkSpan 自动保留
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
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }
    val contentSegs = splitLongContent(content)
    // 09-24 单行状态行重构: 思考/工具不再逐条独立气泡, 汇总为单行摘要
    // ("💭 已思考X字 · 🔧 N个工具", 与流式收尾定格同形态), 点击原地展开脉络时间线(竖线+圆点)
    val events = statusEventsOf(timelineJson, thinking, toolsJson)
    if (events.isNotEmpty()) {
        val col = LinearLayout(this@fillAiRich).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val summary = makeStatusShell(this@fillAiRich).apply {
            val tv = TextView(this@fillAiRich).apply {
                textSize = 13f
                setTextColor(THINK_TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                // 2026-10-25: 同流式壳, 历史恢复摘要也设最小宽度=图标宽兜底, 防转静态瞬间被斩
                minimumWidth = this@fillAiRich.dp(42)
                // 限宽(2026-11-29): 摘要文字最长可达 22 字+字数, 超 chatMaxW 会撑宽整行,
                // 导致展开面板宽度 clamp 区间反序崩溃(coerceIn min>max), 限宽走省略号
                maxWidth = this@fillAiRich.chatMaxW() - this@fillAiRich.dp(24)
                // 轻量版形态: 首行摘要+字数(与流式收尾同形态); 无思考纯工具时保留原计数文案
                val thinkEvt = events.firstOrNull { it.type == "think" && it.text.isNotBlank() }
                val toolCnt = events.count { it.type == "tool" }
                text = if (thinkEvt != null) {
                    val line = thinkingSummaryLine(thinkEvt.text)
                    if (toolCnt > 0) line + " · ${toolCnt}个工具" else line
                } else statusSummaryText(0, toolCnt)
            }
            addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@fillAiRich).apply {
                text = "›"
                textSize = 13f
                setTextColor(THINK_TEXT)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = this@fillAiRich.dp(4)
            })
            setOnClickListener {
                // 2026-11-29 用户拍板: 撤掉 200 字分流, 统一原地展开轻量版抽屉(限高内部滚动)
                val anchor = this
                val arrow = getChildAt(1)
                val existing = col.findViewWithTag<View>("thinkDrawer")
                if (existing != null) {
                    col.removeView(existing)
                    arrow?.animate()?.rotation(0f)?.setDuration(200)?.start()
                    return@setOnClickListener
                }
                val drawer = buildThinkingDrawer(this@fillAiRich, events, null)
                drawer.tag = "thinkDrawer"
                val before = IntArray(2)
                anchor.getLocationOnScreen(before)
                // 预测量: 用 col 实际内容宽度 EXACTLY 测高后固定高度添加,
                // 规避 LinearLayout 双阶段测量(临时宽度与最终宽度换行数不同,
                // 父容器按第一遍高度提交, 实际布局超出被裁剪, 底角圆角变方角)
                drawer.measure(
                    View.MeasureSpec.makeMeasureSpec(col.width - col.paddingLeft - col.paddingRight, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                val targetH = drawer.measuredHeight.coerceAtLeast(1)
                    .coerceAtMost(this@fillAiRich.dp(200))   // 轻量版: 抽屉限高 200dp, 超出内部滚动
                col.addView(drawer, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, targetH).apply {
                    topMargin = this@fillAiRich.dp(4)
                })
                arrow?.animate()?.rotation(90f)?.setDuration(200)?.start()
                // 下一帧校正一次滚动: 锁定摘要行屏幕位置, 抽屉只向下伸展(轻量版同款)
                chatRec.viewTreeObserver.addOnPreDrawListener(
                    object : android.view.ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                            val after = IntArray(2)
                            anchor.getLocationOnScreen(after)
                            val dy = after[1] - before[1]
                            if (dy != 0) chatRec.scrollBy(0, dy)
                            return true
                        }
                    })
            }
        }
        col.addView(summary)
        container.addView(obtainChatWrap(col))
    }
    // 正文独立气泡: 按 timeline content 事件精确还原交错顺序(新格式), 旧格式回退全部分片
    val timeline = parseTimeline(timelineJson)
    // 阶段1: rendered 直出/写回仅适用"单段渲染"(timeline content 事件<=1 条 且 content 未分段);
    // 多段时整条 rendered 的 span 区间与单段文本不匹配, 强制走现场渲染(与现状一致, 防纯文本降级)
    val contentEvts = timeline.count { it[0] == "content" }
    val singleSeg = contentEvts <= 1 && contentSegs.size <= 1

    val segRendered = if (singleSeg) rendered else ""
    val segWriteback = if (singleSeg) writeback else null
    var contentPlaced = false
    if (timeline.isNotEmpty()) {
        timeline.forEach { (type, thinkText, name, arg, result) ->
            if (type == "content" && thinkText.isNotBlank()) {
                obtainSeg(thinkText, segRendered, segWriteback)?.let { container.addView(obtainChatWrap(it)); contentPlaced = true }
            }
        }
        if (!contentPlaced && content.isNotBlank()) {
            contentSegs.forEach { obtainSeg(it, segRendered, segWriteback)?.let { r -> container.addView(obtainChatWrap(r)) } }
        }
    } else if (content.isNotBlank()) {
        contentSegs.forEach { obtainSeg(it, segRendered, segWriteback)?.let { r -> container.addView(obtainChatWrap(r)) } }
    }
}

// ===== Discord 改版第一批: 青春版渲染核心单例(注入母体 Markwon 与渲染锁) =====
private var renderCoreInst: MarkdownContentRenderer? = null
internal fun MainActivity.renderCore(): MarkdownContentRenderer =
    renderCoreInst ?: MarkdownContentRenderer(markwon, markwonRenderLock) { chatMaxW() }.also { renderCoreInst = it }
