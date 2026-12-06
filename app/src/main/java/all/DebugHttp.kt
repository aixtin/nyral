package io.github.aixtin.nyral

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun DebugServer.handle(s: Socket, c: Context) {
    try {
        lastActivityAt.set(SystemClock.elapsedRealtime())
        acquireWakeLock(c)
        s.soTimeout = 180_000
        // 安全审查加固(2026-10-03): 非本机来源连接打醒目告警(局域网模式暴露提示, 请求仍需 X-Auth-Token 鉴权)
        val peer = s.remoteSocketAddress?.toString() ?: "?"
        if (!peer.startsWith("/127.0.0.1") && !peer.startsWith("/::1") && peer != "?") {
            Log.w("Nyral", "DebugServer: 收到非本机连接 ${peer}; 若未启用局域网模式请检查网络暴露面, 所有请求均需 X-Auth-Token 鉴权")
        }
        val input = s.getInputStream()
        val out = s.getOutputStream()
        val readLine = fun(): String? {
            // 按字节读一行(到 \n), 兼容 \r\n, 返回去掉行尾换行的字符串
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                if (b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }

        // keep-alive(吞吐优化): 仅 GET 普通端点复用连接(降 TCP 握手/线程创建开销); POST/SSE 处理完关闭
        // 单连接请求数上限 200, 防长连接泄漏
        var keepAlive = true
        var reqs = 0
        while (keepAlive && reqs < 200) {
            reqs++
            val reqLine = readLine() ?: break
            if (reqLine.isBlank()) break
            val parts = reqLine.split(" ")
            if (parts.size < 2) break
            val method = parts[0].uppercase()
            var path = parts[1]
            val qIdx = path.indexOf('?')
            var query = ""
            if (qIdx >= 0) { query = path.substring(qIdx + 1); path = path.substring(0, qIdx) }

            // headers
            var contentLength = 0L
            var authToken: String? = null
            var clientKeepAlive = false
            while (true) {
                val line = readLine() ?: break
                if (line.isBlank()) break
                val ci = line.indexOf(':')
                if (ci > 0) {
                    val k = line.substring(0, ci).trim().lowercase()
                    val v = line.substring(ci + 1).trim()
                    // 2026-10-31: Long 解析 —— Int 溢出时 >2GB 的声明值变 0, 绕过 413 上限
                    if (k == "content-length") {
                        contentLength = v.toLongOrNull() ?: 0L
                        // fix(2026-11-16): 这里原先直接 writeJson(413)+break, 而下面的统一闸门还会再写一次,
                        // 同一 socket 上出现两个响应体(keep-alive 客户端会串包)。只跳出 header 循环,
                        // 由鉴权后那道统一 413 闸门负责回包(且不与 401 抢着写)。
                        if (contentLength > 32L * 1024 * 1024) break
                    }
                    if (k == "x-auth-token") authToken = v
                    // 兼容 MCP 客户端惯例的 Authorization: Bearer <token>, 与 X-Auth-Token 等价
                    if (k == "authorization" && v.startsWith("Bearer ", ignoreCase = true)) authToken = v.substring(7).trim()
                    if (k == "connection") clientKeepAlive = v.equals("keep-alive", ignoreCase = true)
                }
            }
            // 安全修复(2026-10-31): 鉴权提前到读 body 之前, 防未认证请求按超长 Content-Length 先吃内存;
            // body 上限 32MB, 超限直接 413(够容纳 base64 图片附件, 堵死 2GB 级 OOM)
            val expect = token(c)
            val got = authToken
            val authOk = got != null && MessageDigest.isEqual(got.toByteArray(Charsets.UTF_8), expect.toByteArray(Charsets.UTF_8))
            if (!authOk) {
                // 失败小延迟: 拖慢同机暴力枚举(非常量时间比较已换 MessageDigest.isEqual)
                try { Thread.sleep(300) } catch (_: InterruptedException) {}
                writeJson(out, 401, JSONObject().put("error", "unauthorized"), false)
                break
            }
            val maxBodyBytes = 32L * 1024 * 1024
            if (contentLength > maxBodyBytes) {
                writeJson(out, 413, JSONObject().put("error", "body too large"), false)
                break
            }
            val body = if (contentLength > 0) {
                // Content-Length 是字节数, 必须按字节读满, UTF-8 中文(3字节/字)不能按字符数读
                val len = contentLength.toInt()
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = input.read(buf, read, len - read)
                    if (n < 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else ""

            // 本请求是否可复用连接: GET 普通端点且客户端声明 keep-alive
            val reuse = method == "GET" && clientKeepAlive

            when {
                method == "GET" && path == "/v1/state" -> writeJson(out, 200, stateJson(c), reuse)
                method == "GET" && path == "/v1/ui" -> writeJson(out, 200, uiJson(c), reuse)
                method == "GET" && path == "/v1/logs" -> writeJson(out, 200, logsJson(query), reuse)
                // 帧级布局轨迹(fix 11-21): 切换瞬态的逐帧证据, 用于机器判定"掉底/闪烁"
                method == "GET" && path == "/v1/trace" -> writeJson(out, 200, traceJson(), reuse)
                method == "POST" && path == "/v1/trace" -> traceSet(out, body)
                method == "POST" && path == "/v1/mem/search" -> memSearch(c, out, body)
                method == "POST" && path == "/v1/chat" -> { chat(c, out, body); keepAlive = false }
                // 2026-10-31: 调试侧停止入口(方案B 现场保留验证用)
                // 与 UI 停止按钮同一入口 requestCancel: 置 cancelRequested + 断活跃连接 + 进程组刹车
                method == "POST" && path == "/v1/cancel" -> {
                    LocalEngine.requestCancel()
                    writeJson(out, 200, JSONObject().put("cancelled", true), reuse)
                }
                method == "GET" && path == "/v1/screen" -> writeJson(out, 200, screenJson(c), reuse)
                method == "POST" && path == "/v1/touch" -> touch(c, out, body)
                method == "POST" && path == "/v1/key" -> key(c, out, body)
                method == "POST" && path == "/v1/input" -> inputText(c, out, body)
                method == "GET" && path == "/v1/ping" -> writeJson(out, 200, JSONObject().put("pong", true).put("time", System.currentTimeMillis()), reuse)
                // 2026-11-07 P2 真机回归: 只读观测口 + provider 切换开关
                method == "GET" && path == "/v1/chatstate" -> writeJson(out, 200, chatStateJson(c), reuse)
                method == "POST" && path == "/v1/provider/mock" -> { mockProvider(c, out, body); keepAlive = false }
                // 2026-11-15 回归: 临时下调上游存活探测阈值, 让"只发心跳不返内容"能在秒级收敛,
                // 不必真等 90s/120s; 仅调试口可调, 进程重启恢复默认
                method == "POST" && path == "/v1/timeouts" -> { timeouts(out, body); keepAlive = false }
                // 手机端 MCP Server(只读): 桌面 MCP 客户端反向调用手机能力
                method == "POST" && path == McpServer.PATH -> {
                    val resp = McpServer.handle(c, body)
                    // 通知类消息无响应体, 回 202 满足 2xx 语义
                    if (resp != null) writeJson(out, 200, resp, false)
                    else writeJson(out, 202, JSONObject().put("accepted", true), false)
                    keepAlive = false
                }
                method == "GET" && path == McpServer.PATH -> writeJson(out, 200, JSONObject()
                    .put("server", "nyral-phone").put("transport", "http-jsonrpc")
                    .put("protocol", "2025-06-18").put("tools", 3), reuse)
                // 浏览器页调试(完整闭环: 状态快照 / open / close / status / think / scan / highlight / click / type)
                method == "GET" && path == "/v1/browser" -> writeJson(out, 200, browserJson(), reuse)
                method == "POST" && path == "/v1/browser/open" -> browserOpen(out, body)
                method == "POST" && path == "/v1/browser/close" -> browserCmd(out, body) { p, _ -> p.close() }
                method == "POST" && path == "/v1/browser/status" -> browserCmd(out, body) { p, s -> p.setStatus(s) }
                method == "POST" && path == "/v1/browser/think" -> browserCmd(out, body) { p, s -> p.setThink(s) }
                method == "POST" && path == "/v1/browser/scan" -> browserScan(out)
                method == "POST" && path == "/v1/browser/highlight" -> browserHighlight(out, body)
                method == "POST" && path == "/v1/browser/highlight/xy" -> browserHighlightXY(out, body)
                method == "POST" && path == "/v1/browser/click" -> browserClick(out, body)
                method == "POST" && path == "/v1/browser/type" -> browserType(out, body)
                method == "POST" && path == "/v1/browser/scroll" -> browserScroll(out, body)
                method == "POST" && path == "/v1/browser/eval" -> browserEval(c, out, body)
                method == "POST" && path == "/v1/browser/text" -> browserText(out)
                method == "POST" && path == "/v1/app/scan" -> appScan(out)
                method == "POST" && path == "/v1/app/click" -> appClick(out, body)
                method == "POST" && path == "/v1/app/type" -> appType(out, body)
                method == "POST" && path == "/v1/app/back" -> appBack(out)
                method == "POST" && path == "/v1/app/home" -> appHome(out)
                method == "POST" && path == "/v1/app/launch" -> appLaunch(out, body)
                method == "POST" && path == "/v1/app/installed" -> appInstalled(out)
                method == "POST" && path == "/v1/app/tap" -> appTap(out, body)
                method == "GET" && path == "/v1/app/screenshot" -> appScreenshot(out)
                method == "POST" && path == "/v1/js/run" -> jsRun(c, out, body)
                method == "POST" && path == "/v1/sh/run" -> shRun(c, out, body)
                method == "GET" && path == "/v1/status" -> writeJson(out, 200, statusJson(c))
                method == "GET" && path == "/v1/file/read" -> writeJson(out, 200, fileRead(c, query), reuse)
                else -> {
                    writeJson(out, 404, JSONObject().put("error", "not found"), false)
                    keepAlive = false
                }
            }
            if (!reuse) keepAlive = false
        }
    } catch (e: Exception) {
        Log.w("Nyral", "DebugServer handle: ${e.message}")
    } finally {
        try { s.close() } catch (e: Exception) {}
    }
}

/** M4: 只读文件端点(白名单: app filesDir 私有目录或公共工作目录), base64 返回, 上限 5MB */
internal fun DebugServer.fileRead(c: Context, query: String): JSONObject {
    val p = queryParam(query, "path") ?: return JSONObject().put("error", "path required")
    // N1(2026-10-03): canonicalPath 规范化后再校验, 防 filesDir/../ 穿越
    val private = try { File(c.filesDir, "").canonicalPath } catch (e: Exception) { File(c.filesDir, "").absolutePath }
    val work = try { File(WorkDir.displayPath).canonicalPath } catch (e: Exception) { WorkDir.displayPath.trimEnd('/') }
    val abs = try { File(p).canonicalPath } catch (e: Exception) { File(p).absolutePath }
    val inPrivate = abs == private || abs.startsWith(private + File.separator)
    val inWork = abs == work || abs.startsWith(work + File.separator)
    if (!inPrivate && !inWork) return JSONObject().put("error", "path not allowed")
    val f = File(abs)
    if (!f.isFile) return JSONObject().put("error", "not a file")
    if (f.length() > 5L * 1024 * 1024) return JSONObject().put("error", "too large")
    return try {
        val bytes = f.readBytes()
        JSONObject().put("ok", true).put("name", f.name).put("size", bytes.size)
            .put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
    } catch (e: Exception) { JSONObject().put("error", e.message ?: "read failed") }
}

internal fun DebugServer.queryParam(query: String, key: String): String? {
    return query.split("&").mapNotNull { kv ->
        val i = kv.indexOf('=')
        if (i > 0 && kv.substring(0, i) == key) kv.substring(i + 1) else null
    }.firstOrNull()
}

internal fun DebugServer.writeJson(out: OutputStream, code: Int, obj: JSONObject, keepAlive: Boolean = false) {
    val bytes = obj.toString().toByteArray()
    val conn = if (keepAlive) "keep-alive" else "close"
    val head = "HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
        "Content-Length: ${bytes.size}\r\nConnection: $conn\r\n\r\n"
    out.write(head.toByteArray())
    out.write(bytes)
    out.flush()
}

// ================= /v1/state =================
