package io.github.aixtin.nyral

import android.database.sqlite.SQLiteDatabase
internal fun MemoryDb.createAll(db: SQLiteDatabase) {
    ensureDiaryPages(db)
    db.execSQL(
        "CREATE TABLE memory (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "content TEXT NOT NULL," +
            "ts INTEGER NOT NULL," +
            "embedding BLOB NOT NULL," +
            "session_title TEXT)"
    )
    db.execSQL("CREATE INDEX idx_memory_ts ON memory(ts)")
    db.execSQL(
        "CREATE TABLE summary (" +
            "id INTEGER PRIMARY KEY," +
            "content TEXT NOT NULL," +
            "ts INTEGER NOT NULL)"
    )
    db.execSQL(
        "CREATE TABLE pending (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "role TEXT NOT NULL," +
            "content TEXT NOT NULL," +
            "ts INTEGER NOT NULL," +
            "session_id INTEGER," +
            "msg_no INTEGER)"
    )
    db.execSQL(
        "CREATE TABLE sessions (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "title TEXT NOT NULL," +
            "updated_at INTEGER NOT NULL," +
            "pinned INTEGER NOT NULL DEFAULT 0," +
            "mode INTEGER NOT NULL DEFAULT 0," +
            "kind INTEGER NOT NULL DEFAULT 0)"
    )
    db.execSQL(
        "CREATE TABLE session_msgs (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "session_id INTEGER NOT NULL," +
            "role TEXT NOT NULL," +
            "content TEXT NOT NULL," +
            "ts INTEGER," +
            "date TEXT," +
            "seq INTEGER NOT NULL," +
            "tools TEXT, " +
            "thinking TEXT, " +
            "timeline TEXT, " +
            "rendered TEXT, " +
            "rendered_version INTEGER DEFAULT 0, model TEXT)"
    )
    db.execSQL("CREATE INDEX idx_sms_sid ON session_msgs(session_id)")
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_kind ON sessions(kind, mode, updated_at)")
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
    ensureMemIndex(db)
}

internal fun MemoryDb.openInit(db: SQLiteDatabase) {
    // 幂等兜底：每次打开都检查 session_msgs.thinking 列，缺失则补齐
    val cols = db.rawQuery("PRAGMA table_info(session_msgs)", null)
    var hasThinking = false
    var hasTools = false
    var hasTimeline = false
    var hasTs = false
    var hasDate = false
    var hasRendered = false
    var hasRenderedVersion = false
    var hasModel = false
    while (cols.moveToNext()) {
        when (cols.getString(1)) {
            "thinking" -> hasThinking = true
            "tools" -> hasTools = true
            "timeline" -> hasTimeline = true
            "ts" -> hasTs = true
            "date" -> hasDate = true
            "rendered" -> hasRendered = true
            "rendered_version" -> hasRenderedVersion = true
            "model" -> hasModel = true
        }
    }
    cols.close()
    // 幂等兜底：ts 列保存消息时间戳(v10)，缺失则补齐
    if (!hasTs) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN ts INTEGER")
    }
    // 幂等兜底：date 列保存消息日期(yyyy-MM-dd)，缺失则补齐
    if (!hasDate) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN date TEXT")
    }
    if (!hasThinking) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN thinking TEXT")
    }
    // 幂等兜底：tools 列保存 AI 工具调用序列(name/arg/result)，缺失则补齐
    if (!hasTools) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN tools TEXT")
    }
    // 幂等兜底：timeline 列保存思考/工具交错时间线(v8)，缺失则补齐
    if (!hasTimeline) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN timeline TEXT")
    }
    // 幂等兜底：rendered 列保存序列化渲染产物(阶段1 渲染产物落库)，缺失则补齐
    if (!hasRendered) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN rendered TEXT")
    }
    if (!hasRenderedVersion) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN rendered_version INTEGER DEFAULT 0")
    }
    // model 列: 这条回复哪个模型说的(2026-12-24 切换接力盖章)
    if (!hasModel) {
        db.execSQL("ALTER TABLE session_msgs ADD COLUMN model TEXT")
    }
    // 幂等兜底：pending 缺 session_id/msg_no 列则补齐(v10+ 新增，防止 onCreate 旧库/坏库崩溃)
    val pcols = db.rawQuery("PRAGMA table_info(pending)", null)
    var hasPid = false
    var hasPno = false
    while (pcols.moveToNext()) {
        when (pcols.getString(1)) {
            "session_id" -> hasPid = true
            "msg_no" -> hasPno = true
        }
    }
    pcols.close()
    if (!hasPid) {
        db.execSQL("ALTER TABLE pending ADD COLUMN session_id INTEGER")
    }
    if (!hasPno) {
        db.execSQL("ALTER TABLE pending ADD COLUMN msg_no INTEGER")
    }
    // 幂等兜底：memory 缺 src_session_id/src_msg_no 列则补齐(v10+ 新增)
    // 曾有库 user_version 已=12 但表结构旧, onUpgrade 不再触发, 长期记忆页必崩, 故放 onOpen 每次校验
    val mcols = db.rawQuery("PRAGMA table_info(memory)", null)
    var hasMsid = false
    var hasMmno = false
    while (mcols.moveToNext()) {
        when (mcols.getString(1)) {
            "src_session_id" -> hasMsid = true
            "src_msg_no" -> hasMmno = true
        }
    }
    mcols.close()
    if (!hasMsid) {
        db.execSQL("ALTER TABLE memory ADD COLUMN src_session_id INTEGER")
    }
    if (!hasMmno) {
        db.execSQL("ALTER TABLE memory ADD COLUMN src_msg_no INTEGER")
    }
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_src ON memory(src_session_id, src_msg_no)")

    // 幂等兜底：sessions.kind 会话类型列(v13)，缺失则补齐
    ensureSessionKind(db)
    // 幂等兜底：sessions.last_used 最近使用时间列(2026-10-30 第三批), 老库 user_version 未升也能补
    ensureSessionLastUsed(db)
    // 幂等兜底：体检档案表(v13)，缺失则补齐
    ensureDiagArchive(db)
    // 幂等兜底：记忆索引层(v14)。ensureMemIndex 内部含全表残留清理，代价高，
    // 故仅在表缺失时补建；表已存在则跳过，避免每次启动扫全表。
    val hasMemIndex = db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type='table' AND name='mem_index'", null
    ).use { it.moveToNext() }
    if (!hasMemIndex) ensureMemIndex(db)

    // 体检会话退场(2026-10-30): 「手机体检」改为只读设备面板, 历史 kind=2 会话降级为普通会话,
    // 不再单独分组; 档案表保留(空表无害), 老报告仍可查
    db.execSQL("UPDATE sessions SET kind = 0 WHERE kind = 2")

    // 会话池合并(2026-12-14): 皮肤不再隔离会话。存量 chat 皮肤(mode=1)会话统一并入 mode=0,
    // 否则列表按 mode=0 过滤后这批会话整体消失。幂等: 已归零时影响 0 行。
    db.execSQL("UPDATE sessions SET mode = 0 WHERE mode <> 0")

    // 防 SQLiteBlobTooBigException：单字段超限则截断（CursorWindow 单值上限约 1MB，200KB 留足余量）
    val maxLen = MemoryDb.MAX_FIELD_LEN
    for (col in listOf("content", "thinking", "tools", "timeline", "rendered")) {
        db.execSQL("UPDATE session_msgs SET " + col + " = substr(" + col + ", 1, " + maxLen + ") WHERE length(" + col + ") > " + maxLen)
    }
    // D-1 存量历史气泡一次性去壳
    runCatching { scrubStoredOnce(db) }
}

