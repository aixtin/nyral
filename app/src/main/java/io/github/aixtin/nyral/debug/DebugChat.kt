package io.github.aixtin.nyral.debug

import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.memory.MemoryTools
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.requestCancel
import io.github.aixtin.nyral.model.resetTuning
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.ChatProbe
import io.github.aixtin.nyral.MainActivity

/**
 * /v1/timeouts: 调整 LocalEngine 上游存活探测阈值(仅回归用)。
 * body {"first":8000,"stall":10000,"max":30000,"notice":2000}, 字段可缺省; {"reset":true} 恢复默认。
 * 返回生效后的实际值, 验证脚本据此断言, 避免"改了没生效"的假阳性。
 */
internal fun DebugServer.timeouts(out: OutputStream, body: String) {
    try {
        val req = if (body.isBlank()) JSONObject() else JSONObject(body)
        if (req.optBoolean("reset", false)) LocalEngine.resetTuning()
        if (req.has("first")) LocalEngine.tuneFirstContentMs = req.optLong("first", LocalEngine.tuneFirstContentMs)
        if (req.has("stall")) LocalEngine.tuneStallMs = req.optLong("stall", LocalEngine.tuneStallMs)
        if (req.has("max")) LocalEngine.tuneMaxStreamMs = req.optLong("max", LocalEngine.tuneMaxStreamMs)
        if (req.has("notice")) LocalEngine.tuneWaitNoticeMs = req.optLong("notice", LocalEngine.tuneWaitNoticeMs)
        writeJson(out, 200, JSONObject()
            .put("ok", true)
            .put("first", LocalEngine.tuneFirstContentMs)
            .put("stall", LocalEngine.tuneStallMs)
            .put("max", LocalEngine.tuneMaxStreamMs)
            .put("notice", LocalEngine.tuneWaitNoticeMs))
    } catch (e: Exception) {
        writeJson(out, 500, JSONObject().put("error", e.message ?: "bad request"))
    }
}

/**
 * /v1/provider/mock: 回归专用。on=true 新增(或复用) mock provider 并切过去, on=false 切回原 provider。
 * 全程不修改使用者既有 provider 的任何字段, 测完不留痕。
 */
internal fun DebugServer.mockProvider(c: Context, out: OutputStream, body: String) {
    val req = try { JSONObject(body) } catch (e: Exception) { JSONObject() }
    val on = req.optBoolean("on", true)
    val base = req.optString("base", "").ifBlank { "http://127.0.0.1:18080/v1" }
    val prefs = c.getSharedPreferences("debug_server", Context.MODE_PRIVATE)
    try {
        if (on) {
            val prev = ApiConfig.providerId()
            prefs.edit().putString("mock_prev_provider", prev).apply()
            // 2026-12-15 fix: 原实现命中已有 mock-local 源时直接复用, base 参数被忽略,
            // 导致 mock 地址永远停在首次创建时的值(如旧地址), 换回环/新地址不生效。
            // 现在若已有源的 base 与本次请求不一致, 删除旧源按新 base 重建。
            var exist = ApiConfig.providers().find { it.id == "custom_mock" }
                ?: ApiConfig.providers().find { it.label == "mock-local" }
            if (exist != null && exist.defaultBase != base) {
                ApiConfig.deleteProvider(exist.id)
                exist = null
            }
            val id = exist?.id
                ?: ApiConfig.addCustomProvider("mock-local", base, "sk-mock", "mock-model")
            ApiConfig.setCurrent(id)
            writeJson(out, HTTP_OK, JSONObject().put("ok", true).put("provider", id)
                .put("base", base).put("prev", prev))
        } else {
            val prev = prefs.getString("mock_prev_provider", "") ?: ""
            if (prev.isNotBlank()) ApiConfig.setCurrent(prev)
            writeJson(out, HTTP_OK, JSONObject().put("ok", true)
                .put("provider", ApiConfig.providerId()).put("prev", prev))
        }
    } catch (e: Exception) {
        writeJson(out, HTTP_500, JSONObject().put("error", e.message ?: e.javaClass.simpleName))
    }
}

/** /v1/logs: 支持 query 参数 tag(来源tag)、level(I/W/E)、tail(条数, 默认300, 上限1000) */
internal fun DebugServer.logsJson(query: String): JSONObject {
    val tag = queryParam(query, "tag")
    val tail = (queryParam(query, "tail") ?: "300").toIntOrNull()?.coerceIn(1, 1000) ?: 300
    val level = queryParam(query, "level")
    var list = LogStore.snapshot(tag).takeLast(tail)
    if (!level.isNullOrBlank()) {
        val lv = level.uppercase()
        list = list.filter { it.level == lv }
    }
    val arr = JSONArray()
    for (e in list) {
        arr.put(JSONObject().put("ts", e.ts).put("tag", e.tag).put("level", e.level).put("msg", e.msg))
    }
    return JSONObject().put("count", arr.length()).put("logs", arr)
}

internal fun DebugServer.memSearch(c: Context, out: OutputStream, body: String) {
    val q = try { JSONObject(body).optString("query", "") } catch (e: Exception) { "" }
    if (q.isBlank()) {
        writeJson(out, 400, JSONObject().put("error", "query required"))
        return
    }
    val result = MemoryTools.search(c, q)
    writeJson(out, 200, JSONObject().put("query", q).put("result", result))
}

// ================= UI 操作（/v1/screen /v1/touch /v1/key /v1/input） =================


// ================= /v1/chat (SSE) =================
internal fun DebugServer.chat(out: OutputStream, body: String) {
    val message = try { JSONObject(body).optString("message", "") } catch (e: Exception) { "" }
    val atts = try {
        val arr = JSONObject(body).optJSONArray("attachments")
        if (arr == null) emptyList() else (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LocalEngine.Attachment(
                mime = o.optString("mime", "text/plain"),
                base64 = o.optString("base64", ""),
                name = o.optString("name", "attachment"),
                text = o.optString("text", "")
            )
        }
    } catch (e: Exception) { emptyList() }
    if (message.isBlank() && atts.isEmpty()) {
        writeJson(out, 400, JSONObject().put("error", "message required"))
        return
    }
    val act = main ?: run {
        writeJson(out, 503, JSONObject().put("error", "MainActivity not alive"))
        return
    }
    // 并发互斥: CAS 原子抢占, 同一时刻仅一个 /v1/chat 连接占用 sink/回调
    if (!chatLock.compareAndSet(false, true)) {
        writeJson(out, 409, JSONObject().put("error", "已有其他调试客户端对话中, 请稍后再试"))
        return
    }
    if (act.aiBusy) {
        writeJson(out, 409, JSONObject().put("error", "AI 正忙, 稍后再试"))
        chatLock.set(false)
        return
    }

    // SSE 响应头
    val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\n" +
        "Cache-Control: no-cache\r\nConnection: close\r\n\r\n"
    out.write(head.toByteArray())
    out.flush()

    // P2 回归: 每轮注入前重置观测状态, 保证断言只读本轮数据(否则 cancelled/finish_note 会串轮)
    ChatProbe.onRoundStart()

    // 事件队列: MainActivity 回调(工作线程) -> SSE writer(本线程)
    val queue = LinkedBlockingQueue<Pair<String, String>>()  // (event, data)
    val sink: (String, String) -> Unit = { event, data -> queue.offer(event to data) }
    val oldSink = act.debugSseSink
    act.debugSseSink = sink

    val finished = AtomicBoolean(false)
    val accepted = AtomicBoolean(true)
    try {
        // 触发主链路(UI 线程), 完成后自行停止 TaskService
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val ok = act.submitDebugChat(message, atts) {
                queue.offer("_sys_done" to "")
            }
            if (!ok) {
                accepted.set(false)
                queue.offer("error" to "AI 正忙, 请求被拒绝")
                queue.offer("_sys_done" to "")
            }
        }
        var done = false
        var idle = 0
        while (!done) {
            val ev = queue.poll(5, TimeUnit.SECONDS)
            if (ev == null) {
                // 主链路未产生事件(理论不会), 防死循环: 连续 36 次空轮询(180s)视为异常
                // 延长阈值: ask_user 澄清弹窗会阻塞主链路等待使用者点选(最长120s), 30s 会误判超时
                idle++
                if (idle >= 36) {
                    queue.offer("error" to "调试链路超时")
                    queue.offer("_sys_done" to "")
                }
                continue
            }
            idle = 0
            val (event, data) = ev
            if (event == "_sys_done") { done = true; continue }
            out.write("event: $event\n".toByteArray())
            out.write("data: $data\n\n".toByteArray())
            out.flush()
            if (event == "error" || event == "done") done = true
        }
        finished.set(true)
    } catch (e: Exception) {
        Log.w("Nyral", "DebugServer chat SSE: ${e.message}")
    } finally {
        act.debugSseSink = oldSink
        // 仅"主链路未接受"时取消; 调试客户端断开(如 curl 超时)不取消——App 是独立主体,
        // 生成应继续跑完并入库, 否则中断整轮工具循环且 onDone 走取消分支不写库, UI 气泡全部丢失(2026-09-18)
        if (!accepted.get()) {
            try { LocalEngine.requestCancel() } catch (e: Exception) {}
        }
        try { out.flush() } catch (e: Exception) {}
        chatLock.set(false)
    }
}
