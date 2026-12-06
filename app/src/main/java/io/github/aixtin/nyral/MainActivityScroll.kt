package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager

/** 键盘弹起贴底跟随(09-24): 静态(非 AI 输出)时键盘顶起压缩视口, 列表同帧上滚让
 *  最新消息底部始终贴住输入框顶; 强制拉回底(翻阅历史中途点输入框也追底——复制粘贴
 *  发送场景必须能看到最新消息)。AI 输出中(aiBusy)完全不响应, 输出结束键盘还开着也
 *  不补抬(保正文阅读位)。post 到下一帧按压缩后真实视口算 gap(同表情抽屉 alignChatToViewport) */
internal fun MainActivity.imeLiftToBottom(force: Boolean = false) {
    if (turnPinned) return
    if (session.aiBusy) return
    if (chatAdapter.itemCount == 0) return
    // 键盘收起视口变高后, 短回复尾部可能仍停在让位线下(收尾时键盘未收): 先补显再走贴底判断
    revealClippedShortReply()
    // D28(2026-11-30) 青春版同款机制: 列表不在底部(用户上翻阅读中)时键盘顶起不拉底,
    // 保持阅读位置; 贴底态才跟随视口压缩上移。以真实滚动位置为准, 不依赖触摸标记
    // (气泡可点击时 DOWN 被子 view 消费, scrollUserScrolled 收不到置位)
    if (chatRec.canScrollVertically(1)) return
    chatRec.post {
        val lmA = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val n = chatAdapter.itemCount
        if (n == 0) return@post
        val lastChild = lmA.findViewByPosition(n - 1)
        if (lastChild != null) {
            val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
            // 默认仅内容溢出视口底时下滚贴底; force(输出完成重建后)则无论正负都滚到贴底,
            // 消除"重建后视口留白未滚到底"造成的空隙(09-25)
            if (gap > 0 || (force && gap != 0)) chatRec.scrollBy(0, gap)
        } else {
            lmA.scrollToPosition(n - 1)   // 翻阅历史中: 强制拉回最新
        }
    }
}


/** 收尾短回复补显(2026-12-01): 内联呈现后收尾零动作, 信任封顶跟随——但键盘压缩视口、
 *  触摸/抽屉接管都会让锚底中途停, 整行能放进视口的短回复尾部被裁在让位线下
 *  (用户观感: 短消息不上移, 5 行只显 3 行)。行可完整显示且行顶仍在视口内
 *  (非上翻阅读位)时, 一次贴底补显; 长回复保持封顶阅读位与跳转按钮不动 */
internal fun MainActivity.revealClippedShortReply() {
    chatRec.post {
        val lm = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val n = chatAdapter.itemCount
        if (n == 0) return@post
        val row = lm.findViewByPosition(n - 1) ?: return@post
        val viewBottom = chatRec.height - chatRec.paddingBottom
        val gap = row.bottom - viewBottom
        if (gap <= 0) return@post
        // 整行放得进视口才补: 长回复是封顶阅读位(开头钉顶), 补底会把用户拽到结尾
        if (row.height > chatRec.height - chatRec.paddingTop - chatRec.paddingBottom) return@post
        // 行顶已顶出视口上缘(用户上翻阅读中)或行顶还在视口下缘外(已滚走): 都不动
        if (row.top < chatRec.paddingTop || row.top > viewBottom) return@post
        chatRec.scrollBy(0, gap)
    }
}


/** 用户接管滚动(09-24): 点击状态行展开/收起思考/工具时间线时, 点击落在可点击子 view 上,
 *  RV 的 onTouch(ACTION_DOWN 置 scrollUserScrolled)不触发, 自动滚动源畅通会把视口拉底;
 *  展开/收起点击视同用户接管, 置标记掐断一切自动拉底(贴底或下轮发送时自动复位) */
internal fun MainActivity.markUserTakeover() {
    scrollUserScrolled = true
}

/** 流式状态行展开/收起后的滚动补偿(09-24): 状态行 col 高度变化引起 RV 布局漂移,
 *  用 getLocationInWindow 实测展开前后 col 顶部窗口位移差, 反向 scrollBy 钉住原位 */
internal fun MainActivity.compensateStatusToggle(col: View, colH0: Int, colBaseY: Int = -1) {
    chatRec.post {
        val loc = IntArray(2)
        col.getLocationInWindow(loc)
        val delta = if (colBaseY >= 0) loc[1] - colBaseY else col.height - colH0
        if (delta != 0) chatRec.scrollBy(0, delta)
    }
}

/**
 * 本轮对齐(2026-12-06 抄底重做): 聊天滚动的唯一不变量, 所有滚动入口只调这一个函数。
 * 「本轮」= 最后一条用户消息起到列表末尾。规则:
 *  - 用户接管(scrollUserScrolled)或本轮已钉住(turnPinned): 视口不动, 完全交还用户;
 *  - 本轮高度 > 视口: 把用户消息顶部平移到标题栏下沿(paddingTop)然后钉住不再动,
 *    用户从头往下自己翻;
 *  - 本轮高度 <= 视口: 贴底对齐, 新内容每帧增量上翻, 翻到整轮全部看得见为止,
 *    没有新内容就不滚, 底部不留空白。
 * 转折点连续: 高度恰好满屏时用户行顶正好在 paddingTop, 钉顶位移为 0, 无跳变。
 */
internal fun MainActivity.alignTurnToViewport() {
    if (turnPinned || scrollUserScrolled) return
    if (chatAdapter.itemCount == 0) return
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
    val target = chatRows.indexOfLast { it is ChatRow.User }
    val last = lm.findViewByPosition(chatAdapter.itemCount - 1)
    if (target < 0 || last == null) {
        // 无用户行(欢迎页/纯系统行)或末行尚未布局: 贴底兜底
        if (last == null) lm.scrollToPosition(chatAdapter.itemCount - 1)
        else {
            val gap = last.bottom - (chatRec.height - chatRec.paddingBottom)
            if (gap > 0) chatRec.scrollBy(0, gap)
        }
        return
    }
    val row = lm.findViewByPosition(target)
    if (row == null) {
        // 用户行已被挤出布局(本轮远超视口): 直接按 offset 落位钉住
        lm.scrollToPositionWithOffset(target, chatRec.paddingTop)
        turnPinned = true
        return
    }
    val avail = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
    if (avail <= 0) return
    if (last.bottom - row.top > avail) {
        // 本轮超过一屏: 用户消息顶到标题栏下沿, 钉住, 之后视口不动
        val dy = row.top - chatRec.paddingTop
        if (dy != 0) chatRec.smoothScrollBy(0, dy)
        turnPinned = true
        return
    }
    // 本轮不足一屏: 贴底对齐, 增量跟随
    val gap = last.bottom - (chatRec.height - chatRec.paddingBottom)
    if (gap > 0) chatRec.scrollBy(0, gap)
}

/** AI 是否正在打字输出: 供块容器长按复制守卫(与 makeCopyable 打字中不弹窗一致, 2026-10-02) */
internal fun MainActivity.aiTypewriting(): Boolean = activeAiHolder?.hasActiveTypewriter() == true

/**
 * 一键到底(2026-12-06 抄底): 用户显式要求看最新(跳转按钮/切会话定位)。
 * 复位两标记后直接落底, 不做本轮判断——钉住的长轮也允许拉到底。
 */
internal fun MainActivity.jumpToBottom() {
    turnPinned = false
    scrollUserScrolled = false
    if (chatAdapter.itemCount == 0) return
    chatRec.stopScroll()
    chatRec.scrollToPosition(chatAdapter.itemCount - 1)
    chatRec.post {
        if (scrollUserScrolled) return@post
        val lmA = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val lastChild = lmA.findViewByPosition(chatAdapter.itemCount - 1) ?: return@post
        val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
        if (gap != 0) chatRec.scrollBy(0, gap)
    }
}
