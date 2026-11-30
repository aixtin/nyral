package io.github.aixtin.nyral

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.text.SpannableStringBuilder
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.render.SegmentStreamApplier
/** 取/建块容器: 首块时把懒挂的占位 TextView 原位换成块容器(全程只换这一次) */
internal fun AiBubbleHolder.ensureBlockContainer(b: AiBubbleHolder.ContentBlock): MdBlocksView? {
    b.blocksView?.let { return it }
    val tv = b.view ?: (attachContentView(b) ?: return null)
    return ensureBlocksView(b, tv)
}

/** D30 段式容器: 把占位 TextView 原位替换为纵向 LinearLayout(段式增量渲染容器) */
internal fun AiBubbleHolder.ensureSegContainer(b: AiBubbleHolder.ContentBlock): LinearLayout? {
    b.segApplier?.container?.let { return it }
    val tv = b.view ?: (attachContentView(b) ?: return null)
    val c = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        if (agentWideBody()) {
            setPadding(0, host.dp(2), 0, host.dp(2))
            layoutParams = tv.layoutParams
        } else if (ModeConfig.actionTrack()) {
            setPadding(host.dp(Ui.SP1), host.dp(2), host.dp(Ui.SP1), host.dp(2))
            layoutParams = tv.layoutParams
        } else {
            setPadding(0, host.dp(Ui.SP2), 0, host.dp(Ui.SP2))
            layoutParams = tv.layoutParams
        }
    }
    // 替换: 摘除占位 TextView, 原位挂段容器(保持气泡顺序/边距)
    val parent = tv.parent as? ViewGroup
    if (parent != null) {
        val idx = parent.indexOfChild(tv)
        parent.removeView(tv)
        parent.addView(c, idx)
    }
    // 长按弹原文本(与块容器一致)
    c.setOnLongClickListener {
        if (host.aiTypewriting()) return@setOnLongClickListener false
        host.openRawText(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
        true
    }
    c.isLongClickable = true
    b.segApplier = SegmentStreamApplier(host.renderCore()).also { it.bind(c) }
    return c
}

/** 段式容器退役(产物卡标签中途出现): 摘容器清状态, 回退旧块化路径重渲 */
internal fun AiBubbleHolder.teardownSeg(b: AiBubbleHolder.ContentBlock) {
    b.segApplier?.container?.let { c -> (c.parent as? ViewGroup)?.removeView(c) }
    b.segApplier?.release()
    b.segApplier = null
    b.lastSegApplyNs = 0L
    b.view = null   // 原占位 TextView 已随容器摘除, 旧路径重新懒挂
}

/** 闲置兜底: 模型停顿(调工具/网络卡)时不满阈值也上屏, 避免长时间僵住 */
internal fun AiBubbleHolder.scheduleChunkIdle(b: AiBubbleHolder.ContentBlock) {
    cancelChunkIdle(b)
    val r = Runnable { b.chunkIdle = null; emitChunks(b, final = false, idle = true) }
    b.chunkIdle = r
    uiHandler.postDelayed(r, CHUNK_IDLE_MS)
}

internal fun AiBubbleHolder.cancelChunkIdle(b: AiBubbleHolder.ContentBlock) {
    b.chunkIdle?.let { uiHandler.removeCallbacks(it) }
    b.chunkIdle = null
}

/** 懒挂正文气泡视图(09-24 空气泡修复): 首个非空白字符到达才创建, 挂载后立即渲染
 *  已推进的打字机进度(空白期 shownLen 已推进但无视图可渲), 并通知主层正文顶定位。
 *  静默分层(阶段4): 视图挂载推迟到收尾/封段占位, 本函数仅收尾成品挂载使用,
 *  不再显示打字机进度(静默期无打字), 内容由 finishTypeRender 一次性填充 */
internal fun AiBubbleHolder.attachContentView(b: AiBubbleHolder.ContentBlock): TextView? {
    val tv = TextView(host).apply {
        movementMethod = android.text.method.LinkMovementMethod.getInstance()
        textSize = 15f
        setTextColor(BUBBLE_AI_TEXT)
        setLineSpacing(host.dp(3).toFloat(), 1.45f)
        includeFontPadding = false
        if (agentWideBody()) {
            // 单轨折叠流(2026-10-25): 正文全宽直排无框(无气泡背景/阴影, 不缩进), 打字机照旧
            setPadding(0, host.dp(2), 0, host.dp(2))
            maxWidth = host.chatMaxW()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = host.dp(2)
                bottomMargin = host.dp(Ui.SP2)
            }
        } else if (ModeConfig.actionTrack()) {
            // 行动轨道(方案A): 正文走无框文本轨道, 缩进到珠子列右侧, 打字机照旧
            setPadding(host.dp(Ui.SP1), host.dp(2), host.dp(Ui.SP1), host.dp(2))
            maxWidth = maxW - host.dp(24)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = host.dp(Ui.SP6)   // 与行动行珠子列对齐(spine 20dp + margin 4dp)
                topMargin = host.dp(2)
                bottomMargin = host.dp(Ui.SP2)
            }
        } else {
            // D29: 垂直 padding 对齐静态恢复(SP2), 消除收尾显现/重建时正文下跳 6dp
            setPadding(0, host.dp(Ui.SP2), 0, host.dp(Ui.SP2))   // D2: Discord 行式, 正文无底色
            maxWidth = maxW
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = host.dp(Ui.SP2)
                bottomMargin = host.dp(Ui.SP1)
            }
        }
    }
    val block = b
    host.makeCopyable(tv) {
        val rawB = ModeConfig.stripChatProtocolPrefix(block.text.toString())
        if (ModeConfig.chatPlainText()) stripMarkdownForChat(rawB) else rawB
    }
    b.view = tv
    addChatBubble(tv)
    return tv
}

/** 是否存在正在输出(打字/逐字未收尾)的正文段: 供 MainActivity 锚底注册/长按守卫判断;
 *  流式渐显(2026-10-29): 活段逐字上屏期(已挂视图未封段的非表格段)视同打字期 */
internal fun AiBubbleHolder.hasActiveTypewriter(): Boolean =
    contentBlocks.any { it.typeActive || (!it.done && !it.isTable && it.view != null) || (!it.done && it.chunked) }

// ===== 静默分层(阶段4): 正文输出期排版与 UI 解耦, 收尾原位显现 =====

/** 封段占位: 段在输出中被截断(思考/工具/超长分片插入)时, 挂空占位保持时间线顺序,
 *  成品留待收尾 revealContent 原位显现; 未挂过视图且非空白才挂(空白段走空气泡修复丢弃) */
internal fun AiBubbleHolder.sealContentPlaceholder(b: AiBubbleHolder.ContentBlock) {
    if (b.view != null || b.text.isBlank()) return
    val ph = TextView(host).apply {
        textSize = 15f
        setTextColor(BUBBLE_AI_TEXT)
        setLineSpacing(host.dp(3).toFloat(), 1.45f)
        includeFontPadding = false
        if (agentWideBody()) {
            // 单轨折叠流(2026-10-25): 占位与正文一致全宽无框
            setPadding(0, host.dp(2), 0, host.dp(2))
            maxWidth = host.chatMaxW()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = host.dp(2)
                bottomMargin = host.dp(Ui.SP2)
            }
        } else if (ModeConfig.actionTrack()) {
            setPadding(host.dp(Ui.SP1), host.dp(2), host.dp(Ui.SP1), host.dp(2))
            maxWidth = maxW - host.dp(24)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = host.dp(Ui.SP6)
                topMargin = host.dp(2)
                bottomMargin = host.dp(Ui.SP2)
            }
        } else {
            // D29: 垂直 padding 对齐静态恢复(SP2), 消除收尾显现/重建时正文下跳 6dp
            setPadding(0, host.dp(Ui.SP2), 0, host.dp(Ui.SP2))   // D2: Discord 行式, 正文无底色
            maxWidth = maxW
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = host.dp(Ui.SP2)
                bottomMargin = host.dp(Ui.SP1)
            }
        }
    }
    b.view = ph
    addChatBubble(ph)
    b.shownLen = b.text.length   // 占位即全文: 封段段收尾不再有打字节奏(打字机已让位)
}

/** 静默排版(方案B 块化): 完整文本块化解析一次暂存(pendingBlocks), 收尾直接上屏不再二次排版;
 *  含附件(att://)因卡片挂载依赖视图, 推迟到收尾由 finishTypeRender 走 markwon */
internal fun AiBubbleHolder.renderSilent(b: AiBubbleHolder.ContentBlock) {
    if (b.renderedSilent || b.text.isBlank()) return
    b.renderedSilent = true
    if (ModeConfig.chatPlainText()) return
    if (b.segApplier != null) return   // 段式流式: 成品由 segFinal 上屏, 不走块化暂存
    val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim()
    if (stripped.isEmpty()) return
    if (stripped.contains("att://")) return   // 附件走收尾 markwon(需视图挂卡片)
    if (b.isTable && !stripped.contains("\uD83D\uDCE6 产物")) return   // 表格段: 新渲染核心收尾
    // 方案B: 文本流统一转块列表(文本块/表格块), 表格不再走 RoundedTableRowSpan 自绘
    b.pendingBlocks = MdToBlocks.render(stripped)
}

/** 收尾显现: 段成品原位上屏(占位淡出+文字淡入), 每段只执行一次;
 *  方案B 块化: pendingBlocks 非空 -> 占位淡出后挂 MdBlocksView 成品(块化布局),
 *  无块化(att:///异常)由 finishTypeRender 先上屏, 本函数兜底直接可见(无闪帧) */
internal fun AiBubbleHolder.revealContent(b: AiBubbleHolder.ContentBlock) {
    if (b.revealed) return
    if (b.segApplier != null) {   // 段式流式: 成品已在屏, 无需显现动画
        b.revealed = true
        removeBodyDots()
        return
    }
    b.revealed = true
    val tv = b.view ?: return
    val blocks = b.pendingBlocks
    if (blocks != null) {
        // 块化成品: 空占位/raw(alpha 1)淡出 -> 块容器淡入原位切换
        val fadeOut = tv.animate().alpha(0f).setDuration(120).setInterpolator(DecelerateInterpolator())
        fadeOut.withEndAction {
            val bv = ensureBlocksView(b, tv)
            bv.bindBlocks(blocks)
            keepBubbleWidth(b, bv)
            bv.alpha = 0f   // 换上的成品从 0 淡入, 与占位淡出衔接成一次交叉淡变
            bv.animate().alpha(1f).setDuration(140).setInterpolator(AccelerateInterpolator()).start()
        }
        // 兜底(动画取消): 滑出屏幕 detach 会取消淡出, withEndAction 不执行 -> 块容器永不挂载、
        // 气泡永久空白; onAnimationCancel 在此直接原位上屏成品(无动画), 正常结束路径不受影响
        fadeOut.setListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) {
                tv.alpha = 1f
                val bv = ensureBlocksView(b, tv)
                bv.bindBlocks(blocks)
                keepBubbleWidth(b, bv)
                bv.alpha = 1f
            }
        })
        fadeOut.start()
    } else if (b.pendingSpanned != null) {
        // 旧路径暂存(att:// 走 markwon 等): 占位淡出 -> 成品淡入
        val spanned = b.pendingSpanned
        val fadeOut = tv.animate().alpha(0f).setDuration(120).setInterpolator(DecelerateInterpolator())
        fadeOut.withEndAction {
            tv.text = spanned
            applyArtifactCardPadding(tv)
            keepBubbleWidth(b, tv)
            tv.animate().alpha(1f).setDuration(140).setInterpolator(AccelerateInterpolator()).start()
        }
        // 兜底(动画取消): 与块化路径同理, 淡出被取消时直接上屏成品防空白
        fadeOut.setListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) {
                tv.text = spanned
                applyArtifactCardPadding(tv)
                keepBubbleWidth(b, tv)
                tv.alpha = 1f
            }
        })
        fadeOut.start()
    } else {
        // 无暂存段(att:// 走 markwon 上屏等): 文本已就位, 直接可见, 不做二次动画
        tv.alpha = 1f
    }
    removeBodyDots()
}

/** 方案B: 把当前占位 TextView 原位替换为 MdBlocksView 块容器(气泡外壳与占位一致),
 *  已创建则直接复用(幂等); 边框/表头底色与 mdTableTheme 同源(Ui.PRIMARY/Ui.INPUT_BG) */
internal fun AiBubbleHolder.ensureBlocksView(b: AiBubbleHolder.ContentBlock, tv: TextView): MdBlocksView {
    b.blocksView?.let { return it }
    val bv = MdBlocksView(host).apply {
        if (agentWideBody()) {
            // 单轨折叠流(2026-10-25): 块容器与占位一致全宽无框
            setPadding(0, host.dp(2), 0, host.dp(2))
            layoutParams = tv.layoutParams
        } else if (ModeConfig.actionTrack()) {
            // 行动轨道(方案A): 正文无框文本轨道, 块容器缩进与占位一致
            setPadding(host.dp(Ui.SP1), host.dp(2), host.dp(Ui.SP1), host.dp(2))
            layoutParams = tv.layoutParams
        } else {
            // D29: 垂直 padding 对齐静态恢复(SP2), 消除收尾显现/重建时正文下跳 6dp
            setPadding(0, host.dp(Ui.SP2), 0, host.dp(Ui.SP2))   // D2: Discord 行式, 块容器无底色
            layoutParams = tv.layoutParams
        }
    }
    // 替换: 占位淡出后摘除原 TextView, 在原位挂块容器(保持气泡顺序/边距)
    val parent = tv.parent as? ViewGroup
    if (parent != null) {
        val idx = parent.indexOfChild(tv)
        parent.removeView(tv)
        parent.addView(bv, idx)
    }
    // 可用宽 = 占位 maxWidth - 块容器自身左右 padding(表格实际可摆放空间,
    // 否则表格按未减 padding 的宽度计算 -> 恒超宽被横滑裁剪, 右边框缺失)
    val padH = when {
        agentWideBody() -> 0
        ModeConfig.actionTrack() -> host.dp(Ui.SP2)
        else -> host.dp(Ui.SP6)
    }
    bv.setRenderContext(tv.maxWidth, tv.maxWidth - padH, BUBBLE_AI_TEXT, Ui.STROKE, Ui.SURFACE)
    // 长按复制(2026-10-02): 块容器取代占位 TextView 后原 makeCopyable 监听随 TextView 摘除,
    // 需在块容器上重建长按入口(与用户侧一致弹原文本对话框)
    // 块级增量: 容器在首块即建(全文未到), 长按必须实时取当前全文, 不能用建容器时的快照
    bv.setOnLongClickListener {
        if (host.aiTypewriting()) return@setOnLongClickListener false
        host.openRawText(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
        true
    }
    bv.isLongClickable = true
    b.blocksView = bv
    return bv
}

/** 静默分层正文快照(持久化用): 富文本上屏前取其文本, 收尾显现后直接取成品文本 */
internal fun AiBubbleHolder.contentSnapshot(): String {
    val sb = StringBuilder()
    for (b in contentBlocks) {
        if (b.text.isBlank()) continue
        if (sb.isNotEmpty()) sb.append('\n')
        // 方案B: 块化段成品在 blocksView, 原占位已摘除(无 text), 直接取原始 MD(所见即原文);
        // 未块化段沿用旧逻辑(成品 text 优先)
        if (b.blocksView != null || b.segApplier != null) {
            sb.append(ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim())
            continue
        }
        val v = b.view   // 局部捕获: 成员 var 不能智能转换
        // 附件/产物段(2026-11-02): 成品视图文本是"📦 产物 · x"展示形态, 不含 att:// 引用,
        // 持久化用它会把产物链接弄丢 -> 一律落原始 MD
        if (v != null && b.revealed && !b.text.contains("att://")) {
            sb.append(v.text?.toString() ?: b.text.toString())
        } else {
            sb.append(ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim())
        }
    }
    return sb.toString()
}

/** 静默分层成品快照(写回 rendered 用): 与 finishTypeRender 同一排版路径, 保证落库=所见;
 *  方案B: 含表格段块化渲染, span 快照无意义 -> 落原始 MD(恢复时重新块化);
 *  无表格段保持 markwon/streamRenderer 富文本快照(恢复零解析) */
internal fun AiBubbleHolder.renderedSnapshot(): CharSequence? {
    if (ModeConfig.chatPlainText()) return null
    // 方案B 收尾(10-02): 块化渲染段(TextBlock/TableBlock)无法 span 序列化,
    // 落原始 MD 会在重建时 decode 回显源码 -> 统一不写回, 重建走块化路径
    if (contentBlocks.any { it.pendingBlocks != null || it.segApplier != null }) return null
    var any = false
    val sb = SpannableStringBuilder()
    for (b in contentBlocks) {
        if (b.text.isBlank()) continue
        any = true
        val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim()
        if (stripped.isEmpty()) continue
        if (stripped.contains("att://") || b.pendingBlocks?.any { it is MdRenderBlock.TableBlock } == true) {
            // 附件走 markwon 卡片快照? 附件不可复用(att:// 路径渲染依赖视图), 兜底纯文本;
            // 含表格段: 块化成品 -> 落原始 MD, 恢复时重新块化
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(stripped)
            continue
        }
        val tv = b.view
        val spanned = when {
            tv != null && !b.revealed -> {
                MdSpannable.tableMaxWidth = tv.maxWidth
                b.streamRenderer.render(stripped)
            }
            else -> null
        }
        val chunk = spanned ?: SpannableStringBuilder(stripped)   // 附件/异常兜底纯文本, 保证落库完整
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(chunk)
    }
    return if (any) sb else null
}
