package io.github.aixtin.nyral.memory

import android.database.sqlite.SQLiteDatabase
import io.github.aixtin.nyral.browser.close
/**
 * 迁移链严格按版本号从小到大跑。以前的顺序是 16/17/15/14/13/9/2… 倒着来的,
 * v13 以后的库碰巧没事(表都在), 但更老的库有真漏洞: v13 的 ensureSessionKind 会建
 * (kind, mode, updated_at) 索引, 而 mode 列要到 v9 才加, 倒序跑到那里就炸了。
 * 往后加新版本就往末尾接, 别再插队。
 */
internal fun MemoryDb.upgradeAll(db: SQLiteDatabase, oldVersion: Int) {
    if (oldVersion < 2) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS summary (" +
                "id INTEGER PRIMARY KEY," +
                "content TEXT NOT NULL," +
                "ts INTEGER NOT NULL)"
        )
    }
    if (oldVersion < 3) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS pending (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "role TEXT NOT NULL," +
                "content TEXT NOT NULL," +
                "ts INTEGER NOT NULL)"
        )
    }
    if (oldVersion < 4) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS sessions (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "title TEXT NOT NULL," +
                "updated_at INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS session_msgs (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "session_id INTEGER NOT NULL," +
                "role TEXT NOT NULL," +
                "content TEXT NOT NULL," +
                "seq INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sms_sid ON session_msgs(session_id)")
    }
    if (oldVersion < 5) {
        // session_msgs 新增 thinking 列，保存 AI 思考内容
        val cols = db.rawQuery("PRAGMA table_info(session_msgs)", null)
        var hasThinking = false
        while (cols.moveToNext()) {
            if (cols.getString(1) == "thinking") {
                hasThinking = true
                break
            }
        }
        cols.close()
        if (!hasThinking) {
            db.execSQL("ALTER TABLE session_msgs ADD COLUMN thinking TEXT")
        }
    }
    if (oldVersion < 6) {
        // sessions 新增 pinned 置顶标记；memory 新增 session_title 会话名快照
        val sessCols = db.rawQuery("PRAGMA table_info(sessions)", null)
        var hasPinned = false
        while (sessCols.moveToNext()) {
            if (sessCols.getString(1) == "pinned") {
                hasPinned = true
                break
            }
        }
        sessCols.close()
        if (!hasPinned) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        }
        val memCols = db.rawQuery("PRAGMA table_info(memory)", null)
        var hasSessionTitle = false
        while (memCols.moveToNext()) {
            if (memCols.getString(1) == "session_title") {
                hasSessionTitle = true
                break
            }
        }
        memCols.close()
        if (!hasSessionTitle) {
            db.execSQL("ALTER TABLE memory ADD COLUMN session_title TEXT")
        }
    }
    if (oldVersion < 7) {
        // session_msgs 新增 tools 工具调用序列列(v7)
        val msgCols = db.rawQuery("PRAGMA table_info(session_msgs)", null)
        var hasTools = false
        while (msgCols.moveToNext()) {
            if (msgCols.getString(1) == "tools") {
                hasTools = true
                break
            }
        }
        msgCols.close()
        if (!hasTools) {
            db.execSQL("ALTER TABLE session_msgs ADD COLUMN tools TEXT")
        }
    }
    if (oldVersion < 8) {
        // session_msgs 新增 timeline 交错时间线列(v8)：思考/工具按真实顺序 JSON 数组
        val tlCols = db.rawQuery("PRAGMA table_info(session_msgs)", null)
        var hasTimeline = false
        while (tlCols.moveToNext()) {
            if (tlCols.getString(1) == "timeline") {
                hasTimeline = true
                break
            }
        }
        tlCols.close()
        if (!hasTimeline) {
            db.execSQL("ALTER TABLE session_msgs ADD COLUMN timeline TEXT")
        }
    }
    if (oldVersion < 9) {
        // sessions 新增 mode 列(v9)：0=Agent 模式, 1=聊天模式，会话隔离
        val sessMode = db.rawQuery("PRAGMA table_info(sessions)", null)
        var hasMode = false
        while (sessMode.moveToNext()) {
            if (sessMode.getString(1) == "mode") {
                hasMode = true
                break
            }
        }
        sessMode.close()
        if (!hasMode) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN mode INTEGER NOT NULL DEFAULT 0")
        }
    }
    if (oldVersion < 10) {
        // v10: pending/memory 新增来源指针(会话id + 消息序号), 支撑删除联动清同源块
        val pCols = db.rawQuery("PRAGMA table_info(pending)", null)
        var pSid = false; var pMno = false
        while (pCols.moveToNext()) {
            val n = pCols.getString(1)
            if (n == "session_id") pSid = true
            if (n == "msg_no") pMno = true
        }
        pCols.close()
        if (!pSid) db.execSQL("ALTER TABLE pending ADD COLUMN session_id INTEGER")
        if (!pMno) db.execSQL("ALTER TABLE pending ADD COLUMN msg_no INTEGER")

        val mCols = db.rawQuery("PRAGMA table_info(memory)", null)
        var mSid = false; var mMno = false
        while (mCols.moveToNext()) {
            val n = mCols.getString(1)
            if (n == "src_session_id") mSid = true
            if (n == "src_msg_no") mMno = true
        }
        mCols.close()
        if (!mSid) db.execSQL("ALTER TABLE memory ADD COLUMN src_session_id INTEGER")
        if (!mMno) db.execSQL("ALTER TABLE memory ADD COLUMN src_msg_no INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_src ON memory(src_session_id, src_msg_no)")
    }
    if (oldVersion < 11) {
        // v11(2026-10-20): 修复历史库 pending 缺来源列(曾存在 version=10 但表结构旧的库, onUpgrade 不触发导致 addPending 必崩)
        val pCols11 = db.rawQuery("PRAGMA table_info(pending)", null)
        var pSid11 = false; var pMno11 = false
        while (pCols11.moveToNext()) {
            val n = pCols11.getString(1)
            if (n == "session_id") pSid11 = true
            if (n == "msg_no") pMno11 = true
        }
        pCols11.close()
        if (!pSid11) db.execSQL("ALTER TABLE pending ADD COLUMN session_id INTEGER")
        if (!pMno11) db.execSQL("ALTER TABLE pending ADD COLUMN msg_no INTEGER")
    }
    if (oldVersion < 12) {
        // v12(2026-10-20): 补修 memory 表缺 src_session_id/src_msg_no 列
        // v4 分支只在 oldVersion<4 时生效, 历史库(v10/v11)升级时漏加, 导致 consumePending 的 INSERT 必败,
        // 归档失败无限重试 = memory-keeper 持续 200% CPU 发热根因
        val mCols12 = db.rawQuery("PRAGMA table_info(memory)", null)
        var mSid12 = false; var mMno12 = false
        while (mCols12.moveToNext()) {
            val n = mCols12.getString(1)
            if (n == "src_session_id") mSid12 = true
            if (n == "src_msg_no") mMno12 = true
        }
        mCols12.close()
        if (!mSid12) db.execSQL("ALTER TABLE memory ADD COLUMN src_session_id INTEGER")
        if (!mMno12) db.execSQL("ALTER TABLE memory ADD COLUMN src_msg_no INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mem_src ON memory(src_session_id, src_msg_no)")
    }
    if (oldVersion < 13) {
        ensureSessionKind(db)
        ensureSessionLastUsed(db)
    }
    if (oldVersion < 14) {
        ensureMemIndex(db)
    }
    if (oldVersion < 15) {
        // ask_user 留痕退出聊天流(2026-12-07): 清掉历史版本写入的"AI 确认: ... → ..."系统留痕
        db.execSQL("DELETE FROM session_msgs WHERE role='system' AND content LIKE 'AI 确认: %'")
    }
    if (oldVersion < 16) {
        ensureDiaryPages(db)
    }
    if (oldVersion < 17) {
        // v17: 日记定稿列 + 删页不再生成名单(已装 v16 的设备补列)
        ensureDiaryFinal(db)
    }
    if (oldVersion < 18) {
        // v18: memory.ts 从归档入库时刻修回消息原始时刻, 受影响日记页作废重写
        MemoryTsRepair.repair(db)
        invalidateVectorCache()
    }
}

