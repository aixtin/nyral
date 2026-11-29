package io.github.aixtin.nyral

import kotlin.concurrent.withLock
internal fun MemoryDb.appendSessionMsgs(id: Long, msgs: List<MemoryDb.SessionMsg>, title: String? = null, mode: Int? = null): Int {
    if (id <= 0L || msgs.isEmpty()) return 0
    lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            val cvSession = android.content.ContentValues().apply {
                put("updated_at", now)
                if (title != null) put("title", title)
                if (mode != null) put("mode", mode)
            }
            // 先探会话是否存在: 影响 0 行说明悬空, 直接返回 0 交给上层重建
            if (db.update("sessions", cvSession, "id = ?", arrayOf(id.toString())) <= 0) {
                db.setTransactionSuccessful()
                return 0
            }
            val base = db.rawQuery(
                "SELECT IFNULL(MAX(seq), -1) + 1 FROM session_msgs WHERE session_id = ?",
                arrayOf(id.toString())
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            var written = 0
            msgs.forEachIndexed { i, m0 -> val m = scrubMsg(m0);
                val ts = if (m.ts > 0) m.ts else now
                val r = db.insert("session_msgs", null,
                    android.content.ContentValues().apply {
                        put("session_id", id)
                        put("role", m.role)
                        put("content", m.content.take(MemoryDb.MAX_FIELD_LEN))
                        put("ts", ts)
                        put("date", m.date.ifBlank { fmtDate(ts) })
                        put("thinking", m.thinking.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("tools", m.tools.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("timeline", m.timeline.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("rendered", m.rendered.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("rendered_version", m.renderedVersion)
                        put("seq", base + i)
                    })
                if (r >= 0) written++
            }
            db.setTransactionSuccessful()
            return written
        } finally {
            db.endTransaction()
        }
    }
}

internal fun MemoryDb.updateSession(id: Long, title: String, msgs: List<MemoryDb.SessionMsg>, mode: Int = 0, baseSeq: Int = 0) {
    lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM session_msgs WHERE session_id = ? AND seq >= ?", arrayOf(id.toString(), baseSeq.toString()))
            db.execSQL(
                "UPDATE sessions SET title = ?, updated_at = ?, mode = ? WHERE id = ?",
                arrayOf(title, System.currentTimeMillis(), mode, id)
            )
            msgs.forEachIndexed { i, m0 -> val m = scrubMsg(m0);
                db.insert("session_msgs", null,
                    android.content.ContentValues().apply {
                        put("session_id", id)
                        put("role", m.role)
                        put("content", m.content.take(MemoryDb.MAX_FIELD_LEN))
                        put("ts", if (m.ts > 0) m.ts else System.currentTimeMillis())
                        put("date", m.date.ifBlank { fmtDate(if (m.ts > 0) m.ts else System.currentTimeMillis()) })
                        put("thinking", m.thinking.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("tools", m.tools.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("timeline", m.timeline.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("rendered", m.rendered.take(MemoryDb.MAX_FIELD_LEN).ifBlank { null })
                        put("rendered_version", m.renderedVersion)
                        put("seq", baseSeq + i)
                    })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

/** 增量写回单条消息渲染产物(阶段1): 流式/历史渲染完成后落库, 防中途退出丢失 */
internal fun MemoryDb.updateRendered(sessionId: Long, seq: Int, rendered: String, version: Int) {
    if (rendered.isBlank()) return
    lock.withLock {
        writableDatabase.execSQL(
            "UPDATE session_msgs SET rendered = ?, rendered_version = ? WHERE session_id = ? AND seq = ?",
            arrayOf(rendered.take(MemoryDb.MAX_FIELD_LEN), version, sessionId.toString(), seq.toString())
        )
    }
}

/** 读取某个会话的全部消息 (role, content, thinking, tools, timeline, rendered, rendered_version, date) */
internal fun MemoryDb.loadSessionMessages(id: Long): List<MemoryDb.SessionMsg> {
    lock.withLock {
        val out = mutableListOf<MemoryDb.SessionMsg>()
        readableDatabase.rawQuery(
            "SELECT role, content, thinking, tools, timeline, COALESCE(ts, 0), COALESCE(rendered, ''), COALESCE(rendered_version, 0), COALESCE(date, '') FROM session_msgs WHERE session_id = ? ORDER BY seq ASC",
            arrayOf(id.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.SessionMsg(
                    c.getString(0),
                    c.getString(1),
                    if (c.isNull(2)) "" else c.getString(2),
                    if (c.isNull(3)) "" else c.getString(3),
                    if (c.isNull(4)) "" else c.getString(4),
                    c.getLong(5),
                    -1,
                    c.getString(6),
                    c.getInt(7),
                    if (c.isNull(8)) "" else c.getString(8)
                ))
            }
        }
        return out
    }
}

/** 统计会话消息总数（用于决定是否走窗口化加载） */
internal fun MemoryDb.countSessionMessages(id: Long): Int {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM session_msgs WHERE session_id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }
}

/**
 * 只读某个会话的最近 tail 条消息（按 seq 升序返回），用于超长会话内存瘦身：
 * 旧消息不载入内存，仅保留在 DB 供搜索/回溯，更早内容由 summary 承担上下文。
 */
internal fun MemoryDb.loadSessionMessagesTail(id: Long, tail: Int): List<MemoryDb.SessionMsg> {
    if (tail <= 0) return emptyList()
    lock.withLock {
        val out = mutableListOf<MemoryDb.SessionMsg>()
        readableDatabase.rawQuery(
            "SELECT role, content, thinking, tools, timeline, COALESCE(ts, 0), COALESCE(rendered, ''), COALESCE(rendered_version, 0), seq, COALESCE(date, '') FROM session_msgs " +
                "WHERE session_id = ? ORDER BY seq DESC LIMIT ?",
            arrayOf(id.toString(), tail.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.SessionMsg(
                    c.getString(0),
                    c.getString(1),
                    if (c.isNull(2)) "" else c.getString(2),
                    if (c.isNull(3)) "" else c.getString(3),
                    if (c.isNull(4)) "" else c.getString(4),
                    c.getLong(5),
                    c.getInt(8),
                    c.getString(6),
                    c.getInt(7),
                    if (c.isNull(9)) "" else c.getString(9)
                ))
            }
        }
        return out.asReversed()
    }
}

/** 更新会话标题（以首条用户消息为准） */
internal fun MemoryDb.renameSession(id: Long, title: String) {
    lock.withLock {
        writableDatabase.execSQL(
            "UPDATE sessions SET title = ?, updated_at = ? WHERE id = ?",
            arrayOf(title, System.currentTimeMillis(), id)
        )
    }
}

// ===================== 会话全文搜索 =====================

/** 单条搜索命中：matchedField 0=正文(content) 1=AI思考(thinking) */
