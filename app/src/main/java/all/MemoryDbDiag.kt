package io.github.aixtin.nyral

import kotlin.concurrent.withLock

/** 落一份体检档案; 全量明细只留最近 5 份, 更早的抹掉明细(摘要永久保留) */
internal fun MemoryDb.saveDiagArchive(levelMax: Int, okCount: Int, failCount: Int, digest: String, detailRaw: String, sessionId: Long): Long {
    lock.withLock {
        val db = writableDatabase
        val id = db.insert("diag_archive", null, android.content.ContentValues().apply {
            put("created_at", System.currentTimeMillis())
            put("device", android.os.Build.MODEL ?: "")
            put("level_max", levelMax)
            put("ok_count", okCount)
            put("fail_count", failCount)
            put("digest", digest.take(MemoryDb.MAX_FIELD_LEN))
            put("detail_raw", detailRaw.take(MemoryDb.MAX_FIELD_LEN))
            put("session_id", sessionId)
        })
        db.execSQL(
            "UPDATE diag_archive SET detail_raw = NULL WHERE detail_raw IS NOT NULL AND id NOT IN " +
                "(SELECT id FROM diag_archive WHERE detail_raw IS NOT NULL ORDER BY created_at DESC, id DESC LIMIT 5)"
        )
        return id
    }
}

/** 档案列表(仅摘要, 新→旧) */
internal fun MemoryDb.listDiagArchives(limit: Int = 20): List<MemoryDb.DiagArchive> {
    lock.withLock {
        val out = mutableListOf<MemoryDb.DiagArchive>()
        readableDatabase.rawQuery(
            "SELECT id, created_at, level_max, ok_count, fail_count, digest, session_id FROM diag_archive ORDER BY created_at DESC, id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.DiagArchive(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getString(5) ?: "", c.getLong(6)))
            }
        }
        return out
    }
}

/** 最近一份档案 */
internal fun MemoryDb.latestDiagArchive(): MemoryDb.DiagArchive? = listDiagArchives(1).firstOrNull()

/** 按 id 取档案摘要 */
internal fun MemoryDb.getDiagArchive(id: Long): MemoryDb.DiagArchive? {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT id, created_at, level_max, ok_count, fail_count, digest, session_id FROM diag_archive WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return MemoryDb.DiagArchive(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getString(5) ?: "", c.getLong(6))
            }
        }
        return null
    }
}

/** 档案全量明细; null 表示已被滚动淘汰(只剩摘要) */
internal fun MemoryDb.diagArchiveDetail(id: Long): String? {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT detail_raw FROM diag_archive WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getString(0)
        }
        return null
    }
}

/** 删除某体检会话关联的全部档案(用户选"连档案一起删") */
internal fun MemoryDb.deleteDiagArchivesBySession(sessionId: Long) {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM diag_archive WHERE session_id = ?", arrayOf(sessionId.toString()))
    }
}

/** 设置/取消会话置顶 */
internal fun MemoryDb.setPinned(id: Long, pinned: Boolean) {
    lock.withLock {
        writableDatabase.execSQL(
            "UPDATE sessions SET pinned = ? WHERE id = ?",
            arrayOf(if (pinned) 1 else 0, id)
        )
    }
}

/** 查询单个会话标题（用于记忆写入时快照会话名） */
internal fun MemoryDb.sessionTitleOf(id: Long): String? {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT title FROM sessions WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }
}

/** 会话是否真实存在(fix 2026-11-15): 定时任务绑定会话被用户删除后 session_id 会悬空, 需据此自愈重建 */
internal fun MemoryDb.sessionExists(id: Long): Boolean {
    if (id <= 0L) return false
    lock.withLock {
        readableDatabase.rawQuery("SELECT 1 FROM sessions WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return true
        }
        return false
    }
}

/** 删除会话及其全部消息 */
internal fun MemoryDb.deleteSession(id: Long) {
    lock.withLock {
        val db = writableDatabase
        db.execSQL("DELETE FROM session_msgs WHERE session_id = ?", arrayOf(id.toString()))
        db.execSQL("DELETE FROM sessions WHERE id = ?", arrayOf(id.toString()))
    }
}

/** 更新已存在会话：标题、时间戳，并整体重写消息
 *  @param baseSeq 若 >0，仅重写 seq >= baseSeq 的消息（保留更早窗口外消息），用于超长会话内存瘦身 */
/**
 * 增量追加消息(2026-11-15): 只 insert 新产生的消息, 不再 loadSessionMessages 全量读 + updateSession 全量重写。
 * seq 从该会话现有最大 seq 续接, 历史行原样保留; 顺便刷新 updated_at(可选刷新 title/mode)。
 * 返回实际写入条数; 返回 0 表示会话不存在(由调用方决定是否重建), 不再静默丢消息。
 */
