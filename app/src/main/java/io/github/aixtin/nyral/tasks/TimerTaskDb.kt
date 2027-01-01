package io.github.aixtin.nyral.tasks

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.Diag

/**
 * 任务表(2026-10-11): 独立 SQLite 库 timer.db, 避免升级 memory.db 主库版本。
 * MVP 字段: 任务名/目标/触发描述/开关/上次执行时间/上次结果摘要。
 */
class TimerTaskDb(context: Context) : SQLiteOpenHelper(context, "timer.db", null, 5) {

    internal val lock = ReentrantLock()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS timer_tasks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "name TEXT NOT NULL," +
                "goal TEXT NOT NULL," +
                "cron_desc TEXT NOT NULL," +
                "enabled INTEGER NOT NULL DEFAULT 1," +
                "last_run_ts INTEGER NOT NULL DEFAULT 0," +
                "last_result TEXT," +
                "session_id INTEGER NOT NULL DEFAULT 0," +
                "mode INTEGER NOT NULL DEFAULT 0," +
                "allow_tools TEXT NOT NULL DEFAULT ''," +
                "last_slot_ts INTEGER NOT NULL DEFAULT 0," +
                "created_ts INTEGER NOT NULL," +
                "updated_ts INTEGER NOT NULL)"
        )
        createRunsTable(db)
    }

    /**
     * 执行台账表(2026-11-14, 第四批)。
     * 为什么单独一张表而不是往 timer_tasks 上加字段: 任务行只存"最后一次结果", 丢掉了历史;
     * 而"到底有没有按时跑"这个问题必须靠时间序列回答(昨晚那次是没触发, 还是触发后失败了?)。
     * task_id 不做外键级联: 任务删除后台账保留, 否则"删了任务就查不到它老失败的证据"。
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE timer_tasks ADD COLUMN session_id INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE timer_tasks ADD COLUMN mode INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            // 能力预授权(2026-10-13): 逗号分隔的危险工具 key 白名单, 静默执行命中即放行
            db.execSQL("ALTER TABLE timer_tasks ADD COLUMN allow_tools TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 4) {
            // 第二批(2026-11-14): 最近一次已认领的触发 slot, 与单行 UPDATE 配合做原子占位去重
            db.execSQL("ALTER TABLE timer_tasks ADD COLUMN last_slot_ts INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 5) {
            // 第四批(2026-11-14): 执行台账, 记录每次真实执行(含补跑)的起止/成败/摘要
            createRunsTable(db)
        }
    }

    data class Task(
        val id: Long,
        val name: String,
        val goal: String,
        val cronDesc: String,
        val enabled: Boolean,
        val lastRunTs: Long,
        val lastResult: String?,
        val sessionId: Long = 0L,
        val allowTools: String = "",
        /** 第二批(2026-11-14): 最近一次已认领的触发 slot, 0 表示尚未认领过 */
        val lastSlotTs: Long = 0L
    )

    fun insert(name: String, goal: String, cronDesc: String, allowTools: String = ""): Long {
        lock.withLock {
            val db = writableDatabase
            val now = System.currentTimeMillis()
            db.execSQL(
                "INSERT INTO timer_tasks(name, goal, cron_desc, enabled, allow_tools, created_ts, updated_ts) VALUES(?, ?, ?, 1, ?, ?, ?)",
                arrayOf(name, goal, cronDesc, allowTools, now.toString(), now.toString())
            )
            return db.rawQuery("SELECT last_insert_rowid()", null).use {
                if (it.moveToFirst()) it.getLong(0) else -1L
            }
        }
    }

    fun update(id: Long, name: String, goal: String, cronDesc: String, allowTools: String = "") {
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET name = ?, goal = ?, cron_desc = ?, allow_tools = ?, updated_ts = ? WHERE id = ?",
                arrayOf(name, goal, cronDesc, allowTools, System.currentTimeMillis().toString(), id.toString())
            )
        }
    }

    /** 能力预授权(2026-10-13): 单独更新危险工具白名单 */
    fun updateAllowTools(id: Long, allowTools: String) {
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET allow_tools = ?, updated_ts = ? WHERE id = ?",
                arrayOf(allowTools, System.currentTimeMillis().toString(), id.toString())
            )
        }
    }

    fun setEnabled(id: Long, enabled: Boolean) {
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET enabled = ?, updated_ts = ? WHERE id = ?",
                arrayOf(if (enabled) 1 else 0, System.currentTimeMillis().toString(), id.toString())
            )
        }
    }

    /** 绑定专属会话(2026-10-13): 任务创建时建会话并回写 session_id; 旧任务首次触发时补绑 */
    fun bindSession(id: Long, sessionId: Long) {
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET session_id = ?, updated_ts = ? WHERE id = ?",
                arrayOf(sessionId.toString(), System.currentTimeMillis().toString(), id.toString())
            )
        }
    }

    /** 解除会话绑定(fix 2026-11-15): 使用者在会话列表里删掉任务专属会话时把 session_id 置 0, 下次触发按需重建 */
    fun unbindSessionBySessionId(sessionId: Long) {
        if (sessionId <= 0L) return
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET session_id = 0, updated_ts = ? WHERE session_id = ?",
                arrayOf(System.currentTimeMillis().toString(), sessionId.toString())
            )
        }
    }

    fun setLastRun(id: Long, ts: Long, result: String) {
        lock.withLock {
            writableDatabase.execSQL(
                "UPDATE timer_tasks SET last_run_ts = ?, last_result = ?, updated_ts = ? WHERE id = ?",
                arrayOf(ts.toString(), result, System.currentTimeMillis().toString(), id.toString())
            )
        }
    }

    /**
     * 原子占位(2026-11-14, 第二批): 单行 UPDATE 同时完成"校验 + 认领", 返回 true 表示本次投递拿到执行权。
     * 条件 last_slot_ts < slotTs 保证同一 slot 只被认领一次 —— 即便闹钟被重复投递两次、
     * 或 Receiver 与服务各走一遍, 第二次 UPDATE 影响 0 行, 直接被判重复。SQLite 单条 UPDATE 天然串行,
     * 无需显式事务。原型: momoding ScheduledTaskManager 的 store.update(taskId){...} 单步取号。
     */
    fun tryClaimSlot(id: Long, slotTs: Long): Boolean {
        if (slotTs <= 0L) return false
        lock.withLock {
            return try {
                val rows = writableDatabase.update(
                    "timer_tasks",
                    android.content.ContentValues().apply { put("last_slot_ts", slotTs) },
                    "id = ? AND last_slot_ts < ?",
                    arrayOf(id.toString(), slotTs.toString())
                )
                rows > 0
            } catch (e: Exception) {
                Diag.e("TimerTaskDb", "占位失败 id=" + id + " slot=" + slotTs + ": " + e.message)
                false
            }
        }
    }

    fun delete(id: Long) {
        lock.withLock {
            writableDatabase.execSQL("DELETE FROM timer_tasks WHERE id = ?", arrayOf(id.toString()))
        }
    }

    fun get(id: Long): Task? {
        lock.withLock {
            return readableDatabase.rawQuery(
                "SELECT id, name, goal, cron_desc, enabled, last_run_ts, last_result, session_id, allow_tools, last_slot_ts FROM timer_tasks WHERE id = ?",
                arrayOf(id.toString())
            ).use { c ->
                if (c.moveToFirst()) row(c) else null
            }
        }
    }

    fun all(): List<Task> {
        lock.withLock {
            return readableDatabase.rawQuery(
                "SELECT id, name, goal, cron_desc, enabled, last_run_ts, last_result, session_id, allow_tools, last_slot_ts FROM timer_tasks ORDER BY id DESC",
                null
            ).use { c ->
                val out = ArrayList<Task>()
                while (c.moveToNext()) out.add(row(c))
                out
            }
        }
    }

    /**
     * 对账用(2026-11-18): 按槽位读台账行, 只读不改状态。
     * ok 保留原值(-1 表示 beginRun 占位未收尾), 不能折成 Boolean —— 折了就分不清
     * "跑完失败(0)" 和 "跑到一半没了(-1)", 而这两者的 why 归因完全不同。
     */
    data class SlotRun(
        val id: Long,
        val startTs: Long,
        val endTs: Long,
        val okInt: Int,
        val catchUp: Boolean,
        val result: String?
    )

    /** 台账单行 */
    data class RunRecord(
        val id: Long,
        val taskId: Long,
        val slotTs: Long,
        val startTs: Long,
        val endTs: Long,
        val ok: Boolean,
        val catchUp: Boolean,
        val result: String?
    )

    private fun row(c: android.database.Cursor) = Task(
        id = c.getLong(0),
        name = c.getString(1),
        goal = c.getString(2),
        cronDesc = c.getString(3),
        enabled = c.getInt(4) == 1,
        lastRunTs = c.getLong(5),
        lastResult = c.getString(6),
        sessionId = c.getLong(7),
        allowTools = c.getString(8),
        lastSlotTs = c.getLong(9)
    )
}
