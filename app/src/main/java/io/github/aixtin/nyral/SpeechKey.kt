package io.github.aixtin.nyral

/**
 * 判断两段文本是不是“同一条回复”。
 * 朗读用的是原始累积文本，气泡里存的是清洗+渲染后的正文，
 * 两者常差在空白、换行、markdown 符号，甚至开头多一句人设前缀，
 * 直接 == 会一直判不等，于是自动朗读时小喇叭永远不亮。
 */
internal fun speechSame(a: String, b: String): Boolean {
    fun norm(s: String): String = s
        .replace(Regex("[\\s\\u3000\\u00A0]"), "")
        .replace(Regex("[*`#>/_~]"), "")
        .trim()
    val na = norm(a)
    val nb = norm(b)
    if (na.isEmpty() || nb.isEmpty()) return false
    if (na == nb) return true
    val head = minOf(na.length, nb.length, 20)
    val ka = na.take(head)
    val kb = nb.take(head)
    return ka == kb || na.contains(kb) || nb.contains(ka)
}
