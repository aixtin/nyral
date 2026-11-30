package io.github.aixtin.nyral.render

/** CJK 标点贴星号导致 CommonMark 侧翼判定失败(**「x」** 不加粗)的渲染前修复。
 *  规矩: 开头 ** 后跟标点且前面不是空白/标点时, 不算左翼; 结尾 ** 前跟标点且后面不是
 *  空白/标点时, 不算右翼 —— 全角引号/括号/问句等贴边加粗因此原样漏出。
 *  修法: 在 ** 与全角标点之间插入零宽空格(U+200B, 非空白非标点), 两侧判定即通过;
 *  零宽空格不可见, 只改渲染入参, 原文不落库不改写, stableKey diff 不受影响。 */
internal object CjkEmphasisFix {

    /** 全角/CJK 常用标点(含引号、括号、句读、省略破折), 覆盖模型输出常见贴边形态 */
    private val PUNCT = Regex("[\u3000-\u303F\uFF01-\uFF20\uFF3B-\uFF40\uFF5B-\uFF65\u2018\u2019\u201C\u201D\u2026\u2014\u00B7]")

    fun fix(text: String): String {
        if (!text.contains("**")) return text
        val sb = StringBuilder(text.length + 8)
        var i = 0
        val n = text.length
        while (i < n) {
            if (text.startsWith("**", i)) {
                val prevPunct = i > 0 && PUNCT.matches(text[i - 1].toString())
                val nextPunct = i + 2 < n && PUNCT.matches(text[i + 2].toString())
                if (prevPunct) sb.append('\u200B')
                sb.append("**")
                if (nextPunct) sb.append('\u200B')
                i += 2
            } else {
                sb.append(text[i])
                i++
            }
        }
        return sb.toString()
    }
}
