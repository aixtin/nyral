package io.github.aixtin.nyral.render

import android.text.SpannableStringBuilder
import android.text.Spanned
import io.github.aixtin.nyral.RoundedCodeBlockSpan

/**
 * 长无空格串强制折行(2026-12-18):
 * TextView/StaticLayout 对无空格长串(URL、路径、配置名)没有断行点, 整行按不折行绘制——
 * 代码块里长 URL 画出白色底色右缘、尾部被屏幕裁掉; 表格单元格长路径被硬裁无省略号
 * (12-18 真机取证两图)。在长 run 的字符间插入零宽断行点(U+200B), 行布局按可折行重新走,
 * 测量与绘制一致, 代码块底色/单元格随之兜住文字; 不引入横向滑动。
 *
 * 断行点只插在渲染后的 Spannable 上, 不改 markdown 原文(长按看原文不受影响);
 * 断行点是"可断"不是"必断", 宽度够时视觉不变。
 * CJK 相邻字符间 ICU 本可断行, 不插; 代理对(emoji)中间不插。
 */
internal object BreakAll {

    private const val ZWSP = '\u200B'
    private val ZWSP_STR = ZWSP.toString()

    /** 无空格 run 超过该长度才插断行点 */
    private const val MIN_RUN = 8

    /** 原文自带零宽空格时整段跳过, 保证幂等(流式同段反复重渲不叠加) */
    private fun alreadyBroken(s: CharSequence): Boolean {
        for (i in s.indices) if (s[i] == ZWSP) return true
        return false
    }

    /** 代码块范围(RoundedCodeBlockSpan 覆盖段)内插断行点 */
    fun codeBlocks(text: CharSequence): CharSequence {
        val spanned = text as? Spanned ?: return text
        if (alreadyBroken(spanned)) return text
        val sb = spanned as? SpannableStringBuilder ?: SpannableStringBuilder(spanned)
        val spans = sb.getSpans(0, sb.length, RoundedCodeBlockSpan::class.java)
        if (spans.isEmpty()) return text
        // 从后往前处理各块, 前面块的坐标不受后面插入影响
        val ranges = spans.map { sb.getSpanStart(it) to sb.getSpanEnd(it) }
            .sortedByDescending { it.first }
        for ((s, e) in ranges) insertInRange(sb, s, e)
        return sb
    }

    /** 整段插断行点(表格单元格: 单元格本身就是"块", 全部长串都该可断) */
    fun whole(text: CharSequence): CharSequence {
        val spanned = text as? Spanned ?: return text
        if (alreadyBroken(spanned)) return text
        val sb = spanned as? SpannableStringBuilder ?: SpannableStringBuilder(spanned)
        insertInRange(sb, 0, sb.length)
        return sb
    }

    private fun insertInRange(sb: SpannableStringBuilder, start: Int, end: Int) {
        if (end - start <= MIN_RUN) return
        val insertAt = ArrayList<Int>()
        var i = start
        while (i < end) {
            var j = i
            while (j < end && !isBoundary(sb[j])) j++
            if (j - i > MIN_RUN) {
                var k = i
                while (k < j - 1) {
                    val cur = sb[k]
                    val next = sb[k + 1]
                    // CJK 相邻 ICU 本可断行; 代理对中间不能拆
                    if (!(isCjk(cur) && isCjk(next)) &&
                        !(Character.isHighSurrogate(cur) && Character.isLowSurrogate(next))
                    ) {
                        insertAt.add(k + 1)
                    }
                    k++
                }
            }
            i = if (j == i) i + 1 else j
        }
        // 从后往前插, 前面的插入坐标不失效; 插入点都在 run 内部, 覆盖该范围的 span 随之扩展
        for (pos in insertAt.asReversed()) sb.insert(pos, ZWSP_STR)
    }

    /** 空白(含 NBSP)是天然断点, run 到此为止 */
    private fun isBoundary(c: Char): Boolean =
        Character.isWhitespace(c) || Character.isSpaceChar(c)

    private fun isCjk(c: Char): Boolean {
        val v = c.code
        return v in 0x1100..0x11FF ||   // 谚文字母
            v in 0x2E80..0x9FFF ||      // 部首/汉字/假名/谚文
            v in 0xAC00..0xD7A3 ||      // 谚文音节
            v in 0xF900..0xFAFF ||      // CJK 兼容表意
            v in 0xFE30..0xFE4F ||      // CJK 兼容形式
            v in 0xFF00..0xFF60 ||      // 全角形式
            v in 0xFFE0..0xFFE6         // 全角符号
    }
}
