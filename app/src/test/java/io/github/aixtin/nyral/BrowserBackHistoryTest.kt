package io.github.aixtin.nyral

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.browser.shouldGoBackToPrevious

/** 浏览器返回根判定纯函数测试: 欢迎页即根, about:blank 永不展示 */
class BrowserBackHistoryTest {

    @Test
    fun `welcome page never goes back`() {
        assertFalse(shouldGoBackToPrevious("file:///android_asset/home.html", "https://example.com", true))
        assertFalse(shouldGoBackToPrevious("file:///android_asset/home.html", null, true))
    }

    @Test
    fun `blank current page never goes back`() {
        assertFalse(shouldGoBackToPrevious("about:blank", "file:///android_asset/home.html", true))
        assertFalse(shouldGoBackToPrevious(null, "https://example.com", true))
    }

    @Test
    fun `normal page with blank previous does not go to blank`() {
        assertFalse(shouldGoBackToPrevious("https://example.com", "about:blank", true))
        assertFalse(shouldGoBackToPrevious("https://example.com", null, true))
    }

    @Test
    fun `normal page back to welcome is allowed`() {
        assertTrue(shouldGoBackToPrevious("https://example.com", "file:///android_asset/home.html", true))
    }

    @Test
    fun `normal page back to normal page is allowed`() {
        assertTrue(shouldGoBackToPrevious("https://example.com/a", "https://example.com/b", true))
    }

    @Test
    fun `no history means no back`() {
        assertFalse(shouldGoBackToPrevious("https://example.com", "https://example.com/b", false))
        assertFalse(shouldGoBackToPrevious("file:///android_asset/home.html", "https://example.com", false))
    }
}
