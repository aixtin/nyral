package io.github.aixtin.nyral

import org.junit.Test
import java.lang.reflect.Method
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.tools.McpClientManager

/**
 * McpClientManager 服务名消毒逻辑 JVM 测试。
 * sanitizeName 决定 MCP 工具名前缀: 前缀错误会导致模型无法回溯工具归属服务、撞名等;
 * 2026-12-12 真机 400 事故后, 额外要求前缀必须是 ASCII(OpenAI 兼容接口对 function name 有硬约束)。
 */
class McpClientManagerTest {

    private val sanitizeMethod: Method by lazy {
        McpClientManager::class.java.getDeclaredMethod("sanitizeName", String::class.java)
            .apply { isAccessible = true }
    }

    private fun sanitize(s: String): String =
        sanitizeMethod.invoke(McpClientManager, s) as String

    @Test
    fun keepsAsciiAlnumUnderscoreAndDash() {
        check(sanitize("mt_apk_mcp") == "mt_apk_mcp") { "字母数字下划线应原样保留" }
        check(sanitize("Server_01") == "Server_01") { "混合名应保留" }
        check(sanitize("mt-apk") == "mt-apk") { "连字符合法, 应保留" }
    }

    @Test
    fun chineseBecomesAsciiOnly() {
        // 关键回归: 中文前缀会让整条请求 400("invalid name"), 模型看不到任何 MCP 工具
        check(sanitize("APK分析") == "APK") { "中文应被剔除, 实际 ${sanitize("APK分析")}" }
        check(sanitize("mt 管理器") == "mt") { "中文服务名应只留 ASCII 部分, 实际 ${sanitize("mt 管理器")}" }
        check(sanitize("管理器") == "mcp") { "全中文应回退为 mcp, 实际 ${sanitize("管理器")}" }
    }

    @Test
    fun convertsOtherCharsToUnderscore() {
        check(sanitize("mt apk mcp") == "mt_apk_mcp") { "空格应转下划线, 实际 ${sanitize("mt apk mcp")}" }
        check(sanitize("a.b/c") == "a_b_c") { "点/斜杠应转下划线, 实际 ${sanitize("a.b/c")}" }
    }

    @Test
    fun trimsLeadingTrailingUnderscores() {
        check(sanitize("_mt_apk_") == "mt_apk") { "首尾下划线应去除, 实际 ${sanitize("_mt_apk_")}" }
        check(sanitize(" -mt- ") == "mt") { "全转下划线后应去除首尾, 实际 ${sanitize(" -mt- ")}" }
    }

    @Test
    fun emptyAndBlankFallBackToMcp() {
        // 旧实现返回空串, 由调用方判空拼原工具名; 现在统一回退, 保证前缀永远可直接拼进 function name
        check(sanitize("") == "mcp") { "空串应回退 mcp" }
        check(sanitize("   ") == "mcp") { "空白串应回退 mcp" }
        check(sanitize("!!!") == "mcp") { "纯特殊字符应回退 mcp" }
    }

    @Test
    fun resultIsAlwaysLegalFunctionName() {
        val legal = Regex("[A-Za-z0-9_-]+")
        val samples = listOf("mt 管理器", "APK分析", "MT管理器", "文件 管理", "!!!", "Server_01", "mt-apk", "")
        for (s in samples) {
            val out = sanitize(s)
            check(legal.matches(out)) { "「$s」消毒结果「$out」不是合法 function name" }
        }
    }

    @Test
    fun distinctNamesStayDistinct() {
        // 不同服务名应尽量保持区分度(真撞名时 reload 用 _2 后缀兜底)
        val a = sanitize("mt apk")
        val b = sanitize("mt-apk")
        check(a != b) { "空格与连字符写法应消毒为不同前缀, 实际都是 $a" }
        check(a.isNotBlank() && b.isNotBlank()) { "消毒结果不应为空" }
    }
}
