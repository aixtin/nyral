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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.BackfillRound
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.FingerprintGate
import io.github.aixtin.nyral.memory.ItemOutcome
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.backfillTitlesLocal
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.memory.pendingIndexRows
import io.github.aixtin.nyral.memory.staleDiaryDates
import io.github.aixtin.nyral.memory.upgradeAll
import io.github.aixtin.nyral.memory.upsertDiaryPage
import io.github.aixtin.nyral.model.ModelSnapshot

/**
 * v13 旧库升级回归 + 90 天旧库首启模拟。
 *
 * 旧库结构照 2.8.29 的 onCreate 原样重造, 分两种: 真机用过一阵的(onOpen 已经补过
 * src/last_used 列)和装上没怎么开过的(只有 onCreate 的表)。真有最近版本的使用者在
 * 2.13 一带, 这条链不能靠"应该没事"。
 *
 * 首启模拟验的是礼貌: 90 天记忆升级上来, 一轮只排最近 10 天日记 + 20 条索引,
 * 今天不写, 总共 30 次模型调用封顶。模型调用本身用假的, 排队和预算是生产逻辑。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], shadows = [ShadowEnvironmentAllFiles::class])
class MemoryDbUpgradeTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("memory.db")
    }

    private fun dayTs(offset: Int): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 12); c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        c.add(Calendar.DAY_OF_YEAR, offset)
        return c.timeInMillis
    }

    private fun dayText(offset: Int): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(dayTs(offset))

    /** 2.8.29 的 onCreate 原样; withOpenColumns 表示真机用过、onOpen 补过列的那种库 */
    private fun createV13(days: Int, withOpenColumns: Boolean) {
        val file = context.getDatabasePath("memory.db")
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        listOf(
            "CREATE TABLE memory (id INTEGER PRIMARY KEY AUTOINCREMENT,content TEXT NOT NULL," +
                "ts INTEGER NOT NULL,embedding BLOB NOT NULL,session_title TEXT)",
            "CREATE INDEX idx_memory_ts ON memory(ts)",
            "CREATE TABLE summary (id INTEGER PRIMARY KEY,content TEXT NOT NULL,ts INTEGER NOT NULL)",
            "CREATE TABLE pending (id INTEGER PRIMARY KEY AUTOINCREMENT,role TEXT NOT NULL," +
                "content TEXT NOT NULL,ts INTEGER NOT NULL,session_id INTEGER,msg_no INTEGER)",
            "CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT NOT NULL," +
                "updated_at INTEGER NOT NULL,pinned INTEGER NOT NULL DEFAULT 0," +
                "mode INTEGER NOT NULL DEFAULT 0,kind INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE session_msgs (id INTEGER PRIMARY KEY AUTOINCREMENT,session_id INTEGER NOT NULL," +
                "role TEXT NOT NULL,content TEXT NOT NULL,ts INTEGER,date TEXT,seq INTEGER NOT NULL," +
                "tools TEXT, thinking TEXT, timeline TEXT, rendered TEXT, rendered_version INTEGER DEFAULT 0)",
            "CREATE INDEX idx_sms_sid ON session_msgs(session_id)",
            "CREATE TABLE IF NOT EXISTS diag_archive (id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "created_at INTEGER NOT NULL,device TEXT,level_max INTEGER NOT NULL DEFAULT 0," +
                "ok_count INTEGER NOT NULL DEFAULT 0,fail_count INTEGER NOT NULL DEFAULT 0," +
                "digest TEXT NOT NULL,detail_raw TEXT,session_id INTEGER NOT NULL DEFAULT 0)",
        ).forEach { db.execSQL(it) }
        if (withOpenColumns) {
            db.execSQL("ALTER TABLE memory ADD COLUMN src_session_id INTEGER")
            db.execSQL("ALTER TABLE memory ADD COLUMN src_msg_no INTEGER")
            db.execSQL("ALTER TABLE sessions ADD COLUMN last_used INTEGER NOT NULL DEFAULT 0")
        }
        // days 天记忆, 最后一天是今天
        for (i in 0 until days) {
            db.execSQL(
                "INSERT INTO memory(content,ts,embedding,session_title) VALUES(?,?,?,?)",
                arrayOf("第${i}天记忆", dayTs(i - days + 1), ByteArray(16), "旧会话")
            )
        }
        db.execSQL("INSERT INTO sessions(title,updated_at,mode,kind) VALUES('普通',1,0,0)")
        db.execSQL("INSERT INTO sessions(title,updated_at,mode,kind) VALUES('聊天皮肤',2,1,0)")
        db.execSQL("INSERT INTO sessions(title,updated_at,mode,kind) VALUES('体检',3,0,2)")
        db.execSQL("INSERT INTO session_msgs(session_id,role,content,seq) VALUES(1,'user','你好',1)")
        db.execSQL(
            "INSERT INTO session_msgs(session_id,role,content,seq) VALUES(1,'system','AI 确认: x → y',2)"
        )
        db.execSQL("INSERT INTO session_msgs(session_id,role,content,seq) VALUES(2,'assistant','回复',1)")
        db.execSQL("INSERT INTO pending(role,content,ts,session_id,msg_no) VALUES('user','待归档',1,1,3)")
        db.version = 13
        db.close()
    }

    private fun tables(db: SQLiteDatabase): Set<String> =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            val out = HashSet<String>()
            while (c.moveToNext()) out.add(c.getString(0))
            out
        }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val out = HashSet<String>()
            while (c.moveToNext()) out.add(c.getString(1))
            out
        }

    private fun count(db: SQLiteDatabase, sql: String): Int =
        db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }

    private fun assertUpgraded(helper: MemoryDb, days: Int) {
        val db = helper.readableDatabase
        assertEquals(18, db.version)
        assertTrue(tables(db).containsAll(listOf("mem_index", "diary_pages", "diary_skip", "memory")))
        assertTrue(columns(db, "diary_pages").contains("final"))
        assertTrue(columns(db, "memory").containsAll(listOf("src_session_id", "src_msg_no")))
        assertTrue(columns(db, "sessions").contains("last_used"))
        // 数据一条不少, 只有 v15 该清的确认留痕没了
        assertEquals(days, count(db, "SELECT COUNT(*) FROM memory"))
        assertEquals(3, count(db, "SELECT COUNT(*) FROM sessions"))
        assertEquals(2, count(db, "SELECT COUNT(*) FROM session_msgs"))
        assertEquals(0, count(db, "SELECT COUNT(*) FROM session_msgs WHERE content LIKE 'AI 确认: %'"))
        assertEquals(1, count(db, "SELECT COUNT(*) FROM pending"))
        // onOpen 的会话归一: 聊天皮肤并回普通池, 体检会话降级普通, 不然列表里整批消失
        assertEquals(0, count(db, "SELECT COUNT(*) FROM sessions WHERE mode <> 0 OR kind = 2"))
        assertEquals("ok", db.rawQuery("PRAGMA integrity_check", null).use { c ->
            if (c.moveToFirst()) c.getString(0) else "?"
        })
    }

    @Test
    fun `v13 真机用过的旧库能干净升到 v18`() {
        createV13(days = 30, withOpenColumns = true)
        assertUpgraded(MemoryDb(context), 30)
    }

    @Test
    fun `v13 只有 onCreate 表的旧库也能升`() {
        createV13(days = 5, withOpenColumns = false)
        assertUpgraded(MemoryDb(context), 5)
    }

    @Test
    fun `迁移链重跑一遍不炸`() {
        createV13(days = 3, withOpenColumns = true)
        val helper = MemoryDb(context)
        helper.upgradeAll(helper.writableDatabase, 13)
        assertUpgraded(helper, 3)
    }

    @Test
    fun `更老的库也不再倒序炸在 mode 列上`() {
        // v1 只有 memory 一张表。旧顺序先跑 v13 建 (kind, mode, ...) 索引,
        // 而 mode 要到 v9 才加, 到这里就抛了; 按版本号排好之后整条链能走完。
        val db = SQLiteDatabase.create(null)
        db.execSQL(
            "CREATE TABLE memory (id INTEGER PRIMARY KEY AUTOINCREMENT,content TEXT NOT NULL," +
                "ts INTEGER NOT NULL,embedding BLOB NOT NULL)"
        )
        db.execSQL(
            "INSERT INTO memory(content,ts,embedding) VALUES(?,?,?)",
            arrayOf("很久以前", dayTs(-400), ByteArray(16))
        )
        MemoryDb(context).upgradeAll(db, 1)
        assertTrue(columns(db, "sessions").containsAll(listOf("mode", "kind", "last_used", "pinned")))
        assertTrue(tables(db).containsAll(listOf("mem_index", "diary_pages", "pending", "summary")))
        assertEquals(1, count(db, "SELECT COUNT(*) FROM memory"))
        db.close()
    }

    @Test
    fun `90 天旧库首启只排最近 10 天日记, 一轮总共 30 次调用`() {
        createV13(days = 90, withOpenColumns = true)
        val helper = MemoryDb(context)
        assertUpgraded(helper, 90)
        assertEquals(90, helper.backfillTitlesLocal()) // 本地占位不花模型调用

        val today = BackgroundBackfill.today()
        val stale = helper.staleDiaryDates()
        assertEquals(90, stale.size)
        val planned = BackgroundBackfill.planDiary(stale, today)
        assertEquals(10, planned.size)
        assertEquals(dayText(-1), planned.first())   // 从昨天开始, 不是三个月前
        assertEquals(dayText(-10), planned.last())
        assertFalse(today in planned)                // 今天等明天写
        assertEquals(89, BackgroundBackfill.diaryBacklog(stale, today).size)

        // 照 MemoryKeeper.runBackfillRound 的顺序真跑一轮, 只是模型调用换成计数器
        val cfg = ModelSnapshot(
            ModelSnapshot.SOURCE_MAIN, "custom_1", "某厂商",
            "https://api.example.com/v1", "key-a", "model-a", "bearer", "Authorization"
        )
        val round = BackfillRound(
            snapshot = { cfg }, paused = { false }, gate = FingerprintGate(),
            log = {}, warn = {}, sleep = {},
        )
        var calls = 0
        val diary = BackgroundBackfill.runSection(round, "日记", planned, 0, { it }) { date, _ ->
            calls++
            helper.upsertDiaryPage(date, "标题", "[\"散文\"]", "[]")
            ItemOutcome.DONE
        }
        val rows = helper.pendingIndexRows(round.budget.remaining)
        assertEquals(20, rows.size)
        assertTrue("索引也是最近优先", rows.first().ts > rows.last().ts)
        val index = BackgroundBackfill.runSection(round, "索引", rows, 0, { "${it.id}" }) { _, _ ->
            calls++; ItemOutcome.DONE
        }
        assertEquals(10, diary.done)
        assertEquals(20, index.done)
        assertEquals(30, calls) // 旧版这里是约 300 次

        // 下一轮接着补再往前的 10 天, 不重复写已经写过的
        val next = BackgroundBackfill.planDiary(helper.staleDiaryDates(), today)
        assertEquals(dayText(-11), next.first())
        assertEquals(dayText(-20), next.last())
    }
}
