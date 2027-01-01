package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.count

/** buildHistory 的 token 预算裁剪: 空/单条超预算/恰好/条数上限/不改原列表 */
class TokenBudgetHistoryTest {

    private fun msg(content: String) = MemoryDb.SessionMsg(role = "user", content = content)

    @Test
    fun `empty list stays empty`() {
        assertTrue(recentWithinTokenBudget(emptyList(), keep = 20, tokenBudget = 6000, maxChars = 8000).isEmpty())
    }

    @Test
    fun `zero budget or keep yields nothing`() {
        val messages = listOf(msg("你好"))
        assertTrue(recentWithinTokenBudget(messages, keep = 0, tokenBudget = 6000, maxChars = 8000).isEmpty())
        assertTrue(recentWithinTokenBudget(messages, keep = 20, tokenBudget = 0, maxChars = 8000).isEmpty())
    }

    @Test
    fun `single message over budget is skipped`() {
        val messages = listOf(msg("长".repeat(3000)))
        assertTrue(recentWithinTokenBudget(messages, keep = 20, tokenBudget = 100, maxChars = 8000).isEmpty())
    }

    @Test
    fun `exactly at budget keeps newest message`() {
        val messages = listOf(msg("旧"), msg("新".repeat(30)))
        val out = recentWithinTokenBudget(messages, keep = 20, tokenBudget = 10, maxChars = 8000)
        assertEquals(1, out.size)
        assertEquals("新".repeat(30), out[0].content)
    }

    @Test
    fun `keep cap applies before token budget`() {
        val messages = (1..30).map { msg("短$it") }
        val out = recentWithinTokenBudget(messages, keep = 5, tokenBudget = 6000, maxChars = 8000)
        assertEquals(5, out.size)
        assertEquals("短30", out.last().content) // 保持原顺序, 最新的在末尾
        assertEquals("短26", out.first().content)
    }

    @Test
    fun `original messages list is not modified`() {
        val messages = (1..50).map { msg("消息$it") }.toMutableList()
        val snapshot = messages.toList()
        recentWithinTokenBudget(messages, keep = 5, tokenBudget = 6000, maxChars = 8000)
        assertEquals(snapshot, messages.toList())
        assertEquals(50, messages.size)
    }

    @Test
    fun `per message truncation counts toward budget`() {
        // 单条 900 字但 maxChars=300, 预算按 300/3=100 计, 两条应都能放下
        val messages = listOf(msg("甲".repeat(900)), msg("乙".repeat(900)))
        val out = recentWithinTokenBudget(messages, keep = 20, tokenBudget = 200, maxChars = 300)
        assertEquals(2, out.size)
    }
}

// ==== P2: 窗口边界提示 ====

class WindowBoundaryNoteTest {

    private fun msg(content: String) = MemoryDb.SessionMsg(role = "user", content = content)

    @Test
    fun `note appears only when real outside count is positive`() {
        assertEquals("", windowBoundaryNote(0))
        assertEquals("", windowBoundaryNote(-3))
        val note = windowBoundaryNote(17)
        assertTrue(note.contains("17"))
        assertTrue(note.contains("memory_search"))
    }

    @Test
    fun `outside count is derived from real message totals`() {
        val messages = (1..45).map { msg("消息$it") }
        val recent = recentWithinTokenBudget(messages, keep = 20, tokenBudget = 6000, maxChars = 8000)
        val note = windowBoundaryNote(messages.size - recent.size)
        assertTrue(note.contains("25"))
    }
}
