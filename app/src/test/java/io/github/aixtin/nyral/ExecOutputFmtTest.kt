package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.tools.cleanTerm
import io.github.aixtin.nyral.tools.clip
import io.github.aixtin.nyral.tools.grepLines
import io.github.aixtin.nyral.tools.sliceLines

/** 终端输出净化/切片/过滤/截断的纯函数单测(2026-12-04 输出层提炼) */
class ExecOutputFmtTest {

    @Test
    fun cleanStripsAnsiAndCollapsesCr() {
        val raw = "\u001B[32mOK\u001B[0m\r\n10%\r50%\r100%\n\n\n\ndone\n"
        val out = cleanTerm(raw)
        assertEquals("OK\n100%\n\ndone", out)
    }

    @Test
    fun cleanKeepsPlainTextUntouched() {
        assertEquals("a\nb", cleanTerm("a\nb\n"))
        assertEquals("", cleanTerm(""))
    }

    @Test
    fun sliceByRangeAddsLineNumbers() {
        val text = "a\nb\nc\nd"
        assertEquals("2: b\n3: c", sliceLines(text, "2-3"))
        assertEquals("4: d", sliceLines(text, "4"))
        assertEquals("", sliceLines(text, "9-20"))
        assertEquals("", sliceLines(text, "0-2"))
        assertEquals("", sliceLines(text, "abc"))
    }

    @Test
    fun grepReturnsHitsAndContext() {
        val text = "x\nerror one\ny\nz\nerror two\n"
        val (txt, hits) = grepLines(text, "error", 1)
        assertEquals(2, hits)
        assertTrue(txt.contains("2: error one"))
        assertTrue(txt.contains("5: error two"))
        assertEquals(0, grepLines(text, "nothing-here", 1).second)
        assertEquals(-1, grepLines(text, "[unclosed", 1).second)
    }

    @Test
    fun clipKeepsHeadTailAndHint() {
        val lines = (1..3000).map { "line" + it }
        val text = lines.joinToString("\n")
        val out = clip(text)
        assertTrue(out.length < text.length)
        assertTrue(out.startsWith("line1\n"))
        assertTrue(out.contains("共 3000 行"))
        assertTrue(out.endsWith("line3000"))
        // 短文本原样返回
        assertEquals("short", clip("short"))
    }
}
