package io.github.aixtin.nyral

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryTsRepair
import io.github.aixtin.nyral.memory.staleDiaryDates

/**
 * v18 记忆时间修复: 前缀解析的各种格式, 加一个攒了半个月才归档的库跑完整迁移。
 * 真实事故是 12 月 4 日的对话 12 月 20 日才入库, 日记把 4 日的事写进了 20 日。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], shadows = [ShadowEnvironmentAllFiles::class])
class MemoryTsRepairTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("memory.db")
    }

    private fun ts(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0): Long {
        val c = Calendar.getInstance(); c.clear(); c.set(y, mo - 1, d, h, mi, 0)
        return c.timeInMillis
    }

    @Test
    fun `前缀三种格式都认`() {
        val stored = ts(2026, 12, 20, 3, 0)
        assertEquals(
            MemoryTsRepair.Kind.TIME_ONLY,
            MemoryTsRepair.parsePrefix("user[14:30]: 今天聊的", stored).kind
        )
        val a = MemoryTsRepair.parsePrefix("user[12-04 14:30]: 半个月前", stored)
        assertEquals(MemoryTsRepair.Kind.EXACT, a.kind)
        assertEquals(ts(2026, 12, 4, 14, 30), a.ts)
        val b = MemoryTsRepair.parsePrefix("assistant[25-12-31 23:50]: 跨年夜", ts(2026, 1, 5))
        assertEquals(ts(2025, 12, 31, 23, 50), b.ts)
    }

    @Test
    fun `省年分靠不晚于入库定年, 跨年攒归档不落到未来`() {
        // 12 月 31 日聊、次年 1 月 5 日归档: 就算前缀没年分, 也不能算成次年 12 月 31 日
        val p = MemoryTsRepair.parsePrefix("user[12-31 23:50]: 跨年", ts(2027, 1, 5, 9, 0))
        assertEquals(ts(2026, 12, 31, 23, 50), p.ts)
        // 同年攒了半个月还是同年
        val q = MemoryTsRepair.parsePrefix("user[01-02 10:00]: 年初", ts(2027, 1, 5))
        assertEquals(ts(2027, 1, 2, 10, 0), q.ts)
    }

    @Test
    fun `正文里的方括号时间不误认`() {
        val stored = ts(2026, 12, 20)
        listOf(
            "我记得 [12-04 14:30] 那天说过",           // 不在行首
            "system[12-04 14:30]: 不是写过的 role",
            "user[12-04 14:30]少了冒号空格",
            "user: 没有时间前缀",
            "AI 自己记的记忆, 没有前缀",
        ).forEach {
            assertEquals(it, MemoryTsRepair.Kind.NONE, MemoryTsRepair.parsePrefix(it, stored).kind)
        }
        assertEquals(
            MemoryTsRepair.Kind.INVALID,
            MemoryTsRepair.parsePrefix("user[02-30 10:00]: 不存在的日期", stored).kind
        )
        assertEquals(
            MemoryTsRepair.Kind.FUTURE,
            MemoryTsRepair.parsePrefix("user[27-01-01 10:00]: 晚于入库", stored).kind
        )
    }

    /** 造 v17 库: 12 月 4 日的对话全记成 20 日入库, 另带分块、定稿页、删过的页 */
    private fun createV17() {
        val file = context.getDatabasePath("memory.db")
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        listOf(
            "CREATE TABLE memory (id INTEGER PRIMARY KEY AUTOINCREMENT,content TEXT NOT NULL," +
                "ts INTEGER NOT NULL,embedding BLOB NOT NULL,session_title TEXT," +
                "src_session_id INTEGER,src_msg_no INTEGER)",
            "CREATE TABLE mem_index (mem_id INTEGER PRIMARY KEY,title TEXT NOT NULL DEFAULT ''," +
                "status INTEGER NOT NULL DEFAULT 0,ts INTEGER NOT NULL,anchor TEXT,triggers TEXT)",
            "CREATE TABLE diary_pages (date TEXT PRIMARY KEY,title TEXT NOT NULL DEFAULT ''," +
                "prose TEXT NOT NULL DEFAULT '[]',daylog TEXT NOT NULL DEFAULT '[]'," +
                "final INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE diary_skip (date TEXT PRIMARY KEY)",
            "CREATE TABLE summary (id INTEGER PRIMARY KEY,content TEXT NOT NULL,ts INTEGER NOT NULL)",
            "CREATE TABLE pending (id INTEGER PRIMARY KEY AUTOINCREMENT,role TEXT NOT NULL," +
                "content TEXT NOT NULL,ts INTEGER NOT NULL,session_id INTEGER,msg_no INTEGER)",
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT NOT NULL," +
                "updated_at INTEGER NOT NULL,pinned INTEGER NOT NULL DEFAULT 0," +
                "mode INTEGER NOT NULL DEFAULT 0,kind INTEGER NOT NULL DEFAULT 0," +
                "last_used INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE session_msgs (id INTEGER PRIMARY KEY AUTOINCREMENT,session_id INTEGER NOT NULL," +
                "role TEXT NOT NULL,content TEXT NOT NULL,ts INTEGER,date TEXT,seq INTEGER NOT NULL," +
                "tools TEXT, thinking TEXT, timeline TEXT, rendered TEXT, rendered_version INTEGER DEFAULT 0)",
        ).forEach { db.execSQL(it) }
        val archived = ts(2026, 12, 20, 3, 0)
        fun mem(content: String, t: Long, sid: Any? = null, mno: Any? = null) {
            db.execSQL(
                "INSERT INTO memory(content,ts,embedding,session_title,src_session_id,src_msg_no) VALUES(?,?,?,?,?,?)",
                arrayOf(content, t, ByteArray(16), "会话", sid, mno)
            )
        }
        mem("user[12-04 14:30]: 四号聊的事", archived, 1L, 1)
        mem("assistant[12-04 14:31]: 四号的回复", archived, 1L, 2)
        mem("user[12-04 15:00]: 超长消息第一块", archived, 1L, 3)
        mem("超长消息第二块, 没有前缀", archived, 1L, 3)
        mem("user[03:10]: 归档当天聊的", ts(2026, 12, 20, 3, 20), 1L, 4)
        mem("AI 主动记的, 没有前缀也没有来源", archived)
        mem("user[12-06 10:00]: 六号的事, 日记页被使用者删过", archived, 1L, 5)
        mem("user[12-08 10:00]: 八号的事, 日记页是定稿", archived, 1L, 6)
        db.execSQL("INSERT INTO mem_index(mem_id,title,status,ts) SELECT id,'标题',0,ts FROM memory")
        db.execSQL(
            "INSERT INTO diary_pages(date,title,final,updated_at) VALUES('2026-12-20','错位页',0,?)",
            arrayOf(archived + 1000)
        )
        db.execSQL(
            "INSERT INTO diary_pages(date,title,final,updated_at) VALUES('2026-12-08','定稿页',1,?)",
            arrayOf(archived + 1000)
        )
        db.execSQL("INSERT INTO diary_skip(date) VALUES('2026-12-06')")
        db.version = 17
        db.close()
    }

    private fun scalar(db: SQLiteDatabase, sql: String): String? =
        db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    @Test
    fun `攒了半个月的库升上来, 时间回原日, 错位页作废, 定稿页不动`() {
        createV17()
        val helper = MemoryDb(context)
        val db = helper.writableDatabase
        assertEquals(18, db.version)

        fun dayOf(like: String) = MemoryTsRepair.dayKey(
            scalar(db, "SELECT ts FROM memory WHERE content LIKE '%$like%'")!!.toLong()
        )
        assertEquals("2026-12-04", dayOf("四号聊的事"))
        assertEquals("2026-12-04", dayOf("超长消息第二块")) // 同源块跟第一块走
        assertEquals("2026-12-20", dayOf("归档当天聊的"))   // 只有时刻, 不动
        assertEquals("2026-12-20", dayOf("AI 主动记的"))     // 没依据, 不动
        assertEquals("2026-12-06", dayOf("六号的事"))
        // 索引表那份 ts 副本也得跟着改, 不然索引页排序还是错的
        assertEquals(
            "2026-12-04",
            MemoryTsRepair.dayKey(scalar(db, "SELECT ts FROM mem_index WHERE mem_id=1")!!.toLong())
        )

        assertEquals(null, scalar(db, "SELECT date FROM diary_pages WHERE date='2026-12-20'"))
        assertEquals("定稿页", scalar(db, "SELECT title FROM diary_pages WHERE date='2026-12-08'"))
        val stale = helper.staleDiaryDates()
        assertTrue("四号该进补写队列: $stale", "2026-12-04" in stale)
        assertFalse("删过的页不复活: $stale", "2026-12-06" in stale)
        assertFalse("定稿页不重写: $stale", "2026-12-08" in stale)

        // 幂等: 再跑一遍零改动
        val again = MemoryTsRepair.repair(db)
        assertEquals(0, again.repaired)
        assertEquals(0, again.diaryPagesInvalidated)
    }

    @Test
    fun `同源块时间冲突时整组不动`() {
        createV17()
        val helper = MemoryDb(context)
        val db = helper.writableDatabase
        db.execSQL(
            "INSERT INTO memory(content,ts,embedding,src_session_id,src_msg_no) VALUES(?,?,?,?,?)",
            arrayOf("user[12-01 10:00]: 冲突块一", ts(2026, 12, 20), ByteArray(16), 9L, 1)
        )
        db.execSQL(
            "INSERT INTO memory(content,ts,embedding,src_session_id,src_msg_no) VALUES(?,?,?,?,?)",
            arrayOf("assistant[12-02 10:00]: 冲突块二", ts(2026, 12, 20), ByteArray(16), 9L, 1)
        )
        val stats = MemoryTsRepair.repair(db)
        assertEquals(2, stats.ambiguous)
        assertEquals(0, stats.repaired)
    }
}
