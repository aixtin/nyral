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

/** 会话/模型/记忆状态快照; 同时供 MCP Server(phone_status) 复用 */
internal fun DebugServer.stateJson(c: Context): JSONObject {
    val o = JSONObject()
    try {
        val m = JSONObject()
        m.put("provider", ApiConfig.providerId())
        m.put("model", ApiConfig.model())
        m.put("chat_url", ApiConfig.chatUrl())
        m.put("api_key_set", ApiConfig.apiKey().isNotBlank())
        m.put("is_local", ApiConfig.isCurrentLocal())
        o.put("model", m)
    } catch (e: Exception) { o.put("model_error", e.message) }

    try {
        val db = MemoryDb(c)
        val mem = JSONObject()
        mem.put("count", db.count())
        mem.put("pending", db.pendingCount())
        db.loadSummary()?.let { mem.put("summary", it.take(300)) }
        o.put("memory", mem)
    } catch (e: Exception) { o.put("memory_error", e.message) }

    try {
        val tools = JSONArray()
        for (t in LocalEngine.toolList()) {
            tools.put(JSONObject().put("name", t.name).put("desc", t.desc))
        }
        o.put("tools", tools)
    } catch (e: Exception) { o.put("tools_error", e.message) }

    try {
        // 仅暴露连接元信息, 不泄露密码/私钥
        val sshArr = JSONArray()
        for (cfg in SshConfigStore.load(c)) {
            sshArr.put(JSONObject()
                .put("name", cfg.name)
                .put("host", cfg.host)
                .put("port", cfg.port)
                .put("user", cfg.user)
                .put("has_proxy", cfg.hasProxy))
        }
        o.put("ssh", sshArr)
    } catch (e: Exception) { o.put("ssh_error", e.message) }

    try {
        val s = TokenStore.stats(c)
        val tk = JSONObject()
        tk.put("total_prompt", s.totalPrompt)
        tk.put("total_completion", s.totalCompletion)
        tk.put("total", s.total)
        tk.put("count", s.count)
        tk.put("day_prompt", s.dayPrompt)
        tk.put("day_completion", s.dayCompletion)
        o.put("token", tk)
    } catch (e: Exception) { o.put("token_error", e.message) }

    try {
        val sess = JSONObject()
        val act = main
        if (act != null) {
            sess.put("current_session_id", act.currentSessionId)
            sess.put("current_session_title", act.currentSessionTitle)
            sess.put("ai_busy", act.aiBusy)
            sess.put("message_count", act.messages.size)
        } else {
            sess.put("error", "MainActivity not alive")
        }
        o.put("session", sess)
    } catch (e: Exception) { o.put("session_error", e.message) }

    o.put("server", JSONObject()
        .put("enabled", isEnabled(c))
        .put("running", running.get())
        .put("port", port(c))
        .put("lan", lanEnabled(c)))
    return o
}

/**
 * /v1/ui: UI 态快照(减少对截图/OCR 的依赖):
 *  - window: DA 前台态 + 当前前台 Activity 简单类名
 *  - permissions: 关键运行时权限/特殊权限快照
 */
internal fun DebugServer.uiJson(c: Context): JSONObject {
    val o = JSONObject()
    try {
        val win = JSONObject()
        val act = main
        if (act != null && !act.isFinishing && !act.isDestroyed) {
            win.put("da_in_foreground", true)
            win.put("activity", act.javaClass.simpleName)
        } else {
            win.put("da_in_foreground", false)
            win.put("activity", JSONObject.NULL)
            win.put("note", "MainActivity not alive")
        }
        o.put("window", win)
    } catch (e: Exception) { o.put("window_error", e.message) }

    try {
        val perms = JSONObject()
        perms.put("overlay", Settings.canDrawOverlays(c))
        // 2026-11-16: isExternalStorageManager 是 API 30 新增, minSdk 29 上直呼抛 NoSuchMethodError
        // (Error 系, 外层 catch(Exception) 拦不住)。加版本守卫, API<30 报 false。
        val allFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()
        perms.put("all_files", allFiles)
        perms.put("install_unknown", c.packageManager.canRequestPackageInstalls())
        perms.put("post_notifications", c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        perms.put("record_audio", c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        o.put("permissions", perms)
    } catch (e: Exception) { o.put("permissions_error", e.message) }
    try {
        val act = main
        if (act != null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var snap: JSONObject? = null
            var err: String? = null
            val posted = android.os.Handler(android.os.Looper.getMainLooper()).post {
                try { snap = act.uiLayoutSnapshot() } catch (e: Exception) { err = e.message } finally { latch.countDown() }
            }
            val got = posted && latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            val s = snap
            if (s != null) o.put("layout", s)
            else o.put("layout", JSONObject().put("error", err ?: (if (got) "null" else "main_thread_timeout")))
        } else {
            o.put("layout", JSONObject().put("error", "MainActivity not alive"))
        }
    } catch (e: Exception) { o.put("layout_error", e.message) }
    return o
}


/**
 * /v1/trace: 帧级布局轨迹(只读)。CSV 列序:
 * tMs, inputBarY, inputBarH, chatH, padB, panelH, panelOpen, imeTarget, imeShown
 * 判定口径: 切换过程中 inputBarY 应单调(面板↔键盘互斥, 输入框零位移), 出现回升即"掉底再顶回"。
 */
internal fun DebugServer.traceJson(): JSONObject {
    val o = JSONObject()
    val act = main ?: return o.put("error", "MainActivity not alive")
    val latch = java.util.concurrent.CountDownLatch(1)
    var lines: List<String>? = null
    var on = false
    val posted = android.os.Handler(android.os.Looper.getMainLooper()).post {
        try {
            on = act.uiTraceOn
            lines = act.uiTraceDump()
        } catch (e: Exception) {
        } finally { latch.countDown() }
    }
    val got = posted && latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
    if (!got) return o.put("error", "main_thread_timeout")
    val arr = org.json.JSONArray()
    lines?.forEach { arr.put(it) }
    o.put("on", on)
    o.put("count", arr.length())
    o.put("cols", "tMs,inputBarY,inputBarH,chatH,padB,panelH,panelOpen,imeTarget,imeShown")
    o.put("frames", arr)
    return o
}

/** /v1/trace POST {"on":true} 开关探针(开启即清空历史轨迹) */
internal fun DebugServer.traceSet(out: java.io.OutputStream, body: String) {
    val act = main
    if (act == null) { writeJson(out, 200, JSONObject().put("error", "MainActivity not alive"), false); return }
    val on = try { JSONObject(body).optBoolean("on", false) } catch (e: Exception) { false }
    val latch = java.util.concurrent.CountDownLatch(1)
    val posted = android.os.Handler(android.os.Looper.getMainLooper()).post {
        try { act.uiTraceSet(on) } catch (e: Exception) {
        } finally { latch.countDown() }
    }
    val got = posted && latch.await(600, java.util.concurrent.TimeUnit.MILLISECONDS)
    writeJson(out, 200, JSONObject().put("on", on).put("ok", got), false)
}

/**
 * /v1/chatstate: P2 真机回归观测口(只读)。
 * 主线程活性探针自带 700ms 超时且由 HTTP 线程独立应答, 主线程卡死时本接口仍能返回
 * main_stuck=true —— 这是区分"UI 卡死"与"进程崩溃"的可靠信号(自绘气泡文本 uiautomator 抓不到)。
 */
internal fun DebugServer.chatStateJson(c: Context): JSONObject {
    val o = JSONObject()
    o.put("ts", System.currentTimeMillis())
    o.put("pid", android.os.Process.myPid())
    val latched = java.util.concurrent.CountDownLatch(1)
    val t0 = System.nanoTime()
    try {
        android.os.Handler(android.os.Looper.getMainLooper()).post { latched.countDown() }
    } catch (e: Exception) {
        o.put("probe_post_error", e.message)
    }
    val alive = try {
        latched.await(PROBE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    } catch (e: Exception) { false }
    o.put("main_alive", alive)
    o.put("main_post_ms", (System.nanoTime() - t0) / NANOS_PER_MS)
    o.put("main_stuck", !alive)
    try { o.put("probe", ChatProbe.snapshot()) } catch (e: Exception) { o.put("probe_error", e.message) }
    try {
        val act = main
        if (act == null) {
            o.put("activity", JSONObject.NULL)
        } else {
            val lastText = lastAssistantText(act)
            val list = act.messages
            o.put("activity", JSONObject()
                .put("ai_busy", act.aiBusy)
                .put("session_id", act.currentSessionId)
                .put("message_count", list.size)
                .put("last_assistant_text", lastText))
        }
    } catch (e: Exception) { o.put("activity_error", e.message) }
    try {
        val files = java.io.File(c.filesDir, "crash").listFiles() ?: emptyArray()
        o.put("crash_files", files.count { it.name.startsWith("crash_") })
        o.put("anr_files", files.count { it.name.startsWith("anr_") })
    } catch (e: Exception) { o.put("crash_error", e.message) }
    return o
}

/** 最后一条 assistant 正文（观测口用；抽函数削掉多层嵌套） */
internal fun DebugServer.lastAssistantText(act: io.github.aixtin.nyral.MainActivity): String {
    val list = act.messages
    for (i in list.indices.reversed()) {
        if (list[i].role == "assistant") return list[i].content
    }
    return ""
}
