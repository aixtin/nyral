package io.github.aixtin.nyral

// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.chat.ChatRow
import io.github.aixtin.nyral.chat.hasActiveTypewriter
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.count

/** 滚动决策日志(2026-12-12 常驻): 对齐入口有多个提前返回分支, 不滚动时必须能事后看出是哪一条挡的 */
private var alignLogMs = 0L
private const val ALIGN_LOG_INTERVAL_MS = 300L

/** 旋转后的贴底过渡窗口: 布局换向 + 键盘重新弹起需要几个帧才稳定(2026-12-12) */
internal const val ROTATION_FOLLOW_MS = 900L

internal fun scrollLog(s: String) {
    val now = System.currentTimeMillis()
    if (now - alignLogMs < ALIGN_LOG_INTERVAL_MS) return
    alignLogMs = now
    Diag.d("NyralScroll", s)
}

private fun alignLog(s: String) = scrollLog(s)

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
    // preDraw 而非 post(2026-12-22): 静态瞬时压缩时 post 可能跑在 relayout 前,
    // chatRec.height 还是旧全高, gap 算出约 0 空转一帧, 布局压缩后末条掉到折叠线下
    // 再无人补 lift(回前台点输入框消息不上移)。preDraw 在布局后绘制前, gap 是真值。
    // 多帧对账(2026-12-22 晚): 渲染改动(可断行 span 等宽重排/段样式重算/段容器
    // 内边距)会让末条高度在首帧滚动后又变, 一次 scrollBy(gap) 只抬一半就停。
    // 贴底跟随期间连查数帧, gap 不归零就继续补滚, 直到真贴底; 使用者拖动接管即停。
    var attempts = 0
    chatRec.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            attempts++
            val lmA2 = chatRec.layoutManager as? LinearLayoutManager
            val n = chatAdapter.itemCount
            val lastChild = if (lmA2 != null && n > 0) lmA2.findViewByPosition(n - 1) else null
            val cannotLift = lmA2 == null || n == 0 || scrollUserScrolled ||
                chatRec.scrollState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE
            if (cannotLift) {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                chatAlignPending = false
                return true
            }
            if (lastChild == null) {
                scrollLog("lift: 末行未布局 items=$n follow=$imeFollowBottom attempt=$attempts")
                if (imeFollowBottom && attempts < 4) {
                    lmA2?.scrollToPosition(n - 1)
                    chatRec.invalidate()
                    return true
                }
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                chatAlignPending = false
                return true
            }
            val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
            if (gap > dp(16)) {
                scrollLog("lift: gap=$gap follow=$imeFollowBottom " +
                    "userScrolled=$scrollUserScrolled chatH=${chatRec.height} attempt=$attempts")
            }
            if (gap > dp(16) && !imeFollowBottom) {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
                chatAlignPending = false
                return true
            }
            if (gap != 0) {
                chatRec.scrollBy(0, gap)
            }
            // 滚完再查一帧: 高度重测/压缩落地后 gap 可能重新出现(抬一半的来源)
            if (imeFollowBottom && attempts < 4 && gap != 0) {
                chatRec.invalidate()
                return true
            }
            chatRec.viewTreeObserver.removeOnPreDrawListener(this)
            chatAlignPending = false
            return true
        }
    })
}

/** 键盘动画开始前的贴底采样(2026-12-07): 动画中视口逐帧压缩, 原贴底列表的 gap 会瞬间
 *  变成已压缩量(数百 px, 远超容差), 用动画后视口算 gap 无法区分"原本贴底"与"上翻阅读"。
 *  必须在视口变化前(onPrepare/静态 insets 压缩前)采样, 供 imeLiftToBottom 决定是否跟随 */
internal fun MainActivity.imeWasAtBottom(): Boolean {
    if (chatAdapter.itemCount == 0) return true
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return true
    val last = lm.findViewByPosition(chatAdapter.itemCount - 1) ?: return true
    val atBottom = last.bottom - (chatRec.height - chatRec.paddingBottom) <= dp(16)
    // 贴底再上滑(2026-12-23 使用者复现): 已在底部时继续上滑只进 DRAGGING 置
    // scrollUserScrolled, 位置没离开底部、dy=0 不触发 onScrolled 的稳定贴底清除,
    // 标记残留把键盘 lift 挡死(一键到底清标记才恢复)。采样时刻视口未压缩、
    // 几何贴底是真值: 残留标记在此派生解除, 与 resolveUserScrolled 同口径。
    if (atBottom && scrollUserScrolled) {
        scrollUserScrolled = false
        scrollLog("键盘采样贴底 -> scrollUserScrolled=false(派生解除残留标记)")
    }
    return atBottom
}

/** 收尾短回复补显(2026-12-01): 内联呈现后收尾零动作, 信任封顶跟随——但键盘压缩视口、
 *  触摸/抽屉接管都会让锚底中途停, 整行能放进视口的短回复尾部被裁在让位线下
 *  (使用者观感: 短消息不上移, 5 行只显 3 行)。行可完整显示且行顶仍在视口内
 *  (非上翻阅读位)时, 一次贴底补显; 长回复保持封顶阅读位与跳转按钮不动 */
internal fun MainActivity.revealClippedShortReply() {
    chatRec.post {
        // 12-08 键盘抖动根因修复: 上翻停在半屏时点输入框, 几何判定把"使用者拖出的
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
        // 行顶已顶出视口上缘(使用者上翻阅读中)或行顶还在视口下缘外(已滚走): 都不动
        if (row.top < chatRec.paddingTop || row.top > viewBottom) return@post
        chatRec.scrollBy(0, gap)
    }
}

/**
 * 本轮对齐(2026-12-06 抄底重做; 2026-12-08 无状态化重写): 聊天滚动的唯一不变量,
 * 所有滚动入口只调这一个函数。「本轮」= 最后一条使用者消息起到列表末尾。
 * 无状态化(对标竞品流式滚动取证结论): 不再依赖 turnPinned 粘性标记——
 * 钉顶/贴底每帧由当前布局位置派生重判, 状态行高度瞬时膨胀造成的误钉随下一帧自愈;
 * 使用者滚动中让位当帧, 接管语义只由 scrollUserScrolled(真实拖动)承载, 轻按不再冻结跟随。
 * 规则:
 *  - 使用者接管(scrollUserScrolled): 视口不动, 完全交还使用者;
 *  - 本轮高度 > 视口: 使用者消息顶部平移到标题栏下沿(每帧派生, 行顶已在线上则不动,
 *    使用者上翻重读不被拽回——接管标记在拖动时已置位);
 *  - 本轮高度 <= 视口: 贴底对齐, 新内容每帧增量上翻, gap<=0 不滚(delta≤0 自关)。
 * 转折点连续: 高度恰好满屏时使用者行顶正好在 paddingTop, 钉顶位移为 0, 无跳变。
 */
/** 接管标记的派生解除(2026-12-12 死锁修复): 原实现的唯一解除点在 onScrolled 里——
 *  标记置真后 align 直接返回、程序不再滚动, 于是 onScrolled 根本不会再被调用,
 *  标记永久为真直到使用者亲手把列表拖到底。真机取证: 12-12 21:42:21 拖动一次后
 *  每帧 "skip: userScrolled=true" 直到流结束; 旋转屏幕必然踩中。
 *  改为每帧按真实几何派生: 已贴底即恢复跟随。返回 true 表示本次已解除。 */
private fun MainActivity.resolveUserScrolled(): Boolean {
    val atBottom = scrollUserScrolled &&
        chatRec.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
        !chatRec.canScrollVertically(1)
    if (atBottom) {
        scrollUserScrolled = false
        scrollLog("已贴底 -> scrollUserScrolled=false(派生解除, 恢复自动跟随)")
    }
    return atBottom
}

/** 无使用者行(欢迎页/纯系统行)或末行尚未布局时的贴底兜底 */
private fun MainActivity.alignBottomFallback(count: Int, last: android.view.View?) {
    if (last == null) {
        alignLog("bottom: 末行未布局 -> scrollToPosition(${count - 1})")
        (chatRec.layoutManager as? LinearLayoutManager)?.scrollToPosition(count - 1)
        return
    }
    val gap = last.bottom - (chatRec.height - chatRec.paddingBottom)
    alignLog("bottom: 无使用者行 gap=$gap")
    if (gap > 0) chatRec.scrollBy(0, gap)
}

internal fun MainActivity.alignTurnToViewport() {
    val n = chatAdapter.itemCount
    if (n == 0) return
    if (scrollUserScrolled && !resolveUserScrolled()) {
        alignLog("skip: userScrolled=true(使用者拖动/上翻接管中) items=$n")
        return
    }
    // 使用者滚动中(拖动/惯性/程序平滑滚动)让位当帧, 不叠加不fighting
    if (chatRec.scrollState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
        alignLog("skip: scrollState=${chatRec.scrollState}(非 IDLE 让位) items=$n")
        return
    }
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
    val target = chatRows.indexOfLast { it is ChatRow.User }
    val last = lm.findViewByPosition(n - 1)
    val viewBottom = chatRec.height - chatRec.paddingBottom
    if (target < 0 || last == null) {
        alignBottomFallback(n, last)
        return
    }
    val row = lm.findViewByPosition(target)
    if (row == null) {
        // 使用者行已被挤出布局(本轮远超视口)。自动跟随态下这说明视口本来就在末尾附近,
        // 应贴底而不是不动——横屏视口矮时尤其明显(使用者行必然挤出, 旧逻辑直接"不动"
        // 让流式内容完全不再上翻)。真上翻阅读的接管态已在上方 return, 到不了这里。
        alignLog("使用者行 pos=$target 不在布局内(自动跟随态) -> 贴底")
        alignBottomFallback(n, last)
        return
    }
    val avail = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
    if (avail <= 0) return
    if (last.bottom - row.top > avail) {
        // 本轮超过一屏: 使用者消息顶到标题栏下沿。每帧派生: 行顶低于该线(初始落位/
        // 转折点/状态行收起回退)才平移, 已在线上不动——无需粘性标记
        val dy = row.top - chatRec.paddingTop
        alignLog("pin: 本轮高超一屏(turnH=${last.bottom - row.top} avail=$avail) " +
            "rowTop=${row.top} padTop=${chatRec.paddingTop} dy=$dy")
        if (dy != 0) chatRec.smoothScrollBy(0, dy)
        return
    }
    // 本轮不足一屏: 贴底对齐, 增量跟随; gap<=0 不滚
    val gap = last.bottom - viewBottom
    alignLog("follow: gap=$gap lastBottom=${last.bottom} viewBottom=$viewBottom")
    if (gap > 0) chatRec.scrollBy(0, gap)
}

/** AI 是否正在打字输出: 供块容器长按复制守卫(与 makeCopyable 打字中不弹窗一致, 2026-10-02) */
internal fun MainActivity.aiTypewriting(): Boolean = activeAiHolder?.hasActiveTypewriter() == true

/**
 * 一键到底(2026-12-06 抄底): 使用者显式要求看最新(跳转按钮/切会话定位)。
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
