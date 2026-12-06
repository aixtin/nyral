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

internal const val HTTP_OK = 200
internal const val HTTP_500 = 500
internal const val PROBE_TIMEOUT_MS = 700L
internal const val NANOS_PER_MS = 1_000_000L

/** 空闲看门狗多久检查一次 */
internal const val WATCHDOG_PERIOD_MS = 60_000L
internal const val MS_PER_MINUTE = 60_000L

/**
 * 开发者调试服务: 本机内置轻量 HTTP 服务器(ServerSocket 手写, 无第三方依赖)。
 *
 * 端点:
 *  - POST /v1/chat   body {"message":"..."} 走完整 LocalEngine 链路(含工具循环), SSE 流式返回
 *  - GET  /v1/state   读 会话/记忆/工具/token 统计
 *  - GET  /v1/logs    拉运行日志(替代 adb logcat)
 *  - POST /v1/mem/search  body {"query":"..."} 测记忆检索
 *  - GET  /v1/screen  截当前 Activity 窗口 PNG(base64), 云端可"亲眼看到" UI
 *  - POST /v1/touch   body {"type":"tap","x":..,"y":..} / {"type":"swipe","x1":..,"y1":..,"x2":..,"y2":..,"duration":..} 模拟手势(含惯性 fling)
 *  - POST /v1/key     body {"action":"back"|"home"|"keycode","code":..} 模拟按键
 *  - POST /v1/input   body {"text":".."} 向当前焦点 EditText 追加文本
 *
 * 安全底线:
 *  - 默认关闭(设置开关), 非 debuggable 构建(release)直接拒绝启动
 *  - Token 鉴权: 仅请求头 X-Auth-Token（query 参数 token 已移除, 防日志泄露）
 *  - GET  /v1/file/read  path=<app私有filesDir或公共工作目录内绝对路径>  只读文件(base64, ≤5MB)(M4)
 *  - 默认仅绑定 127.0.0.1(本机/adb forward 可访问); 设置开启"局域网访问"后绑定 0.0.0.0
 */
object DebugServer {

    internal const val PREFS = "debug_server"
    internal const val K_ENABLED = "enabled"
    internal const val K_TOKEN = "token"
    internal const val K_PORT = "port"
    internal const val K_LAN = "lan"
    internal const val K_UNLOCKED = "unlocked"

    internal const val DEFAULT_PORT = 8765

    @Volatile internal var serverSocket: ServerSocket? = null
    internal val pool = Executors.newCachedThreadPool { r -> Thread(r, "debug-http").apply { isDaemon = true } }
    internal val running = AtomicBoolean(false)
    /** /v1/chat 并发互斥: 同一时刻仅允许一个客户端持有 SSE sink/回调, 防止 debugSseSink 单引用被并发覆盖导致串话/丢事件(2026-09-13 压测发现) */
    internal val chatLock = AtomicBoolean(false)
    internal val acceptThread = LinkedBlockingQueue<Thread>()

    @Volatile internal var app: Context? = null
    @Volatile internal var wakeLock: PowerManager.WakeLock? = null

    /** 最后一次 HTTP 请求的时刻 (elapsedRealtime)。看门狗据此判断该不该放掉黑屏保活锁 */
    internal val lastActivityAt = java.util.concurrent.atomic.AtomicLong(0L)

    /** 无请求超过这个时长就释放黑屏保活锁。服务与进程都不动, 只让 CPU 能睡 */
    internal const val IDLE_WAKELOCK_MS = 10 * 60 * 1000L
    @Volatile internal var main: MainActivity? = null

    // ================= 配置 =================
    internal fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = prefs(c).getBoolean(K_ENABLED, false)
    fun setEnabled(c: Context, v: Boolean) { prefs(c).edit().putBoolean(K_ENABLED, v).apply() }
    fun port(c: Context): Int = prefs(c).getInt(K_PORT, DEFAULT_PORT)
    fun setPort(c: Context, v: Int) { prefs(c).edit().putInt(K_PORT, v).apply() }
    fun lanEnabled(c: Context): Boolean = prefs(c).getBoolean(K_LAN, false)
    fun setLan(c: Context, v: Boolean) { prefs(c).edit().putBoolean(K_LAN, v).apply() }
    fun unlocked(c: Context): Boolean = prefs(c).getBoolean(K_UNLOCKED, false)
    fun setUnlocked(c: Context, v: Boolean) { prefs(c).edit().putBoolean(K_UNLOCKED, v).apply() }

    /** 隐藏调试服务（总开关）：关闭启用开关、停止服务并撤销设置页入口；需再次连点版本号 7 次才恢复 */
    fun hideDebug(c: Context) {
        setEnabled(c, false)
        setUnlocked(c, false)
        stop()
    }

    fun token(c: Context): String {
        val p = prefs(c)
        var t = p.getString(K_TOKEN, null)
        if (t.isNullOrBlank()) {
            // 加固(2026-10-31): 新签发 token 提到 96bit(UUID 去横线取 24 字符十六进制), 旧 token 保留(用户可在设置里重置换新)
            t = "droid-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)
            p.edit().putString(K_TOKEN, t).apply()
        }
        return t
    }

    fun resetToken(c: Context) {
        val t = "droid-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)
        prefs(c).edit().putString(K_TOKEN, t).apply()
    }

    fun statusText(c: Context): String {
        if (!isEnabled(c)) return "未开启"
        val s = if (running.get()) "运行中" else "未运行"
        return "$s · 端口 " + port(c) + (if (lanEnabled(c)) " · 局域网" else " · 仅本机")
    }

    // ================= 生命周期 =================
    fun init(activity: MainActivity) {
        main = activity
        app = activity.applicationContext
        val debuggable = (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) {
            Log.i("Nyral", "DebugServer: release 构建, 不启动")
            return
        }
        if (!isEnabled(activity)) return
        start(activity)
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
        releaseWakeLock("stop")
    }

    fun detach(activity: MainActivity) {
        if (main === activity) main = null
    }

    fun running(): Boolean = running.get()

    /** 拿黑屏保活锁。空闲 10 分钟后由看门狗释放, 之后第一个请求会把它重新拿回来 */
    internal fun acquireWakeLock(c: Context) {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nyral:debugserver")
            wl.setReferenceCounted(false)
            wl.acquire()
            wakeLock = wl
            Log.i("Nyral", "DebugServer: 已持有 PARTIAL_WAKE_LOCK(黑屏保活)")
        } catch (e: Exception) {
            Log.w("Nyral", "DebugServer: WakeLock 获取失败: ${e.message}")
        }
    }

    internal fun releaseWakeLock(reason: String) {
        val held = wakeLock?.isHeld == true
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w("Nyral", "DebugServer: WakeLock 释放异常: ${e.message}")
        }
        wakeLock = null
        if (held) Log.i("Nyral", "DebugServer: 释放 PARTIAL_WAKE_LOCK ($reason)")
    }

    /** 设置变更后重启服务(仅当已启用且当前进程为 debug 构建时) */
    fun restart(c: Context) {
        if (!isEnabled(c)) return
        if ((c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        stop()
        start(c.applicationContext)
    }

    internal fun start(c: Context) {
        if (running.get()) return
        val p = port(c)
        val lan = lanEnabled(c)
        try {
            val bindAddr = if (lan) null else InetAddress.getByName("127.0.0.1")
            val ss = if (bindAddr == null) ServerSocket(p) else ServerSocket(p, 50, bindAddr)
            serverSocket = ss
            running.set(true)
            // 黑屏保活(2026-10-07): PARTIAL_WAKE_LOCK 让屏幕熄灭时 CPU 保持活跃, DebugServer 黑屏可远程控制
            lastActivityAt.set(SystemClock.elapsedRealtime())
            acquireWakeLock(c)
            Log.i("Nyral", "DebugServer 启动: ${if (lan) "0.0.0.0" else "127.0.0.1"}:$p")
            if (lan) {
                // 安全审查加固(2026-10-03): 局域网模式醒目告警
                Log.w("Nyral", "DebugServer: 局域网模式已启用, 服务暴露于 0.0.0.0:$p, 同网段任意设备可访问; 仅应在可信网络下使用, 所有请求均需 X-Auth-Token 鉴权")
            }
            val t = Thread {
                while (running.get()) {
                    try {
                        val s = ss.accept()
                        pool.execute { handle(s, c.applicationContext) }
                    } catch (e: Exception) {
                        if (running.get()) Log.w("Nyral", "DebugServer accept: ${e.message}")
                    }
                }
            }
            t.name = "debug-accept"
            t.isDaemon = true
            t.start()
            startIdleWatchdog()
        } catch (e: Exception) {
            Log.e("Nyral", "DebugServer 启动失败: ${e.message}")
            running.set(false)
            try { serverSocket?.close() } catch (e2: Exception) {}
            serverSocket = null
        }
    }

    /**
     * 空闲看门狗(2026-12-05): 实测 App 常驻 250MB 且黑屏保活锁一直不放, 手机整夜温热。
     * 现在只做一件事 —— 无请求 10 分钟后放锁, 让 CPU 睡下去; 服务和进程都不停,
     * 有新请求时 handle() 会立刻把锁拿回来, 黑屏远程控制能力不丢。
     */
    private fun startIdleWatchdog() {
        val wd = Thread {
            while (running.get()) {
                try {
                    Thread.sleep(WATCHDOG_PERIOD_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                if (!running.get()) return@Thread
                val idle = SystemClock.elapsedRealtime() - lastActivityAt.get()
                if (idle > IDLE_WAKELOCK_MS && wakeLock != null) {
                    releaseWakeLock("空闲 " + idle / MS_PER_MINUTE + " 分钟")
                }
            }
        }
        wd.name = "debug-watchdog"
        wd.isDaemon = true
        wd.start()
    }

    fun mainActivity(): MainActivity? = main

    // ================= HTTP 处理 =================
}