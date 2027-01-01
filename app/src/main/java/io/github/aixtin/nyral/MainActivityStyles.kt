package io.github.aixtin.nyral

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.recyclerview.widget.LinearLayoutManager
import android.widget.TextView
import java.io.File
import io.github.aixtin.nyral.app.BlurBarDrawable
import io.github.aixtin.nyral.app.FixedBgDrawable
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.chat.ChatBackgroundActivity
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.NO_FLOAT_TAG
import io.github.aixtin.nyral.chat.msgBubbleAlpha
import io.github.aixtin.nyral.chat.refreshMsgAlpha
import io.github.aixtin.nyral.chat.userBubbleAlpha
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.settings.AvatarConfig
import io.github.aixtin.nyral.settings.ModeConfig
/** 当前主题是否暗色: 按主题底色亮度判, 不写死主题 id(新主题自动跟随) */
internal fun chatBgIsDarkTheme(): Boolean {
    val c = Ui.BG
    val lum = (0.2126 * ((c shr 16) and 0xFF) + 0.7152 * ((c shr 8) and 0xFF) +
        0.0722 * (c and 0xFF)) / 255.0
    return lum < 0.5
}

/** 自定义背景罩层色: 浅色主题罩白提亮(原行为); 暗色主题罩主题底色压暗,
 *  否则浅字压被提亮的浅图完全看不清(2026-12-27 真机 bug)。强度与原白色罩层一致。 */
internal fun chatBgWashColor(): Int =
    if (chatBgIsDarkTheme()) (0xC8 shl 24) or (Ui.BG and 0x00FFFFFF)
    else 0xC8FFFFFF.toInt()

/** 预设渐变色适配主题: 预设全是浅色, 暗色主题下向主题底色混 82% 只留色调,
 *  不然与自定义浅图同一个看不清的毛病; 浅色主题原样返回零变化。 */
internal fun chatBgPresetColor(c: Int): Int {
    if (!chatBgIsDarkTheme()) return c
    fun mix(a: Int, b: Int) = (a * 82 + b * 18) / 100
    val bg = Ui.BG
    return (0xFF shl 24) or
        (mix((bg shr 16) and 0xFF, (c shr 16) and 0xFF) shl 16) or
        (mix((bg shr 8) and 0xFF, (c shr 8) and 0xFF) shl 8) or
        mix(bg and 0xFF, c and 0xFF)
}

/** 应用聊天背景: 预设渐变 / 自定义模糊图 / 默认纯色 */
internal fun MainActivity.applyChatBackground() {
    val type = ChatBackgroundActivity.loadType(this)
    val presets = arrayOf(
        intArrayOf(0xFFF8F8F8.toInt(), 0xFFE5E1DC.toInt()),
        intArrayOf(0xFFF5F7FA.toInt(), 0xFFE4E9F2.toInt()),
        intArrayOf(0xFFFDF6EC.toInt(), 0xFFF5E6D3.toInt()),
        intArrayOf(0xFFF0F7F0.toInt(), 0xFFDCEBDC.toInt()),
        intArrayOf(0xFFF0F4FB.toInt(), 0xFFDCE6F5.toInt()),
        intArrayOf(0xFFFBF0F6.toInt(), 0xFFF0DCE8.toInt()),
        intArrayOf(0xFFF4F0FA.toInt(), 0xFFE4DCF0.toInt())
    )
    // 挂到独立 bgLayer 上: 背景固定, 消息在背景上滚动(类微信)
    bgLayer.background = when (type) {
        "preset" -> {
            val idx = ChatBackgroundActivity.loadPreset(this).coerceIn(0, presets.size - 1)
            GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(chatBgPresetColor(presets[idx][0]), chatBgPresetColor(presets[idx][1])))
        }
        "custom" -> {
            val f = java.io.File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
            if (f.exists()) {
                try {
                    val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                    if (bmp != null) FixedBgDrawable(
                        bmp, ChatBackgroundActivity.loadWash(this), chatBgWashColor()) else null
                } catch (e: Exception) { null }
            } else null
        }
        else -> android.graphics.drawable.ColorDrawable(Ui.BG)
    }
    // 噪声层已去掉(2026-12-28 atin: 老式电视花屏), 背景保持干净
    // 顶栏/输入框栏透明化(普通透明 / 静态毛玻璃), 消息区不参与
    applyBarStyle()
    // 全局消息气泡透明度: 按聊天背景页滑条换算 alpha 并刷新已渲染气泡(文字类; 图片/视频/文件跳过)
    msgBubbleAlpha = (100 - ChatBackgroundActivity.loadMsgAlpha(this)) * 255 / 100
    refreshMsgAlphaOnBubbles()
}

/** 全局消息气泡透明度就地刷新: 遍历已渲染气泡背景, 统一写入全局 alpha;
 *  图片(背景 null)/视频/文件(NO_FLOAT_TAG)跳过; 流式行 bubbleBox 常驻同样刷新 */
internal fun MainActivity.refreshMsgAlphaOnBubbles() {
    val alpha = msgBubbleAlpha
    fun apply(v: View) {
        if (v.tag == NO_FLOAT_TAG) return
        (v.background as? android.graphics.drawable.GradientDrawable)?.let { d ->
            val cur = d.color?.defaultColor ?: 0
            if (cur != 0) {
                // 使用者白字气泡底 alpha 有下限(见 userBubbleAlpha), 刷新
                // 遍历按颜色认出它, 别把下限打回全局透明度又隐形
                val a = if ((cur and 0x00FFFFFF) == (BUBBLE_USER and 0x00FFFFFF))
                    userBubbleAlpha(BUBBLE_USER_TEXT) else alpha
                val g = d.mutate() as android.graphics.drawable.GradientDrawable
                g.setColor((cur and 0x00FFFFFF) or (a shl 24))
            }
        }
        if (v is ViewGroup) for (j in 0 until v.childCount) apply(v.getChildAt(j))
    }
    for (i in 0 until chatRec.childCount) {
        val c = chatRec.getChildAt(i)
        apply(c)
    }
    val list = chatAdapter.currentList
    for (row in list) if (row is ChatRow.Streaming) {
        row.bubbleBox?.let { apply(it) }
        // 段级 dimBaseBg/dimAnim 同步: 就地刷新只改 View 背景, 段上缓存旧 alpha 会被渐亮动画打回
        row.holder.refreshMsgAlpha()
    }
    // 池化缓存同步刷新: 分片 TextView/chatWrap 容器不在屏时处于池中,
    // 不刷则滚回复用时背景仍是旧 alpha(气泡透明度"有的透明有的不透明"根因)
    for (wrap in aiRichWrapPool) apply(wrap)
    // 离屏 holder 可绕过 onBind 直接复用旧树，清形态池后还须让 RecyclerView 缓存行全部重绑
    if (chatAdapterIsInit()) {
        chatAdapter.clearPool()
        chatAdapter.notifyDataSetChanged()
    }
}

/** 顶栏/输入框栏透明样式: 按聊天背景页设置重挂背景
 *  none  -> Ui.SURFACE 纯色不透明
 *  alpha -> Ui.SURFACE 带不透明度(透出下方聊天背景)
 *  blur  -> 自定义图背景时用已模糊图做毛玻璃; 渐变/纯色背景退化 alpha 模式 */
internal fun MainActivity.applyBarStyle() {
    if (!titleBarBgIsInit() || !inputBarIsInit() || !titleBarIsInit() || !inputIsInit()) return
    val mode = ChatBackgroundActivity.loadBarMode(this)
    val alpha = ChatBackgroundActivity.loadBarAlpha(this) * 255 / 100
    // 状态带胶囊(模型 · 上下文)跟随标题栏透明; 但至少保留 72% 玻璃底, 全透明时文字仍可读
    fun syncFollowers(a: Int) {
        if (statusWrapBgIsInit()) {
            statusWrapBg.setColor(Ui.SURFACE)
            statusWrapBg.alpha = maxOf(a, 0xB8)
        }
    }
    val blurBmp: android.graphics.Bitmap? = if (mode == "blur") {
        val type = ChatBackgroundActivity.loadType(this)
        val f = java.io.File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
        if (type == "custom" && f.exists()) {
            try {
                android.graphics.BitmapFactory.decodeFile(f.absolutePath)
            } catch (e: Exception) { null }
        } else null
    } else null
    if (blurBmp != null) {
        val r = dp(22).toFloat()
        val all = floatArrayOf(r, r, r, r, r, r, r, r)
        titleBar.background = BlurBarDrawable(
            blurBmp, if (chatBgIsDarkTheme()) chatBgWashColor() else 0).apply {
            setCornerRadii(all); this.alpha = alpha
        }
        input.background = inputPillBg(Ui.INPUT_BG)
        syncFollowers(alpha)
        return
    }
    titleBar.background = titleBarBg
    titleBarBg.setColor(Ui.BG)
    if (mode == "alpha") {
        titleBarBg.alpha = alpha
        // 输入胶囊只让"填充"跟透明度, 描边保留: 全透明时仍能看到输入框边界
        input.background = inputPillBg(
            (Ui.INPUT_BG and 0x00FFFFFF) or (alpha shl 24), stroke = true)
    } else {
        titleBarBg.alpha = 255
        input.background = inputPillBg(Ui.INPUT_BG)
    }
    syncFollowers(if (mode == "alpha") alpha else 255)
}

/** 输入框胶囊: 设计稿固定 16dp 圆角。 */
internal fun MainActivity.inputPillBg(fill: Int, stroke: Boolean = false): GradientDrawable {
    val r = dp(16).toFloat()
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
        setColor(fill)
        if (stroke) setStroke(dp(1), Ui.STROKE)
    }
}
/** 换肤/宽度变化后整表重建(2026-12-14): 气泡走廊宽(chatMaxW)在构建期写死到 TextView.maxWidth、
 *  图片 span 宽、chatWrap 头像结构上, 跨宽度复用池化行会留着旧宽度(Markdown 换行/表格/代码块错位)。
 *  这里先丢干净两类池(RecyclerView 形态池 + AiRich 三池), 再按 messages 重建当前会话;
 *  行内容没变时 DiffUtil 不会重绑, 所以提交后再强制 notifyDataSetChanged 让可见行重新构建。 */
internal fun MainActivity.rebuildChatRows() {
    if (!chatAdapterIsInit()) return
    chatAdapter.clearPool()
    aiRichWrapPool.clear()
    aiAvatarPool.clear()
    if (messages.isEmpty()) return
    buildRowsFromMessages { chatRec.post { chatAdapter.notifyDataSetChanged() } }
}

/** 皮肤或气泡走廊宽变化即重建: 换肤(窄↔宽)、平板旋转、折叠屏展开都走这一条。 */
internal fun MainActivity.applyChatLayoutIfChanged() {
    val skin = ModeConfig.chatMode()
    val w = chatMaxW()
    if (skin == lastSkinChat && w == lastChatWidth) return
    lastSkinChat = skin
    lastChatWidth = w
    rebuildChatRows()
}

/** 流式期间皮肤/宽度变过: 收尾"原地转正"会保留旧皮肤的宽度与头像结构, 改为整表重建。
 *  返回 true 表示已重建, 调用方不要再 replaceRow。 */
internal fun MainActivity.rebuildChatRowsIfLayoutChanged(widthAtStart: Int, skinAtStart: Boolean): Boolean {
    if (widthAtStart == chatMaxW() && skinAtStart == ModeConfig.chatMode()) return false
    rebuildChatRows()
    return true
}

/** 递归刷新一棵 View 子树内所有头像 TextView(findViewWithTag 只返首个, Streaming/AiRich 行多段各带一个头像会漏刷) */
internal fun MainActivity.refreshAvatarsIn(root: View) {
    if (root is TextView) {
        val tag = root.tag as? String
        if (tag == AVATAR_AI_TAG) { bindAvatar(root, isAi = true); return }
        if (tag == AVATAR_USER_TAG) { bindAvatar(root, isAi = false); return }
    }
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) refreshAvatarsIn(root.getChildAt(i))
    }
}

/** 换头像后刷新当前会话旧气泡: 头像版本戳变化时按 messages 重建 chatRows(RecyclerView), 保留滚动位置 */
internal fun MainActivity.refreshChatAvatars() {
    val stamp = AvatarConfig.avatarStamp()
    if (stamp == lastAvatarStamp) return
    lastAvatarStamp = stamp
    // AI 正在输出时跳过, 避免打断流式渲染(其后的新气泡自然使用新头像)
    // 清池不设前置守卫: 即使 AI 正在流式输出/列表为空, 也必须先让后续 bind 从空池新建(新配置),
    // 否则池化复用旧头像导致"换头像后部分行不跟随"间歇性复现
    if (chatAdapterIsInit()) chatAdapter.clearPool()
    aiAvatarPool.clear()
    if (session.aiBusy || messages.isEmpty()) return
    // DiffUtil 不感知头像(areContentsTheSame 只比较文本字段), 池化行 bind 也不更新头像,
    // 重建列表无法让旧气泡换图, 只能遍历可见 ViewHolder 直接替换头像内容
    // (此时形态池与 aiAvatarPool 已清, 未在屏的池化行滚回会走 buildRow 重建出新头像)
    chatRec.post {
        val lm = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val first = lm.findFirstVisibleItemPosition()
        val last = lm.findLastVisibleItemPosition()
        if (first < 0 || last < first) return@post
        for (i in first..last) {
            val root = chatRec.findViewHolderForAdapterPosition(i)?.itemView ?: continue
            refreshAvatarsIn(root)
        }
    }
}
