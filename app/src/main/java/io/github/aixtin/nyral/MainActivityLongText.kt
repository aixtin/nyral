package io.github.aixtin.nyral

import android.graphics.text.LineBreaker
import android.graphics.Paint
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.view.View
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.chat.BadgeSpan

private const val LONG_TEXT_SIZE_SP = 15f
// 与聊天正文共用同一套行距取值(2026-12-13), 避免全文页和气泡里同一段文字疏密不同
private const val LONG_TEXT_LINE_GAP_DP = Ui.AI_BODY_LINE_EXTRA_DP
private const val LONG_TEXT_LINE_MULT = Ui.AI_BODY_LINE_MULT
private const val LONG_TEXT_BADGE = "TXT"
private const val BADGE_SLOT = "\uFFFC"
private const val BADGE_GAP = "  "

/**
 * 长文本卡片(2026-12-06): 使用者消息超过 6 行不再折叠正文, 直接按"发附件"的卡片样式渲染
 * —— 类型角标 + 名称 + 字数, 点击打开全文。判定在绑定前用 StaticLayout 预估折行完成,
 * 不会出现"先渲染全文再变矮"的列表跳动; 不建容器、不改 LayoutParams, 间距与对齐沿用气泡本身。
 */

/** 按气泡真实度量预估折行数(同字号/行距/折行策略), 与 TextView 实际排版一致 */
internal fun MainActivity.longTextLines(content: String, textWidth: Int): Int {
    if (textWidth <= 0 || content.isEmpty()) return 0
    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = LONG_TEXT_SIZE_SP * resources.displayMetrics.scaledDensity
    }
    return StaticLayout.Builder.obtain(content, 0, content.length, tp, textWidth)
        .setLineSpacing(dp(LONG_TEXT_LINE_GAP_DP).toFloat(), LONG_TEXT_LINE_MULT)
        .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL)
        .build()
        .lineCount
}

/** 使用者消息是否超行(超过 Ui.USER_FOLD_LINES 行): 扣除气泡左右内边距后的可用宽度 */
internal fun MainActivity.isLongUserText(content: String, maxW: Int): Boolean =
    longTextLines(content, maxW - dp(Ui.SP4) * 2) > Ui.USER_FOLD_LINES

/** 卡片文本: 与文件卡片同款角标 + 文字, 整段可点, 打开原文本对话框看全文 */
internal fun MainActivity.longTextCard(content: String): CharSequence {
    val sb = SpannableStringBuilder()
    sb.append(BADGE_SLOT)
    sb.setSpan(
        BadgeSpan(LONG_TEXT_BADGE, resources.displayMetrics.density),
        0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
    sb.append(BADGE_GAP)
    sb.append(getString(R.string.ma_long_text_card, content.length))
    sb.setSpan(object : ClickableSpan() {
        override fun onClick(widget: View) { openRawText(content, "") }
        override fun updateDrawState(ds: TextPaint) {
            super.updateDrawState(ds)
            ds.isUnderlineText = false
            ds.color = BUBBLE_USER_TEXT
        }
    }, 0, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    return sb
}
