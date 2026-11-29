package io.github.aixtin.nyral

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.util.Log
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.TextView
import java.io.File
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
                intArrayOf(presets[idx][0], presets[idx][1]))
        }
        "custom" -> {
            val f = java.io.File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
            if (f.exists()) {
                try {
                    val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                    if (bmp != null) FixedBgDrawable(bmp, ChatBackgroundActivity.loadWash(this)) else null
                } catch (e: Exception) { null }
            } else null
        }
        else -> GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(presets[0][0], presets[0][1]))
    }
    // 顶栏/输入框栏透明化(普通透明 / 静态毛玻璃), 消息区不参与
    applyBarStyle()
    // 全局消息气泡透明度: 按聊天背景页滑条换算 alpha 并刷新已渲染气泡(文字类; 图片/视频/文件跳过)
    msgBubbleAlpha = (100 - ChatBackgroundActivity.loadMsgAlpha(this)) * 255 / 100
    Log.d("ALPHAFIX", "applyChatBackground msgBubbleAlpha=" + msgBubbleAlpha + " load=" + ChatBackgroundActivity.loadMsgAlpha(this))
    refreshMsgAlphaOnBubbles()
}

/** 全局消息气泡透明度就地刷新: 遍历已渲染气泡背景, 统一写入全局 alpha;
 *  图片(背景 null)/视频/文件(NO_FLOAT_TAG)跳过; 流式行 bubbleBox 常驻同样刷新 */
internal fun MainActivity.refreshMsgAlphaOnBubbles() {
    val alpha = msgBubbleAlpha
    Log.d("ALPHAFIX", "refreshMsgAlphaOnBubbles alpha=" + alpha + " child=" + chatRec.childCount + " rows=" + chatAdapter.currentList.size)
    fun apply(v: View) {
        if (v.tag == NO_FLOAT_TAG) return
        if (v.background != null) Log.d("ALPHAFIX", "applybg v=" + v.javaClass.simpleName + " tag=" + v.tag + " bg=" + v.background.javaClass.simpleName + " gd=" + (v.background is android.graphics.drawable.GradientDrawable))
        (v.background as? android.graphics.drawable.GradientDrawable)?.let { d ->
            val cur = d.color?.defaultColor ?: 0
            if (cur != 0) {
                val g = d.mutate() as android.graphics.drawable.GradientDrawable
                g.setColor((cur and 0x00FFFFFF) or (alpha shl 24))
                Log.d("ALPHAFIX", "apply setColor cur=0x" + Integer.toHexString(cur) + " ->alpha=" + alpha)
            }
        }
        if (v is ViewGroup) for (j in 0 until v.childCount) apply(v.getChildAt(j))
    }
    for (i in 0 until chatRec.childCount) {
        val c = chatRec.getChildAt(i)
        Log.d("ALPHAFIX", "child i=" + i + " pos=" + chatRec.getChildAdapterPosition(c) + " rootTag=" + c.tag + " rootBg=" + (c.background?.javaClass?.simpleName ?: "null"))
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
    for (tv in aiRichSegPool) apply(tv)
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
    if (!titleBarBgIsInit() || !inputBarBgIsInit() || !inputBarIsInit() || !titleBarIsInit() || !inputIsInit()) return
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
        val r = dp(16).toFloat()
        val all = floatArrayOf(r, r, r, r, r, r, r, r)
        // 输入栏只圆上方两角, 底部与附件行拼平
        val topOnly = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        // 附件行顶部拼平, 底部保留圆角
        val bottomOnly = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
        titleBar.background = BlurBarDrawable(blurBmp).apply {
            setCornerRadii(all); this.alpha = alpha
        }
        inputBar.background = BlurBarDrawable(blurBmp).apply {
            setCornerRadii(topOnly); this.alpha = alpha
        }
        input.background = inputPillBg(Ui.INPUT_BG)
        if (attachRowIsInit()) {
            // 毛玻璃模式下附件行同样用模糊底, 不再强制不透明白条
            attachRow.background = BlurBarDrawable(blurBmp).apply {
                setCornerRadii(bottomOnly); this.alpha = alpha
            }
        }
        syncFollowers(alpha)
        return
    }
    titleBar.background = titleBarBg
    inputBar.background = inputBarBg
    if (attachRowIsInit()) {
        attachRow.background = attachRowBg
        attachRowBg.setColor(Ui.BG)
        attachRowBg.alpha = if (mode == "alpha") alpha else 255
    }
    titleBarBg.setColor(Ui.BG)
    inputBarBg.setColor(Ui.BG)
    if (mode == "alpha") {
        titleBarBg.alpha = alpha
        inputBarBg.alpha = alpha
        // 输入胶囊只让"填充"跟透明度, 描边保留: 全透明时仍能看到输入框边界
        input.background = inputPillBg(
            (Ui.INPUT_BG and 0x00FFFFFF) or (alpha shl 24), stroke = true)
    } else {
        titleBarBg.alpha = 255
        inputBarBg.alpha = 255
        input.background = inputPillBg(Ui.INPUT_BG)
    }
    syncFollowers(if (mode == "alpha") alpha else 255)
}

/** 输入框胶囊: 四角全圆角 */
internal fun MainActivity.inputPillBg(fill: Int, stroke: Boolean = false): GradientDrawable {
    val r = dp(22).toFloat()
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
        setColor(fill)
        if (stroke) setStroke(dp(1), Ui.STROKE)
    }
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
    Log.d("AVFIX", "refresh enter stamp=" + stamp + " last=" + lastAvatarStamp + " busy=" + session.aiBusy + " msgs=" + messages.size)
    if (stamp == lastAvatarStamp) { Log.d("AVFIX", "refresh skip: same stamp"); return }
    lastAvatarStamp = stamp
    // AI 正在输出时跳过, 避免打断流式渲染(其后的新气泡自然使用新头像)
    // 清池不设前置守卫: 即使 AI 正在流式输出/列表为空, 也必须先让后续 bind 从空池新建(新配置),
    // 否则池化复用旧头像导致"换头像后部分行不跟随"间歇性复现
    if (chatAdapterIsInit()) chatAdapter.clearPool()
    aiAvatarPool.clear()
    Log.d("AVFIX", "refresh pools cleared")
    if (session.aiBusy || messages.isEmpty()) { Log.d("AVFIX", "refresh early-return busy=" + session.aiBusy + " msgs=" + messages.size); return }
    // DiffUtil 不感知头像(areContentsTheSame 只比较文本字段), 池化行 bind 也不更新头像,
    // 重建列表无法让旧气泡换图, 只能遍历可见 ViewHolder 直接替换头像内容
    // (此时形态池与 aiAvatarPool 已清, 未在屏的池化行滚回会走 buildRow 重建出新头像)
    chatRec.post {
        val lm = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val first = lm.findFirstVisibleItemPosition()
        val last = lm.findLastVisibleItemPosition()
        Log.d("AVFIX", "refresh notify first=" + first + " last=" + last)
        if (first < 0 || last < first) return@post
        for (i in first..last) {
            val root = chatRec.findViewHolderForAdapterPosition(i)?.itemView ?: continue
            refreshAvatarsIn(root)
        }
    }
}
