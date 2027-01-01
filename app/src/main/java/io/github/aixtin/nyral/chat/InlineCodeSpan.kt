package io.github.aixtin.nyral.chat

import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import io.github.aixtin.nyral.app.Ui

/**
 * 行内代码 span(2026-12-23 改灰字, 参考同类客户端):
 * 等宽字体 + 次级灰字色, 不画底色。
 *
 * 原为圆角浅灰底:
 * 模型爱写 ` code ` 首尾带空格、等宽字距又虚胖, 底色头尾怎么收都宽一截,
 * 多轮调整(断行/缩进/空格/内边距)仍不贴合。灰字区分靠颜色不靠色块,
 * 宽度问题不存在, 断行断哪儿都一样, 换字体/密度不翻车。
 *
 * 灰度取主题次级灰 Ui.SUB(默认主题 #999999, 随主题走, 暗色主题为浅灰),
 * 与引用文字同口径; 由调用方在建 span 时传入当前主题值。
 * 流式(MdSpannable)与收尾/历史(markwon factory)两路共用本类,
 * 表格/气泡走同一 markwon, 全线同口径。
 * 文字参与正常断行(长路径斜杠/点处断), 文本一字不改, 长按复制原文不受影响。
 */
class InlineCodeSpan(
    val greyColor: Int
) : MetricAffectingSpan() {

    override fun updateMeasureState(p: TextPaint) = applyMono(p)

    override fun updateDrawState(ds: TextPaint) {
        applyMono(ds)
        ds.color = greyColor
    }

    private fun applyMono(p: TextPaint) {
        val style = p.typeface?.style ?: Typeface.NORMAL
        p.typeface = Typeface.create(Typeface.MONOSPACE, style)
    }
}
