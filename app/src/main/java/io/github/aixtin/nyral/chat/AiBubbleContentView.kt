package io.github.aixtin.nyral.chat

import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.render.SegmentStreamApplier
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.bindLongPressTree
import io.github.aixtin.nyral.chatWrap
import io.github.aixtin.nyral.longPressRawListener
import io.github.aixtin.nyral.makeCopyable
import io.github.aixtin.nyral.openRawText
import io.github.aixtin.nyral.renderCore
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
            // 顶 10dp 对齐静态恢复(D31c 文本段字心): 此前 8dp, 收尾重绑时正文整体上跳 2dp
            setPadding(0, host.dp(10), 0, host.dp(Ui.SP2))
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
    // 长按弹原文本(与静态路径统一, 2026-12-20): 此前只挂外层容器, 流式行收尾不重建,
    // 屏幕上留的是流式树——文字段/表格自己吃掉触摸时长按到不了容器, 时好时坏全看按在哪段。
    // 每次增量渲染后整树补挂(新段、新表格格都覆盖), 见 bindLongPressTree
    val longClick = host.longPressRawListener("stream") {
        host.openRawText(ModeConfig.stripChatProtocolPrefix(b.text.toString()))
    }
    bindLongPressTree(c, longClick)
    b.segApplier = SegmentStreamApplier(host.renderCore()).also {
        it.bind(c)
        it.afterApply = { container -> bindLongPressTree(container, longClick) }
    }
    return c
}

/** 懒挂正文气泡视图(09-24 空气泡修复): 首个非空白字符到达才创建, 挂载后立即渲染
 *  已推进的打字机进度(空白期 shownLen 已推进但无视图可渲), 并通知主层正文顶定位。
 *  静默分层(阶段4): 视图挂载推迟到收尾/封段占位, 本函数仅收尾成品挂载使用,
 *  不再显示打字机进度(静默期无打字), 内容由 finishTypeRender 一次性填充 */
internal fun AiBubbleHolder.attachContentView(b: AiBubbleHolder.ContentBlock): TextView? {
    val tv = TextView(host).apply {
        movementMethod = android.text.method.LinkMovementMethod.getInstance()
        textSize = Ui.FS_BASE
        typeface = Ui.bodyTypeface(typeface)
        setTextColor(BUBBLE_AI_TEXT)
        setLineSpacing(host.dp(Ui.AI_BODY_LINE_EXTRA_DP).toFloat(), Ui.AI_BODY_LINE_MULT)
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
            // D31c: chatWrap 会用全新 LayoutParams 覆盖子视图 margin, 对齐量改挂 paddingTop:
            // 文本段 10dp(真机实测字心距行顶 30.5px, +2dp 后=头像中心 60px); 产物卡段 8dp(胶囊自身已对齐)
            setPadding(0, host.dp(if (b.text.toString().contains("\uD83D\uDCE6 产物")) 6 else 10), 0, host.dp(Ui.SP2))
            maxWidth = maxW
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = host.dp(if (b.text.toString().contains("\uD83D\uDCE6 产物")) 10 else 8)
                bottomMargin = host.dp(Ui.SP1)
            }
        }
    }
    val block = b
    host.makeCopyable(tv) { ModeConfig.stripChatProtocolPrefix(block.text.toString()) }
    b.view = tv
    addChatBubble(tv)
    return tv
}

/** 是否存在正在输出(打字/逐字未收尾)的正文段: 供 MainActivity 锚底注册/长按守卫判断;
 *  流式渐显(2026-10-29): 活段逐字上屏期(已挂视图未封段的非表格段)视同打字期 */
internal fun AiBubbleHolder.hasActiveTypewriter(): Boolean =
    contentBlocks.any { it.typeActive || (!it.done && !it.isTable && it.view != null) }

// ===== 静默分层(阶段4): 正文输出期排版与 UI 解耦, 收尾原位显现 =====

/** 封段占位: 段在输出中被截断(思考/工具/超长分片插入)时, 挂空占位保持时间线顺序,
 *  成品留待收尾 revealContent 原位显现; 未挂过视图且非空白才挂(空白段走空气泡修复丢弃) */
internal fun AiBubbleHolder.sealContentPlaceholder(b: AiBubbleHolder.ContentBlock) {
    if (b.view != null || b.text.isBlank()) return
    val ph = TextView(host).apply {
        textSize = Ui.FS_BASE
        typeface = Ui.bodyTypeface(typeface)
        setTextColor(BUBBLE_AI_TEXT)
        setLineSpacing(host.dp(Ui.AI_BODY_LINE_EXTRA_DP).toFloat(), Ui.AI_BODY_LINE_MULT)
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

/** 静默分层正文快照(持久化用): 富文本上屏前取其文本, 收尾显现后直接取成品文本 */
internal fun AiBubbleHolder.contentSnapshot(): String {
    val sb = StringBuilder()
    for (b in contentBlocks) {
        if (b.text.isBlank()) continue
        if (sb.isNotEmpty()) sb.append('\n')
        // 段式段: 容器在屏, 直接取原始 MD(所见即原文); 其余沿用旧逻辑(成品 text 优先)
        if (b.segApplier != null) {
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
