package io.github.aixtin.nyral

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlin.concurrent.withLock
internal fun MemoryDb.fmtDate(ts: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(ts))

/** 保存当前会话为新会话，返回 session id；assistant 消息附思考内容(可空) */
/** D-1 落库侧同源净化: content 含壳标签则清洗, 并让旧 rendered 缓存失效 */
internal fun MemoryDb.scrubMsg(m: MemoryDb.SessionMsg): MemoryDb.SessionMsg {
    if (!m.content.contains('<')) return m
    val c = StreamSanitizer.scrubText(m.content)
    if (c == m.content) return m
    return m.copy(content = c, rendered = "", renderedVersion = 0)
}

/** D-1 存量清洗: 历史 session_msgs.content 一次性去壳, flag 保证只跑一次 */
internal fun MemoryDb.scrubStoredOnce(db: SQLiteDatabase) {
    val sp = appCtx.getSharedPreferences("nyral_db", Context.MODE_PRIVATE)
    if (sp.getBoolean("scrub_stored_v2", false)) return
    val todo = ArrayList<Array<Any>>()
    db.rawQuery("SELECT session_id, seq, content FROM session_msgs WHERE content LIKE '%<%'", null).use { c ->
        while (c.moveToNext()) {
            val raw = c.getString(2) ?: continue
            val clean = StreamSanitizer.scrubText(raw)
            if (clean != raw) todo.add(arrayOf(c.getLong(0), c.getInt(1), clean))
        }
    }
    if (todo.isNotEmpty()) {
        db.beginTransaction()
        try {
            for (a in todo) {
                db.execSQL("UPDATE session_msgs SET content = ?, rendered = NULL, rendered_version = 0 WHERE session_id = ? AND seq = ?",
                    arrayOf((a[2] as String).take(MemoryDb.MAX_FIELD_LEN), (a[0] as Long).toString(), (a[1] as Int).toString()))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    sp.edit().putBoolean("scrub_stored_v2", true).apply()
}

internal fun MemoryDb.saveSession(title: String, msgs: List<MemoryDb.SessionMsg>, mode: Int = 0, kind: Int = 0): Long {
    lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insert("sessions", null,
                android.content.ContentValues().apply {
                    put("title", title)
                    put("updated_at", System.currentTimeMillis())
                    put("mode", mode)
                    put("kind", kind)
                })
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
                        put("seq", i)
                    })
            }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }
}

/** 列出会话（置顶优先，其次按更新时间倒序） */
internal fun MemoryDb.listSessions(limit: Int = 20, mode: Int = 0, kind: Int = MemoryDb.KIND_NORMAL): List<MemoryDb.SessionInfo> {
    lock.withLock {
        val out = mutableListOf<MemoryDb.SessionInfo>()
        readableDatabase.rawQuery(
            // 最近使用排序(2026-10-30 第三批): 发消息或打开会话都会把该会话顶到组内最前
            "SELECT id, title, MAX(updated_at, COALESCE(last_used, 0)) AS t, pinned, kind FROM sessions WHERE mode = ? AND kind = ? ORDER BY pinned DESC, t DESC LIMIT ?",
            arrayOf(mode.toString(), kind.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryDb.SessionInfo(c.getLong(0), c.getString(1), c.getLong(2), c.getInt(3) != 0, c.getInt(4)))
            }
        }
        return out
    }
}

/** 标记会话最近打开(2026-10-30 第三批): 60s 内重复打开不写库, 避免频繁 IO */
internal fun MemoryDb.touchSessionUsed(id: Long) {
    lock.withLock {
        try {
            val db = writableDatabase
            val now = System.currentTimeMillis()
            var last = 0L
            db.rawQuery("SELECT COALESCE(last_used, 0) FROM sessions WHERE id = ?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) last = c.getLong(0)
            }
            if (now - last < 60_000L) return
            db.execSQL("UPDATE sessions SET last_used = ? WHERE id = ?", arrayOf(now.toString(), id.toString()))
        } catch (_: Throwable) {
        }
    }
}

/** 分组头计数: 指定类型会话条数(不受列表 20 条上限影响) */
internal fun MemoryDb.countSessions(kind: Int = MemoryDb.KIND_NORMAL, mode: Int = 0): Int {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM sessions WHERE mode = ? AND kind = ?",
            arrayOf(mode.toString(), kind.toString())
        ).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return 0
    }
}

/** 清空会话正文, 保留会话壳(体检会话与档案解耦: 清对话不丢档案) */
internal fun MemoryDb.clearSessionMessages(id: Long) {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM session_msgs WHERE session_id = ?", arrayOf(id.toString()))
    }
}

/** 取会话类型(0 普通 / 1 定时任务 / 2 体检); 不存在或老库无值时按普通处理 */
internal fun MemoryDb.sessionKindOf(id: Long): Int {
    lock.withLock {
        readableDatabase.rawQuery("SELECT kind FROM sessions WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) return c.getInt(0)
        }
        return MemoryDb.KIND_NORMAL
    }
}

/** 按类型取最近一条会话(体检会话复用判定用); 无则 null */
internal fun MemoryDb.findSessionByKind(kind: Int, mode: Int = 0): Long? {
    lock.withLock {
        readableDatabase.rawQuery(
            "SELECT id FROM sessions WHERE kind = ? AND mode = ? ORDER BY updated_at DESC LIMIT 1",
            arrayOf(kind.toString(), mode.toString())
        ).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return null
    }
}

// ===== 体检档案(2026-10-30 P2): 报告正文与对话彻底解耦 =====

/** 档案摘要行(不含 detail_raw, 避免整行带大字段) */
