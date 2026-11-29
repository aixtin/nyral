package io.github.aixtin.nyral

import kotlin.concurrent.withLock
internal fun MemoryDb.add(content: String, embedding: FloatArray, sessionTitle: String? = null) {
    lock.withLock {
        val db = writableDatabase
        val bytes = FloatArrayToBytes(embedding)
        db.execSQL(
            "INSERT INTO memory(content, ts, embedding, session_title) VALUES(?, ?, ?, ?)",
            arrayOf(content, System.currentTimeMillis(), bytes, sessionTitle)
        )
    }
}

/**
 * 原子消费 pending：同一事务内"原文入库(带 content 去重) + 按 id 删除已消费的 pending"。
 * 要么全部成功(队列清空)，要么整体回滚(队列保留可重试)。
 * 修复 bug: 旧逻辑原文先入库、索引失败后 pending 未清，导致同一批 pending 被反复归档，
 * memory 表无限叠加相同内容(实测 2850 条相同记忆)。
 */
internal fun MemoryDb.consumePending(ids: List<Long>, chunks: List<MemoryDb.PendingChunk>, sessionTitle: String? = null) {
    lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (ch in chunks) {
                // content 去重: 库中已存在完全相同内容则跳过, 防止重复叠加
                val exists = db.rawQuery(
                    "SELECT 1 FROM memory WHERE content = ? LIMIT 1",
                    arrayOf(ch.content)
                ).use { it.moveToFirst() }
                if (!exists) {
                    db.execSQL(
                        "INSERT INTO memory(content, ts, embedding, session_title, src_session_id, src_msg_no) VALUES(?, ?, ?, ?, ?, ?)",
                        arrayOf(ch.content, System.currentTimeMillis(), FloatArrayToBytes(ch.vec), sessionTitle, ch.sessionId?.toString(), ch.msgNo?.toString())
                    )
                }
            }
            if (ids.isNotEmpty()) {
                val ph = ids.joinToString(",") { "?" }
                db.execSQL("DELETE FROM pending WHERE id IN ($ph)", ids.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        invalidateVectorCache()
    }
}

/** 删除单条记忆 */
internal fun MemoryDb.delete(id: Long) {
    lock.withLock {
        val db = writableDatabase
        // 有来源指针: 连带删除同一消息切出的所有块(同 session_id + msg_no)
        val src = db.rawQuery("SELECT src_session_id, src_msg_no FROM memory WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0) && !c.isNull(1)) Pair(c.getLong(0), c.getInt(1)) else null
        }
        if (src != null) {
            db.execSQL("DELETE FROM memory WHERE src_session_id = ? AND src_msg_no = ?",
                arrayOf(src.first.toString(), src.second.toString()))
        } else {
            db.execSQL("DELETE FROM memory WHERE id = ?", arrayOf(id.toString()))
        }
        invalidateVectorCache()
    }
}

/** 批量删除指定 id 的记忆（事务保证原子性） */
internal fun MemoryDb.deleteMany(ids: List<Long>) {
    if (ids.isEmpty()) return
    lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // 收集选中行的来源指针
            val srcPairs = HashSet<Pair<Long, Int>>()
            val ph1 = ids.joinToString(",") { "?" }
            db.rawQuery("SELECT src_session_id, src_msg_no FROM memory WHERE id IN ($ph1)", ids.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    if (!c.isNull(0) && !c.isNull(1)) srcPairs.add(Pair(c.getLong(0), c.getInt(1)))
                }
            }
            // 删选中的行
            for (chunk in ids.chunked(500)) {
                val ph = chunk.joinToString(",") { "?" }
                db.execSQL("DELETE FROM memory WHERE id IN ($ph)", chunk.map { it.toString() }.toTypedArray())
            }
            // 删同源块(同一消息切出的其他块, 可能未被选中)
            for ((sid, mno) in srcPairs) {
                db.execSQL("DELETE FROM memory WHERE src_session_id = ? AND src_msg_no = ?",
                    arrayOf(sid.toString(), mno.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        invalidateVectorCache()
    }
}

/** 清空全部记忆 */
internal fun MemoryDb.clearAll() {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM memory")
        // v10: 清空记忆同时清空主题索引, 杜绝假记忆残留
        writableDatabase.execSQL("DELETE FROM summary")
        invalidateVectorCache()
    }
}

/** 修改单条记忆: 更新内容 + 语义向量 + 时间戳 */
internal fun MemoryDb.update(id: Long, content: String, embedding: FloatArray) {
    lock.withLock {
        writableDatabase.execSQL(
            "UPDATE memory SET content = ?, embedding = ?, ts = ? WHERE id = ?",
            arrayOf(content, FloatArrayToBytes(embedding), System.currentTimeMillis(), id.toString())
        )
        invalidateVectorCache()
    }
}

internal fun MemoryDb.all(): List<MemoryDb.Mem> {
    lock.withLock {
        val db = readableDatabase
        val list = mutableListOf<MemoryDb.Mem>()
        db.rawQuery("SELECT id, content, ts, embedding, session_title, src_session_id, src_msg_no FROM memory ORDER BY ts DESC", null).use { c ->
            while (c.moveToNext()) {
                list.add(MemoryDb.Mem(
                    id = c.getLong(0),
                    content = c.getString(1),
                    ts = c.getLong(2),
                    embedding = BytesToFloatArray(c.getBlob(3)),
                    sessionTitle = if (c.isNull(4)) null else c.getString(4),
                    srcSessionId = if (c.isNull(5)) null else c.getLong(5),
                    srcMsgNo = if (c.isNull(6)) null else c.getInt(6)
                ))
            }
        }
        return list
    }
}

// ===== v10: 向量缓存(进程内, 写路径失效), search 走缓存避免每次全表反序列化 =====
@Volatile
internal var vectorCache: List<MemoryDb.Mem>? = null

internal fun MemoryDb.invalidateVectorCache() {
    vectorCache = null
}

/** 供语义检索使用: 首次全量加载并缓存, 写路径后自动失效重建 */
internal fun MemoryDb.allCached(): List<MemoryDb.Mem> = lock.withLock {
    vectorCache?.let { return@withLock it }
    all().also { vectorCache = it }
}

// ===== v14: 记忆索引层 mem_index 读写 =====

/** 写入/更新一条索引。title 传空串时保留原值, 便于分阶段回填 */
internal fun MemoryDb.upsertMemIndex(
    memId: Long,
    title: String?,
    status: Int?,
    ts: Long,
    anchor: String? = null,
    triggers: String? = null
) {
    lock.withLock {
        writableDatabase.execSQL(
            "INSERT INTO mem_index(mem_id, title, status, ts, anchor, triggers) " +
                "VALUES(?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(mem_id) DO UPDATE SET " +
                "title = CASE WHEN excluded.title = '' THEN title ELSE excluded.title END, " +
                "status = excluded.status, " +
                "ts = excluded.ts, " +
                "anchor = COALESCE(excluded.anchor, anchor), " +
                "triggers = COALESCE(excluded.triggers, triggers)",
            arrayOf(memId, title ?: "", status ?: 0, ts, anchor, triggers)
        )
    }
}

/** 索引页: 上下文注入用。只读 mem_index, 不碰 memory 主表, 复杂度 O(limit) */
internal fun MemoryDb.loadIndexPage(limit: Int = 30): List<MemoryDb.IndexRow> {
    lock.withLock {
        val out = ArrayList<MemoryDb.IndexRow>()
        readableDatabase.rawQuery(
            "SELECT mem_id, title, status, ts FROM mem_index WHERE title <> '' " +
                "ORDER BY CASE status WHEN 1 THEN 0 WHEN 2 THEN 1 WHEN 0 THEN 2 WHEN 3 THEN 3 ELSE 4 END, " +
                "ts DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.IndexRow(c.getLong(0), c.getString(1), c.getInt(2), c.getLong(3)))
            }
        }
        return out
    }
}

/** 按 id 取全文: 第二轮"回取详情"用 */
internal fun MemoryDb.getByIds(ids: List<Long>): List<MemoryDb.Mem> {
    if (ids.isEmpty()) return emptyList()
    lock.withLock {
        val out = ArrayList<MemoryDb.Mem>()
        val ph = ids.joinToString(",") { "?" }
        readableDatabase.rawQuery(
            "SELECT id, content, ts, embedding, session_title, src_session_id, src_msg_no " +
                "FROM memory WHERE id IN ($ph)",
            ids.map { it.toString() }.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.Mem(
                    id = c.getLong(0),
                    content = c.getString(1),
                    ts = c.getLong(2),
                    embedding = BytesToFloatArray(c.getBlob(3)),
                    sessionTitle = if (c.isNull(4)) null else c.getString(4),
                    srcSessionId = if (c.isNull(5)) null else c.getLong(5),
                    srcMsgNo = if (c.isNull(6)) null else c.getInt(6)
                ))
            }
        }
        return out
    }
}

/** 索引缺口: 有记忆但无索引的条数 */
internal fun MemoryDb.indexGapCount(): Int = lock.withLock {
    readableDatabase.rawQuery(
        "SELECT count(*) FROM memory WHERE id NOT IN (SELECT mem_id FROM mem_index)", null
    ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
}

/** 索引总条数 */
internal fun MemoryDb.indexCount(): Int = lock.withLock {
    readableDatabase.rawQuery("SELECT count(*) FROM mem_index", null).use { c ->
        if (c.moveToFirst()) c.getInt(0) else 0
    }
}

/** 第一段回填: 本地截断占位标题(零模型成本)。只补缺口行, 已有索引不覆盖; 返回待精修条数 */
internal fun MemoryDb.backfillTitlesLocal(): Int = lock.withLock {
    writableDatabase.execSQL(
        "INSERT OR IGNORE INTO mem_index(mem_id, title, status, ts) " +
            "SELECT id, substr(trim(content), 1, 15), 0, ts FROM memory " +
            "WHERE id NOT IN (SELECT mem_id FROM mem_index)"
    )
    readableDatabase.rawQuery(
        "SELECT count(*) FROM mem_index WHERE status = 0 AND anchor IS NULL", null
    ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
}

/**
 * 第二段回填/增量精修队列: 取仍为占位标题的索引行(anchor 为空 = 尚未被辅助AI精修),
 * 按时间新->旧取 limit 条, 返回原文供 MemoryKeeper 逐条生成「标题|状态|触发词|锚点」。
 */
internal fun MemoryDb.pendingIndexRows(limit: Int = 20): List<MemoryDb.PendingIndexRow> = lock.withLock {
    val db = readableDatabase
    val list = ArrayList<MemoryDb.PendingIndexRow>()
    db.rawQuery(
        "SELECT m.id, m.content, m.ts FROM mem_index i " +
            "JOIN memory m ON m.id = i.mem_id " +
            "WHERE i.status = 0 AND i.anchor IS NULL ORDER BY i.ts DESC LIMIT ?",
        arrayOf(limit.toString())
    ).use { c ->
        while (c.moveToNext()) {
            list.add(MemoryDb.PendingIndexRow(c.getLong(0), c.getString(1) ?: "", c.getLong(2)))
        }
    }
    list
}

/** 重建 summary 用: 只取 content+ts, 不反序列化向量 */
internal fun MemoryDb.allContents(): List<MemoryDb.ContentRow> {
    lock.withLock {
        val db = readableDatabase
        val list = mutableListOf<MemoryDb.ContentRow>()
        db.rawQuery("SELECT content, ts FROM memory ORDER BY ts DESC", null).use { c ->
            while (c.moveToNext()) list.add(MemoryDb.ContentRow(c.getString(0), c.getLong(1)))
        }
        return list
    }
}

/** B5 修复(2026-10-20): LIKE 通配符转义, 防止 %/_ 被当作通配符 */
internal fun MemoryDb.escapeLike(kw: String): String =
    kw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

internal fun MemoryDb.searchKeyword(keyword: String, limit: Int = 5): List<MemoryDb.Mem> {
    lock.withLock {
        val db = readableDatabase
        val list = mutableListOf<MemoryDb.Mem>()
        db.rawQuery(
            "SELECT id, content, ts, embedding, session_title, src_session_id, src_msg_no FROM memory WHERE content LIKE ? ESCAPE '\\' ORDER BY ts DESC LIMIT ?",
            arrayOf("%" + escapeLike(keyword) + "%", limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(MemoryDb.Mem(
                    id = c.getLong(0),
                    content = c.getString(1),
                    ts = c.getLong(2),
                    embedding = BytesToFloatArray(c.getBlob(3)),
                    sessionTitle = if (c.isNull(4)) null else c.getString(4),
                    srcSessionId = if (c.isNull(5)) null else c.getLong(5),
                    srcMsgNo = if (c.isNull(6)) null else c.getInt(6)
                ))
            }
        }
        return list
    }
}

internal fun MemoryDb.count(): Int {
    lock.withLock {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM memory", null).use { c ->
            c.moveToFirst(); return c.getInt(0)
        }
    }
}

/** 中期记忆: 保存/覆盖对话摘要(单条, id=1) */
