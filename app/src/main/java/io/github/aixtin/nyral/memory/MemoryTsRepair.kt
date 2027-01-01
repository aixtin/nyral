package io.github.aixtin.nyral.memory

import android.database.sqlite.SQLiteDatabase
import java.util.Calendar
import io.github.aixtin.nyral.debug.LogStore

/**
 * v18: 把 memory.ts 从「归档入库时刻」修回「消息原始时刻」。
 *
 * 旧归档只把原始时间写进正文前缀(user[12-04 14:30]: ...), ts 列填入库时刻。
 * 归档攒久了才跑, 12 月 4 日的对话就记成了 12 月 20 日, 日记按 ts 分天跟着错位。
 *
 * 修复只认行首 role[时间]: 这个确切形状, role 只有代码真写过的 user/assistant。
 * 拿不准的一律不动: 只有 HH:mm 说明归档当天聊的、日期本来就对; 没前缀又没
 * 同源块的没有依据; 解析出的时间晚于入库时间说明数据对不上; 同源块给出两个
 * 不同时间也不猜。跑两遍第二遍零改动。
 */
internal object MemoryTsRepair {

    internal enum class Kind { EXACT, TIME_ONLY, NONE, INVALID, FUTURE }

    internal data class Parsed(val kind: Kind, val ts: Long = 0L)

    internal data class Stats(
        var scanned: Int = 0,
        var repaired: Int = 0,
        var alreadyCorrect: Int = 0,
        var timeOnly: Int = 0,
        var noPrefix: Int = 0,
        var invalid: Int = 0,
        var future: Int = 0,
        var ambiguous: Int = 0,
        var diaryPagesInvalidated: Int = 0,
    )

    private val PREFIX = Regex(
        """^(?:user|assistant)\[(\d{2}:\d{2}|\d{2}-\d{2} \d{2}:\d{2}|\d{2}-\d{2}-\d{2} \d{2}:\d{2})\]: """
    )

    /** 本地日期键, 只用来比「是不是同一天」 */
    internal fun dayKey(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return "%04d-%02d-%02d".format(
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun build(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long? {
        if (hour !in 0..23 || minute !in 0..59) return null
        val c = Calendar.getInstance()
        c.isLenient = false
        c.clear()
        return try {
            c.set(year, month - 1, day, hour, minute, 0)
            c.timeInMillis
        } catch (_: IllegalArgumentException) {
            null // 2 月 30 日这类不存在的日期, 当无效前缀
        }
    }

    /**
     * 解析正文前缀。fmtTs 写的时候: 当天只写 HH:mm, 同年写 MM-dd, 跨年带 yy。
     * MM-dd 没年分, 用「消息不可能晚于入库」定年: 在入库那年和前一年里,
     * 取不晚于入库时刻的最近一个。12 月 31 日聊、次年 1 月 5 日才归档,
     * 按入库年算会落到未来, 于是自然退到前一年。
     */
    @Suppress("ReturnCount") // 无前缀/只有时刻/带年/省年, 每种形状一条出口
    internal fun parsePrefix(content: String, storedTs: Long): Parsed {
        val m = PREFIX.find(content) ?: return Parsed(Kind.NONE)
        val t = m.groupValues[1]
        val parts = t.split("-", " ", ":").map { it.toInt() }
        return when (parts.size) {
            2 -> if (parts[0] in 0..23 && parts[1] in 0..59) Parsed(Kind.TIME_ONLY)
                else Parsed(Kind.INVALID)
            5 -> {
                val ts = build(2000 + parts[0], parts[1], parts[2], parts[3], parts[4])
                    ?: return Parsed(Kind.INVALID)
                if (ts > storedTs) Parsed(Kind.FUTURE) else Parsed(Kind.EXACT, ts)
            }
            else -> {
                val storedYear = Calendar.getInstance().apply { timeInMillis = storedTs }
                    .get(Calendar.YEAR)
                val candidates = listOf(storedYear, storedYear - 1).mapNotNull { y ->
                    build(y, parts[0], parts[1], parts[2], parts[3])
                }
                if (candidates.isEmpty()) return Parsed(Kind.INVALID)
                val ts = candidates.filter { it <= storedTs }.maxOrNull()
                    ?: return Parsed(Kind.FUTURE)
                Parsed(Kind.EXACT, ts)
            }
        }
    }

    private data class Row(
        val id: Long, val content: String, val ts: Long,
        val srcSession: Long?, val srcMsg: Int?,
    )

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)
        ).use { it.moveToFirst() }

    /** 一次性修复。返回统计, 同时记一行日志; 迁移和测试都走它 */
    internal fun repair(db: SQLiteDatabase): Stats {
        val stats = Stats()
        val rows = ArrayList<Row>()
        // 只装过没怎么开过的旧库可能还没有来源列(onOpen 才补), 迁移里不能假设它在
        val hasSrc = db.rawQuery("PRAGMA table_info(memory)", null).use { c ->
            var found = false
            while (c.moveToNext()) if (c.getString(1) == "src_session_id") found = true
            found
        }
        val srcCols = if (hasSrc) "src_session_id, src_msg_no" else "NULL, NULL"
        db.rawQuery("SELECT id, content, ts, $srcCols FROM memory", null).use { c ->
            while (c.moveToNext()) {
                rows.add(Row(
                    c.getLong(0), c.getString(1) ?: "", c.getLong(2),
                    if (c.isNull(3)) null else c.getLong(3),
                    if (c.isNull(4)) null else c.getInt(4),
                ))
            }
        }
        stats.scanned = rows.size
        // 超长消息只有第一块带前缀, 同源块必须整组看; 没来源指针的各自一组
        val groups = rows.groupBy { r ->
            if (r.srcSession != null && r.srcMsg != null) "s${r.srcSession}:${r.srcMsg}"
            else "r${r.id}"
        }
        val affectedDays = HashSet<String>()
        db.beginTransaction()
        try {
            for (group in groups.values) repairGroup(db, group, stats, affectedDays)
            stats.diaryPagesInvalidated = invalidateDiary(db, affectedDays)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        LogStore.i(
            LogStore.MEM,
            "记忆时间修复(v18): 扫 ${stats.scanned} 条, 改 ${stats.repaired} 条, " +
                "作废日记页 ${stats.diaryPagesInvalidated} 页; 跳过: 日期本就对 ${stats.alreadyCorrect}, " +
                "只有时刻 ${stats.timeOnly}, 没前缀 ${stats.noPrefix}, 前缀无效 ${stats.invalid}, " +
                "时间晚于入库 ${stats.future}, 同源冲突 ${stats.ambiguous}"
        )
        return stats
    }

    private fun repairGroup(
        db: SQLiteDatabase, group: List<Row>, stats: Stats, affectedDays: MutableSet<String>,
    ) {
        val parsed = group.map { parsePrefix(it.content, it.ts) }
        val exact = parsed.filter { it.kind == Kind.EXACT }.map { it.ts }.distinct()
        if (exact.size > 1) {
            stats.ambiguous += group.size
            return
        }
        val target = exact.singleOrNull()
        if (target == null) {
            for (p in parsed) when (p.kind) {
                Kind.TIME_ONLY -> stats.timeOnly++
                Kind.INVALID -> stats.invalid++
                Kind.FUTURE -> stats.future++
                else -> stats.noPrefix++
            }
            return
        }
        for (r in group) {
            if (dayKey(r.ts) == dayKey(target)) {
                stats.alreadyCorrect++
                continue
            }
            affectedDays.add(dayKey(r.ts))
            affectedDays.add(dayKey(target))
            db.execSQL("UPDATE memory SET ts = ? WHERE id = ?", arrayOf(target, r.id))
            if (tableExists(db, "mem_index")) {
                db.execSQL("UPDATE mem_index SET ts = ? WHERE mem_id = ?", arrayOf(target, r.id))
            }
            stats.repaired++
        }
    }

    /**
     * 受影响日期的日记页作废, 让现有限量补写链重写。定稿页(final=1)绝不动;
     * diary_skip 不碰, 删过的页不会复活。某天记忆全挪走了, 页删掉后自然不再生。
     */
    private fun invalidateDiary(db: SQLiteDatabase, days: Set<String>): Int {
        if (days.isEmpty() || !tableExists(db, "diary_pages")) return 0
        var n = 0
        for (d in days) {
            val exists = db.rawQuery(
                "SELECT 1 FROM diary_pages WHERE date = ? AND final = 0", arrayOf(d)
            ).use { it.moveToFirst() }
            if (exists) {
                db.execSQL("DELETE FROM diary_pages WHERE date = ? AND final = 0", arrayOf(d))
                n++
            }
        }
        return n
    }
}
