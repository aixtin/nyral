package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.browser.WebProbeFormat
import io.github.aixtin.nyral.tools.ToolExecutor

/**
 * WebMCP/WebGPU 探针格式化单测(2026-12-26)。
 * 固化: 没探到工具时 scan 尾巴必须为空(不污染上下文); 探到要列名+不可信提醒+门禁说法;
 * probe 全量对「没有」也要说清是正常降级, 不许装作有。
 */
class WebProbeFormatTest {

    private val withTools = """{"url":"https://example.com/","webmcp":{"present":true,
        "canRegister":true,"tools":[{"name":"search","desc":"站内搜索","src":"modelContext"},
        {"name":"buy","desc":"","src":"form"}]},"gpu":{"present":true,"adapter":true,"info":"arm/mali"}}"""

    private val empty = """{"url":"https://example.com/","webmcp":{"present":false,
        "canRegister":false,"tools":[]},"gpu":{"present":false,"adapter":false,"info":""}}"""

    @Test
    fun noTools_suffixEmpty() {
        assertEquals("", WebProbeFormat.toolsSuffix(""))
        assertEquals("", WebProbeFormat.toolsSuffix(empty))
        assertEquals("", WebProbeFormat.toolsSuffix("not json"))
        assertEquals(0, WebProbeFormat.toolCount(empty))
    }

    @Test
    fun tools_listedWithUntrustedWarning() {
        val s = WebProbeFormat.toolsSuffix(withTools)
        assertTrue(s.contains("search"))
        assertTrue(s.contains("站内搜索"))
        assertTrue(s.contains("buy"))
        assertTrue(s.contains("不可信"))
        assertTrue(s.contains("webmcp_call"))
        assertEquals(2, WebProbeFormat.toolCount(withTools))
    }

    @Test
    fun full_reportsDegradationHonestly() {
        val s = WebProbeFormat.full(empty)
        assertTrue(s.contains("WebMCP: 没有"))
        assertTrue(s.contains("WebGPU: 没有"))
        val t = WebProbeFormat.full(withTools)
        assertTrue(t.contains("有 adapter"))
        assertTrue(t.contains("arm/mali"))
        assertTrue(WebProbeFormat.full("").contains("还没探到"))
    }

    @Test
    fun webmcpCall_isGated() {
        // 页面工具用使用者登录态执行, 必须在危险名单里过门禁
        assertTrue("browser:webmcp_call" in ToolExecutor.DANGER_CONFIRM_TOOLS)
    }
}
