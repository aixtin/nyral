package io.github.aixtin.nyral

import android.util.Log
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextSwitcher
import android.widget.TextView

// ==== AI 状态脉络时间线(自 AiBubbleHolder.kt 外移, 2026-10-25, 低耦纯函数层) ====

/** 全局取色: 文字类气泡背景色统一带全局 alpha(0-255) */
internal fun floatBubbleColor(base: Int): Int =
    (base and 0x00FFFFFF) or (msgBubbleAlpha shl 24)

internal fun applyBubbleTheme(t: AppTheme) {
    BUBBLE_AI = t.bubbleAi
    BUBBLE_AI_TEXT = t.bubbleAiText
    THINK_TEXT = t.thinkText
    THINK_BG = t.thinkBg
}

/** 脉络时间线事件(流式 AiBubbleHolder 与历史 AiRich 重建共用的展示数据, 09-24 重构):
 *  type = "think"(text=全文) | "tool"(name/arg/result); tool 可带 ms=执行耗时毫秒(历史恢复显示「成功 · 耗时」) */
internal class StatusEvent(val type: String, val text: String, val name: String, val arg: String, val result: String, val ms: Long = 0L)

/** 单行状态行外壳(流式与历史同形态): 深色圆角胶囊行, 内容由调用方填充 */
internal fun makeStatusShell(host: MainActivity): LinearLayout = LinearLayout(host).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    // 左内边距收窄(2026-11-29 用户反馈: 扁平化后头像与思考文字间空当太大), 向头像靠拢
    setPadding(host.dp(4), host.dp(11), host.dp(12), host.dp(8))   // D31c: 顶 11dp, 摘要字心对齐头像中心
    // 2026-10-25 用户修复思路: 最小宽度=一个图标宽(18dp)+两侧 padding(24dp)=42dp,
    // 防转静态瞬间行宽塌缩把左侧图标竖斩一半; 覆盖流式状态行与历史恢复壳两条路径
    minimumWidth = host.dp(42)
    // 轻量版形态(2026-11-29): 去胶囊底与阴影, 扁平次级行(与 Discord 浅色语言一致);
    // D5-10 起自定义背景由整体提亮保证可读, 此处恒为扁平(2026-11-29 用户拍板)
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = 0   // D31: 顶边距并入状态列(3dp), 首行字心对齐头像
        bottomMargin = host.dp(4)
    }
}

/** 收尾/历史摘要文案: "已思考X字 · N个工具"(缺项自动省略) */
internal fun statusSummaryText(host: android.content.Context, thinkChars: Int, toolCount: Int): String = buildString {
    if (thinkChars > 0) append(host.getString(R.string.status_thought, thinkChars))
    if (toolCount > 0) {
        if (isNotEmpty()) append(" · ")
        append(host.getString(R.string.status_tools, toolCount))
    }
}

/** 轨道行左列(状态行展开时间线与行动轨道共用, R3 归一): 珠子行顶 + 竖线从珠子下留白处起(线不穿珠) */
/** 返回 (左列容器, 珠子图标): 珠子由调用方按需绑定点击(行动轨道=展开详情) */
internal fun buildTrackSpine(host: MainActivity, isThink: Boolean, beadSizeDp: Int = 15): Pair<FrameLayout, ImageView> {
    val lineColor = (THINK_TEXT and 0x00FFFFFF) or (0x55 shl 24)
    val iconH = host.dp(18)
    val beadGap = host.dp(4)   // 珠子下方留白: 线不贴珠子(给表情留一段)
    val spine = FrameLayout(host)
    spine.clipChildren = false   // 中间珠子负边距上移出界可见
    spine.addView(View(host).apply { setBackgroundColor(lineColor) },
        FrameLayout.LayoutParams(host.dp(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = iconH + beadGap
            bottomMargin = beadGap
        })
    val bead = ImageView(host).apply {
        setImageDrawable(if (isThink) Ui.lucideBrain(host, THINK_TEXT, beadSizeDp)
        else Ui.lucideWrench(host, THINK_TEXT, beadSizeDp))
        contentDescription = if (isThink) host.getString(R.string.cd_think) else host.getString(R.string.cd_tool)
    }
    spine.addView(bead, FrameLayout.LayoutParams(iconH, iconH).apply {
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
    })
    return spine to bead
}

/** 轨道收尾标记(共用): route 图标与珠子同列对齐(行顶), 流程终点 */
internal fun buildRouteEndRow(host: MainActivity): LinearLayout {
    val end = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 0   // route 紧贴末行收尾, 底部不留空白行
        }
    }
    val left = FrameLayout(host)
    end.addView(left, LinearLayout.LayoutParams(host.dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
    val ic = ImageView(host).apply {
        setImageDrawable(Ui.lucideRoute(host, THINK_TEXT, 16))
        contentDescription = host.getString(R.string.cd_done)
    }
    left.addView(ic, FrameLayout.LayoutParams(host.dp(18), host.dp(18)).apply {
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
    })
    return end
}

/** 脉络时间线(原地展开形态): 左侧竖线贯穿 + 段首 9dp 圆点衔接(手串意象),
 *  思考段=💭头深色块全文 / 工具段=🔧头深色块(名称/参数/结果), 事件间以圆点分段;
 *  onBody(事件序号, 内容块): 流式侧借此建立 block->视图映射实现展开态实时刷新 */
/** 时间线全文安全截断(2026-10-20 v2): 思考与工具全文统一, 防超长 selectable 文本 DynamicLayout reflow 打爆主线程 */
internal fun safeTimelineText(host: android.content.Context, raw: String, max: Int = 12000): String {
    val text = raw.ifBlank { "…" }
    val cnt = text.codePointCount(0, text.length)
    return if (cnt <= max) text
    else text.substring(0, text.offsetByCodePoints(0, max)) + "\n\n" + host.getString(R.string.timeline_truncated)
}

/** 轻量版思考抽屉(2026-11-29): 摘要行下方原地展开的限高纯文本滚动区,
 *  每事件一个文本块(思考=全文, 工具=名称/参数/结果行), 无珠子无胶囊;
 *  onBody(事件序号, 文本块): 流式侧借此建立 block->视图映射实现展开态实时刷新 */
internal fun buildThinkingDrawer(
    host: MainActivity, events: List<StatusEvent>,
    onBody: ((Int, TextView) -> Unit)? = null
): View {
    val col = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
    }
    events.forEachIndexed { i, e ->
        val tv = TextView(host).apply {
            textSize = 13f
            setTextColor(THINK_TEXT)
            setLineSpacing(host.dp(2).toFloat(), 1f)
            text = when (e.type) {
                "think" -> safeTimelineText(host, e.text)
                else -> buildString {
                    append("🔧 ").append(e.name)
                    if (e.arg.isNotBlank()) append(" · ").append(safeTimelineText(host, e.arg, 2000))
                    if (e.result.isNotBlank()) append("\n→ ").append(safeTimelineText(host, e.result))
                }
            }
            // 不设 setTextIsSelectable(2026-12-01): 可选中文本会吃掉触摸事件, 抽屉限高后滑不动(青春版同款纯文本)
        }
        col.addView(tv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = if (i > 0) host.dp(6) else 0
        })
        onBody?.invoke(i, tv)
    }
    return MaxHeightScrollView(host).apply {
        // 青春版同款(2026-12-01): 圆角 10dp + 内边距 10/8
        setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8))
        background = rounded(host.dp(10), floatBubbleColor(THINK_BG))
        isFillViewport = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = host.dp(4)
        }
        addView(col, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

internal fun buildStatusTimeline(
    host: MainActivity, events: List<StatusEvent>,
    onBody: ((Int, TextView) -> Unit)? = null
): View {
    val box = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
            clipChildren = false   // 气泡阴影不被父容器裁剪
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = host.dp(4)
        }
    }
    events.forEachIndexed { i, e ->
        // 左列脉络: R3 归一后与行动轨道共用同一构建(珠子/竖线同源)
        val (spine, _) = buildTrackSpine(host, e.type == "think")
        // 内容块: 与原思考/工具深色气泡同款
        val body = TextView(host).apply {
            textSize = 14f
            setTextColor(THINK_TEXT)
            maxWidth = host.chatMaxW()
            setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8))
            // 展开态思考/工具全文块: 不跟随全局透明度(透明会看不清全文), 打标记防就地刷新改色
            tag = NO_FLOAT_TAG
            background = rounded(host.dp(10), THINK_BG)
            elevation = host.dp(2).toFloat()   // 状态块阴影(2dp 次级)
            text = if (e.type == "think") {
                if (e.text.isBlank()) "…" else safeTimelineText(host, e.text)
            } else {
                safeTimelineText(host, buildString {
                    append(host.getString(R.string.timeline_tool, e.name))
                    if (e.arg.isNotBlank()) append(host.getString(R.string.timeline_arg, e.arg))
                    if (e.result.isNotBlank()) append(host.getString(R.string.timeline_result, e.result))
                })
            }
            setTextIsSelectable(true)
            // 2026-10-20 卡死修复 v2: 09:15 真机复现 LineBreaker ANR(3002ms) 证明 v1 未挡住; 策略移后防 selectable 重置
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        }
        onBody?.invoke(i, body)
        val row = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            clipChildren = false   // 中间珠子负边距上移出界可见
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(spine, LinearLayout.LayoutParams(host.dp(20), ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = host.dp(4)
            topMargin = if (i == 0) host.dp(10) else host.dp(20)   // 首行内容在珠子下10dp; 中间行内容在珠子下20dp(珠子18+2留白)
            bottomMargin = 0   // 行间空隙由下一行 body topMargin 承担, 此处不留行底空隙
        })
        box.addView(row)
    }
    // 轨道末尾: R3 归一后与行动轨道共用同一收尾标记
    box.addView(buildRouteEndRow(host))
    return box
}
