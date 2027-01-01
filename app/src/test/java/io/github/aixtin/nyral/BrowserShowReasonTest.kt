package io.github.aixtin.nyral

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.browser.browserBannerReason
import io.github.aixtin.nyral.browser.browserHelp
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.tools.browserShowAllowed

/** show=true 理由门禁(2026-12-27 atin 真机: 调用浏览器直接全屏):
 *  无理由/截图/展示一律不许展开, 登录/验证码/接管/使用者明确要看才行。 */
class BrowserShowReasonTest {
    @Test fun allowed_reasons() {
        assertTrue(browserShowAllowed("登录"))
        assertTrue(browserShowAllowed("验证码"))
        assertTrue(browserShowAllowed("扫码登录"))
        assertTrue(browserShowAllowed("交使用者接管"))
        assertTrue(browserShowAllowed("使用者明确要看"))
        assertTrue(browserShowAllowed("login"))
    }
    @Test fun rejected_reasons() {
        assertFalse(browserShowAllowed(""))
        assertFalse(browserShowAllowed("  "))
        assertFalse(browserShowAllowed("截图"))
        assertFalse(browserShowAllowed("给使用者展示页面"))
        assertFalse(browserShowAllowed("看看页面"))
        assertFalse(browserShowAllowed("打开网页"))
    }

    @Test fun banner_reason_sanitized() {
        assertEquals("登录 验证码", browserBannerReason("  登录\n  验证码  "))
        assertEquals(60, browserBannerReason("长".repeat(100)).length)
        assertEquals("", browserBannerReason("   "))
    }
    @Test fun help_layered() {
        val short = browserHelp(null)
        assertTrue(short.contains("open 打开"))
        assertTrue(short.contains("系统横幅"))
        assertTrue(short.contains("browser --help <动作>"))
        // 简版不许再长成墙: 旧全版两千多字, 简版压在一千内
        assertTrue(short.length < 1000)
        assertTrue(browserHelp("full") == short)
        assertTrue(browserHelp("open").contains("show_reason"))
        assertTrue(browserHelp("offscreen").contains("wait_ms"))
        assertTrue(browserHelp("不存在的动作").contains("没有这个动作"))
    }
}
