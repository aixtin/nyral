package io.github.aixtin.nyral

import android.database.sqlite.SQLiteDatabase
internal fun MemoryDb.ensureSessionKind(db: SQLiteDatabase) {
    var exists = false
    db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sessions'", null).use { c ->
        exists = c.moveToFirst()
    }
    if (!exists) return
    var hasKind = false
    db.rawQuery("PRAGMA table_info(sessions)", null).use { c ->
        while (c.moveToNext()) {
            if (c.getString(1) == "kind") {
                hasKind = true
                break
            }
        }
    }
    if (!hasKind) {
        db.execSQL("ALTER TABLE sessions ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")
    }
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_kind ON sessions(kind, mode, updated_at)")
}

/** 幂等补列(2026-10-30 第三批): sessions.last_used 记录"最近打开时间",
 *  抽屉列表按 MAX(updated_at, last_used) 排序, 打开旧会话即回到列表顶部 */
internal fun MemoryDb.ensureSessionLastUsed(db: SQLiteDatabase) {
    var exists = false
    db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sessions'", null).use { c ->
        exists = c.moveToFirst()
    }
    if (!exists) return
    var hasLast = false
    db.rawQuery("PRAGMA table_info(sessions)", null).use { c ->
        while (c.moveToNext()) {
            if (c.getString(1) == "last_used") {
                hasLast = true
                break
            }
        }
    }
    if (!hasLast) {
        db.execSQL("ALTER TABLE sessions ADD COLUMN last_used INTEGER NOT NULL DEFAULT 0")
    }
}

/** 幂等建表: 体检档案(v13 新增) */
internal fun MemoryDb.ensureDiagArchive(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS diag_archive (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "created_at INTEGER NOT NULL," +
                "device TEXT," +
                "level_max INTEGER NOT NULL DEFAULT 0," +
                "ok_count INTEGER NOT NULL DEFAULT 0," +
                "fail_count INTEGER NOT NULL DEFAULT 0," +
                "digest TEXT NOT NULL," +
                "detail_raw TEXT," +
                "session_id INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diag_created ON diag_archive(created_at)")
}

/** 幂等建表: 记忆索引层(v14 新增)。与 memory 行 1:1, 删记忆经触发器级联删除 */
internal fun MemoryDb.ensureMemIndex(db: SQLiteDatabase) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS mem_index (" +
            "mem_id INTEGER PRIMARY KEY," +
            "title TEXT NOT NULL DEFAULT ''," +
            "status INTEGER NOT NULL DEFAULT 0," +
            "ts INTEGER NOT NULL DEFAULT 0," +
            "anchor TEXT," +
            "triggers TEXT)"
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_index_order ON mem_index(status, ts DESC)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_index_ts ON mem_index(ts DESC)")
    // 删记忆级联删索引: 触发器挂在 memory 表上, 自动覆盖 delete/deleteMany/deleteBySrc/clearAll 全部路径
    db.execSQL(
        "CREATE TRIGGER IF NOT EXISTS trg_mem_index_del " +
            "AFTER DELETE ON memory BEGIN " +
            "DELETE FROM mem_index WHERE mem_id = OLD.id; END"
    )
    // 清理指向已不存在记忆的残留索引
    db.execSQL("DELETE FROM mem_index WHERE mem_id NOT IN (SELECT id FROM memory)")
}
