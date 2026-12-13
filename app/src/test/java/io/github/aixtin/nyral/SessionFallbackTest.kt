package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** memory_search 会话内灰区召回(纯格式化)的单测: 只留当前会话、去重、上限、截断、边界 */
class SessionFallbackTest {

    private fun hit(
        session: Long,
        content: String,
        role: String = "user",
        thinking: String = "",
        matchedField: Int = 0,
    ) = MemoryDb.SearchHit(
        sessionId = session,
        title = "测试会话",
        updatedAt = 1797000000000L,
        role = role,
        seq = 25,
        content = content,
        thinking = thinking,
        matchedField = matchedField,
        score = 100,
    )

    @Test
    fun `only current session hits are shown`() {
        val out = formatSessionFallback(
            listOf(hit(2, content = "别的会话的隐私内容"), hit(1, content = "本会话窗口外的关键细节")),
            sessionId = 1,
            memoryContents = emptyList(),
        )
        assertTrue(out.contains("本会话窗口外的关键细节"))
        assertFalse(out.contains("别的会话的隐私内容"))
        assertTrue(out.startsWith("本会话较早消息"))
    }

    @Test
    fun `no provider means no fallback`() {
        assertEquals("", formatSessionFallback(listOf(hit(1, content = "不该出现")), null, emptyList()))
    }

    @Test
    fun `deduplicated against memory table results`() {
        val out = formatSessionFallback(
            listOf(hit(1, content = "这段内容已经进过记忆主表索引了"), hit(1, content = "这段是灰区独有的新内容")),
            sessionId = 1,
            memoryContents = listOf("这段内容已经进过记忆主表索引了，这里是主表的正文。"),
        )
        assertFalse(out.contains("已经进过记忆主表"))
        assertTrue(out.contains("灰区独有的新内容"))
    }

    @Test
    fun `at most three hits and each truncated to 300 chars`() {
        val long = "重".repeat(400)
        val out = formatSessionFallback(
            (1..5).map { hit(1, content = "第$it 条 $long") },
            sessionId = 1,
            memoryContents = emptyList(),
        )
        assertEquals(3, out.lines().count { it.startsWith("[user ") })
        assertTrue(out.contains("…"))
        assertFalse(out.contains("第4 条"))
    }

    @Test
    fun `thinking-only hit falls back to thinking text`() {
        val out = formatSessionFallback(
            listOf(hit(1, content = "", thinking = "思考里的关键线索", matchedField = 1)),
            sessionId = 1,
            memoryContents = emptyList(),
        )
        assertTrue(out.contains("思考里的关键线索"))
    }

    @Test
    fun `45 message grey area is reachable`() {
        // 构造 45 条消息, 第 25 条是目标; 灰区召回直接处理 searchChatMessages 的结果
        val all = (1..45).map { i ->
            hit(1, "第 $i 条消息" + if (i == 25) " 猫喝牛奶的特殊细节" else "")
        }
        val kw = "猫喝牛奶"
        val matched = all.filter { it.content.contains(kw) }
        val out = formatSessionFallback(matched, sessionId = 1, memoryContents = emptyList())
        assertTrue(out.contains("猫喝牛奶的特殊细节"))
        assertTrue(out.contains("[user "))
    }
}
