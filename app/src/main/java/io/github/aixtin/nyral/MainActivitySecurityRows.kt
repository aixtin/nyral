package io.github.aixtin.nyral

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.settings.ModeConfig
/** 温和错误卡(2026-10-29): 流式出错不再红字直弹——软红圆角卡(图标+简述+详情)+重试按钮;
 *  重试复用最后一条使用者消息重发 AI 轮次(不重复落库/不重复渲染使用者气泡) */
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
            // 重试成功发起才摘卡; 未能发起(正忙/末条非使用者消息)保留卡片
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

/** 安全确认队列同步: 队列变化只驱动底部确认面板(2026-12-06 门禁改版, 聊天流不再插确认卡, 留痕走审计页) */
internal fun MainActivity.syncSecurityRows(list: List<SecurityUi.PendingRequest>) {
    syncSecuritySheet(list)
}
