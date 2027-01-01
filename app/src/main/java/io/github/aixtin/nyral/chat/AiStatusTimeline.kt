package io.github.aixtin.nyral.chat

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.lucideBrain
import io.github.aixtin.nyral.app.lucideRoute
import io.github.aixtin.nyral.app.lucideWrench
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.settings.AppTheme
import io.github.aixtin.nyral.tools.ToolIntent
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.MaxHeightScrollView
import io.github.aixtin.nyral.R

// ==== AI 状态脉络时间线(自 AiBubbleHolder.kt 外移, 2026-10-25, 低耦纯函数层) ====

/** 全局取色: 文字类气泡背景色统一带全局 alpha(0-255) */
internal fun floatBubbleColor(base: Int): Int =
    (base and 0x00FFFFFF) or (msgBubbleAlpha shl 24)

/** 使用者气泡 alpha(2027-01-01 真机): 白字气泡的底被全局透明度吃掉后,
 *  浅色自定义背景上白字压浅底直接隐形——AI 侧深字不怕, 使用者侧漏了。
 *  白字时气泡底 alpha 设下限 85%, 保证字有底托着; 深字主题照旧跟随
 *  全局透明度, 不动使用者调好的观感。 */
internal fun userBubbleAlpha(textColor: Int): Int {
    val lum = (0.2126 * ((textColor shr 16) and 0xFF) +
        0.7152 * ((textColor shr 8) and 0xFF) + 0.0722 * (textColor and 0xFF)) / 255.0
    return if (lum > 0.6) maxOf(msgBubbleAlpha, 217) else msgBubbleAlpha
}

internal fun floatUserBubbleColor(base: Int, textColor: Int): Int =
    (base and 0x00FFFFFF) or (userBubbleAlpha(textColor) shl 24)

internal fun applyBubbleTheme(t: AppTheme) {
    BUBBLE_AI = t.bubbleAi
    BUBBLE_AI_TEXT = t.bubbleAiText
    THINK_TEXT = t.thinkText
    THINK_BG = t.thinkBg
}

/** 脉络时间线事件(流式 AiBubbleHolder 与历史 AiRich 重建共用的展示数据, 09-24 重构):
 *  type = "think"(text=全文) | "tool"(name/arg/result); tool 可带 ms=执行耗时毫秒(历史恢复显示「成功 · 耗时」) */
internal class StatusEvent(val type: String, val text: String, val name: String, val arg: String, val result: String, val ms: Long = 0L, val title: String = "")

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
                    append("🔧 ").append(ToolIntent.displayTitle(e.name, e.arg, e.title))
                    append("\n").append(e.name)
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
