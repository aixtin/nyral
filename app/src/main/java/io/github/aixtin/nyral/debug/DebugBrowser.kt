package io.github.aixtin.nyral.debug

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.browser.BrowserPage
import io.github.aixtin.nyral.browser.clickIndex
import io.github.aixtin.nyral.browser.elementsSnapshot
import io.github.aixtin.nyral.browser.evalScript
import io.github.aixtin.nyral.browser.fetchTextSync
import io.github.aixtin.nyral.browser.highlightIndex
import io.github.aixtin.nyral.browser.highlightNear
import io.github.aixtin.nyral.browser.lastActionResult
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.browser.scanSync
import io.github.aixtin.nyral.browser.scrollBySync
import io.github.aixtin.nyral.browser.typeIndex
import io.github.aixtin.nyral.browser.waitLoaded
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.MainActivity

internal fun DebugServer.browserJson(): JSONObject {
    val act = main ?: return JSONObject().put("ok", false).put("error", "MainActivity not alive")
    var url = ""; var open = false; var count = 0; var highlighted = -1
    val elements = JSONArray()
    val latch = CountDownLatch(1)
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) {
            val p = act.browserPage
            url = p.currentUrl; open = p.open; count = p.elementCount; highlighted = p.highlightedIndex
            for (m in p.elementsSnapshot()) {
                val o = JSONObject()
                for ((k, v) in m) o.put(k, v)
                elements.put(o)
            }
        }
        latch.countDown()
    }
    try { latch.await(1, TimeUnit.SECONDS) } catch (e: Exception) {}
    return JSONObject().put("ok", true)
        .put("open", open).put("url", url)
        .put("count", count).put("highlighted", highlighted)
        .put("elements", elements)
}

internal fun DebugServer.browserOpen(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val url = try { JSONObject(body).optString("url", "") } catch (e: Exception) { "" }
    // show_reason 调试入口(2026-12-27): 真机验接管横幅不用真等她撞验证码
    val reason = try { JSONObject(body).optString("show_reason", "") } catch (e: Exception) { "" }
    val latch = CountDownLatch(1)
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) act.browserPage.open(url.ifBlank { null }, show = true, showReason = reason)
        latch.countDown()
    }
    try { latch.await(1, TimeUnit.SECONDS) } catch (e: Exception) {}
    // 等待页面加载完成(onPageFinished)后同步扫描回填, 避免重站点/慢网下快照读到旧页串页
    val loaded = act.browserPage.waitLoaded(10_000)
    val count = if (loaded) act.browserPage.scanSync(4000) else 0
    writeJson(out, 200, JSONObject().put("ok", true).put("open", true).put("url", url).put("loaded", loaded).put("count", count))
}

/** /v1/browser/scan: 同步等待 JS 扫描器回填(onElements)完成再返回元素数, 消除异步回填竞态(scan 后 elements 被 clear 尚未回填时快照读到 0/旧) */
internal fun DebugServer.browserScan(out: OutputStream) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    if (!act.browserPageReady()) {
        writeJson(out, 200, JSONObject().put("ok", false).put("count", 0).put("message", "浏览器页未初始化"))
        return
    }
    val count = act.browserPage.scanSync(4000)
    writeJson(out, 200, JSONObject().put("ok", true).put("count", count))
}

/** /v1/browser/text: 提取整页可见文本(fetchTextSync), 元素扫不到时兜底阅读页面内容 */
internal fun DebugServer.browserText(out: OutputStream) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    if (!act.browserPageReady()) {
        writeJson(out, 200, JSONObject().put("ok", false).put("text", "").put("message", "浏览器页未初始化"))
        return
    }
    val text = act.browserPage.fetchTextSync(4000)
    writeJson(out, 200, JSONObject().put("ok", true).put("text", text))
}

internal fun DebugServer.browserCmd(out: OutputStream, body: String, op: (BrowserPage, String) -> Unit) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val v = try { if (body.isBlank()) "" else JSONObject(body).let { it.optString("status", it.optString("think", "")) } } catch (e: Exception) { "" }
    val latch = CountDownLatch(1)
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) op(act.browserPage, v)
        latch.countDown()
    }
    try { latch.await(1, TimeUnit.SECONDS) } catch (e: Exception) {}
    writeJson(out, 200, JSONObject().put("ok", true))
}

internal fun DebugServer.browserHighlight(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val idx = try { JSONObject(body).optInt("index", -1) } catch (e: Exception) { -1 }
    val latch = CountDownLatch(1); var msg = ""
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) {
            val p = act.browserPage
            msg = when {
                p.elementCount == 0 -> "页面暂无元素"
                idx < 0 || idx >= p.elementCount -> "索引 $idx 越界(共 ${p.elementCount} 个)"
                else -> { p.highlightIndex(idx); "已高亮 $idx" }
            }
        } else msg = "浏览器页未初始化"
        latch.countDown()
    }
    try { latch.await(1, TimeUnit.SECONDS) } catch (e: Exception) {}
    writeJson(out, 200, JSONObject().put("ok", true).put("message", msg))
}

internal fun DebugServer.browserHighlightXY(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val x = try { JSONObject(body).optInt("x", -1) } catch (e: Exception) { -1 }
    val y = try { JSONObject(body).optInt("y", -1) } catch (e: Exception) { -1 }
    val latch = CountDownLatch(1); var msg = ""
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) { msg = act.browserPage.highlightNear(x, y) } else msg = "浏览器页未初始化"
        latch.countDown()
    }
    try { latch.await(1, TimeUnit.SECONDS) } catch (e: Exception) {}
    writeJson(out, 200, JSONObject().put("ok", true).put("message", msg))
}

internal fun DebugServer.browserClick(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val idx = try { JSONObject(body).optInt("index", -1) } catch (e: Exception) { -1 }
    val latch = CountDownLatch(1); var msg = ""
    Thread {
        if (act.browserPageReady()) msg = act.browserPage.clickIndex(idx) else msg = "浏览器页未初始化"
        latch.countDown()
    }.start()
    try { latch.await(12, TimeUnit.SECONDS) } catch (e: Exception) {}
    writeJson(out, 200, JSONObject().put("ok", true).put("message", msg))
}


internal fun DebugServer.browserEval(c: Context, out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val script = try { JSONObject(body).optString("script", "") } catch (e: Exception) { "" }
    if (script.isBlank()) { writeJson(out, 400, JSONObject().put("error", "script required")); return }
    // R3-6(2026-10-04): /v1/browser/eval 任意 JS 求值同挂三档门禁(与 /v1/js/run 同款)
    if (SecurityConfig.needsConfirm(c, "browser_eval", body)) {
        when (SecurityUi.requestConfirm(c, "browser_eval", body, SecurityConfig.riskOf("browser_eval"))) {
            true -> { /* 票据已签发 */ }
            false -> { writeJson(out, 403, JSONObject().put("error", "使用者拒绝执行 browser_eval, 已停止")); return }
            null -> { writeJson(out, 503, JSONObject().put("error", "确认通道不可用(应用不在前台且通知被禁用), 请打开 App 后重试")); return }
        }
    }
    val latch = CountDownLatch(1); var msg = ""
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        if (act.browserPageReady()) act.browserPage.evalScript(script, latch) else latch.countDown()
    }
    try { latch.await(2, TimeUnit.SECONDS) } catch (e: Exception) {}
    msg = if (act.browserPageReady()) act.browserPage.lastActionResult() else "浏览器页未初始化"
    writeJson(out, 200, JSONObject().put("ok", true).put("result", msg))
}

internal fun DebugServer.browserType(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val idx = try { JSONObject(body).optInt("index", -1) } catch (e: Exception) { -1 }
    val text = try { JSONObject(body).optString("text", "") } catch (e: Exception) { "" }
    if (text.isBlank()) { writeJson(out, 400, JSONObject().put("error", "text required")); return }
    val latch = CountDownLatch(1); var msg = ""
    Thread {
        if (act.browserPageReady()) msg = act.browserPage.typeIndex(idx, text) else msg = "浏览器页未初始化"
        latch.countDown()
    }.start()
    try { latch.await(12, TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    writeJson(out, 200, JSONObject().put("ok", true).put("message", msg))
}

/** /v1/browser/scroll: 容器感知滚动并同步回报实际滚动量, 供测试线直接回归 scroll 工具链路 */
internal fun DebugServer.browserScroll(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val delta = try { JSONObject(body).optInt("delta", 0) } catch (e: Exception) { 0 }
    val latch = CountDownLatch(1); var msg = ""
    Thread {
        if (act.browserPageReady()) msg = act.browserPage.scrollBySync(delta) else msg = "浏览器页未初始化"
        latch.countDown()
    }.start()
    try { latch.await(6, TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    writeJson(out, 200, JSONObject().put("ok", true).put("message", msg))
}
