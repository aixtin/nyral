package io.github.aixtin.nyral

import android.content.Intent
import android.graphics.Color
import io.github.aixtin.nyral.Diag as Log
import android.graphics.drawable.GradientDrawable
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.render.BreakAll
import java.lang.ref.WeakReference
/** 生成一条消息气泡 View (用户右深色 / AI 左浅色) */
internal fun MainActivity.bubble(content: String, isUser: Boolean): View {
    val maxW = chatMaxW()
    // Agent 模式用户右气泡最大宽=chatBox内容宽(屏宽-左右padding 12dp*2), 与AI同为全屏幅宽且左右对称;
    // 不可用全屏w: 全屏w+END右对齐且可用区<气泡宽时左边缘偏移为负→左边越出屏幕
    val userMaxW = if (ModeConfig.chatMode()) maxW else (maxW - dp(24)).coerceAtLeast(dp(120))
    // 专门表情气泡(微信式96dp小图贴边): 表情库项统一入口, 优先于视频/图片链路;
    // 接收端气泡循环播放管线: 纯视频单附件消息 -> 气泡内嵌 PlayerView 自动循环播放(动图/多帧媒体
    // 播放完一次自动重播 loop), 对齐微信"大动图循环视频"; 非纯视频/异常回退原缩略图渲染
    val loopView = try { videoLoopBubble(content, isUser, if (isUser) userMaxW else maxW) } catch (e: Exception) { null }
    if (loopView != null) return loopView
    // 纯图片附件消息: 贴边不留白; 纯文件/上传音频保留正常内边距(文件卡片角标+文件名需留白)
    val pureImage = isUser && content.replace(Regex("""\[.+?\]\(att://[^)]+\)"""), "").trim().isEmpty() &&
        content.contains("[图片]")
    // 纯视频消息: 与图片同机制, 首帧缩略图内嵌气泡, 四边边距无限接近 0
    val pureVideo = isUser && content.replace(Regex("""\[.+?\]\(att://[^)]+\)"""), "").trim().isEmpty() &&
        content.contains("[视频:")
    // 纯语音消息: 微信式语音气泡, 加大内边距 + 最小宽度, 保证可点区域够大
    val pureAudio = isUser && content.replace(Regex("""\[.+?\]\(att://[^)]+\)"""), "").trim().isEmpty() &&
        content.contains("[音频]")
    // 纯文件卡片消息(文件/视频/上传音频): 文件名在渲染时已按参考宽度手动中间省略(短名自适应, 长名保留首尾+后缀)
    val isFileCard = isUser && (content.contains("[文件:") || content.contains("[视频:")) &&
        content.replace(Regex("""\[.+?\]\(att://[^)]+\)"""), "").trim().isEmpty()
    // 长文本按附件卡片渲染(超 6 行): 判定在绑定前完成, 避免先渲染全文再变矮造成列表跳动
    val longText = isUser && !pureImage && !pureVideo && !pureAudio && !isFileCard &&
        isLongUserText(content, userMaxW)
    val tv = TextView(this).apply {
        if (isUser) {
            text = if (longText) longTextCard(content) else renderUserContent(content)
            movementMethod = LinkMovementMethod.getInstance()
            // 视频缩略图异步就绪后重建本气泡文本以显示画面缩略图(原: 系统栈取帧失败→ 仅文件卡片)
            val vkN = Regex("""\[视频:.+?\]\(att://([^)]+)\)""").find(content)?.groupValues?.get(1)
            if (vkN != null && isThumbPending(vkN)) {
                registerThumbRefresh(vkN) {
                    try { text = renderUserContent(content) } catch (_: Throwable) {}
                }
            }
        } else {
            // 第四批: 渲染缓存域退役, 直接 markwon 同步渲染 + 产物卡描边
            val md = ModeConfig.stripChatProtocolPrefix(content.trim())
            synchronized(markwonRenderLock) { markwon.setMarkdown(this, md) }
            // 长无空格串(代码块内 URL/路径)插零宽断行点, 流式期与收尾同视觉(12-18 溢出修复)
            text = BreakAll.codeBlocks(text)
            (text as? android.text.Spannable)?.let { attachArtifactCardBorders(it) }
            applyArtifactCardPadding(this)
        }
        textSize = 15f
        val edgeImage = pureImage || pureVideo
        setLineSpacing(if (edgeImage) 0f else dp(Ui.AI_BODY_LINE_EXTRA_DP).toFloat(), Ui.AI_BODY_LINE_MULT)   // 与正文视图统一, 避免同一段文字不同路径行距跳变
        // 纯图片/纯视频气泡关掉系统字体上下留白, 行高紧贴内容, 消除残余细边
        includeFontPadding = !edgeImage
        setTextColor(if (isUser) BUBBLE_USER_TEXT else BUBBLE_AI_TEXT)
        val padH = if (pureAudio) dp(Ui.SP5) else if (edgeImage) dp(0) else dp(Ui.SP4)
        val padV = if (pureAudio) dp(Ui.SP3) else if (edgeImage) dp(0) else dp(Ui.SP3)
        setPadding(padH, padV, padH, padV)
        if (pureAudio) minWidth = dp(132)
        // 纯语音气泡: 整块点击 播放/暂停 切换; 注册到列表, 状态变化时统一刷新图标
        if (pureAudio) {
            tag = content
            audioBubbles.add(WeakReference(this))
            val fname = Regex("""\(att://([^)]+)\)""").find(content)?.groupValues?.get(1)
            if (fname != null) setOnClickListener { togglePlayAudio(fname) }
        }
        // 纯图/纯视频气泡: 背景改透明, 气泡形态完全由图片圆角(dp14)体现, 彻底消除四角蓝色边线
        // 文件气泡不跟随全局透明度: 打 NO_FLOAT_TAG + 原色背景, 刷新遍历跳过
        if (isFileCard) tag = NO_FLOAT_TAG
        background = if (edgeImage) null else rounded(dp(8),
            if (isFileCard) (if (isUser) BUBBLE_USER else BUBBLE_AI)
            else floatBubbleColor(if (isUser) BUBBLE_USER else BUBBLE_AI))
        if (!edgeImage) elevation = 0f   // 微信式扁平气泡(无投影)
        maxWidth = if (isUser) userMaxW else maxW
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            // 用户气泡>60字符固定宽, 短文本自适应; 文件卡片始终自适应(由 maxWidth 负责超宽省略);
            // AI 气泡始终自适应(与流式路径一致, 短内容收窄, 长内容由 maxWidth 封顶)
            // 纯图片/纯视频气泡(edgeImage): 必须 WRAP_CONTENT —— 宽度由图片 span 决定,
            // 否则长文件名(content>60)触发 maxW 固定宽, 图片 span 在 TextView 内默认左对齐,
            // 整个图片气泡会被推到屏幕左侧(右对齐被固定宽度架空)
            width = when {
                isUser && content.length > 60 && !isFileCard && !edgeImage && !longText -> userMaxW
                else -> ViewGroup.LayoutParams.WRAP_CONTENT
            }
            gravity = if (isUser) Gravity.END else Gravity.START
            topMargin = dp(Ui.SP2)
        }
        // 附件消息(含图片 span)不能用 setTextIsSelectable: 该模式下 ReplacementSpan 图片不绘制;
        // 纯文本消息保持可选中复制
        if (!longText && !content.contains("att://")) makeCopyable(this)
    }
    return tv
}

/**
 * 接收端气泡循环播放管线: 纯视频单附件消息 气泡内嵌 PlayerView 自动循环播放。
 * 动图/多帧媒体 播放完一次后自动重播(loop), 对齐微信"大动图循环视频" — 发送后接收端气泡内自己动。
 * v1.3 已启用回退保护: 仅当消息为"纯单视频无其他文本"、文件未损坏且尺寸合理时内嵌; 否则返回 null 走原缩略图渲染。
 */

/** 递归找行视图树里是否有 PlayerView(= 内嵌播放器活跃): 行结构随模式变化(有无头像包装层), 逐层找最稳 */
internal fun MainActivity.hasActivePlayerView(v: View): Boolean {
    // 只认"持有活播放器"的 PlayerView: killSelf 会把 pv.player 置空, 残留的空 PlayerView 视为无播放器。
    // 若按"存在 PlayerView"判定, killSelf 后离屏未降级的空壳会被补播复核当成"已在播"永久跳过
    // → 视频黑屏且只有切会话/重启(整行重建)才恢复(真机 09-19 02:50 滚动压测复现)
    if (v is PlayerView) return v.player != null
    if (v is ViewGroup) for (i in 0 until v.childCount) if (hasActivePlayerView(v.getChildAt(i))) return true
    return false
}

/** 纯视频消息判定(与 videoLoopBubble 同规则): 只有纯视频单附件消息才建内嵌播放器,
 *  非纯视频行 notify 重绑也只会得到缩略图, 白耗整行重建 */
internal fun MainActivity.isPureVideoMsg(content: String): Boolean {
    val re = Regex("""\[.+?\]\(att://[^)]+\)""")
    val marks = re.findAll(content).toList()
    if (marks.size != 1 || !marks[0].value.startsWith("[视频:")) return false
    return content.replace(re, "").trim().isEmpty()
}

/** 递归找行视图树里活跃 ExoPlayer(PlayerView.player 非空即活); 与 hasActivePlayerView 同遍历,
 *  对账时用于收集"可见行持有的播放器", 杀离屏只认活跃实例 */
internal fun MainActivity.activePlayerOf(v: View): ExoPlayer? {
    if (v is PlayerView) return v.player as? ExoPlayer
    if (v is ViewGroup) for (i in 0 until v.childCount) {
        activePlayerOf(v.getChildAt(i))?.let { return it }
    }
    return null
}
/** AI 头像: 圆形深灰蓝底 + 固定 N(Nyral), 放气泡上方(与 MD 排版解耦) */
internal fun MainActivity.aiAvatar(): TextView = TextView(this@aiAvatar).apply {
    tag = AVATAR_AI_TAG
    Log.d("AVFIX", "aiAvatar NEW stamp=" + AvatarConfig.avatarStamp())
    bindAvatar(this, isAi = true)
    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
        bottomMargin = dp(Ui.SP1)
    }
    // 点击 AI 头像进入 AI 个性化（原设置页入口已移除）
    setOnClickListener {
        startActivity(Intent(this@aiAvatar, PersonalityActivity::class.java))
    }
}

/** 用户头像: 圆形蓝底"A"(对外昵称 atin 首字母), 聊天模式用户消息右侧并排; 点击进入我的资料(与AI头像平级) */
internal fun MainActivity.userAvatar(): TextView = TextView(this@userAvatar).apply {
    tag = AVATAR_USER_TAG
    Log.d("AVFIX", "userAvatar NEW stamp=" + AvatarConfig.avatarStamp())
    bindAvatar(this, isAi = false)
    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    // 点击用户头像进入我的资料（UserProfileActivity），与点 AI 头像进 AI 个性化对称
    setOnClickListener {
        startActivity(Intent(this@userAvatar, UserProfileActivity::class.java))
    }
}

/** 按当前 AvatarConfig 填充头像: 自定义圆形图优先, 否则默认文字圆(换头像后旧气泡实时更新复用)
 *  [sizePx] 同时决定落盘图的缩放尺寸, 顶栏按钮比气泡头像大一号, 必须跟着走, 否则图会被按 30dp 缩小 */
internal fun MainActivity.bindAvatar(v: TextView, isAi: Boolean, sizePx: Int = dp(30)) {
    val file = if (isAi) AvatarConfig.aiAvatarFile() else AvatarConfig.userAvatarFile()
    val custom = AvatarConfig.avatarDrawable(file, sizePx)
    Log.d("AVFIX", "bindAvatar isAi=" + isAi + " stamp=" + AvatarConfig.avatarStamp() + " custom=" + (custom != null) + " v=" + System.identityHashCode(v))
    if (custom != null) {
        v.background = custom
        v.text = ""
    } else {
        v.text = ""
        v.background = AvatarConfig.letterDrawable(
            if (isAi) "N" else "A",
            if (isAi) Color.parseColor("#5A6478") else Ui.PRIMARY, sizePx)
    }
}

/** 聊天模式: 混合形态(D2b)——用户消息右侧气泡+头像居右, AI 消息行式通栏+头像居左; Agent 模式原样返回 */
internal fun MainActivity.chatWrap(content: View, isUser: Boolean): View {
    if (!ModeConfig.chatMode()) return content
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        // 气泡阴影溢出不被行容器裁剪
        clipChildren = false
        // 禁用 baseline 对齐: 气泡与头像均为 TextView, 默认会按文字基线对齐,
        // 导致无文本头像被下推, 短气泡时头像底部超出行边界被裁剪(下边缺角)
        isBaselineAligned = false
        // 用户气泡右对齐, AI 行式左对齐; 头像固定顶部
        gravity = if (isUser) (Gravity.END or Gravity.TOP) else (Gravity.START or Gravity.TOP)
        val lp = content.layoutParams as? LinearLayout.LayoutParams
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = if (isUser) Gravity.END else Gravity.START
            topMargin = lp?.topMargin ?: dp(Ui.SP2)
            bottomMargin = lp?.bottomMargin ?: 0
        }
    }
    val lp = content.layoutParams as? LinearLayout.LayoutParams
    val cw = lp?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT
    // 保留内容的显式高度(如 videoLoopBubble 算出的视频框高 568px):
    // 若改成 WRAP_CONTENT, PlayerView(MATCH_PARENT) 在 WRAP_CONTENT 下无固有高度 → 塌缩成 1px, 气泡整体不可见
    val ch = lp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
    if (isUser) {
        row.addView(content, LinearLayout.LayoutParams(cw, ch).apply {
            rightMargin = dp(Ui.SP2)
        })
        row.addView(userAvatar(), LinearLayout.LayoutParams(dp(40), dp(40)))
    } else {
        row.addView(aiAvatar(), LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            rightMargin = dp(Ui.SP2)
        })
        row.addView(content, LinearLayout.LayoutParams(cw, ch))
    }
    return row
}
