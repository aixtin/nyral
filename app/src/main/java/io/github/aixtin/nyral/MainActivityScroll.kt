package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager

/** 视口变化贴底跟随(09-24 建立, 2026-12-07 抄底统一): 键盘/抽屉压缩或恢复视口后,
 *  以真实滚动位置决定是否跟随——内容底距视口底在容差内(贴底/惯性落点差之毫厘)则
 *  对齐贴底, 最新消息始终可见; 上翻阅读态保持阅读位不动。不查接管标记, 纯位置派生:
 *  钉顶/接管态必然不在贴底容差内, 位置检查天然涵盖; 旧版"先查标记再查精确贴底"的
 *  双重守卫依赖交互历史, 是"键盘抬起随机失效、一键到底清标记后才恢复"的根因。
 *  AI 输出中不响应(保正文阅读位, 输出结束键盘还开着也不补抬)。
 *  post 到下一帧按变化后真实视口算 gap, 合并节流防掉帧补偿堆积(原 alignChatToViewport 机制,
 *  2026-12-07 起本函数为其唯一实现, alignChatToViewport 已删)。 */
internal fun MainActivity.imeLiftToBottom() {
    if (session.aiBusy) return
    if (chatAdapter.itemCount == 0) return
    // 键盘收起视口变高后, 短回复尾部可能仍停在让位线下(收尾时键盘未收): 先补显再走贴底判断
    revealClippedShortReply()
    if (chatAlignPending) return
    chatAlignPending = true
    chatRec.post {
        chatAlignPending = false
        if (chatRec.scrollState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) return@post
        val lmA2 = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val n = chatAdapter.itemCount
        if (n == 0) return@post
        val lastChild = lmA2.findViewByPosition(n - 1) ?: return@post
        val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
        if (gap > dp(16) && !imeFollowBottom) return@post
        if (gap != 0) {
            chatRec.scrollBy(0, gap)
        }
    }
}

/** 键盘动画开始前的贴底采样(2026-12-07): 动画中视口逐帧压缩, 原贴底列表的 gap 会瞬间
 *  变成已压缩量(数百 px, 远超容差), 用动画后视口算 gap 无法区分"原本贴底"与"上翻阅读"。
 *  必须在视口变化前(onPrepare/静态 insets 压缩前)采样, 供 imeLiftToBottom 决定是否跟随 */
internal fun MainActivity.imeWasAtBottom(): Boolean {
    if (chatAdapter.itemCount == 0) return true
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return true
    val last = lm.findViewByPosition(chatAdapter.itemCount - 1) ?: return true
    return last.bottom - (chatRec.height - chatRec.paddingBottom) <= dp(16)
}

/** 收尾短回复补显(2026-12-01): 内联呈现后收尾零动作, 信任封顶跟随——但键盘压缩视口、
 *  触摸/抽屉接管都会让锚底中途停, 整行能放进视口的短回复尾部被裁在让位线下
 *  (用户观感: 短消息不上移, 5 行只显 3 行)。行可完整显示且行顶仍在视口内
 *  (非上翻阅读位)时, 一次贴底补显; 长回复保持封顶阅读位与跳转按钮不动 */
internal fun MainActivity.revealClippedShortReply() {
    chatRec.post {
        // 12-08 键盘抖动根因修复: 上翻停在半屏时点输入框, 几何判定把"用户拖出的
        // 阅读位"误当"键盘裁尾", 连跳 281px+19px 拽到底(真机取证 SCROLLDBG
        // REVEAL_SCROLL)。补显只服务跟随位被键盘裁尾的场景, 接管语义与全局滚动一致
        if (scrollUserScrolled) return@post
        val lm = chatRec.layoutManager as? LinearLayoutManager ?: return@post
        val n = chatAdapter.itemCount
        if (n == 0) return@post
        val row = lm.findViewByPosition(n - 1) ?: return@post
        val viewBottom = chatRec.height - chatRec.paddingBottom
        val gap = row.bottom - viewBottom
        if (gap <= 0) return@post
        // 整轮放得进视口才补(12-09 判据修正): 长回复是封顶阅读位(开头钉顶, D26),
        // 旧判据只量末行高度——多段长回复末行可以很矮但本轮远超一屏, 放行后把视口
        // 从钉顶位拽到回复尾部(真机取证 REVEAL_SCROLL dy=420, "尾部闪出来")
        val availR = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
        val targetR = chatRows.indexOfLast { it is ChatRow.User }
        if (targetR >= 0) {
            val userRowR = lm.findViewByPosition(targetR)
            if (userRowR != null && row.bottom - userRowR.top > availR) return@post
        }
        // 行顶已顶出视口上缘(用户上翻阅读中)或行顶还在视口下缘外(已滚走): 都不动
        if (row.top < chatRec.paddingTop || row.top > viewBottom) return@post
        chatRec.scrollBy(0, gap)
    }
}

/** 用户接管滚动(09-24): 点击状态行展开/收起思考/工具时间线时, 点击落在可点击子 view 上,
 *  RV 的 onTouch 不触发, 自动滚动源畅通会把视口拉底;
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
 * 本轮对齐(2026-12-06 抄底重做; 2026-12-08 无状态化重写): 聊天滚动的唯一不变量,
 * 所有滚动入口只调这一个函数。「本轮」= 最后一条用户消息起到列表末尾。
 * 无状态化(对标竞品流式滚动取证结论): 不再依赖 turnPinned 粘性标记——
 * 钉顶/贴底每帧由当前布局位置派生重判, 状态行高度瞬时膨胀造成的误钉随下一帧自愈;
 * 用户滚动中让位当帧, 接管语义只由 scrollUserScrolled(真实拖动)承载, 轻按不再冻结跟随。
 * 规则:
 *  - 用户接管(scrollUserScrolled): 视口不动, 完全交还用户;
 *  - 本轮高度 > 视口: 用户消息顶部平移到标题栏下沿(每帧派生, 行顶已在线上则不动,
 *    用户上翻重读不被拽回——接管标记在拖动时已置位);
 *  - 本轮高度 <= 视口: 贴底对齐, 新内容每帧增量上翻, gap<=0 不滚(delta≤0 自关)。
 * 转折点连续: 高度恰好满屏时用户行顶正好在 paddingTop, 钉顶位移为 0, 无跳变。
 */
internal fun MainActivity.alignTurnToViewport() {
    if (scrollUserScrolled) return
    if (chatAdapter.itemCount == 0) return
    // 用户滚动中(拖动/惯性/程序平滑滚动)让位当帧, 不叠加不fighting
    if (chatRec.scrollState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) return
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
    val target = chatRows.indexOfLast { it is ChatRow.User }
    val last = lm.findViewByPosition(chatAdapter.itemCount - 1)
    if (target < 0 || last == null) {
        // 无用户行(欢迎页/纯系统行)或末行尚未布局: 贴底兜底
        if (last == null) {
            lm.scrollToPosition(chatAdapter.itemCount - 1)
        }
        else {
            val gap = last.bottom - (chatRec.height - chatRec.paddingBottom)
            if (gap > 0) chatRec.scrollBy(0, gap)
        }
        return
    }
    val row = lm.findViewByPosition(target)
    if (row == null) {
        // 用户行已被挤出布局(本轮远超视口, 用户正在中段阅读): 不动, 交还用户
        return
    }
    val avail = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
    if (avail <= 0) return
    if (last.bottom - row.top > avail) {
        // 本轮超过一屏: 用户消息顶到标题栏下沿。每帧派生: 行顶低于该线(初始落位/
        // 转折点/状态行收起回退)才平移, 已在线上不动——无需粘性标记
        val dy = row.top - chatRec.paddingTop
        if (dy != 0) chatRec.smoothScrollBy(0, dy)
        return
    }
    // 本轮不足一屏: 贴底对齐, 增量跟随; gap<=0 不滚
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
    scrollUserScrolled = false
    if (chatAdapter.itemCount == 0) return
    chatRec.stopScroll()
    chatRec.scrollToPosition(chatAdapter.itemCount - 1)
    // 12-09: 补偿滚动从 post 改为 preDraw —— 会话打开走布局冻结, 解冻后的布局在帧内
    // 完成, post 跑在布局之前空转(取证 JUMP_POST_NULL); 末行高过视口时首帧会停在
    // 末行顶部无人纠正。preDraw 在布局后、绘制前执行, 补齐一次, 中间帧不上屏。
    chatRec.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            chatRec.viewTreeObserver.removeOnPreDrawListener(this)
            if (scrollUserScrolled) return true
            val lmA = chatRec.layoutManager as? LinearLayoutManager ?: return true
            val lastChild = lmA.findViewByPosition(chatAdapter.itemCount - 1) ?: return true
            val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
            if (gap != 0) {
                chatRec.scrollBy(0, gap)
            }
            return true
        }
    })
}
