package io.github.aixtin.nyral

import android.util.Log
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
/** 触摸冻结: 置接管标志, stepBlock 直接跳过渲染/推进(布局零变化, 可立即拖动) */
internal fun AiBubbleHolder.freezeTypewriter() {
    userTakeover = true
}

/** 恢复打字: 先一次性追平冻结期间积压的已收文本(布局追上模型), 再继续逐字慢打 */
internal fun AiBubbleHolder.resumeTypewriter() {
    userTakeover = false
    for (b in contentBlocks) {
        if (b.typeFinishedRender || !b.typeActive) continue
        if (b.shownLen >= b.text.length) continue
        b.shownLen = b.text.length
        b.lastFrameNs = 0L
        if (b.segApplier != null) continue   // 段式容器: 追平由 stepBlock 节流上屏, 跳过 raw 视图
        b.view?.let { tv ->
            // 09-28 后渲染: 打字期间纯文本(含卡片/表情占位), markdown 富文本收尾一次到位
            tv.text = suppressCards(b.text.toString())
            keepBubbleWidth(b, tv)
        }
        if (b.done) {
            finishTypeRender(b)
            continue
        }
    }
}

/** 状态行是否活跃(思考/工具阶段单行状态行在屏): 供 MainActivity 判断状态行锚底(09-24) */
internal fun AiBubbleHolder.hasStatusRow(): Boolean = statusCol != null

/** 当前模型吐字速率(字符/秒) EMA 值, 供涌动滚动分支使用 */
internal fun AiBubbleHolder.currentModelRate(): Double = modelRate

/** 墨水节奏(方案2): 最近环形窗瞬时速率(字符/秒), 直接反映当前吐字快慢;
 *  窗未填满或全为停顿采样时回落 EMA, 保证起步期不误判 */
internal fun AiBubbleHolder.instRate(): Double {
    if (instFill == 0) return modelRate
    var c = 0.0
    var d = 0.0
    for (i in 0 until instFill) {
        val idx = (instHead - 1 - i + instChars.size) % instChars.size
        c += instChars[idx]
        d += instDts[idx]
    }
    return if (d > 0) c / d else modelRate
}

/** 气泡宽度单向性: 文本更新后布局完成时测量真实宽度, 记忆本段历史最大宽(不超过 chatMaxW 封顶),
 *  后续文本变短(排版变化/静默重渲染/append 变窄)时保持 minimumWidth 不缩, 避免 AI 输出长短变化
 *  导致气泡整体放大放小左右跳动; 只在变宽时更新, 窄了不动 */
internal fun AiBubbleHolder.keepBubbleWidth(b: AiBubbleHolder.ContentBlock, tv: View) {
    tv.post {
        val w = tv.width
        if (w > b.maxShownW) {
            b.maxShownW = minOf(w, maxW)
            tv.minimumWidth = b.maxShownW
        }
    }
}

/** 输出中暗色态: 新正文段创建即调用, 气泡背景+文字亮度压暗(随模型速率动态),
 *  暗色降低逐字刷新/换行重排的视觉"闪感"; 原始亮色与参数存段上, 完成时渐亮恢复 */
internal fun AiBubbleHolder.dimBlock(b: AiBubbleHolder.ContentBlock, tv: TextView) {
    if (b.dimmed) return
    b.dimmed = true
    b.dimBaseBg = Color.TRANSPARENT  // D2: 正文无底色, 打字机只暗文字
    b.dimBaseText = BUBBLE_AI_TEXT
    // 速率映射: 慢模型重暗+长缓出, 快模型轻暗+短过渡; modelRate 未建立(0)时取中间默认
    val mr = modelRate.toFloat()
    val t = if (mr <= 0f) 0.5f else ((mr - 10f) / 30f).coerceIn(0f, 1f)
    b.dimFactor = TYPE_DIM_FACTOR_SLOW + (TYPE_DIM_FACTOR_FAST - TYPE_DIM_FACTOR_SLOW) * t
    b.brightenMs = TYPE_BRIGHTEN_MS_SLOW + ((TYPE_BRIGHTEN_MS_FAST - TYPE_BRIGHTEN_MS_SLOW) * t).toLong()
    val bg = rounded(host.dp(8), dimColor(b.dimBaseBg, b.dimFactor))
    b.dimBg = bg
    tv.background = bg
    tv.setTextColor(dimColor(b.dimBaseText, b.dimFactor))
}

/** 全局消息气泡透明度变更后的段级同步: 段上缓存的亮/暗背景色按新全局 alpha 重算,
 *  进行中的渐亮动画立即取消落定(旧 alpha 滞留根因: 动画每帧 setColor 覆盖就地刷新值) */
internal fun AiBubbleHolder.refreshMsgAlpha() {
    Log.d("ALPHAFIX", "holder refreshMsgAlpha blocks=" + contentBlocks.size + " dimmed=" + contentBlocks.count { it.dimBaseBg != 0 })
    for (b in contentBlocks) {
        if (b.dimBaseBg == 0) continue
        b.dimBaseBg = Color.TRANSPARENT  // D2: 透明基色, alpha 刷新无需重算
        b.dimBg?.setColor(dimColor(b.dimBaseBg, b.dimFactor))
        b.dimAnim?.cancel()
    }
}

/** 输出完成渐亮: 按本段速率参数时长缓出(DecelerateInterpolator 先快后缓, 收尾柔和),
 *  取消/结束都落回全亮, 不残留暗色 */
internal fun AiBubbleHolder.brightenBlock(b: AiBubbleHolder.ContentBlock, tv: TextView) {
    b.dimAnim?.cancel()
    val bg = b.dimBg
    val fromBg = dimColor(b.dimBaseBg, b.dimFactor)
    val fromText = dimColor(b.dimBaseText, b.dimFactor)
    val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = b.brightenMs
        interpolator = DecelerateInterpolator(1.5f)
        addUpdateListener { v ->
            val t = v.animatedValue as Float
            bg?.setColor(blendColor(fromBg, b.dimBaseBg, t))
            tv.setTextColor(blendColor(fromText, b.dimBaseText, t))
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: Animator) {
                b.dimAnim = null
                b.dimmed = false
            }
            override fun onAnimationCancel(a: Animator) {
                bg?.setColor(b.dimBaseBg)
                tv.setTextColor(b.dimBaseText)
                b.dimAnim = null
                b.dimmed = false
            }
        })
    }
    b.dimAnim = anim
    anim.start()
}

/** 颜色亮度压低(factor), 保留原 alpha(悬浮模式半透明背景不受影响) */
internal fun AiBubbleHolder.dimColor(c: Int, factor: Float): Int {
    val hsv = FloatArray(3)
    Color.colorToHSV(c, hsv)
    hsv[2] *= factor
    return Color.HSVToColor(Color.alpha(c), hsv)
}

/** ARGB 线性插值: 渐亮动画用 */
internal fun AiBubbleHolder.blendColor(a: Int, b: Int, t: Float): Int {
    val ta = (a ushr 24) and 0xFF
    val tr = (a ushr 16) and 0xFF
    val tg = (a ushr 8) and 0xFF
    val tb = a and 0xFF
    val ba = (b ushr 24) and 0xFF
    val br = (b ushr 16) and 0xFF
    val bg = (b ushr 8) and 0xFF
    val bb = b and 0xFF
    return ((ta + ((ba - ta) * t).toInt()) shl 24) or
            ((tr + ((br - tr) * t).toInt()) shl 16) or
            ((tg + ((bg - tg) * t).toInt()) shl 8) or
            (tb + ((bb - tb) * t).toInt())
}

/** 单段打字机推进(逻辑承接原单一 contentText 打字机, 状态内聚到段内;
 *  D26: 块级增量段(blocksView 在屏)由本函数驱动活尾巴逐字上屏, 追到哪切到哪) */
internal fun AiBubbleHolder.stepBlock(b: AiBubbleHolder.ContentBlock, frameNs: Long): Boolean {
    val total = b.text.length
    val chunkedLive = b.blocksView != null && !b.isTable && !ModeConfig.chatPlainText()
    val segLive = b.segApplier != null && !b.isTable && !ModeConfig.chatPlainText()
    // 触摸冻结(09-25): 用户正在拖动列表, 本帧不渲染不推进, 布局零变化;
    // 块级段松手后由 resumeTypewriter 继续逐字追, 此处只管"停"
    if (userTakeover) {
        b.lastFrameNs = frameNs
        return true
    }
    if (b.shownLen >= total) {
        b.lastFrameNs = frameNs
        if (b.done) {
            if (segLive) {
                segFinal(b)
                return false
            }
            if (chunkedLive) {
                // 块级段: 追平后终切剩余尾部上屏(容器已是成品形态, 不走 finishTypeRender 重排)
                emitChunks(b, final = true)
                b.typeActive = false
                b.typeFinishedRender = true
                return false
            }
            finishTypeRender(b)
            return false
        }
        // 追平等待新 delta; 停顿超闲置阈值切一块兜底(防调工具期 raw 尾巴僵住, 800ms 至多一块)
        if (segLive) {
            segApply(b, frameNs, force = false)   // 追平期节流重渲, 末段跟最新内容
            return true
        }
        if (chunkedLive && lastDeltaNs != 0L && frameNs - lastDeltaNs > CHUNK_IDLE_MS * 1_000_000L &&
            frameNs - b.lastIdleEmitNs > CHUNK_IDLE_MS * 1_000_000L) {
            b.lastIdleEmitNs = frameNs
            emitChunks(b, final = false, idle = true, cap = b.shownLen)
        }
        return true
    }
    val elapsed = if (b.lastFrameNs == 0L) 1.0 / 60.0 else (frameNs - b.lastFrameNs) / 1_000_000_000.0
    b.lastFrameNs = frameNs
    // 墨水节奏(方案2): 打字速率跟随模型瞬时吐字速率弹性波动(2026-09-25 替换原
    // modelRate EMA 钝映射): 模型这一瞬吐得快 -> 打字机提速跟紧, 吐得慢/停顿(思考/
    // 工具间隙) -> 打字机降速半拍, 消除"模型急停/急喷时打字机匀速无视"的脱节感
    // D32 追平限速(对齐青春版 stepFor 分级): 输出期跟墨, 收尾期按积压分级追平。
    // 大积压不再无限(青春版大积压步进 10/16 字每帧 ≈ 600/960 字每秒)。
    // 真机取证(2026-11-30): 净化器攒到 EOF 才放行时整段单 delta 到达, 首帧即 done,
    // 旧「done 冲刺 600 不设限 + 限速只挂 !done」正是"一眨眼糊出"的主因
    val backlog = total - b.shownLen
    val cap = when {
        inTableTail(b.text) -> 30.0
        backlog <= 48 -> 60.0
        backlog <= 160 -> if (total > 6000) 480.0 else 240.0
        else -> if (total > 6000) 960.0 else 600.0
    }
    var rate = if (b.done) {
        // 收尾: 模型已停, 无墨可跟可等, 直接按积压分级步进追平(青春版同款 stepFor)
        cap
    } else {
        // 墨水节奏(方案2): 打字速率跟随模型瞬时吐字速率弹性波动(2026-09-25 替换原
        // modelRate EMA 钝映射): 模型这一瞬吐得快 -> 打字机提速跟紧, 吐得慢/停顿(思考/
        // 工具间隙) -> 打字机降速半拍, 消除"模型急停/急喷时打字机匀速无视"的脱节感
        var r = typeSpeed(total).toDouble()
        val ir = instRate()
        if (ir > 0) {
            // 瞬时速率归一映射: 0~12字/秒(停顿/慢吐) 压到基准 0.25 倍, >=80字/秒(涌出) 拉到 1.8 倍,
            // 中间平滑过渡; 上限不封死模型爆发, 下限仍保视觉连续
            val t = ((ir - 12.0) / (80.0 - 12.0)).coerceIn(0.0, 1.0)
            r *= (0.25 + t * 1.55)
        }
        // 等墨降速(方案2): 距上次收到 delta 超 200ms(模型思考/工具间隙/吐字中断),
        // 打字机随之慢半拍等墨, 恢复吐字后由瞬时窗自然提速 —— 墨水节奏的灵魂
        if (lastDeltaNs != 0L && (frameNs - lastDeltaNs) > 200_000_000L) {
            r *= 0.35
        }
        maxOf(minOf(r, cap), 16.0)
    }
    // 墨水微抖(方案2): ±20% 随机抖动消除匀速机器感, 让字迹跟随"脑内节奏"呼吸
    rate *= (0.8 + 0.4 * Math.random())
    if (dbgCnt % 15 == 0) android.util.Log.d("StreamDbg",
        "step backlog=" + backlog + " cap=" + cap.toInt() + " rate=" + rate.toInt() +
        " shown=" + b.shownLen + "/" + total + (if (b.done) " done" else ""))
    // 超屏冲刺(2026-09-23): 气泡完全滚出视口(不可见)时不留余地, 本帧直接追平已收文本;
    // 屏内保留分级变速(短慢长快)打字感, 超屏说明用户不在看输出(上翻阅读/吸顶顶出), 全力追上模型
    // D26: 块级段判 blocksView 的可见性——b.view 是被容器替换摘除的旧占位, 恒判不可见会误冲刺
    val visView = b.blocksView ?: b.segApplier?.container ?: b.view
    if (visView != null && visView.isLaidOut) {
        val vr = android.graphics.Rect()
        visView.getGlobalVisibleRect(vr)
        if (vr.height() > 0) b.everVisible = true
        // D26: 冲刺只对"曾上屏后被滚出"的段生效——新气泡首帧尚未被锚底滚进视口,
        // rect 恒空, 误判超屏会一帧追平整段(打字机直接失效)
        if (vr.height() == 0 && b.everVisible) {
            android.util.Log.d("StreamDbg", "SPRINT offscreen shown=" + b.shownLen + "/" + total)
            rate = 1e9
        }
    }
    charBudget += rate * elapsed
    var budget = charBudget.toInt()
    if (budget >= 1) charBudget -= budget
    if (dbgCnt % 30 == 0) {
        val vis = if (visView != null) { val r = android.graphics.Rect(); visView.getGlobalVisibleRect(r); r.height() == 0 } else false
        android.util.Log.d("SlowDbg", "step mul=" + TypewriterCenter.slowMul() +
            " rate=" + rate + " ir=" + String.format(java.util.Locale.US, "%.1f", instRate()) +
            " el=" + String.format(java.util.Locale.US, "%.5f", elapsed) +
            " b=" + budget + " shown=" + b.shownLen + "/" + total + " off=" + vis)
    }
    dbgCnt++
    // 视觉连续兜底: 距上次推进超50ms(≈20Hz)仍无预算时强制推进1个, 消除慢模型/高帧率下
    // 攒预算等待造成的步进感(原800ms在90/120Hz高刷下会明显一顿一顿)
    if (budget < 1 && b.shownLen < total && frameNs - b.lastAdvanceNs > 50_000_000L) {
        budget = 1
        charBudget = 0.0
    }
    var idx = b.shownLen
    while (budget > 0 && idx < total) {
        val n = Character.charCount(b.text.codePointAt(idx))  // 不拆散 emoji/代理对
        idx += n
        budget -= n
    }
    if (idx > b.shownLen) {
        b.shownLen = idx
        b.lastAdvanceNs = frameNs
        if (segLive) {
            segApply(b, frameNs, force = false)   // 节流重渲: 末段原地更新, 前段布局不动
        } else if (chunkedLive) {
            // D26: 追到 CHUNK_MAX 即切一块排版上屏(raw 尾巴转成品), 未切部分继续逐字
            if (b.shownLen - b.chunkStart >= CHUNK_MAX) emitChunks(b, final = false, cap = b.shownLen)
            b.blocksView?.updateLiveTail(liveTailText(b, b.shownLen))
            b.blocksView?.let { keepBubbleWidth(b, it) }
        } else b.view?.let { tv ->
            // 09-28 后渲染: 打字期间只推纯文本(卡片/表情占位), 不跑 markdown 渲染器;
            // 富文本由 finishTypeRender 收尾一次性渲染 —— 气泡延伸与输出节奏彻底解耦,
            // 消除逐帧 markdown 重排导致的延伸卡顿/高度抖动
            tv.text = suppressCards(b.text.substring(0, b.shownLen))
            keepBubbleWidth(b, tv)
            // 纯文本阶段无 markdown span, 表格 invalidator 收尾渲染时再挂
            // 追底已去除(2026-09-23): 打字期间不再自动滚动, 用户自由阅读; 收尾 force 贴底对齐
        }
    }
    if (b.shownLen >= total && b.done) {
        if (segLive) {
            segFinal(b)
            return false
        }
        if (chunkedLive) {
            emitChunks(b, final = true)
            b.typeActive = false
            b.typeFinishedRender = true
            return false
        }
        finishTypeRender(b)
        return false
    }
    return true
}

/** 段式流式节流重渲: 可见前缀 -> 全量切段 -> 增量 diff, 末段原地更新 */
internal fun AiBubbleHolder.segApply(b: AiBubbleHolder.ContentBlock, frameNs: Long, force: Boolean) {
    if (b.segApplier == null) return
    if (!force && frameNs - b.lastSegApplyNs < SEG_APPLY_MS * 1_000_000L) return
    b.lastSegApplyNs = frameNs
    val end = minOf(b.shownLen, b.text.length)
    if (end <= 0) return
    val stripped = ModeConfig.stripChatProtocolPrefix(b.text.substring(0, end))
    b.segApplier?.apply(suppressCards(stripped), true)
    b.segApplier?.container?.let { keepBubbleWidth(b, it) }
}

/** 段式收尾: 全文一次到位; 变换与 segApply 完全一致, 追平时 diff 早退(真 no-op, 对齐青春版) */
internal fun AiBubbleHolder.segFinal(b: AiBubbleHolder.ContentBlock) {
    val applier = b.segApplier ?: return
    val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString())
    if (stripped.isEmpty() && b.text.isNotBlank()) {
        // 空段兜底(同 finishTypeRender 空气泡修复): 摘除容器不保留空壳
        (applier.container?.parent as? ViewGroup)?.removeView(applier.container)
        applier.release()
        b.segApplier = null
        b.typeActive = false
        b.typeFinishedRender = true
        b.revealed = true
        return
    }
    applier.apply(suppressCards(stripped), false)
    applier.container?.let { keepBubbleWidth(b, it) }
    b.typeActive = false
    b.typeFinishedRender = true
    b.revealed = true
}

/** 分级变速(参考竞品 SpeedTier): 短文本慢打有打字感, 长文本极速掠过 */
internal fun AiBubbleHolder.typeSpeed(total: Int): Int = when {
    total <= 15 -> 80
    total <= 40 -> 160
    total <= 80 -> 240
    total <= 160 -> 320
    else -> 480
}

/** 收尾: 一次性 Markdown 排版, 每段只执行一次 */
internal fun AiBubbleHolder.finishTypeRender(b: AiBubbleHolder.ContentBlock) {
    if (b.typeFinishedRender) return
    b.typeFinishedRender = true
    b.typeActive = false
    b.view?.let { tv ->
        val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim()
        // 空气泡兜底(09-25): 整段剥离协议前缀后为空(纯 思考:/TOOL: 行误入正文, 常见于思考->工具间隙),
        // 不再保留空壳气泡: 摘除视图即可(不动 contentBlocks, 避免 tickFrame 遍历中改列表)
        if (stripped.isEmpty() && b.text.isNotBlank()) {
            (tv.parent as? ViewGroup)?.removeView(tv)
            return
        }
        if (ModeConfig.chatPlainText()) {
            tv.setChatPlainText(b.text.toString())
        } else if (b.isTable && !stripped.contains("\uD83D\uDCE6 产物")) {
            // 表格段: 新渲染核心收尾(与历史恢复同视觉, 横滑表格)
            ensureSegContainer(b)?.let { segFinal(b) }
        } else if (stripped.contains("att://")) {
            // 含附件(att://): 卡片挂载依赖视图, 静默期未排版, 收尾走 markwon 渲染真实卡片
            b.streamRenderer.clearCache()
            host.markwon.setMarkdown(tv, stripped)
            (tv.text as? android.text.Spannable)?.let { attachArtifactCardBorders(it) }
            applyArtifactCardPadding(tv)
            host.makeCopyable(tv) { ModeConfig.stripChatProtocolPrefix(b.text.toString()) }
            keepBubbleWidth(b, tv)
        } else {
            // 方案B 块化主路径: 静默期已块化暂存(pendingBlocks)直接上屏, 未暂存现场渲染兜底;
            // 块容器替换占位(内部文本块/表格块独立), 不再走 span 自绘表格
            val blocks = b.pendingBlocks ?: MdToBlocks.render(stripped)
            val bv = ensureBlocksView(b, tv)
            bv.bindBlocks(blocks)
            keepBubbleWidth(b, bv)
        }
        // 输出完成渐亮: 暗色态(打字中)段在此亮起, 恢复渲染/从未暗色的段不受影响;
        // 块化路径 blocksView 全亮新建(暗色仅打字占位), 无需再渐亮
        if (b.dimmed && b.blocksView == null) brightenBlock(b, tv)
        // 收尾贴底已去除(2026-09-23): 输出完成后不再强制滚动, 用户自由阅读
    }
}

