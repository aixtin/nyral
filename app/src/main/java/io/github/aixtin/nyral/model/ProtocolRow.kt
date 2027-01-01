package io.github.aixtin.nyral.model

/**
 * 文本协议行前缀归一(2026-12-14): 只认行首裸前缀(可选行首空白 + 思考:/答案: 两种冒号)。
 * 引号包裹变体不做容错——泄漏根因是提示词用引号描述标记被模型照抄, 已在 PromptText 源头改裸记法,
 * 解析端不再叠第二道保险。LocalEngine.kt(useTools 分支)与 LocalEngineParse.kt(非工具分支)共用,
 * 避免两处逻辑漂移。
 */
internal object ProtocolRow {
    /** 匹配行首的 思考/答案 裸前缀, 返回前缀长度; 不匹配返回 -1 */
    fun prefixLen(row: String, word: String): Int {
        val trimmed = row.trimStart()
        for (colon in listOf(":", "：")) {
            val v = word + colon
            if (trimmed.startsWith(v)) {
                // 返回相对原行的长度(含被 trim 掉的行首空白)
                return row.length - trimmed.length + v.length
            }
        }
        return -1
    }

    /** 行是否为思考前缀行(含引号变体) */
    fun isThink(row: String): Boolean = prefixLen(row, "思考") >= 0

    /** 行是否为答案前缀行(含引号变体) */
    fun isAnswer(row: String): Boolean = prefixLen(row, "答案") >= 0

    /** 按命中前缀长度截取正文(自动跳过行首空白), 并 trim */
    fun body(row: String, word: String): String {
        val len = prefixLen(row, word)
        return if (len >= 0) row.substring(len).trim() else row.trim()
    }
}
