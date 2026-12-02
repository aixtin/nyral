package io.github.aixtin.nyral

/**
 * 把「书面回复」改成「能读出口的话」。
 *
 * 2026-12-03：云端音色换好之后剩下的就是腔调问题——
 * 一是句子太长（切成 20/32 字像念稿），二是书面连接词多，三是开头爱自报家门。
 */
object OralSpeak {

    /** 书面语 → 口语（先长后短，避免互相吃掉） */
    private val REPLACE = listOf(
        "综上所述" to "所以",
        "需要注意的是" to "不过",
        "值得一提的是" to "对了",
        "总而言之" to "总之",
        "与此同时" to "同时",
        "此外" to "另外",
        "因此" to "所以",
        "但是" to "不过",
        "然而" to "不过",
        "并且" to "而且",
        "以及" to "和",
        "进行" to "做",
        "如果您" to "你要是",
        "您" to "你",
        "请稍等" to "等一下",
        "以下" to "这几个",
        "目前" to "现在",
        "非常" to "挺",
        "极其" to "特别"
    )

    private val BULLET = Regex("^\\s*(?:[-*•·]|\\d+[.、)])\\s+", RegexOption.MULTILINE)
    private val HEADING = Regex("^\\s*#{1,6}\\s*", RegexOption.MULTILINE)
    private val SELF_INTRO = Regex("^\\s*我是\\s*Nyral\\s*[，,：:]\\s*")
    private val BRACKET = Regex("[（(][^）)]{0,20}[）)]")
    /** markdown 表格整行（含 |---| 分隔行）：朗读念出来就是一串乱码，整块跳过 */
    private val TABLE_BLOCK = Regex("(?m)^\\s*\\|.*$")
    private val TABLE_TAIL = Regex("(?m)^.*\\|\\s*$")

    /** 这一段里有没有 markdown 表格 */
    fun containsTable(raw: String): Boolean =
        TABLE_BLOCK.containsMatchIn(raw) || TABLE_TAIL.containsMatchIn(raw)

    fun run(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return s
        s = HEADING.replace(s, "")
        s = BULLET.replace(s, "")
        s = s.replace("*", "").replace("`", "")
        s = BRACKET.replace(s, "")
        // 表格：不念，整块拿掉，末尾给一句提示
        if (containsTable(s)) {
            s = TABLE_BLOCK.replace(TABLE_TAIL.replace(s, ""), "")
            s = s.replace(Regex("\\n{3,}"), "\n")
        }
        // 开头自报家门最像客服，直接吞掉（只吞第一句的前半截）
        s = SELF_INTRO.replace(s, "")
        for ((a, b) in REPLACE) s = s.replace(a, b)
        // 冒号、破折号在朗读里都会被拖长，换成逗号
        s = s.replace("——", "，").replace("：", "，").replace(":", "，")
        s = s.replace("；", "。")
        s = s.replace(Regex("[ \\t]+"), " ")
        s = s.replace(Regex("\\n{2,}"), "\n")
        return s.trim()
    }
}
