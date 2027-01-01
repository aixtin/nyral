package io.github.aixtin.nyral.tasks

import android.database.sqlite.SQLiteDatabase
import kotlin.concurrent.withLock
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.Diag

/** 任务执行台账（timer_runs 表）读写（TimerTaskDb 扩展）。 */

internal fun TimerTaskDb.createRunsTable(db: SQLiteDatabase) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS timer_runs (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "task_id INTEGER NOT NULL DEFAULT 0," +
            "slot_ts INTEGER NOT NULL DEFAULT 0," +
            "start_ts INTEGER NOT NULL DEFAULT 0," +
            "end_ts INTEGER NOT NULL DEFAULT 0," +
            "ok INTEGER NOT NULL DEFAULT 0," +
            "catch_up INTEGER NOT NULL DEFAULT 0," +
            "result TEXT," +
            "created_ts INTEGER NOT NULL DEFAULT 0)"
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS idx_runs_start ON timer_runs(start_ts)")
}

internal fun TimerTaskDb.runOfSlot(taskId: Long, slotTs: Long): TimerTaskDb.SlotRun? {
    lock.withLock {
        return try {
            readableDatabase.rawQuery(
                "SELECT id, start_ts, end_ts, ok, catch_up, result FROM timer_runs WHERE task_id = ? AND slot_ts = ? ORDER BY id DESC LIMIT 1",
                arrayOf(taskId.toString(), slotTs.toString())
            ).use { c ->
                if (!c.moveToFirst()) null else TimerTaskDb.SlotRun(
                    id = c.getLong(0), startTs = c.getLong(1), endTs = c.getLong(2),
                    okInt = c.getInt(3), catchUp = c.getInt(4) == 1, result = c.getString(5)
                )
            }
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * 追加一条执行台账(2026-11-14, 第四批)。
 * slotTs 由调用方从任务行的 lastSlotTs 取回 —— 认领时已由 TimerDispatch 写入, 这里不再重算,
 * 避免"记的 slot 和跑的 slot 不是同一个"导致去重判断错位。
 */
internal fun TimerTaskDb.recordRun(taskId: Long, slotTs: Long, startTs: Long, ok: Boolean, catchUp: Boolean, result: String?) {
    lock.withLock {
        try {
            val now = System.currentTimeMillis()
            writableDatabase.execSQL(
                "INSERT INTO timer_runs(task_id, slot_ts, start_ts, end_ts, ok, catch_up, result, created_ts) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf(taskId.toString(), slotTs.toString(), startTs.toString(), now.toString(),
                    if (ok) "1" else "0", if (catchUp) "1" else "0",
                    result?.take(300), now.toString())
            )
            // 只留最近 200 条: 按每日 1 次算够看半年, 又不至于让库无限增长
            writableDatabase.execSQL(
                "DELETE FROM timer_runs WHERE id NOT IN (SELECT id FROM timer_runs ORDER BY id DESC LIMIT 200)"
            )
        } catch (e: Exception) {
            Diag.w("TimerTaskDb", "写执行台账失败: " + e.message)
        }
    }
}

/**
 * 运行中占位(2026-11-15): 认领 slot 成功、真正开跑之前先落一行 ok=-1。
 *
 * 修的是什么: 原先只有 onDone/onError 才会写台账, 一旦进程在执行途中被系统杀掉
 * (灭屏 Doze 内存回收、厂商清理、FGS 配额到期), 那一轮既没有 timer_runs 记录、
 * 也没有 last_run_ts 更新, 但 slot 早已被 tryClaimSlot 认领 —— 三者叠加后,
 * 任务看起来"从未运行", 且补跑判据把已认领当"跑过", 这一次就永久丢了。
 * (真机 2026-11-14 08:00 冕宁早报即此形态: last_slot=11-14 08:00, last_run 停在 11-13, 无产物无台账)
 *
 * @return 台账行 id; 失败返回 -1, 调用方退回"只写终态一行"的老路径
 */
internal fun TimerTaskDb.beginRun(taskId: Long, slotTs: Long, startTs: Long, catchUp: Boolean): Long {
    lock.withLock {
        return try {
            val now = System.currentTimeMillis()
            val cv = android.content.ContentValues().apply {
                put("task_id", taskId)
                put("slot_ts", slotTs)
                put("start_ts", startTs)
                put("end_ts", 0L)
                put("ok", -1) // -1 = 运行中/未收尾
                put("catch_up", if (catchUp) 1 else 0)
                put("created_ts", now)
            }
            writableDatabase.insert("timer_runs", null, cv)
        } catch (e: Exception) {
            Diag.w("TimerTaskDb", "写运行占位失败: " + e.message)
            -1L
        }
    }
}

/**
 * 收尾(2026-11-15): 把 beginRun 落的占位行改成终态。
 * runId<=0(占位失败或老调用点)时退回一次性追加, 保证任何路径都有终态台账。
 */
internal fun TimerTaskDb.finishRun(
    runId: Long, taskId: Long, slotTs: Long, startTs: Long,
    ok: Boolean, catchUp: Boolean, result: String?
) {
    if (runId <= 0L) {
        recordRun(taskId, slotTs, startTs, ok, catchUp, result)
        return
    }
    lock.withLock {
        try {
            val now = System.currentTimeMillis()
            writableDatabase.execSQL(
                "UPDATE timer_runs SET end_ts = ?, ok = ?, result = ? WHERE id = ? AND ok = -1",
                arrayOf(now.toString(), if (ok) "1" else "0", result?.take(300), runId.toString())
            )
            writableDatabase.execSQL(
                "DELETE FROM timer_runs WHERE id NOT IN (SELECT id FROM timer_runs ORDER BY id DESC LIMIT 200)"
            )
        } catch (e: Exception) {
            Diag.w("TimerTaskDb", "收尾台账失败: " + e.message)
        }
    }
}

/**
 * 该 slot 是否已有终态台账(ok=0/1)。
 * ok=-1 的占位行不算 —— 它就是"认领了但没跑完"的证据, 补跑判据要靠它区分真假执行。
 */
internal fun TimerTaskDb.hasFinishedRun(taskId: Long, slotTs: Long): Boolean {
    if (slotTs <= 0L) return false
    lock.withLock {
        return try {
            readableDatabase.rawQuery(
                "SELECT 1 FROM timer_runs WHERE task_id = ? AND slot_ts = ? AND ok >= 0 LIMIT 1",
                arrayOf(taskId.toString(), slotTs.toString())
            ).use { it.moveToFirst() }
        } catch (e: Exception) {
            false
        }
    }
}

/**
 * 强制重认领(2026-11-15): 供"僵尸认领"补跑使用。
 * tryClaimSlot 的 last_slot_ts < slot 条件会把"已被占但没跑"的 slot 永久挡住,
 * 补跑必须能重新拿到执行权, 因此这里不加条件直接写回。
 */
internal fun TimerTaskDb.reclaimSlot(id: Long, slotTs: Long): Boolean {
    if (slotTs <= 0L) return false
    lock.withLock {
        return try {
            val rows = writableDatabase.update(
                "timer_tasks",
                android.content.ContentValues().apply { put("last_slot_ts", slotTs) },
                "id = ? AND last_slot_ts <= ?",
                arrayOf(id.toString(), slotTs.toString())
            )
            rows > 0
        } catch (e: Exception) {
            Diag.e("TimerTaskDb", "重认领失败 id=" + id + ": " + e.message)
            false
        }
    }
}

/** 近 N 天的执行记录(新->旧), 供任务体检页统计成败 */
internal fun TimerTaskDb.recentRuns(days: Int): List<TimerTaskDb.RunRecord> {
    val since = System.currentTimeMillis() - days.toLong() * 24L * 3600_000L
    lock.withLock {
        return try {
            readableDatabase.rawQuery(
                "SELECT id, task_id, slot_ts, start_ts, end_ts, ok, catch_up, result FROM timer_runs WHERE start_ts >= ? ORDER BY id DESC",
                arrayOf(since.toString())
            ).use { c ->
                val out = ArrayList<TimerTaskDb.RunRecord>()
                while (c.moveToNext()) {
                    out.add(TimerTaskDb.RunRecord(
                        id = c.getLong(0), taskId = c.getLong(1), slotTs = c.getLong(2),
                        startTs = c.getLong(3), endTs = c.getLong(4),
                        ok = c.getInt(5) == 1, catchUp = c.getInt(6) == 1, result = c.getString(7)
                    ))
                }
                out
            }
        } catch (e: Exception) {
            ArrayList<TimerTaskDb.RunRecord>()
        }
    }
}


