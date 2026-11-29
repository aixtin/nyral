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

/** 流式收尾定位(2026-10-27 长短分流; 2026-11-30 封顶跟随改造):
 *  打字期间视口最多顶到回答开头(封顶跟随), 收尾时长短回复各就各位:
 *  - 回答整体能在一屏内完整放下(短回复) → 贴底(防末行被输入框遮挡)
 *  - 超长 → 回答开头顶对齐列表顶(封顶后通常已在该位, 此调用为兜底)
 *  firstIdx = 本轮回答首条 AI 行下标。 */
internal fun MainActivity.scrollAnswerFinish(firstIdx: Int) {
    if (scrollUserScrolled) return
    val n = chatAdapter.itemCount
    if (n == 0) return
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
    chatRec.stopScroll()
    // 封顶跟随(2026-11-30)后收尾不再"先跳底再回顶": 长回复视口已停在回答开头,
    // 短回复本就贴底; 此处仅作兜底测量, 首尾行按当前布局可见性分流
    val decide = Runnable {
        if (scrollUserScrolled) return@Runnable
        if (chatAdapter.itemCount != n) return@Runnable
        val bottomEdge = chatRec.height - chatRec.paddingTop - chatRec.paddingBottom
        val first = lm.findViewByPosition(firstIdx)
        val last = lm.findViewByPosition(n - 1)
        val fits = first != null && last != null &&
            first.top >= chatRec.paddingTop && last.bottom <= bottomEdge + chatRec.paddingTop
        if (fits) {
            // 短回复: 照旧贴底(含 150ms 延迟补一次, 覆盖渲染后增高的末行)
            scrollToBottom(auto = true, force = true)
            chatRec.postDelayed({
                if (!scrollUserScrolled) scrollToBottom(auto = true, force = true)
            }, 150)
        } else {
            // 长回复: 首条 AI 行顶对齐列表顶(scrollToPositionWithOffset 一次性精确到位)
            lm.scrollToPositionWithOffset(firstIdx, chatRec.paddingTop)
            // 程序化滚动后刷新回到底部悬浮球; scrollToPositionWithOffset 下一帧才布局,
            // 立即判断 canScrollVertically 仍是旧位置, 延迟到布局完成后刷新
            chatRec.postDelayed({ updateJumpFab() }, 120)
        }
    }
    val vto = chatRec.viewTreeObserver
    val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            chatRec.viewTreeObserver.removeOnPreDrawListener(this)
            decide.run()
            return true
        }
    }
    vto.addOnPreDrawListener(preDraw)
    chatRec.postDelayed({
        chatRec.viewTreeObserver.removeOnPreDrawListener(preDraw)
    }, 200)
}
