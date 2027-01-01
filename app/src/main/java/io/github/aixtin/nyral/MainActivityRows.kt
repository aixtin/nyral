package io.github.aixtin.nyral

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.chat.ChatAdapter
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.settings.UserConfig

/** 帧驱动打字机回调接口与全局打字机中心已抽离至 Typewriter.kt */

// 行形态稳定且创建成本高的纯文本类行进入形态池：滚出滚回复用同一 View 树，bind 只 setText
internal fun MainActivity.chatRowPoolType(row: ChatRow): Int = when (row) {
    is ChatRow.User -> if (isPoolableUserText(row.content)) ChatAdapter.PT_USER_TEXT else ChatAdapter.PT_NONE
    is ChatRow.Sys -> ChatAdapter.PT_SYS
    is ChatRow.TimeTag -> ChatAdapter.PT_NONE   // 胶囊容器形态, 不入池(池化 bind 只认 TextView)
    is ChatRow.Welcome -> ChatAdapter.PT_WELCOME
    is ChatRow.AiRich -> ChatAdapter.PT_AI_RICH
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
    // Streaming 流式行归入 AI 侧分组: 使用者消息后开新组(显示消息头), AI 连续输出(continueSend)不开新组
    val aiSide = row !is ChatRow.User
    return when (chatRows[idx - 1]) {
        is ChatRow.TimeTag -> true
        is ChatRow.User -> aiSide
        is ChatRow.AiRich, is ChatRow.Streaming -> !aiSide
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
    val name = if (isUser) UserConfig.userName().ifBlank { getString(R.string.row_me) } else "Nyral"
    return chatMsgHeader(name, ts, isUser)
}

/** 消息头构造(流式行复用): 名字/时间/侧别由调用方给定 */
internal fun MainActivity.chatMsgHeader(name: String, ts: Long, isUser: Boolean): View {
    return LinearLayout(this).apply {
        tag = MSG_HEADER_TAG
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = if (ModeConfig.chatMode()) dp(48) else 0   // 头像40+间距8, 与正文列对齐
            topMargin = dp(Ui.SP2)
        }
        // AI 侧不再显示名字(2026-12-13): 顶栏已经是 AI 身份, 每条再署一次名是纯噪音;
        // 更关键的是同行的"已思考X字·N个工具"摘要会挂进来(见 AiBubbleProgress), 需要这行只留时间
        if (isUser) addView(TextView(this@chatMsgHeader).apply {
            text = name
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Ui.TEXT)
        })
        addView(TextView(this@chatMsgHeader).apply {
            text = if (ts > 0L) (if (isUser) "  " else "") + formatTimeTag(ts) else ""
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
                val userMaxW = if (ModeConfig.chatMode()) chatMaxW()
                else (chatMaxW() - dp(24)).coerceAtLeast(dp(120))
                // 复用后同样按新文本判定: 长文本走附件卡片
                val longText = isLongUserText(row.content, userMaxW)
                b.text = if (longText) longTextCard(row.content) else renderUserContent(row.content)
                (b.layoutParams as? LinearLayout.LayoutParams)?.width =
                    if (row.content.length > 60 && !longText) userMaxW
                    else ViewGroup.LayoutParams.WRAP_CONTENT
            }
        }
        is ChatRow.Sys -> if (v is TextView) v.text = row.text
        is ChatRow.TimeTag -> if (v is TextView) v.text = row.text
        is ChatRow.AiRich -> if (v is LinearLayout) bindAiRichPooled(v, row)
        else -> {}
    }
}

internal fun MainActivity.buildRowView(row: ChatRow): View = when (row) {
    // 池化标记只打纯文本行: 语音/文件气泡的 tag 已被 bubble() 用作内容/NO_FLOAT 标记,
    // 无条件覆盖会让 refreshAudioBubbles 把池化 id 当正文渲染(2026-12-29 真机)
    is ChatRow.User -> chatWrap(bubble(row.content, isUser = true).also {
        if (isPoolableUserText(row.content)) it.tag = POOLED_BUBBLE_TAG
    }, true)
    is ChatRow.AiRich -> aiBubbleWithThinking(row.thinking, row.content, row.tools, row.timeline, row.id) // RECALLSRC_FIX
    is ChatRow.Sys -> TextView(this).apply {
        text = row.text
        textSize = 12f
        setTextColor(SYS_TEXT)
        gravity = Gravity.CENTER
        setPadding(0, dp(Ui.SP2), 0, dp(Ui.SP2))
    }
    is ChatRow.Error -> aiSideRowWrap(buildErrorRow(row))
    is ChatRow.Welcome -> welcomeCardView()
    is ChatRow.TimeTag -> LinearLayout(this).apply {
        // 日期分组胶囊(10-30): 居中浅底小胶囊, 与气泡区分又不抢眼; 不再是一条孤零零的灰字
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP1))
        addView(TextView(this@buildRowView).apply {
            text = row.text
            textSize = 11f
            setTextColor(SYS_TEXT)
            letterSpacing = 0.03f
            background = rounded(dp(9), Ui.INPUT_BG)
            setPadding(dp(Ui.SP3), dp(Ui.SP1), dp(Ui.SP3), dp(Ui.SP1))
        })
    }
    is ChatRow.Streaming -> row.bubbleBox ?: View(this)
}
