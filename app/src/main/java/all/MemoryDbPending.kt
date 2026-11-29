package io.github.aixtin.nyral

import kotlin.concurrent.withLock
internal fun MemoryDb.saveSummary(content: String) {
    lock.withLock {
        val db = writableDatabase
        db.execSQL(
            "INSERT OR REPLACE INTO summary(id, content, ts) VALUES(1, ?, ?)",
            arrayOf(content, System.currentTimeMillis())
        )
    }
}

internal fun MemoryDb.loadSummary(): String? {
    lock.withLock {
        val db = readableDatabase
        db.rawQuery("SELECT content FROM summary WHERE id=1", null).use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }
}

/** 待压缩队列(持久化): 消息实时落盘, 防进程被杀丢记忆 */
internal fun MemoryDb.addPending(role: String, content: String, sessionId: Long? = null, msgNo: Int? = null) {
    lock.withLock {
        writableDatabase.execSQL(
            "INSERT INTO pending(role, content, ts, session_id, msg_no) VALUES(?, ?, ?, ?, ?)",
            arrayOf(role, content, System.currentTimeMillis(), sessionId?.toString(), msgNo?.toString())
        )
    }
}


internal fun MemoryDb.FloatArrayToBytes(fa: FloatArray): ByteArray {
    // NANSANITIZE_20261118: 模型偶发输出 NaN/Inf 维度, 写库前清洗为 0, 避免污染 cosine
    for (i in fa.indices) { val v = fa[i]; if (v.isNaN() || v.isInfinite()) fa[i] = 0f }
    val bb = java.nio.ByteBuffer.allocate(fa.size * 4)
    bb.asFloatBuffer().put(fa)
    return bb.array()
}

internal fun MemoryDb.BytesToFloatArray(bytes: ByteArray): FloatArray {
    val bb = java.nio.ByteBuffer.wrap(bytes)
    val fa = FloatArray(bytes.size / 4)
    bb.asFloatBuffer().get(fa)
    return fa
}

// ===================== 多会话 =====================

internal fun MemoryDb.pendingAll(): List<MemoryDb.Pending> {
    lock.withLock {
        val db = readableDatabase
        val list = mutableListOf<MemoryDb.Pending>()
        db.rawQuery("SELECT id, role, content, ts, session_id, msg_no FROM pending ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                list.add(MemoryDb.Pending(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3),
                    if (c.isNull(4)) null else c.getLong(4), if (c.isNull(5)) null else c.getInt(5)))
            }
        }
        return list
    }
}

internal fun MemoryDb.pendingCount(): Int {
    lock.withLock {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM pending", null).use { c ->
            c.moveToFirst(); return c.getInt(0)
        }
    }
}

internal fun MemoryDb.pendingLastTs(): Long {
    lock.withLock {
        readableDatabase.rawQuery("SELECT MAX(ts) FROM pending", null).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return -1L
    }
}

internal fun MemoryDb.clearPending() {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM pending")
    }
}

