package io.github.aixtin.nyral.memory

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import kotlin.concurrent.withLock
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.close

/** v16: diary_pages 表(纯派生物, 可随时从 memory 表重建) */
internal fun MemoryDb.ensureDiaryPages(db: SQLiteDatabase) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS diary_pages (" +
            "date TEXT PRIMARY KEY," +              // yyyy-MM-dd(按本地时区)
            "title TEXT NOT NULL DEFAULT ''," +     // 目录标题
            "prose TEXT NOT NULL DEFAULT '[]'," +   // JSON 数组, 每项一段第一人称散文
            "daylog TEXT NOT NULL DEFAULT '[]'," +  // JSON 数组, 每项 {"t":"HH:MM","text":"..."}
            "final INTEGER NOT NULL DEFAULT 0," +   // v17: 使用者编辑过=定稿, 重写跳过
            "updated_at INTEGER NOT NULL DEFAULT 0)"
    )
    ensureDiarySkip(db)
}

/** v17: diary_skip 表(使用者删过页的日期, 重写永不再生) */
internal fun MemoryDb.ensureDiarySkip(db: SQLiteDatabase) {
    db.execSQL("CREATE TABLE IF NOT EXISTS diary_skip (date TEXT PRIMARY KEY)")
}

/** v17: 已装 v16 的设备补 final 列 + diary_skip 表 */
internal fun MemoryDb.ensureDiaryFinal(db: SQLiteDatabase) {
    val cur = db.rawQuery("PRAGMA table_info(diary_pages)", null)
    var hasFinal = false
    while (cur.moveToNext()) {
        if (cur.getString(1) == "final") { hasFinal = true; break }
    }
    cur.close()
    if (!hasFinal) {
        db.execSQL("ALTER TABLE diary_pages ADD COLUMN final INTEGER NOT NULL DEFAULT 0")
    }
    ensureDiarySkip(db)
}

/** v16: diary_pages 读写(纯派生物, 可随时从 memory 表重建) */

/** 日记页: date=yyyy-MM-dd, prose=散文段落数组, daylog=时间线条目, final=使用者定稿 */
data class DiaryLog(val t: String, val text: String)
data class DiaryPage(val date: String, val title: String, val prose: List<String>, val daylog: List<DiaryLog>, val final: Boolean, val updatedAt: Long)

/** 有记忆但日记缺失或过期的日期(升序); 定稿页跳过, 使用者删过页的日期永不再生 */
internal fun MemoryDb.staleDiaryDates(): List<String> = lock.withLock {
        readableDatabase.rawQuery(
            "SELECT m.d FROM (SELECT date(ts/1000,'unixepoch','localtime') AS d, MAX(ts) AS max_ts FROM memory GROUP BY d) m " +
                "LEFT JOIN diary_pages dp ON dp.date = m.d " +
                "WHERE m.d NOT IN (SELECT date FROM diary_skip) " +
                "AND (dp.date IS NULL OR (dp.final = 0 AND dp.updated_at < m.max_ts)) ORDER BY m.d ASC", null
        ).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out.add(c.getString(0))
            out
        }
}

/** 当天记忆原文(带时间前缀, 按时间排序), 供日记生成 */
internal fun MemoryDb.diaryDayText(date: String): String = lock.withLock {
        readableDatabase.rawQuery(
            "SELECT content, ts FROM memory WHERE date(ts/1000,'unixepoch','localtime') = ? ORDER BY ts ASC", arrayOf(date)
        ).use { c ->
            val sb = StringBuilder()
            while (c.moveToNext()) {
                val content = c.getString(0) ?: continue
                val ts = c.getLong(1)
                val t = MemoryDb.fmtTs(ts)
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(if (t.isEmpty()) content else "[$t] $content")
            }
            sb.toString()
        }
}

/** 全部日记页(按日期升序) */
internal fun MemoryDb.diaryPages(): List<DiaryPage> = lock.withLock {
        readableDatabase.rawQuery(
            "SELECT date, title, prose, daylog, final, updated_at FROM diary_pages ORDER BY date ASC", null
        ).use { c ->
            val out = ArrayList<DiaryPage>()
            while (c.moveToNext()) {
                val date = c.getString(0) ?: continue
                out.add(DiaryPage(
                    date = date,
                    title = c.getString(1) ?: "",
                    prose = parseProse(c.getString(2)),
                    daylog = parseDaylog(c.getString(3)),
                    final = c.getInt(4) == 1,
                    updatedAt = c.getLong(5)
                ))
            }
            out
        }
}

/** 新增/覆盖一天日记(AI 生成, final=0) */
internal fun MemoryDb.upsertDiaryPage(date: String, title: String, proseJson: String, daylogJson: String) {
    upsertDiaryPageInternal(date, title, proseJson, daylogJson, final = false)
}

/** 使用者编辑保存: 定稿页, 重写跳过 */
internal fun MemoryDb.saveDiaryPageFinal(date: String, title: String, proseJson: String, daylogJson: String) {
    upsertDiaryPageInternal(date, title, proseJson, daylogJson, final = true)
}

private fun MemoryDb.upsertDiaryPageInternal(date: String, title: String, proseJson: String, daylogJson: String, final: Boolean) {
    lock.withLock {
        val cv = ContentValues()
        cv.put("date", date)
        cv.put("title", title)
        cv.put("prose", proseJson)
        cv.put("daylog", daylogJson)
        cv.put("final", if (final) 1 else 0)
        cv.put("updated_at", System.currentTimeMillis())
        writableDatabase.insertWithOnConflict("diary_pages", null, cv, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }
}

/** 删除一天日记(概要随页同删), 该日期记入不再生成名单; 底下记忆原文不动(撕页不删记忆) */
internal fun MemoryDb.deleteDiaryPage(date: String) {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM diary_pages WHERE date = ?", arrayOf(date))
        writableDatabase.execSQL("INSERT OR REPLACE INTO diary_skip (date) VALUES (?)", arrayOf(date))
    }
}

/** 清空日记页 + 不再生成名单(不动记忆原文); 连记忆一起清走 MemoryDb.clearAll() */
internal fun MemoryDb.clearDiaryTables() {
    lock.withLock {
        writableDatabase.execSQL("DELETE FROM diary_pages")
        writableDatabase.execSQL("DELETE FROM diary_skip")
    }
}

private fun parseProse(json: String?): List<String> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
    } catch (e: Exception) { emptyList() }
}

private fun parseDaylog(json: String?): List<DiaryLog> {
    if (json.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            DiaryLog(t = o.optString("t"), text = o.optString("text"))
        }
    } catch (e: Exception) { emptyList() }
}
