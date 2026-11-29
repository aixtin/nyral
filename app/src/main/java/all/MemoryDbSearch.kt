package io.github.aixtin.nyral

import kotlin.concurrent.withLock

/**
 * 会话全文搜索：content 与 thinking 分别 LIKE 匹配（大小写不敏感），JOIN sessions 取标题/时间。
 * 相关性打分在 Java 侧完成（命中位置/次数/连续命中），结果按得分降序为主、时间降序兜底。
 */
internal fun MemoryDb.searchChatMessages(keyword: String, limit: Int = 60): List<MemoryDb.SearchHit> {
    lock.withLock {
        val db = readableDatabase
        val out = mutableListOf<MemoryDb.SearchHit>()
        val kw = keyword.trim()
        if (kw.isEmpty()) return out
        // 正文(content) 命中
        db.rawQuery(
            "SELECT m.session_id, s.title, s.updated_at, m.role, m.seq, m.content, m.thinking " +
                "FROM session_msgs m JOIN sessions s ON s.id = m.session_id " +
                "WHERE m.content LIKE ? ESCAPE '\\'",
            arrayOf("%" + escapeLike(kw) + "%")
        ).use { c ->
            while (c.moveToNext()) {
                val content = c.getString(5)
                val sc = scoreOf(content, kw)
                if (sc <= 0) continue
                out.add(MemoryDb.SearchHit(
                    sessionId = c.getLong(0),
                    title = c.getString(1),
                    updatedAt = c.getLong(2),
                    role = c.getString(3),
                    seq = c.getInt(4),
                    content = content,
                    thinking = if (c.isNull(6)) "" else c.getString(6),
                    matchedField = 0,
                    score = sc
                ))
            }
        }
        // AI思考(thinking) 命中
        db.rawQuery(
            "SELECT m.session_id, s.title, s.updated_at, m.role, m.seq, m.content, m.thinking " +
                "FROM session_msgs m JOIN sessions s ON s.id = m.session_id " +
                "WHERE m.thinking LIKE ? ESCAPE '\\'",
            arrayOf("%" + escapeLike(kw) + "%")
        ).use { c ->
            while (c.moveToNext()) {
                val thinking = if (c.isNull(6)) "" else c.getString(6)
                val sc = scoreOf(thinking, kw)
                if (sc <= 0) continue
                out.add(MemoryDb.SearchHit(
                    sessionId = c.getLong(0),
                    title = c.getString(1),
                    updatedAt = c.getLong(2),
                    role = c.getString(3),
                    seq = c.getInt(4),
                    content = if (c.isNull(5)) "" else c.getString(5),
                    thinking = thinking,
                    matchedField = 1,
                    score = sc
                ))
            }
        }
        // 排序: 得分降序为主, 时间降序兜底
        out.sortWith(compareByDescending<MemoryDb.SearchHit> { it.score }.thenByDescending { it.updatedAt })
        return out.take(limit)
    }
}

/** 相关性打分: 命中位置越靠前分越高 + 命中次数 + 连续命中 + 关键词越长权重越高 */
internal fun MemoryDb.scoreOf(text: String, kw: String): Int {
    if (kw.isEmpty()) return 0
    var idx = text.indexOf(kw, ignoreCase = true)
    if (idx < 0) return 0
    var score = 0
    var hits = 0
    var prevEnd = -1
    while (idx >= 0) {
        hits++
        // 位置加分: 命中越靠前(距开头越近)分越高
        score += ((text.length - idx) / 40).coerceAtLeast(10)
        // 连续命中加分: 与上一次命中紧邻(间距<=关键词长)视为连续
        if (prevEnd >= 0 && idx - prevEnd <= kw.length) score += 90
        prevEnd = idx + kw.length
        score += kw.length.coerceAtMost(30)
        idx = text.indexOf(kw, prevEnd, ignoreCase = true)
    }
    score += hits * 50
    return score
}
