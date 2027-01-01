package io.github.aixtin.nyral

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.util.Log as SysLog
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.chat.saveState
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.versionCode
import io.github.aixtin.nyral.debug.versionName
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.MS_PER_SEC

/**
 * 全局诊断日志(2026-12-12)。
 *
 * 背景: 使用者反馈"卡住"时需要切到别的 App 说明情况, 而切走那一刻现场就变了, 无法保留。
 * 因此需要一份**事后可查**的证据: 全量、常驻、落盘、不依赖 adb 是否连着。
 *
 * 做法(框架级, 不是逐功能埋点):
 * 1. 源码里所有 `Log.x(...)` 统一改走本对象(各文件 import 为 `Diag as Log`, 调用点不动),
 *    本对象照常转给系统 logcat(Magisk 模块 / Android Studio 不受影响), 同时追加写入自己的文件。
 *    以后新增代码只要继续用 Log.x, 就自动留证, 不用再补埋点。
 * 2. 额外自抓本进程 logcat(第三方库 / AndroidRuntime 原生行), 尽力而为, 拿不到自动降级。
 * 3. 框架钩子: Activity 生命周期 / 配置变更 / 内存回收 / 未捕获异常 / 5s 心跳(堆、线程、页面),
 *    全部自动产日志, 不需要业务代码配合。
 * 4. 异步写盘(单线程队列) + 按 tag 每秒限流(超出只记一行"另有 N 行"), 不拖慢主线程。
 *
 * 文件位置(取第一个可写):
 *   /sdcard/Nyral/logs/app/           已授予"所有文件访问权限"时 —— adb pull / 文件管理器都方便
 *   Android/data/<pkg>/files/diag/    外部私有目录
 *   /data/data/<pkg>/files/diag/      内部私有目录(兜底)
 * 每处两个文件: diag.log(本 App 全部日志) + logcat.log(自抓原始 logcat), 各 6MB×4 轮转。
 */
// 函数多是刻意的: 对外要镜像 android.util.Log 的全部重载, 业务文件才能零改动平移
@Suppress("TooManyFunctions")
object Diag {

    /** 诊断日志自身 tag(自抓 logcat 时用它去重, 避免同一行落两遍) */
    const val TAG = "NyralDiag"

    private const val MB = 1024L * 1024L
    private const val MAX_FILE_BYTES = 6L * MB
    private const val KEEP_ROTATED = 4
    private const val QUEUE_CAP = 8192

    /**
     * 单 tag 每秒最多落盘行数; 超出的合并成一行"另有 N 行"。
     * 阈值只用来挡"失控循环"(如 holder 孤儿空转两小时几千次), 不挡正常爆发:
     * SSE 逐包日志一秒一百多行是常态, 限太低会把真正的排障证据丢掉(2026-12-12 实测丢 78 行/s)。
     */
    private const val RATE_PER_SEC = 400

    /** 单条消息最大字符数(超长截断, 防止把整段正文写进磁盘) */
    private const val MAX_MSG_CHARS = 6000

    /** 内存中保留的尾部行数, 供崩溃报告 "recent log" 使用 */
    private const val RING = 400

    private const val MS_PER_SEC = 1000L
    private const val LINE_PREFIX_CAP = 48
    private const val WRITE_BATCH = 128
    private const val WRITER_RETRY_MS = 200L
    private const val HEARTBEAT_MS = 5000L
    private const val LOGCAT_FLUSH_LINES = 64
    private const val BUFFER_BYTES = 32 * 1024

    private data class Rec(val msg: String, val raw: Raw? = null)
    private data class Raw(val ts: Long, val priority: Int, val tag: String, val thread: String, val body: String)

    @Volatile private var app: Application? = null
    @Volatile private var dir: File? = null
    @Volatile private var enabled = true
    @Volatile private var installed = false

    private val started = AtomicBoolean(false)
    private val flushing = AtomicBoolean(false)

    private val queue = ArrayBlockingQueue<Rec>(QUEUE_CAP)
    private val writeLock = Any()
    private var sink: RotatingSink? = null

    private val ring = ArrayDeque<String>()
    private val ringLock = Any()

    /** tag -> [当前秒, 本秒已写, 本秒被省略] */
    private val budgets = HashMap<String, LongArray>()

    @Volatile private var lastActivity: WeakReference<Activity>? = null

    private val tsFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    // ---------------------------------------------------------------- 对外 API
    // 与 android.util.Log 签名一致, 便于全仓库把 Log 直接换成 Diag。

    fun v(tag: String, msg: String): Int = log(SysLog.VERBOSE, tag, msg, null)
    fun v(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.VERBOSE, tag, msg, tr)
    fun d(tag: String, msg: String): Int = log(SysLog.DEBUG, tag, msg, null)
    fun d(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.DEBUG, tag, msg, tr)
    fun i(tag: String, msg: String): Int = log(SysLog.INFO, tag, msg, null)
    fun i(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.INFO, tag, msg, tr)
    fun w(tag: String, msg: String): Int = log(SysLog.WARN, tag, msg, null)
    fun w(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.WARN, tag, msg, tr)
    fun e(tag: String, msg: String): Int = log(SysLog.ERROR, tag, msg, null)
    fun e(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.ERROR, tag, msg, tr)
    fun wtf(tag: String, msg: String): Int = log(SysLog.ASSERT, tag, msg, null)
    fun wtf(tag: String, msg: String, tr: Throwable?): Int = log(SysLog.ASSERT, tag, msg, tr)
    fun wtf(tag: String, tr: Throwable?): Int = log(SysLog.ASSERT, tag, "", tr)

    fun println(priority: Int, tag: String, msg: String): Int = log(priority, tag, msg, null)

    fun isLoggable(tag: String, level: Int): Boolean = SysLog.isLoggable(tag, level)

    fun getStackTraceString(t: Throwable?): String = SysLog.getStackTraceString(t)

    /** 日志落盘目录(诊断页展示用); 未初始化时为 null */
    fun logDir(): String? = dir?.absolutePath

    fun isEnabled(): Boolean = enabled

    fun setEnabled(on: Boolean) {
        enabled = on
        app?.getSharedPreferences("diag", Context.MODE_PRIVATE)?.edit()?.putBoolean("enabled", on)?.apply()
        if (on) i(TAG, "诊断日志已开启") else SysLog.i(TAG, "诊断日志已关闭(仅写系统 logcat)")
    }

    // ---------------------------------------------------------------- 初始化

    /** 在 Application.onCreate 最早期调用一次; 重复调用无副作用 */
    fun install(application: Application) {
        if (installed) return
        installed = true
        app = application
        enabled = try {
            application.getSharedPreferences("diag", Context.MODE_PRIVATE).getBoolean("enabled", true)
        } catch (_: Throwable) {
            true
        }
        val d = resolveDir(application)
        dir = d
        sink = RotatingSink(File(d, "diag.log"), MAX_FILE_BYTES, KEEP_ROTATED)
        if (started.compareAndSet(false, true)) {
            Thread(::writerLoop, "nyral-diag-writer").apply { isDaemon = true }.start()
        }
        writeHeader(application, d)
        try { application.registerActivityLifecycleCallbacks(lifecycle) } catch (_: Throwable) {}
        try { application.registerComponentCallbacks(components) } catch (_: Throwable) {}
        installUncaught()
        Thread(::heartbeatLoop, "nyral-diag-heartbeat").apply { isDaemon = true }.start()
        Thread(::captureSelfLogcat, "nyral-diag-logcat").apply { isDaemon = true }.start()
    }

    private fun writeHeader(context: Context, d: File) {
        val sb = StringBuilder()
        sb.append("==== 会话开始 ").append(stamp(System.currentTimeMillis())).append(" ====\n")
        sb.append("app: ").append(versionNameOf(context)).append('\n')
        sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" / Android ").append(Build.VERSION.RELEASE)
            .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("pid: ").append(Process.myPid()).append(" / 进程: ").append(processName()).append('\n')
        sb.append("dir: ").append(d.absolutePath).append('\n')
        sb.append("enabled: ").append(enabled).append('\n')
        sb.append("外部存储管理权限: ")
            .append(runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)).append('\n')
        queue.offer(Rec(sb.toString()))
    }

    // ---------------------------------------------------------------- 写盘

    private fun log(priority: Int, tag: String, msg: String, tr: Throwable?): Int {
        val ret = when (priority) {
            SysLog.VERBOSE -> SysLog.v(tag, msg, tr)
            SysLog.DEBUG -> SysLog.d(tag, msg, tr)
            SysLog.INFO -> SysLog.i(tag, msg, tr)
            SysLog.WARN -> SysLog.w(tag, msg, tr)
            SysLog.ERROR -> SysLog.e(tag, msg, tr)
            else -> SysLog.println(priority, tag, msg)
        }
        if (!enabled) return ret
        try {
            // ANR 修(2026-12-27): 主线程只入队, 格式化/限流/ring/堆栈展开
            // 全挪写盘线程; 欢迎语等启动期密集日志不再同步堵主线程。
            val body = if (tr == null) msg else msg + '\n' + SysLog.getStackTraceString(tr)
            val rec = Rec("", Raw(System.currentTimeMillis(), priority, tag,
                Thread.currentThread().name, body))
            if (!queue.offer(rec)) { queue.poll(); queue.offer(rec) }
        } catch (_: Throwable) {
            // 诊断日志自身绝不影响业务
        }
        return ret
    }

    /** 写盘线程内展开原始记录: 限流/截断/格式化/ring 都不在调用方线程干 */
    private fun record(raw: Raw): String? {
        val priority = raw.priority; val tag = raw.tag; val msg = raw.body
        val now = raw.ts
        if (!allow(tag, now)) return null
        val body = if (msg.length > MAX_MSG_CHARS) {
            msg.substring(0, MAX_MSG_CHARS) + "…(截断 ${msg.length - MAX_MSG_CHARS} 字)"
        } else {
            msg
        }
        val line = lineOf(now, levelOf(priority), tag, raw.thread, body)
        keepInRing(line)
        return line
    }

    private fun allow(tag: String, now: Long): Boolean {
        val sec = now / MS_PER_SEC
        synchronized(budgets) {
            val st = budgets.getOrPut(tag) { longArrayOf(0, 0, 0) }
            if (st[0] != sec) {
                val dropped = st[2]
                st[0] = sec
                st[1] = 0
                st[2] = 0
                if (dropped > 0) {
                    queue.offer(
                        Rec(lineOf(now, 'W', tag, "diag", "…上一秒该 tag 另有 $dropped 行未落盘(限流 $RATE_PER_SEC/s)"))
                    )
                }
            }
            if (st[1] >= RATE_PER_SEC) {
                st[2]++
                return false
            }
            st[1]++
        }
        return true
    }

    private fun levelOf(priority: Int): Char = when (priority) {
        SysLog.VERBOSE -> 'V'
        SysLog.DEBUG -> 'D'
        SysLog.INFO -> 'I'
        SysLog.WARN -> 'W'
        SysLog.ERROR -> 'E'
        else -> 'A'
    }

    private fun lineOf(ts: Long, level: Char, tag: String, thread: String, msg: String): String {
        val t = tsFormat.get()?.format(Date(ts)) ?: ""
        val sb = StringBuilder(msg.length + LINE_PREFIX_CAP)
        sb.append(t).append(' ').append(level).append(' ').append(tag)
        if (thread.isNotEmpty()) sb.append(" [").append(thread).append(']')
        sb.append(' ').append(msg)
        if (!msg.endsWith('\n')) sb.append('\n')
        return sb.toString()
    }

    private fun writerLoop() {
        var running = true
        while (running) {
            running = try {
                drainBatch()
                true
            } catch (_: InterruptedException) {
                false
            } catch (_: Throwable) {
                sleepQuietly(WRITER_RETRY_MS)
            }
        }
    }

    private fun drainBatch() {
        val first = queue.take()
        synchronized(writeLock) {
            val s = sink ?: return
            first.raw?.let { record(it) }?.let { s.write(it) } ?: s.write(first.msg)
            var n = 1
            while (n < WRITE_BATCH) {
                val next = queue.poll() ?: break
                next.raw?.let { record(it) }?.let { s.write(it) } ?: s.write(next.msg)
                n++
            }
            s.flush()
        }
    }

    private fun sleepQuietly(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (_: InterruptedException) {
        false
    }

    private fun keepInRing(line: String) {
        synchronized(ringLock) {
            ring.addLast(line)
            while (ring.size > RING) ring.removeFirst()
        }
    }

    /** 内存里最后 max 行(崩溃报告用) */
    fun tail(max: Int): String = synchronized(ringLock) { ring.takeLast(max).joinToString("") }

    /** 崩溃/异常时同步把队列写空(进程随时会被杀, 不能等异步线程) */
    fun flushSync() {
        if (!enabled) return
        if (!flushing.compareAndSet(false, true)) return
        try {
            drainSync()
        } catch (_: Throwable) {
        } finally {
            flushing.set(false)
        }
    }

    private fun drainSync() {
        synchronized(writeLock) {
            val s = sink ?: return
            var n = 0
            while (n < QUEUE_CAP) {
                val rec = queue.poll() ?: break
                rec.raw?.let { record(it) }?.let { s.write(it) } ?: s.write(rec.msg)
                n++
            }
            s.flush()
            s.close()
        }
    }

    // ---------------------------------------------------------------- 框架钩子

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            i(TAG, "lifecycle create ${name(activity)} " +
                (if (savedInstanceState == null) "fresh" else "restore(keys=${savedInstanceState.size()})"))
        }

        override fun onActivityStarted(activity: Activity) {
            i(TAG, "lifecycle start ${name(activity)}")
        }

        override fun onActivityResumed(activity: Activity) {
            lastActivity = WeakReference(activity)
            i(TAG, "lifecycle resume ${name(activity)}")
            snapshotWindow(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            i(TAG, "lifecycle pause ${name(activity)}")
        }

        override fun onActivityStopped(activity: Activity) {
            i(TAG, "lifecycle stop ${name(activity)}")
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
            i(TAG, "lifecycle saveState ${name(activity)} keys=${outState.keySet().size}")
        }

        override fun onActivityDestroyed(activity: Activity) {
            i(TAG, "lifecycle destroy ${name(activity)} finishing=${activity.isFinishing}")
        }
    }

    private val components = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) {
            i(TAG, "config changed: ${configurationText(newConfig)}")
        }

        override fun onLowMemory() {
            w(TAG, "onLowMemory ${memoryText()}")
        }

        override fun onTrimMemory(level: Int) {
            w(TAG, "onTrimMemory level=$level(${trimName(level)}) ${memoryText()}")
        }
    }

    private fun installUncaught() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val now = System.currentTimeMillis()
                queue.offer(Rec(lineOf(now, 'E', "FATAL", t?.name ?: "?",
                    "未捕获异常 ${e.javaClass.name}: ${e.message} ${memoryText()}\n" + SysLog.getStackTraceString(e))))
            } catch (_: Throwable) {
            }
            flushSync()
            prev?.uncaughtException(t, e)
        }
    }

    /**
     * 5s 心跳: 堆 / 线程数 / 当前页面。使用者"卡住"后回看时, 即便没有任何报错,
     * 也能确认卡住期间进程是否还活着、内存是否异常、页面有没有被切走。
     */
    private fun heartbeatLoop() {
        var lastPage = ""
        while (true) {
            if (!sleepQuietly(HEARTBEAT_MS)) return
            try {
                if (!enabled) continue
                val page = lastActivity?.get()?.let { name(it) } ?: ""
                if (page != lastPage) {
                    i(TAG, "前台页面: ${page.ifEmpty { "-" }}")
                    lastPage = page
                }
                d(TAG, "heartbeat ${memoryText()} threads=${Thread.activeCount()} page=${page.ifEmpty { "-" }}")
            } catch (_: Throwable) {
            }
        }
    }

    /** 只读快照: 当前页面窗口尺寸/位置, 出事时能判断"界面到底还在不在" */
    private fun snapshotWindow(activity: Activity) {
        try {
            val decor = activity.window?.decorView ?: return
            decor.post {
                try {
                    val loc = IntArray(2)
                    decor.getLocationOnScreen(loc)
                    i(TAG, "window ${name(activity)} decor=${decor.width}x${decor.height} " +
                        "at(${loc[0]},${loc[1]}) focus=${decor.findFocus()?.javaClass?.simpleName ?: "-"}")
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * 自抓本进程 logcat: 补上第三方库 / 系统打印的行(崩溃栈、OkHttp、WebView 等)。
     * 无 READ_LOGS 时系统通常只放行本 uid 的日志, 能拿到算额外收益; 拿不到自动降级并留一行说明。
     */
    private fun captureSelfLogcat() {
        val base = dir ?: return
        try {
            runLogcatPipe(base)
        } catch (expected: Exception) {
            i(TAG, "自抓 logcat 启动失败: ${expected.javaClass.simpleName}: ${expected.message}")
        }
    }

    private fun runLogcatPipe(base: File) {
        val proc = ProcessBuilder("/system/bin/logcat", "-v", "threadtime", "--pid=${Process.myPid()}")
            .redirectErrorStream(true)
            .start()
        try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                val out = RotatingSink(File(base, "logcat.log"), MAX_FILE_BYTES, KEEP_ROTATED)
                pumpLogcat(reader, out)
                out.close()
            }
        } finally {
            try { proc.destroy() } catch (_: Throwable) {}
        }
    }

    private fun pumpLogcat(reader: BufferedReader, out: RotatingSink) {
        var checked = false
        var pending = 0
        while (true) {
            val line = reader.readLine() ?: return
            if (!checked) {
                checked = true
                if (isLogcatDenied(line)) {
                    i(TAG, "自抓 logcat 不可用: $line")
                    return
                }
            }
            if (line.contains(TAG)) continue  // 本对象的行已写入 diag.log, 避免重复
            out.write(line + "\n")
            if (++pending >= LOGCAT_FLUSH_LINES) {
                out.flush()
                pending = 0
            }
        }
    }

    private fun isLogcatDenied(line: String): Boolean =
        line.contains("Permission denied") || line.contains("Unable") || line.contains("invalid option")

    // ---------------------------------------------------------------- 工具

    private fun resolveDir(context: Context): File {
        val candidates = ArrayList<File>()
        // 已授予"所有文件访问权限"时直接写公共目录: adb pull 最省事, 使用者自己也能用文件管理器取
        if (runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)) {
            candidates.add(File("/sdcard/Nyral/logs/app"))
        }
        context.getExternalFilesDir("diag")?.let { candidates.add(it) }
        candidates.add(File(context.filesDir, "diag"))
        for (d in candidates) {
            if (isWritableDir(d)) return d
        }
        return File(context.filesDir, "diag").apply { mkdirs() }
    }

    private fun isWritableDir(d: File): Boolean = try {
        if (!d.exists() && !d.mkdirs()) {
            false
        } else {
            val probe = File(d, ".probe")
            probe.writeText("ok")
            probe.delete()
            true
        }
    } catch (_: Throwable) {
        false
    }

    private fun name(a: Activity): String = a.javaClass.simpleName

    private fun versionNameOf(context: Context): String = try {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            p.longVersionCode
        } else {
            @Suppress("DEPRECATION") p.versionCode.toLong()
        }
        "${p.versionName} (vc $vc)"
    } catch (_: Throwable) {
        "?"
    }

    private fun processName(): String = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName() else "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun memoryText(): String {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / MB
        val max = rt.maxMemory() / MB
        return "heap=${used}M/${max}M"
    }

    private fun stamp(ts: Long): String = tsFormat.get()?.format(Date(ts)) ?: ""

    private fun configurationText(c: Configuration): String = buildString {
        append("orient=").append(c.orientation)
        append(' ').append(c.screenWidthDp).append('x').append(c.screenHeightDp)
        append(" density=").append(c.densityDpi)
        append(" fontScale=").append(c.fontScale)
        append(" uiMode=").append(c.uiMode)
    }

    private fun trimName(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
        else -> "?"
    }

    /**
     * 带轮转的追加写: base 超过 maxBytes 时改名为 base.1, 旧文件依次后移, 最多保留 keep 个,
     * 保证磁盘占用有上限。
     */
    private class RotatingSink(
        private val base: File,
        private val maxBytes: Long,
        private val keep: Int
    ) {
        private var out: BufferedOutputStream? = null
        private var size = 0L

        @Synchronized
        fun write(text: String) {
            if (out == null) open()
            val o = out ?: return
            try {
                val bytes = text.toByteArray()
                o.write(bytes)
                size += bytes.size
                if (size >= maxBytes) {
                    close()
                    rotate()
                    open()
                }
            } catch (_: Throwable) {
                close()
            }
        }

        @Synchronized
        fun flush() {
            try { out?.flush() } catch (_: Throwable) {}
        }

        @Synchronized
        fun close() {
            try {
                out?.flush()
                out?.close()
            } catch (_: Throwable) {
            }
            out = null
        }

        private fun open() {
            try {
                base.parentFile?.mkdirs()
                size = if (base.exists()) base.length() else 0L
                out = BufferedOutputStream(FileOutputStream(base, true), BUFFER_BYTES)
            } catch (_: Throwable) {
                out = null
            }
        }

        private fun rotate() {
            try {
                val parent = base.parentFile ?: return
                for (i in keep - 1 downTo 1) {
                    val from = File(parent, "${base.name}.$i")
                    if (from.exists()) from.renameTo(File(parent, "${base.name}.${i + 1}"))
                }
                if (base.exists()) base.renameTo(File(parent, "${base.name}.1"))
            } catch (_: Throwable) {
            }
        }
    }
}
