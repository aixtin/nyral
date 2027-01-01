package io.github.aixtin.nyral.browser

/** Browser history root: local welcome page loaded via loadDataWithBaseURL. */
internal const val BROWSER_WELCOME_URL = "file:///android_asset/home.html"

/** True for the welcome page (exact base URL, or with query/fragment suffix). */
internal fun isBrowserWelcomeUrl(url: String?): Boolean =
    url?.startsWith(BROWSER_WELCOME_URL) == true

/** True for about:blank (and for a missing URL, which must never be navigated to). */
internal fun isBrowserBlankUrl(url: String?): Boolean =
    url.isNullOrBlank() || url == "about:blank"

/**
 * Pure back-navigation decision, unit-tested in BrowserBackHistoryTest.
 *
 * Welcome is the root of a browser session: from the welcome page, back must
 * close the browser instead of navigating. The same applies when the previous
 * history entry is about:blank -- that entry is only ever left behind by
 * wipeDom() after a close, never a page the user visited. Navigating back
 * from a normal page to the welcome page is allowed (previous == welcome).
 */
@Suppress("ReturnCount") // 三段"不返回"判据各自独立, 早退比串成布尔表达式更直观
internal fun shouldGoBackToPrevious(
    currentUrl: String?,
    previousUrl: String?,
    canGoBack: Boolean,
): Boolean {
    if (!canGoBack) return false
    if (isBrowserWelcomeUrl(currentUrl) || isBrowserBlankUrl(currentUrl)) return false
    if (isBrowserBlankUrl(previousUrl)) return false
    return true
}
