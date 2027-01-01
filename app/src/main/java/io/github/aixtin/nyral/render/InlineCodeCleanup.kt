package io.github.aixtin.nyral.render

import android.text.Editable
import android.text.Spannable
import io.github.aixtin.nyral.chat.InlineCodeSpan
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.bubble

/**
 * 行内代码清理(2026-12-23): 自动信息高亮已砍——渲染器不自作主张标
 * 路径/大小/时间/域名, 只留模型主动标的行内代码和链接(Markdown 本来就支持)。
 * 行内代码同日改灰字(等宽+次级灰, 无底色, 见 InlineCodeSpan),
 * 普通词与路径/命令同口径, 不再分档摘底。
 *
 * 只清一件事, 实时流式与历史恢复共用本入口(TextSegmentView create/update
 * 同调, 表格单元格与 bubble 路径亦同调, 防两线漂移):
 * 模型常把代码写成 ` code `, span 首尾空格留在版面里多占一截宽。
 * 把渲染文本里 span 首尾空格删掉(与 commonmark 规范剥一格同义);
 * 长按复制走原始 Markdown, 不受影响。
 */
internal object InlineCodeCleanup {

    fun cleanInlineCode(sp: Spannable) {
        val ed = sp as? Editable ?: return
        val spans = sp.getSpans(0, sp.length, InlineCodeSpan::class.java)
        // 从后往前删首尾空格, 前面区间不受影响
        val ranges = spans.map { sp.getSpanStart(it) to sp.getSpanEnd(it) }
            .filter { it.first >= 0 && it.second > it.first }
            .sortedByDescending { it.first }
        for ((s, e) in ranges) {
            var end = e
            while (end > s && ed[end - 1] == ' ') end--
            if (end < e) ed.delete(end, e)
            var start = s
            while (start < end && ed[start] == ' ') start++
            if (start > s) ed.delete(s, start)
        }
    }
}
