package io.github.aixtin.nyral.debug

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.OutputStream
import io.github.aixtin.nyral.files.ToolProgress
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tools.ScriptEngine
import io.github.aixtin.nyral.tools.UiControlService
import io.github.aixtin.nyral.MainActivity

// ================= 无障碍控制第三方 App (/v1/app/*, 桥接 UiControlService) =================
internal fun DebugServer.appScan(out: OutputStream) {
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.scan()))
}

internal fun DebugServer.appClick(out: OutputStream, body: String) {
    val idx = try { JSONObject(body).optInt("index", -1) } catch (e: Exception) { -1 }
    val result = UiControlService.click(idx)
    writeJson(out, 200, JSONObject().put("ok", true).put("result", result))
}

internal fun DebugServer.appType(out: OutputStream, body: String) {
    val o = try { JSONObject(body) } catch (e: Exception) { null }
    val idx = o?.optInt("index", -1) ?: -1
    val text = o?.optString("text", "").orEmpty()
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.type(idx, text)))
}

internal fun DebugServer.appBack(out: OutputStream) {
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.back()))
}

internal fun DebugServer.appHome(out: OutputStream) {
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.home()))
}

internal fun DebugServer.appLaunch(out: OutputStream, body: String) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    val pkg = try { JSONObject(body).optString("pkg", "") } catch (e: Exception) { "" }
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.launch(act, pkg)))
}

internal fun DebugServer.appInstalled(out: OutputStream) {
    val act = main ?: run { writeJson(out, 503, JSONObject().put("error", "MainActivity not alive")); return }
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.installed(act)))
}

internal fun DebugServer.appTap(out: OutputStream, body: String) {
    val o = try { JSONObject(body) } catch (e: Exception) { null }
    val x = o?.optInt("x", -1) ?: -1
    val y = o?.optInt("y", -1) ?: -1
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.tap(x, y)))
}

internal fun DebugServer.appScreenshot(out: OutputStream) {
    writeJson(out, 200, JSONObject().put("ok", true).put("result", UiControlService.screenshot()))
}

internal fun DebugServer.jsRun(c: Context, out: OutputStream, body: String) {
    val o = try { JSONObject(body) } catch (e: Exception) { null }
    val code = o?.optString("code", "").orEmpty()
    val timeout = o?.optLong("timeoutMs", 8000L) ?: 8000L
    if (code.isBlank()) { writeJson(out, 400, JSONObject().put("error", "code required")); return }
    // 硬门禁 v3(2026-10-04): DebugServer 直调 js_run 也过三档门禁(与 executeTool 同款队列确认)
    if (SecurityConfig.needsConfirm(c, "js_run", body)) {
        when (SecurityUi.requestConfirm(c, "js_run", body, SecurityConfig.riskOf("js_run"))) {
            true -> { /* 票据已签发 */ }
            false -> { writeJson(out, 403, JSONObject().put("error", "使用者拒绝执行 js_run, 已停止")); return }
            null -> { writeJson(out, 503, JSONObject().put("error", "确认通道不可用(应用不在前台且通知被禁用), 请打开 App 后重试")); return }
        }
    }
    writeJson(out, 200, JSONObject().put("ok", true).put("result", ScriptEngine.runJs(code, timeout)))
}

/** /v1/sh/run: 就地执行 Shell 脚本(与 LocalEngine.sh_run 工具同源, 含黑名单+H3 门禁) */
internal fun DebugServer.shRun(c: Context, out: OutputStream, body: String) {
    // 调试通道没有聊天界面接进度, 把工具进度打到 logcat, 不然长命令在真机上没法验进度行
    val r = ToolProgress.withSink({ Log.i("Nyral", "tool progress: $it") }) {
        ScriptEngine.runShConfirmed(c, body)
    }
    writeJson(out, 200, JSONObject().put("result", r))
}

/** /v1/status: 就地脚本能力状态(root 可用性, 供调试侧判断提权能力) */
internal fun DebugServer.statusJson(): JSONObject {
    val o = JSONObject()
    o.put("sh_run", JSONObject()
        .put("root", ScriptEngine.isRootAvailable())
        .put("danger_block", true))
    return o
}
