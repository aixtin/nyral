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
