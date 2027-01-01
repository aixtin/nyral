package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.files.workDirMimeFor
import io.github.aixtin.nyral.tools.parseRawPayload
import io.github.aixtin.nyral.tools.parseTermCmd
import io.github.aixtin.nyral.tools.splitTermChain
import io.github.aixtin.nyral.tools.termBuiltinKeys

/**
 * 工具通道三坑(2026-12-26): heredoc 被切碎、转义被吃、content 只剩第一个词。
 * 根源是终端分词剥引号 + 按 ; && 切串联; payload 原样通道修之。
 */
class TerminalRawTest {

    @Test
    fun heredocScriptKeptVerbatim() {
        val cmd = "sh_run script=cat > a.kt <<'EOF'\nval s = \"时间 \" + t\nval u = \"\\\$name\"\nEOF"
        val raw = parseRawPayload("sh_run", cmd, termBuiltinKeys("sh_run"))!!
        assertEquals("script", raw.payloadKey)
        assertEquals("cat > a.kt <<'EOF'\nval s = \"时间 \" + t\nval u = \"\\\$name\"\nEOF", raw.payload)
        // 整段是一个串联段, 正文里的分号不切
        assertEquals(1, splitTermChain(cmd).size)
    }

    @Test
    fun scriptSemicolonsAndChainNotSplit() {
        val cmd = "sh_run script=echo a; echo b && echo c"
        assertEquals(1, splitTermChain(cmd).size)
        val raw = parseRawPayload("sh_run", cmd, termBuiltinKeys("sh_run"))!!
        assertEquals("echo a; echo b && echo c", raw.payload)
    }

    @Test
    fun leadingParamsBeforeScript() {
        val cmd = "sh_run env=termux timeout_ms=60000 script=pkg install python"
        val raw = parseRawPayload("sh_run", cmd, termBuiltinKeys("sh_run"))!!
        assertEquals("termux", raw.params["env"])
        assertEquals("60000", raw.params["timeout_ms"])
        assertEquals("pkg install python", raw.payload)
    }

    @Test
    fun trailingEnvAfterScriptExtracted() {
        val cmd = "sh_run script=cat > f <<'EOF'\nhi\nEOF\nenv=termux"
        val raw = parseRawPayload("sh_run", cmd, termBuiltinKeys("sh_run"))!!
        assertEquals("termux", raw.params["env"])
        assertTrue(raw.payload.endsWith("EOF"))
    }

    @Test
    fun bareScriptVerbatim() {
        val raw = parseRawPayload("sh_run", "sh_run echo \"hi there\"; pwd", termBuiltinKeys("sh_run"))!!
        assertEquals("echo \"hi there\"; pwd", raw.payload)
    }

    @Test
    fun paramsOnlyNoPayload() {
        assertNull(parseRawPayload("sh_run", "sh_run env=termux setup=install", termBuiltinKeys("sh_run")))
        assertNull(parseRawPayload("sh_run", "sh_run background_list=true", termBuiltinKeys("sh_run")))
    }

    @Test
    fun workdirContentWithSpacesAndEscapes() {
        val cmd = "workdir write name=cat.html content=<html><body>\"hi\" \\\$x; a && b</body></html>"
        val raw = parseRawPayload("workdir", cmd, termBuiltinKeys("workdir"))!!
        assertEquals("write", raw.params["action"])
        assertEquals("cat.html", raw.params["name"])
        assertEquals("<html><body>\"hi\" \\\$x; a && b</body></html>", raw.payload)
        assertEquals(1, splitTermChain(cmd).size)
    }

    @Test
    fun workdirBareNameContentRaw() {
        val cmd = "workdir write a.kt val s = \"x\" + y"
        val raw = parseRawPayload("workdir", cmd, termBuiltinKeys("workdir"))!!
        assertEquals("a.kt", raw.params["name"])
        assertEquals("val s = \"x\" + y", raw.payload)
    }

    @Test
    fun workdirNonWriteNotPayload() {
        assertNull(parseRawPayload("workdir", "workdir list", termBuiltinKeys("workdir")))
        assertNull(parseRawPayload("workdir", "workdir read name=a.txt", termBuiltinKeys("workdir")))
        // 非 payload 段串联照常切
        assertEquals(2, splitTermChain("workdir list && web search q=新闻").size)
        assertEquals(2, splitTermChain("workdir list; get_time").size)
    }

    @Test
    fun chainBeforePayloadSegment() {
        val segs = splitTermChain("get_time && sh_run script=echo a; echo b")
        assertEquals(2, segs.size)
        assertEquals("get_time", segs[0].first)
        assertTrue(segs[1].second)
        assertEquals("sh_run script=echo a; echo b", segs[1].first)
    }

    @Test
    fun quotedOuterScriptStrippedOnce() {
        val raw = parseRawPayload("sh_run", "sh_run script=\"echo \\\"hi\\\"\"", termBuiltinKeys("sh_run"))!!
        assertEquals("echo \"hi\"", raw.payload)
    }

    @Test
    fun parseTermCmdEscapes() {
        val cmd = parseTermCmd("web search q=\"a \\\"b\\\" c\"")!!
        assertEquals(listOf("search", "q=a \"b\" c"), cmd.args)
        val cmd2 = parseTermCmd("calc expr=1+2")!!
        assertEquals(listOf("expr=1+2"), cmd2.args)
        // 空引号参数保留
        val cmd3 = parseTermCmd("browser type text=\"\"")!!
        assertEquals(listOf("type", "text="), cmd3.args)
    }

    @Test
    fun mimeForHtmlNotTextPlain() {
        // html 按 text/plain 落盘会被 MediaProvider 叠成 .html.txt
        assertEquals("text/html", workDirMimeFor("cat.html"))
        assertEquals("text/css", workDirMimeFor("a.css"))
        assertEquals("text/javascript", workDirMimeFor("a.js"))
        assertEquals("text/plain", workDirMimeFor("a.txt"))
        // 规范扩展名对不上的文本类型用 octet-stream 保名, 不给 text/plain
        assertEquals("application/octet-stream", workDirMimeFor("a.toml"))
        assertEquals("application/octet-stream", workDirMimeFor("a.log"))
        assertEquals("application/octet-stream", workDirMimeFor("build.gradle"))
    }
}
