package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.update.markdown

/** 流式朗读文本累积器的纯逻辑测试：子句边界、首块闸门、字数上限、收尾与复位 */
class TtsStreamTextTest {

    @Test
    fun `short fragment without sentence boundary is held`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 8)
        assertNull(f.onDelta("你好，"))
        assertEquals("", f.sentText())
    }

    @Test
    fun `complete Chinese sentence is emitted`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 8)
        val out = f.onDelta("这是一句用于测试的完整句子。")
        assertEquals("这是一句用于测试的完整句子。", out)
        assertEquals(out, f.sentText())
    }

    @Test
    fun `first chunk gate holds until enough chars`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 40)
        assertNull(f.onDelta("短句。"))
        val long = "接下来是另一句更长的完整句子，用来凑够首块闸门需要的字数；" +
            "这里再补上一小段说明，确保累计文本确实超过闸门阈值。"
        val out = f.onDelta(long)
        assertNotNull(out)
        assertTrue(out!!.contains("短句。"))
        assertTrue(out.contains("接下来"))
        assertTrue(out.length >= 40)
    }

    @Test
    fun `tail without punctuation is emitted on finish`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 8)
        assertNotNull(f.onDelta("这是一句完整的话。"))
        assertNull(f.onDelta("尾部没有标点"))
        assertEquals("尾部没有标点", f.finish())
    }

    @Test
    fun `max chars is never exceeded`() {
        val f = TtsStreamText(maxChars = 10, minFirstChunk = 1)
        val out = f.onDelta("一二三四五六七八九十。")
        assertNotNull(out)
        assertTrue(out!!.length <= 10)
        assertTrue(f.reachedLimit())
        assertNull(f.finish())
        assertEquals(10, f.sentText().length)
    }

    @Test
    fun `very long text without punctuation is force cut`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        val out = f.onDelta("啊".repeat(130))
        assertNotNull(out)
        assertEquals(130, out!!.length)
    }

    @Test
    fun `markdown is cleaned before sending`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        val out = f.onDelta("**加粗**的句子。")
        assertNotNull(out)
        assertFalse(out!!.contains("**"))
        assertTrue(out.contains("加粗"))
    }

    @Test
    fun `reset clears all state`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        f.onDelta("一句完整的话。")
        f.reset()
        assertEquals("", f.sentText())
        assertFalse(f.reachedLimit())
        assertNotNull(f.onDelta("另一句完整的话。"))
    }

    /** 把回复按 piece 字切碎逐帧喂进去，模拟模型逐 token 输出；返回实际送给 TTS 的全文 */
    private fun speakInPieces(reply: String, piece: Int): String {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        val out = StringBuilder()
        for (d in reply.chunked(piece)) out.append(f.onDelta(d) ?: "")
        out.append(f.finish() ?: "")
        return out.toString()
    }

    @Test
    fun `table rows are skipped even when split across tiny frames`() {
        val reply = "先说结论。\n| 读法 | 说明 |\n|------|------|\n" +
            "| **奈拉尔** | /ˈnaɪ.rəl/ | 这是一种最自然的读法，接近英文 Nye-ral 的发音 |\n" +
            "| 乙 | 第二种 |\n最后一句。"
        assertEquals("先说结论。最后一句。", speakInPieces(reply, piece = 3))
        assertEquals("先说结论。最后一句。", speakInPieces(reply, piece = 1))
    }

    @Test
    fun `code block is skipped and text after it is still read`() {
        val reply = "看这个例子。\n```kotlin\nfun main() { println(1) }\n```\n解释完毕。"
        assertEquals("看这个例子。解释完毕。", speakInPieces(reply, piece = 4))
        assertEquals("看这个例子。解释完毕。", speakInPieces(reply, piece = 1))
    }

    @Test
    fun `spoken wording matches whole-text reading`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        assertEquals("不过你需要注意，这几个内容。", f.onDelta("但是您需要注意：以下内容。"))
    }

    @Test
    fun `reset clears code block state`() {
        val f = TtsStreamText(maxChars = 1500, minFirstChunk = 1)
        f.onDelta("```\n")
        f.reset()
        assertEquals("正文。", f.onDelta("正文。"))
    }

    @Test
    fun `cap stops at a sentence end instead of cutting a sentence`() {
        val f = TtsStreamText(maxChars = 12, minFirstChunk = 1)
        assertEquals("第一句。", f.onDelta("第一句。第二句比较长一些。"))
        assertTrue(f.reachedLimit())
        assertTrue(f.sentText().length <= 12)
    }

    @Test
    fun `cap at a clause boundary drops the trailing comma`() {
        val f = TtsStreamText(maxChars = 9, minFirstChunk = 1)
        assertEquals("第一句。第二句", f.onDelta("第一句。第二句，第三句。"))
    }

    @Test
    fun `nothing more is sent after the cap cut even if some room is left`() {
        // 额度 8 字落在第二句中间：收尾到「甲。」之后还剩 6 字，也不该再硬切出「一二三四五」这样的半句
        val f = TtsStreamText(maxChars = 8, minFirstChunk = 1)
        assertEquals("甲。", f.onDelta("甲。一二三四五六七八九。尾"))
        assertNull(f.onDelta("后面还有完整的一句。"))
        assertNull(f.finish())
        assertEquals("甲。", f.sentText())
    }

    @Test
    fun `full text cap stays within the official billing limit`() {
        // 官方单次上限 10,000 个计费字符，汉字每个算 2 个
        assertTrue(TTS_FULL_TEXT_CHARS * 2 <= 10_000)
        val f = TtsStreamText(minFirstChunk = 1)
        val text = "这是一段用来测试全文上限的完整句子，长度适中。".repeat(300)
        val out = StringBuilder()
        for (d in text.chunked(37)) out.append(f.onDelta(d) ?: "")
        out.append(f.finish() ?: "")
        assertTrue(out.length <= TTS_FULL_TEXT_CHARS)
        assertTrue(f.reachedLimit())
    }
}
