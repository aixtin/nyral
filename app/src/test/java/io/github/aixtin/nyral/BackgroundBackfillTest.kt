package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.BackfillBudget
import io.github.aixtin.nyral.memory.BackfillRound
import io.github.aixtin.nyral.memory.BackfillStop
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.FingerprintGate
import io.github.aixtin.nyral.memory.ItemOutcome
import io.github.aixtin.nyral.memory.MemoryKeeper
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.clearAll
import io.github.aixtin.nyral.model.ApiClient
import io.github.aixtin.nyral.model.ModelSnapshot

/**
 * 后台补写的礼貌规矩: 一轮最多发多少次、从哪天开始补、配置不对时怎么停。
 *
 * 这里跑的是生产用的 [BackgroundBackfill.runSection] 本身, 只是把快照、暂停、
 * 黑名单和睡眠换成假的, 所以"401 一次停""预算封顶"验的是真逻辑, 不是复刻一份。
 */
class BackgroundBackfillTest {

    private fun cfg(
        key: String = "key-a",
        model: String = "model-a",
        local: Boolean = false,
    ) = ModelSnapshot(
        source = ModelSnapshot.SOURCE_MAIN,
        providerId = if (local) "local_1" else "custom_1",
        label = "某厂商",
        baseUrl = if (local) "" else "https://api.example.com/v1",
        apiKey = key,
        model = model,
        authType = "bearer",
        authHeader = "Authorization",
        isLocal = local,
    )

    private class Harness(
        var snapshot: () -> ModelSnapshot,
        var paused: Boolean = false,
        val gate: FingerprintGate = FingerprintGate(),
        val budget: BackfillBudget = BackfillBudget(),
    ) {
        val logs = ArrayList<String>()
        val round = BackfillRound(
            budget = budget,
            snapshot = { snapshot() },
            paused = { paused },
            gate = gate,
            log = { logs.add(it) },
            warn = { logs.add(it) },
            sleep = {},
        )
    }

    private fun dateOffset(days: Int): String {
        val c = Calendar.getInstance()
        c.set(2026, Calendar.DECEMBER, 20, 12, 0, 0)
        c.add(Calendar.DAY_OF_YEAR, days)
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(c.time)
    }

    @Test
    fun `日记最近优先, 今天和以后都不写`() {
        val today = dateOffset(0)
        val stale = (-30..2).map { dateOffset(it) }.shuffled(java.util.Random(7))
        val backlog = BackgroundBackfill.diaryBacklog(stale, today)
        assertEquals(30, backlog.size)
        assertEquals(dateOffset(-1), backlog.first())
        assertFalse(today in backlog)
        assertEquals((-10..-1).map { dateOffset(it) }.reversed(), BackgroundBackfill.planDiary(stale, today))
    }

    @Test
    fun `90 天欠账一轮只排最近 10 天`() {
        val today = dateOffset(0)
        val stale = (-89..0).map { dateOffset(it) }
        val planned = BackgroundBackfill.planDiary(stale, today)
        assertEquals(10, planned.size)
        assertEquals(dateOffset(-1), planned.first())
        assertEquals(dateOffset(-10), planned.last())
    }

    @Test
    fun `日记和索引共用预算, 一轮总共 30 次且两边都不饿死`() {
        val h = Harness({ cfg() })
        var calls = 0
        val diary = BackgroundBackfill.runSection(
            h.round, "日记", (1..BackgroundBackfill.DIARY_PER_ROUND).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        // 索引按剩下的预算取行, 跟 MemoryKeeper 里一模一样的取法
        val index = BackgroundBackfill.runSection(
            h.round, "索引", (1..h.budget.remaining).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        assertEquals(10, diary.done)
        assertEquals(20, index.done)
        assertEquals(30, calls)
        assertEquals(0, h.budget.remaining)
    }

    @Test
    fun `日记没欠账时索引能用满整轮预算`() {
        val h = Harness({ cfg() })
        val index = BackgroundBackfill.runSection(
            h.round, "索引", (1..200).toList(), 0, { "$it" }
        ) { _, _ -> ItemOutcome.DONE }
        assertEquals(30, index.done)
        assertEquals(BackfillStop.BUDGET, index.stop)
    }

    @Test
    fun `失败的尝试也算预算, 没发请求的条目不算`() {
        val h = Harness({ cfg() })
        var n = 0
        BackgroundBackfill.runSection(h.round, "索引", (1..6).toList(), 0, { "$it" }) { _, _ ->
            n++
            when (n % 3) {
                0 -> ItemOutcome.NO_CALL
                1 -> ItemOutcome.DONE
                else -> ItemOutcome.FAILED
            }
        }
        assertEquals(4, h.budget.used)
    }

    @Test
    fun `401 一次就停整轮, 配置没变下一轮也不再撞`() {
        val gate = FingerprintGate()
        var calls = 0
        val first = Harness({ cfg() }, gate = gate)
        val result = BackgroundBackfill.runSection(
            first.round, "日记", (1..10).toList(), 0, { "$it" }
        ) { _, _ -> calls++; throw ApiClient.HttpError(401, "bad key") }
        assertEquals(1, calls)
        assertEquals(BackfillStop.CONFIG_ERROR, result.stop)
        assertTrue(result.stopsRound) // 索引不该拿同一套配置再撞一次
        assertTrue(first.logs.any { it.contains("401") && it.contains("钥匙=有") })
        assertFalse(first.logs.any { it.contains("key-a") })

        // 下一轮同一套配置: 一次请求都不发
        val second = Harness({ cfg() }, gate = gate)
        val again = BackgroundBackfill.runSection(
            second.round, "日记", (1..10).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        assertEquals(1, calls)
        assertEquals(BackfillStop.BLOCKED, again.stop)

        // 使用者换了钥匙: 指纹变了, 自然放行
        val third = Harness({ cfg(key = "key-b") }, gate = gate)
        val retried = BackgroundBackfill.runSection(
            third.round, "日记", (1..3).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        assertEquals(3, retried.done)
    }

    @Test
    fun `403 同样停, 429 和 5xx 和网络错误只当临时问题`() {
        assertEquals(403, BackgroundBackfill.configErrorCode(ApiClient.HttpError(403, "")))
        assertEquals(401, BackgroundBackfill.configErrorCode(RuntimeException(ApiClient.HttpError(401, ""))))
        assertEquals(null, BackgroundBackfill.configErrorCode(ApiClient.HttpError(429, "")))
        assertEquals(null, BackgroundBackfill.configErrorCode(ApiClient.HttpError(503, "")))
        assertEquals(null, BackgroundBackfill.configErrorCode(ApiClient.HttpError(400, "")))
        assertEquals(null, BackgroundBackfill.configErrorCode(IOException("timeout")))

        val gate = FingerprintGate()
        val h = Harness({ cfg() }, gate = gate)
        var calls = 0
        val result = BackgroundBackfill.runSection(
            h.round, "索引", (1..10).toList(), 0, { "$it" }
        ) { _, _ -> calls++; throw IOException("timeout") }
        // 连着失败 3 次停本轮, 但不记黑名单, 下轮还能试
        assertEquals(3, calls)
        assertEquals(BackfillStop.TOO_MANY_FAILS, result.stop)
        assertFalse(gate.isBlocked(cfg().fingerprint()))
    }

    @Test
    fun `本地模型和空钥匙整轮跳过, 只记一行日志`() {
        for (bad in listOf(cfg(local = true, key = ""), cfg(key = ""))) {
            val h = Harness({ bad })
            var calls = 0
            val result = BackgroundBackfill.runSection(
                h.round, "日记", (1..10).toList(), 0, { "$it" }
            ) { _, _ -> calls++; ItemOutcome.DONE }
            assertEquals(0, calls)
            assertEquals(BackfillStop.UNUSABLE, result.stop)
            assertEquals(1, h.logs.size)
        }
    }

    @Test
    fun `每条请求现拿快照, 中途切模型下一条就跟上`() {
        var current = cfg(model = "model-a")
        val h = Harness({ current })
        val seen = ArrayList<String>()
        BackgroundBackfill.runSection(h.round, "索引", (1..3).toList(), 0, { "$it" }) { i, c ->
            seen.add(c.model + "|" + c.apiKey)
            if (i == 1) current = cfg(model = "model-b", key = "key-b")
            ItemOutcome.DONE
        }
        assertEquals(listOf("model-a|key-a", "model-b|key-b", "model-b|key-b"), seen)
    }

    @Test
    fun `暂停了立刻停, 继续之后能跑`() {
        val h = Harness({ cfg() }, paused = true)
        var calls = 0
        val result = BackgroundBackfill.runSection(
            h.round, "日记", (1..10).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        assertEquals(0, calls)
        assertEquals(BackfillStop.PAUSED, result.stop)
        h.paused = false
        val resumed = BackgroundBackfill.runSection(
            h.round, "日记", (1..2).toList(), 0, { "$it" }
        ) { _, _ -> calls++; ItemOutcome.DONE }
        assertEquals(2, resumed.done)
    }

    @Test
    fun `脚注只在欠账超过一轮或暂停时出现`() {
        assertFalse(BackgroundBackfill.shouldShowHint(0, paused = false))
        assertFalse(BackgroundBackfill.shouldShowHint(10, paused = false))
        assertTrue(BackgroundBackfill.shouldShowHint(11, paused = false))
        assertTrue(BackgroundBackfill.shouldShowHint(0, paused = true))
    }

    @Test
    fun `启动和归档紧挨着只跑一轮`() {
        assertFalse(BackgroundBackfill.isTooSoon(0, 1_000_000))
        assertTrue(BackgroundBackfill.isTooSoon(1_000_000, 1_001_000))
        assertTrue(BackgroundBackfill.isTooSoon(1_000_000, 1_059_999))
        assertFalse(BackgroundBackfill.isTooSoon(1_000_000, 1_060_000))
        // 时钟往回飘不该把补写永久卡住
        assertFalse(BackgroundBackfill.isTooSoon(1_000_000, 900_000))
    }

    @Test
    fun `黑名单记住几套坏配置, 成功一次摘掉那套`() {
        val gate = FingerprintGate()
        gate.block("a"); gate.block("b")
        assertTrue(gate.isBlocked("a"))
        gate.clear("a")
        assertFalse(gate.isBlocked("a"))
        assertTrue(gate.isBlocked("b"))
        repeat(20) { gate.block("fp-$it") }
        assertFalse(gate.isBlocked("b")) // 只留最近几套, 不无限长
        gate.clearAll()
        assertFalse(gate.isBlocked("fp-19"))
    }
}
