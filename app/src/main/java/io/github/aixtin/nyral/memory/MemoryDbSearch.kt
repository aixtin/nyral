package io.github.aixtin.nyral.memory

import kotlin.concurrent.withLock

/**
 * 会话全文搜索：content 与 thinking 分别 LIKE 匹配（大小写不敏感），JOIN sessions 取标题/时间。
 * 相关性打分在 Java 侧完成（命中位置/次数/连续命中），结果按得分降序为主、时间降序兜底。
 */
internal fun MemoryDb.searchChatMessages(
    keyword: String,
    limit: Int = 60,
    sessionId: Long? = null,
): List<MemoryDb.SearchHit> {
    lock.withLock {
        val kw = keyword.trim()
        if (kw.isEmpty()) return emptyList()
        val like = "%" + escapeLike(kw) + "%"
        val out = queryMsgHits("content", kw, like, sessionId, 0) +
            queryMsgHits("thinking", kw, like, sessionId, 1)
        // 排序: 得分降序为主, 时间降序兜底
        return out.sortedWith(compareByDescending<MemoryDb.SearchHit> { it.score }.thenByDescending { it.updatedAt })
            .take(limit)
    }
}

/** 单字段 LIKE 查询: [field] 为 content / thinking, [matchedField] 标记命中字段, 得分为 0 的命中被丢弃 */
private fun MemoryDb.queryMsgHits(
    field: String,
    kw: String,
    like: String,
    sessionId: Long?,
    matchedField: Int,
): List<MemoryDb.SearchHit> {
    val out = mutableListOf<MemoryDb.SearchHit>()
    // sessionId 非空时只查指定会话: 灰区召回是会话内的, 全库搜索会让别的会话挤占 limit 名额
    val scope = if (sessionId != null) " AND m.session_id = ?" else ""
    val args = if (sessionId != null) arrayOf(like, sessionId.toString()) else arrayOf(like)
    readableDatabase.rawQuery(
        "SELECT m.session_id, s.title, s.updated_at, m.role, m.seq, m.content, m.thinking " +
            "FROM session_msgs m JOIN sessions s ON s.id = m.session_id " +
            "WHERE m.$field LIKE ? ESCAPE '\\'" + scope,
        args
    ).use { c ->
        while (c.moveToNext()) {
            val content = if (c.isNull(5)) "" else c.getString(5)
            val thinking = if (c.isNull(6)) "" else c.getString(6)
            val sc = scoreOf(if (matchedField == 0) content else thinking, kw)
            if (sc <= 0) continue
            out.add(MemoryDb.SearchHit(
                sessionId = c.getLong(0),
                title = c.getString(1),
                updatedAt = c.getLong(2),
                role = c.getString(3),
                seq = c.getInt(4),
                content = content,
                thinking = thinking,
                matchedField = matchedField,
                score = sc
            ))
        }
    }
    return out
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

/**
 * SSH 出处核对(2026-12-15): 使用者消息(全库)中是否出现过该主机地址。
 * 只查 role='user' 的消息 —— 模型的回复、思考不算来头; 聊天记录由 App 落库, 模型无法伪造。
 */
internal fun MemoryDb.userMessageMentions(host: String): Boolean {
    lock.withLock {
        val h = host.trim()
        if (h.isEmpty()) return false
        val like = "%" + escapeLike(h) + "%"
        readableDatabase.rawQuery(
            "SELECT 1 FROM session_msgs WHERE role = 'user' AND (content LIKE ? ESCAPE '\\' OR thinking LIKE ? ESCAPE '\\') LIMIT 1",
            arrayOf(like, like)
        ).use { return it.moveToFirst() }
    }
}
