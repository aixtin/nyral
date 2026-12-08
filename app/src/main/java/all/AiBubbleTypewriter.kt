package io.github.aixtin.nyral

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

/** 平均吐字间隔(秒): 与 instRate 同一环形窗, 供慢速模型按节奏放墨(2026-12-08) */
internal fun AiBubbleHolder.avgDeltaGap(): Double {
    if (instFill == 0) return 0.0
    var d = 0.0
    for (i in 0 until instFill) {
        val idx = (instHead - 1 - i + instDts.size) % instDts.size
        d += instDts[idx]
    }
    return d / instFill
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

/** 全局消息气泡透明度变更后的段级同步: 段上缓存的亮/暗背景色按新全局 alpha 重算,
 *  进行中的渐亮动画立即取消落定(旧 alpha 滞留根因: 动画每帧 setColor 覆盖就地刷新值) */
internal fun AiBubbleHolder.refreshMsgAlpha() {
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
            finishTypeRender(b)
            return false
        }
        // 追平等待新 delta
        if (segLive) {
            segApply(b, frameNs, force = false)   // 追平期节流重渲, 末段跟最新内容
            return true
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
    // 12-09: 台阶换连续曲线 —— 视口跟吐字速度, 台阶即滚动速度瞬跳(用户取证 12-08);
    // 随积压 smoothstep 平滑提速, 48/160/6000 三处跳变全部消除, 收尾减速同样连续
    // 12-09 表格尾限速撤销(速度连续化第三刀): inTableTail 钉 30 与 catchUpCap 曲线之间
    // 是布尔断崖 —— 表格行输出期间末行恒为 |...|, cap=30 而模型吐字 50~70 字/秒, 积压
    // 滚到 200+ 后判定翻转, cap 瞬间 30->329, 速率跳 10 倍即用户取证(12-09)的
    // "前面很慢后面突然加速"。列宽冻结已修(12-09), 表格重排稳定, 统一走 catchUpCap
    // 连续曲线; 节奏放墨 backlog/gap 自适应防喷, inTableTail 封段本职不受影响
    val cap = catchUpCap(backlog, total > 6000)
    var rate = if (b.done) {
        // 12-09 done 起步连续化: 收尾追平从流式末帧墨速起步, ~0.8s smoothstep 滑向 cap 曲线,
        // 消除 done 瞬间"墨速→追平"的速度台阶(真机取证 12-08: 30→270 字/秒跳变即"蹦出来"根因);
        // 首帧即 done(净化器 EOF 整段下发)无流式速率可锚, 直接走 cap 曲线
        if (b.doneAtNs == 0L) {
            b.doneAtNs = frameNs
            b.doneRate0 = if (b.lastRate > 0.0) b.lastRate.coerceIn(16.0, cap) else cap
        }
        val doneT = ((frameNs - b.doneAtNs) / 800_000_000.0).coerceIn(0.0, 1.0)
        lerpD(b.doneRate0, cap, doneT * doneT * (3.0 - 2.0 * doneT))
    } else {
        val ir = instRate()
        // 慢模型跟墨(2026-12-07): 模型持续慢吐(<60字/秒)且积压不大时, 打字机按模型速率
        // 的 0.85 倍封顶(下限 3 字/秒), 缓冲不跑空、逐字连续不卡顿 —— 原逻辑下限 16 字/秒
        // 远快于慢模型吐字, 缓冲秒空后"喷一口-停住-再喷一口"顿挫。吐字间隔本身是慢模型
        // 常态, 不再叠加等墨降速; 积压超 96 字(模型爆发/攒批下发)退出慢速模式, 交回收尾
        // 分级追平。快速模型走原墨水节奏不受影响。
        val slowModel = ir > 0 && ir < 60.0 && backlog <= 300
        var r = typeSpeed(total).toDouble()
        if (ir > 0) {
            // 瞬时速率归一映射: 0~12字/秒(停顿/慢吐) 压到基准 0.25 倍, >=80字/秒(涌出) 拉到 1.8 倍,
            // 中间平滑过渡; 上限不封死模型爆发, 下限仍保视觉连续
            val t = ((ir - 12.0) / (80.0 - 12.0)).coerceIn(0.0, 1.0)
            r *= (0.25 + t * 1.55)
        }
        if (slowModel) {
            // 节奏放墨(2026-12-08): 按平均吐字间隔匀速放完积压, 恰好在下一批字到达前放空——
            // 原 0.85 倍瞬时速率在攒批下发(大 delta 长间隔)下仍会喷完即停; 积压/间隔天然
            // 自适应: 间隔越长放得越慢, 缓冲不跑空、逐字连续不卡顿
            val gap = avgDeltaGap()
            r = if (gap > 0.2) backlog / gap else ir * 0.85
            maxOf(minOf(r, cap), 3.0)
        } else {
            // 等墨降速(方案2): 距上次收到 delta 超 200ms(模型思考/工具间隙/吐字中断),
            // 打字机随之慢半拍等墨, 恢复吐字后由瞬时窗自然提速 —— 墨水节奏的灵魂
            if (lastDeltaNs != 0L && (frameNs - lastDeltaNs) > 200_000_000L) {
                r *= 0.35
            }
            maxOf(minOf(r, cap), 16.0)
        }
    }
    if (!b.done) b.lastRate = rate   // 记录流式末帧速率, 供 done 起步连续化锚定
    // 墨水微抖(方案2): ±20% 随机抖动消除匀速机器感, 让字迹跟随"脑内节奏"呼吸
    rate *= (0.8 + 0.4 * Math.random())
    // 超屏冲刺(2026-09-23): 气泡完全滚出视口(不可见)时不留余地, 本帧直接追平已收文本;
    // 屏内保留分级变速(短慢长快)打字感, 超屏说明用户不在看输出(上翻阅读/吸顶顶出), 全力追上模型
    // D26: 块级段判 blocksView 的可见性——b.view 是被容器替换摘除的旧占位, 恒判不可见会误冲刺
    val visView = b.segApplier?.container ?: b.view
    if (visView != null && visView.isLaidOut) {
        val vr = android.graphics.Rect()
        visView.getGlobalVisibleRect(vr)
        if (vr.height() > 0) b.everVisible = true
        // D26: 冲刺只对"曾上屏后被滚出"的段生效——新气泡首帧尚未被锚底滚进视口,
        // rect 恒空, 误判超屏会一帧追平整段(打字机直接失效)
        if (vr.height() == 0 && b.everVisible) {
            rate = 1e9
        }
    }
    charBudget += rate * elapsed
    var budget = charBudget.toInt()
    if (budget >= 1) charBudget -= budget
    // 视觉连续兜底: 距上次推进超50ms(≈20Hz)仍无预算时强制推进1个, 消除慢模型/高帧率下
    // 攒预算等待造成的步进感(原800ms在90/120Hz高刷下会明显一顿一顿)
    val advIntervalNs = (1e9 / rate).toLong().coerceAtLeast(8_000_000L)
    if (budget < 1 && b.shownLen < total && frameNs - b.lastAdvanceNs > advIntervalNs) {
        budget = 1
        charBudget = 0.0
    }
    var idx = b.shownLen
    while (budget > 0 && idx < total) {
        val n = Character.charCount(b.text.codePointAt(idx))  // 不拆散 emoji/代理对
        idx += n
        budget -= n
    }
    val stepChars = idx - b.shownLen
    var contentRendered = false
    if (stepChars > 0) {
        b.shownLen = idx
        b.lastAdvanceNs = frameNs
        if (segLive) {
            contentRendered = segApply(b, frameNs, force = false)   // 节流重渲: 末段原地更新, 前段布局不动
        } else {
            b.view?.let { tv ->
                // 09-28 后渲染: 打字期间只推纯文本(卡片/表情占位), 不跑 markdown 渲染器;
                // 富文本由 finishTypeRender 收尾一次性渲染 —— 气泡延伸与输出节奏彻底解耦,
                // 消除逐帧 markdown 重排导致的延伸卡顿/高度抖动
                tv.text = suppressCards(b.text.substring(0, b.shownLen))
                keepBubbleWidth(b, tv)
                // 纯文本阶段无 markdown span, 表格 invalidator 收尾渲染时再挂
                // 追底已去除(2026-09-23): 打字期间不再自动滚动, 用户自由阅读; 收尾 force 贴底对齐
            }
            contentRendered = true
        }
    }
    // 只有本帧确实推进且通过节流完成渲染才放墨；不能拿上一帧目标反复重启动画。
    if (stepChars > 0 && contentRendered) startInkFade(b, stepChars)
    if (b.shownLen >= total && b.done) {
        if (segLive) {
            segFinal(b)
            return false
        }
        finishTypeRender(b)
        return false
    }
    return true
}

/** 段式流式节流重渲: 可见前缀 -> 全量切段 -> 增量 diff, 返回是否真正渲染了内容变化 */
internal fun AiBubbleHolder.segApply(b: AiBubbleHolder.ContentBlock, frameNs: Long, force: Boolean): Boolean {
    val applier = b.segApplier ?: return false
    if (!force && frameNs - b.lastSegApplyNs < SEG_APPLY_MS * 1_000_000L) return false
    b.lastSegApplyNs = frameNs
    val end = minOf(b.shownLen, b.text.length)
    if (end <= 0) return false
    val stripped = ModeConfig.stripChatProtocolPrefix(b.text.substring(0, end))
    val changed = applier.apply(suppressCards(stripped), true)
    applier.container?.let { keepBubbleWidth(b, it) }
    return changed
}

/** 段式收尾: 全文一次到位; 变换与 segApply 完全一致, 追平时 diff 早退(真 no-op, 对齐青春版) */
internal fun AiBubbleHolder.segFinal(b: AiBubbleHolder.ContentBlock) {
    stopInkFade(b)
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
    // 第四批: 收尾上未掩码全文——附件/产物卡在收尾升级为真实可点卡片(与旧 finishTypeRender 同);
    // 无附件消息 suppressCards 恒等, diff 早退真 no-op 不变
    applier.apply(stripped, false)
    applier.container?.let { keepBubbleWidth(b, it) }
    b.typeActive = false
    b.typeFinishedRender = true
    b.revealed = true
}

// 12-09: 追平限速连续化 —— 积压锚点 (48,60) (160,240|480) (320,600|960), 段内 smoothstep 插值
private fun catchUpCap(backlog: Int, longText: Boolean): Double = when {
    backlog <= 48 -> 60.0
    backlog <= 160 -> lerpD(60.0, if (longText) 480.0 else 240.0, smoothStep(backlog, 48, 160))
    else -> lerpD(if (longText) 480.0 else 240.0, if (longText) 960.0 else 600.0, smoothStep(backlog, 160, 320))
}

private fun smoothStep(x: Int, a: Int, b: Int): Double {
    val t = ((x - a).toDouble() / (b - a)).coerceIn(0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
}

private fun lerpD(a: Double, b: Double, t: Double): Double = a + (b - a) * t

/** 分级变速(参考竞品 SpeedTier): 短文本慢打有打字感, 长文本极速掠过 */
internal fun AiBubbleHolder.typeSpeed(total: Int): Int = when {
    total <= 15 -> 80
    total <= 40 -> 160
    total <= 80 -> 240
    total <= 160 -> 320
    else -> 480
}

/** 收尾: 纯文本模式一次性上屏; 富文本段已统一段式容器(segFinal), 此处仅兜底 */
internal fun AiBubbleHolder.finishTypeRender(b: AiBubbleHolder.ContentBlock) {
    stopInkFade(b)
    if (b.typeFinishedRender) return
    b.typeFinishedRender = true
    b.typeActive = false
    b.view?.let { tv ->
        val stripped = ModeConfig.stripChatProtocolPrefix(b.text.toString()).trim()
        // 空气泡兜底(09-25): 整段剥离协议前缀后为空, 摘除视图不保留空壳
        if (stripped.isEmpty() && b.text.isNotBlank()) {
            (tv.parent as? ViewGroup)?.removeView(tv)
            return
        }
        if (ModeConfig.chatPlainText()) {
            tv.setChatPlainText(b.text.toString())
        } else {
            // 第四批: 富文本段统一段式容器收尾(与流式/历史同视觉)
            ensureSegContainer(b)?.let { segFinal(b) }
        }
        // 输出完成渐亮: 暗色态段在此亮起
        if (b.dimmed) brightenBlock(b, tv)
    }
}

/** 结束墨迹动画并清除临时颜色，收尾后不得留下任何 InkSpan。 */
internal fun AiBubbleHolder.stopInkFade(b: AiBubbleHolder.ContentBlock) {
    val anim = b.inkAnim ?: return
    b.inkAnim = null
    anim.cancel()
}

/** 给本轮真实渲染的新字放墨；单实例播完，不在每个 delta 上从头重启。 */
internal fun AiBubbleHolder.startInkFade(b: AiBubbleHolder.ContentBlock, stepChars: Int) {
    // 段式模式只认领本次 diff 的视图，没有变化目标时绝不回退递归整棵容器。
    val targets: List<View> = b.segApplier?.touchedViews()?.toList() ?: listOfNotNull(b.view)
    if (!TypewriterCenter.sysAnimationsEnabled()) return   // 减动效: 新字立即实色, 不放墨
    if (targets.isEmpty() || b.inkAnim?.isRunning == true) return
    b.inkAnim?.cancel()
    val chars = minOf(stepChars, INK_CHARS)
    val anim = ValueAnimator.ofFloat(INK_FROM_ALPHA, 1f).apply {
        duration = INK_MS
        interpolator = DecelerateInterpolator(1.5f)   // ease-out: 起笔快收笔缓
        addUpdateListener { va -> applyInkAlpha(targets, chars, va.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private fun clearInk() = applyInkAlpha(targets, chars, 1f)

            override fun onAnimationEnd(a: Animator) {
                clearInk()
                if (b.inkAnim === a) b.inkAnim = null
            }

            override fun onAnimationCancel(a: Animator) {
                clearInk()
                if (b.inkAnim === a) b.inkAnim = null
            }
        })
    }
    b.inkAnim = anim
    anim.start()
}

private const val INK_MS = 140L   // 220→140: 对齐竞品取证的 120-150ms 区间
