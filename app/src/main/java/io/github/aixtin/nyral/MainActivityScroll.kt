package io.github.aixtin.nyral

import android.media.MediaPlayer
import android.util.Log
import android.view.View
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
/** 键盘弹起贴底跟随(09-24): 静态(非 AI 输出)时键盘顶起压缩视口, 列表同帧上滚让
 *  最新消息底部始终贴住输入框顶; 强制拉回底(翻阅历史中途点输入框也追底——复制粘贴
 *  发送场景必须能看到最新消息)。AI 输出中(aiBusy)完全不响应, 输出结束键盘还开着也
 *  不补抬(保正文阅读位)。post 到下一帧按压缩后真实视口算 gap(同表情抽屉 alignChatToViewport) */
internal fun MainActivity.imeLiftToBottom(force: Boolean = false) {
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
            LogStore.i(LogStore.MAIN, "imeLift jump-to-bottom n=$n")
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


/** 打字机每帧内容增长回调(AiBubbleHolder.tickFrame -> 本方法): 启用同帧锚底;
 *  finished=true 表示本帧刚收尾排版(短正文推完即收尾), typing 已结束也放行注册一次,
 *  由 preDraw 先补偿后停兜住最后一次增长 */
internal fun MainActivity.onTypeGrownFrame(finished: Boolean = false) {
    // 输出完成已置空(09-25): 收尾帧不再注册锚底, 中间态补偿交给 onDone 重建后统一贴底
    if (activeAiHolder == null) return
    if (typeAnchorActive || scrollUserScrolled || chatAdapter.itemCount == 0) return
    // 09-24 追底回填: 删"正文默认停滚"拦截(思考自动滚动已退役, 无闪烁源), 正文打字恢复锚底;
    // 用户上滑守卫(scrollUserScrolled)仍在前一行生效, 上翻阅读即停不互相打扰
    if (activeAiHolder?.hasActiveTypewriter() != true && !finished) return
    typeAnchorActive = true
    chatRec.viewTreeObserver.addOnPreDrawListener(typeAnchorPreDraw)
}

/** 思考/工具状态行增长回调(AiBubbleHolder 状态行更新 -> 本方法): 启用同帧锚底,
 *  与打字锚底同机制; 思考/工具阶段无打字机驱动, 单独注册入口(09-24) */
internal fun MainActivity.onStatusGrown() {
    if (typeAnchorActive || scrollUserScrolled || chatAdapter.itemCount == 0) return
    if (activeAiHolder?.hasStatusRow() != true) return
    typeAnchorActive = true
    chatRec.viewTreeObserver.addOnPreDrawListener(typeAnchorPreDraw)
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

/** 状态行展开/收起锚点位移补偿(09-24): RV 布局锚点行为(贴底时保持 item 底部)会把
 *  状态行顶出视口(向上展开); 用 getLocationInWindow 测展开前后状态行顶部屏幕位移差,
 *  反向 scrollBy 补偿, 状态行原位不动、时间线原地向下展开。中间阅读态位移≈0 自动不滚 */
internal fun MainActivity.scrollToBottom(auto: Boolean = false, force: Boolean = false) {
    Log.d("SCROLLDBG", "scrollToBottom auto=" + auto + " force=" + force + " itemCount=" + chatAdapter.itemCount + " attached=" + chatRec.isAttachedToWindow + " h=" + chatRec.height + " uScroll=" + scrollUserScrolled + " lastVis=" + ((chatRec.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.findLastVisibleItemPosition()))
    if (auto && scrollUserScrolled) {
        return
    }
    if (chatAdapter.itemCount == 0) return
    // 流式追底去抖: 高频 delta 合并, 避免滚动请求堆积与反复重定位
    // force=true 用于收尾/静默渲染等低频关键帧: 文本变高后必须重新对齐, 不能被去抖吞掉
    if (auto && !force) {
        val now = System.currentTimeMillis()
        if (now - lastAutoScrollTs < 25) return
        lastAutoScrollTs = now
    }
    // 同步设 pending 位置(抢在会话打开首个数据布局帧之前生效, 消除"先顶后底"闪跳);
    // 先杀惯性: 滑动途中切会话时 fling 会持续覆盖新锚点导致"停在中间"
    val lmX = chatRec.layoutManager as? LinearLayoutManager
    val lastVisX = lmX?.findLastVisibleItemPosition() ?: -1
    chatRec.stopScroll()
    // 用 != 精确匹配: 切会话时 lastVis 是旧列表布局残留(如旧 72 行的 65), 若用 < 比较会误判
    // "已在新末条"而跳过重定位, RV 锚点错乱先渲染中间位置再被 align 拉底 = 打开长消息会话闪一次
    if (lastVisX != chatAdapter.itemCount - 1) {
        chatRec.scrollToPosition(chatAdapter.itemCount - 1)
    }
    // 修复(2026-09-18): 原先整段包在 chatRec.post{} 里, scrollToPosition 的
    // 顶锚布局帧会先渲染一帧, preDraw 注册晚一帧才补拉底 = 长气泡两帧位置天差地别(顶锚→底部
    // 大跳); 短气泡 gap≈0 无感, 这正是"特定长度才触发"的原因。现在同步注册 preDraw:
    // 本帧 layout(顶锚)完成后、绘制前同帧执行 align 拉底, 单帧直达底部无中间态上屏
    if (chatAdapter.itemCount == 0) return
    val n = chatAdapter.itemCount
    // 绝对底部对齐: 末条长文高度>视口时 scrollToPosition 只能让其可见无法贴底,
    // 布局完成后按差值一次拉齐; 用末条子 View 真实像素差而非 range 估算
    // (变高消息下 computeVerticalScrollRange 基于平均行高, 估算严重失真会拉错位置)
    val align = Runnable {
        if (auto && scrollUserScrolled) return@Runnable
        if (chatAdapter.itemCount != n) return@Runnable
        pendingAlign--
        val lmA = chatRec.layoutManager as? LinearLayoutManager
        val lastChild = lmA?.findViewByPosition(n - 1)
            ?: lmA?.getChildAt((lmA?.childCount ?: 1) - 1)
        val gap = if (lastChild != null) {
            lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
        } else {
            val target = chatRec.computeVerticalScrollRange() - chatRec.computeVerticalScrollExtent()
            target - chatRec.computeVerticalScrollOffset()
        }
        if (gap != 0) {
            Log.d("SCROLLDBG", "align gap=" + gap + " n=" + n + " lastChild=" + (lastChild != null) + " h=" + chatRec.height + " lastVis=" + (lmA?.findLastVisibleItemPosition()))
            chatRec.scrollBy(0, gap)
        } else {
            Log.d("SCROLLDBG", "align gap=0 n=" + n + " lastChild=" + (lastChild != null) + " h=" + chatRec.height + " lastVis=" + (lmA?.findLastVisibleItemPosition()))
        }
    }
    pendingAlign++
    val vto = chatRec.viewTreeObserver
    val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            chatRec.viewTreeObserver.removeOnPreDrawListener(this)
            if (pendingAlign > 0) align.run()
            return true
        }
    }
    vto.addOnPreDrawListener(preDraw)
    // 兜底: preDraw 未触发时 200ms 后对齐一次(并清掉监听)
    chatRec.postDelayed({
        chatRec.viewTreeObserver.removeOnPreDrawListener(preDraw)
        if (pendingAlign > 0) align.run()
    }, 200)
}

/** AI 是否正在打字输出: 供块容器长按复制守卫(与 makeCopyable 打字中不弹窗一致, 2026-10-02) */
internal fun MainActivity.aiTypewriting(): Boolean = activeAiHolder?.hasActiveTypewriter() == true
