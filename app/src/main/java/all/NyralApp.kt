package io.github.aixtin.nyral

import android.app.Activity
import io.github.aixtin.nyral.BuildConfig
import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 全局崩溃兜底(2026-10-19)。
 * - 崩溃瞬间: 只做本地快写 filesDir/crash/crash_*.txt(毫秒级, 不赌系统回收前能否完成跨进程 IPC)。
 * - 下次冷启动: onCreate 早期把未导出的崩溃文件用 MediaStore 复制到公共 Download/nyral_crash/,
 *   用户不用打开本 App, 用系统文件管理器即可取到并分享。
 * - 导出成功后删除私有源文件并打标记, 避免重复复制。
 */
class NyralApp : Application() {

    /** 主线程心跳超时阈值: 与系统 ANR 的 5s 对齐, 3s 会把 Markdown 排版这类正常重活误判成 ANR */
    private companion object {
        const val ANR_THRESHOLD_MS = 5000L
    }

    /** 崩溃报告匿名上报端点(零鉴权, 只收纯文本崩溃报告) */
    private val UPLOAD_URL = "https://atin.asia/crash"

    /** 崩溃上报鉴权 token(构建时注入, 源码不含明文; 见 local.properties) */
    private val CRASH_TOKEN = BuildConfig.CRASH_TOKEN

    /** 安装实例 ID(首次生成持久化; 服务端按此做 per-install 配额, 2026-10-21) */
    private val installId: String by lazy {
        val p = getSharedPreferences("crash_install", MODE_PRIVATE)
        p.getString("install_id", null) ?: java.util.UUID.randomUUID().toString().also {
            p.edit().putString("install_id", it).apply()
        }
    }

    /** ANR 卡死进行中标记: 只有 正常->卡死 边沿写一次, 恢复后重置 */
    private val anrInProgress = AtomicBoolean(false)

    /** 生命周期标记: 记录前台/后台时间, 用于发现"前台无日志闪退" */
    private val lifecyclePrefs by lazy { getSharedPreferences("lifecycle_marker", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        LogStore.init(this)
        // 语义模型状态全局初始化(2026-11-05): 此前仅配置页 init, 设置页等入口未经配置页时读到 app==null,
        // statusText() 兜底返回"未就绪", 造成"明明已下载却显示未下载"的误判
        ModelUpdater.init(this)
        installCrashHandler()
        installAnrWatchdog()
        checkUnexplainedExit()
        installLifecycleMarkers()
        exportPendingCrashes()
        // 2026-10-31: 回收上次运行遗留的本机脚本进程组(崩溃/被杀/断电后仍占 CPU 的场景)
        ProcGuard.sweepAsync(this)
        // 2026-11-10: 定时岗位三层重排的 L2(冷启动)+L3(兜底 job 注册)。
        // 一加重启后 BOOT_COMPLETED 被 ColorOS BootPressureHolder 压进延迟队列, 广播入口(L1)失效,
        // 一次性 setAlarmClock 随重启消失且无人续期 => 任务永久静默死亡。这里任何进程启动都做一次幂等校验
        // (判据: boot_count 变化 / 启用任务的闹钟 PendingIntent 已不存在), 无变化时零副作用。
        TimerBootJobService.ensureScheduled(this)
        TimerRecovery.ensureAsync(this, "app_start", force = true)
        // 2026-11-18: 可观测性 P0 —— 对账侧。
        // 上面两层只保证"接下来会跑", 没人确认"上一次到底跑成了没有"; 这里只读 timer_runs 台账,
        // 把"该跑没跑 / 跑了但结果不对"记成 evt_ 事件, 落本地队列后按满 50 条或满 5 分钟批量上报。
        // 全程异步且只读, 不排闹钟、不补跑、不碰 UI。
        ObsEvent.start(this)
        TimerReconciler.sweepAsync(this, "cold_start")
    }

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // 2026-11-22 OOM 修复: 堆已满时, 下面 dump 用的 StringWriter/日志分配会二次 OOM,
            // 整个 try 被吞掉 -> 线上只剩空 UNEXPLAINED_EXIT, 病灶不可见。先腾缓存再记录。
            if (e is OutOfMemoryError) {
                try { MemGuard.trimAll() } catch (_: Throwable) {}
            }
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val sb = StringBuilder()
                sb.append("time: ").append(now()).append('\n')
                sb.append("app: ").append(versionName()).append(" (vc ").append(versionCode()).append(")\n")
                sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                sb.append("android: ").append(Build.VERSION.RELEASE).append(" / SDK ").append(Build.VERSION.SDK_INT).append('\n')
                sb.append("thread: ").append(t?.name).append('\n')
                sb.append("stack:\n").append(sw.toString())
                sb.append("recent log:\n").append(recentLogs())
                writeLocalCrash(sb.toString())
                LogStore.e("CRASH", t?.name + ": " + e.javaClass.simpleName + ": " + (e.message ?: ""))
            } catch (ignored: Throwable) {
                // OOM 现场: 完整 dump 又失败时退化为一行最小记录, 至少留下线程与异常类型
                try {
                    writeLocalCrash(
                        "time: " + now() + "\napp: " + versionName() +
                            "\ndevice: " + Build.MANUFACTURER + " " + Build.MODEL +
                            "\nandroid: " + Build.VERSION.RELEASE + "\nthread: " + t?.name +
                            "\nstack: " + e.javaClass.name + ": " + (e.message ?: "") +
                            "\n(minimal dump: full dump failed)\nheap: max=" +
                            java.lang.Runtime.getRuntime().maxMemory() + " total=" +
                            java.lang.Runtime.getRuntime().totalMemory() + " free=" +
                            java.lang.Runtime.getRuntime().freeMemory() + "\n"
                    )
                } catch (_: Throwable) {}
            } finally {
                prev?.uncaughtException(t, e)
            }
        }
    }

    /**
     * 异常退出检测(2026-10-20)。
     * 前台使用中进程直接死亡(OOM/native 杀/无异常闪退)不会触发 Java 异常, 也无 crash/anr 日志。
     * 用生命周期标记区分: 上次到过前台且从未经历"退到后台"过渡进程就消失,
     * 且本次冷启动没有任何 crash/anr 文件 -> 记为 UNEXPLAINED_EXIT, 走同一上传链路。
     */
    private fun checkUnexplainedExit() {
        try {
            val p = lifecyclePrefs
            val fg = p.getLong("last_foreground", 0L)
            val bg = p.getLong("last_background", 0L)
            if (fg <= 0L || fg <= bg) return
            val dir = File(filesDir, "crash")
            val hasLog = dir.listFiles()?.any { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_")) } ?: false
            if (hasLog) return
            // 2026-11-10: 系统权威裁决, 消灭"用户划掉/后台清理"被当成异常退出的误报(线上 22 份里绝大多数是这类)
            var exitDetail = ""
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val info = lastExitInfo()
                if (info == null) {
                    LogStore.w("NYRAL", "无 ApplicationExitInfo 记录, 跳过异常退出判定")
                    return
                }
                // 只采信与上次运行同窗口的记录(时钟漂移容忍 5 分钟)
                if (info.timestamp < fg - 5 * 60_000L) return
                if (!isAbnormalExit(info.reason)) {
                    LogStore.i("NYRAL", "上次退出属正常原因(" + exitReasonName(info.reason) + "), 不上报")
                    return
                }
                exitDetail = "exit_process: " + (info.processName ?: "-") + "\n" +
                        "exit_reason: " + info.reason + " (" + exitReasonName(info.reason) + ")\n" +
                        "exit_timestamp_epoch_ms: " + info.timestamp + "\n" +
                        "exit_importance: " + info.importance + "\n" +
                        "exit_rss_kb: " + info.rss + "\n" +
                        "exit_pss_kb: " + info.pss + "\n" +
                        "exit_description: " + (info.description ?: "-") + "\n"
            }
            val sb = StringBuilder()
            sb.append("type: UNEXPLAINED_EXIT\n")
            sb.append("time: ").append(now()).append('\n')
            sb.append("app: ").append(versionName()).append(" (vc ").append(versionCode()).append(")\n")
            sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            sb.append("android: ").append(Build.VERSION.RELEASE).append(" / SDK ").append(Build.VERSION.SDK_INT).append('\n')
            sb.append("last_foreground_epoch_ms: ").append(fg).append('\n')
            sb.append("last_background_epoch_ms: ").append(bg).append('\n')
            sb.append(exitDetail)
            sb.append("note: 上次到前台后未经历后台过渡即进程消失, 且无 crash/anr 日志(已由系统退出原因确认属异常)\n")
            sb.append("recent log:\n").append(recentLogs())
            dir.mkdirs()
            val f = File(dir, "crash_unexplained_" + System.currentTimeMillis() + ".txt")
            f.writeText(sb.toString())
            LogStore.e("NYRAL", "unexplained exit detected, wrote file")
        } catch (ignored: Exception) {
        }
    }

    /**
     * 上次进程退出的系统记录(API 30+)。
     * 2026-11-10: 此前仅凭"到过前台且没经历后台过渡"就判定异常退出, 把用户主动划掉任务、
     * 厂商后台清理都算成异常(线上 22/31 条属误报)。ApplicationExitInfo 是系统级权威记录,
     * 查询自身进程无需权限, 用它做最终裁决。
     */
    private fun lastExitInfo(): android.app.ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return null
            // 2026-11-17: 按包名查询会带回本包所有进程的退出历史。WebView 渲染子进程是 isolated 进程
            // (com.android.webview:sandboxed_process0...), 系统空闲回收时记 importance=300、
            // description="isolated not needed", 原先未过滤 processName, 导致线上 20 条被误判成
            // 主进程异常退出。这里只认主进程(进程名 == 包名)的退出记录。
            am.getHistoricalProcessExitReasons(packageName, 0, 10)
                .filter { it.processName == packageName }
                .maxByOrNull { it.timestamp }
        } catch (e: Exception) {
            null
        }
    }

    /** 只有这些退出原因才算"需要上报的异常消失"。2026-11-17: 移除 REASON_OTHER —— 线上 20 条
     *  全是 isolated 子进程回收(description="isolated not needed")顶着 OTHER 混进来; 主进程若被
     *  其它原因杀掉, description 会写明实际情形, 不再靠 OTHER 兜底, 宁缺毋滥。 */
    private fun isAbnormalExit(reason: Int): Boolean = when (reason) {
        android.app.ApplicationExitInfo.REASON_CRASH,
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
        android.app.ApplicationExitInfo.REASON_ANR,
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
        android.app.ApplicationExitInfo.REASON_SIGNALED,
        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
        else -> false
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
        android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }

    private fun installLifecycleMarkers() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                lifecyclePrefs.edit().putLong("last_foreground", System.currentTimeMillis()).apply()
            }
            // 2026-11-10: 后台标记改挂在 onActivityStopped。paused 在弹窗/透明页/Activity 切换时也会触发,
            // 会把"还在前台"误记成已退后台, 进而影响异常退出判定; stopped 才等于"对用户不可见"
            override fun onActivityStopped(activity: Activity) {
                lifecyclePrefs.edit().putLong("last_background", System.currentTimeMillis()).apply()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /**
     * 主线程 ANR watchdog(2026-10-20)。
     * 系统 ANR 广播普通应用收不到, 采用心跳自监控: 后台线程每 1s 向主线程 post 心跳,
     * 主线程超过 5s 未响应即判定卡死(与系统 ANR 阈值对齐: 原 3s 把 Markdown 长文排版这类
     * 3~4s 的正常重活全判成 ANR, VPS 上 17/54 条属此类误报), 抓主线程+全线程堆栈写 anr_*.txt。
     * 只有 正常->卡死 边沿写一次, 卡死恢复后重置, 可记录多次卡死事件。
     */
    private fun installAnrWatchdog() {
        val mainLooper = Looper.getMainLooper()
        val mainHandler = Handler(mainLooper)
        val mainThread = mainLooper.thread
        val tickMs = 1000L
        val thresholdMs = ANR_THRESHOLD_MS
        val lastTick = AtomicLong(SystemClock.uptimeMillis())
        mainHandler.post { lastTick.set(SystemClock.uptimeMillis()) }
        Thread {
            while (true) {
                // 2026-10-29 整机冻结误报过滤: 看门狗自己的 sleep 若被拖长(设备挂起/CPU 深度休眠),
                // 说明是"整机暂停"而非"主线程阻塞", 此时 lastTick 的陈旧值会放大成几十秒的假 idle,
                // 直接重置计时跳过, 不采样
                val tickStart = SystemClock.uptimeMillis()
                Thread.sleep(tickMs)
                val nowMs = SystemClock.uptimeMillis()
                if (nowMs - tickStart > tickMs + 1500L) {
                    anrInProgress.set(false)
                    mainHandler.post { lastTick.set(SystemClock.uptimeMillis()) }
                    continue
                }
                val idle = nowMs - lastTick.get()
                if (idle > thresholdMs) {
                    // 2026-10-20 息屏冻结误报过滤: 非交互态(息屏/Doze 冻结)主线程停摆不算卡死,
                    // 直接重置计时跳过, 避免解冻后累计 idle 触发延迟误报
                    if (!isScreenInteractive()) {
                        anrInProgress.set(false)
                        mainHandler.post { lastTick.set(SystemClock.uptimeMillis()) }
                        continue
                    }
                    if (anrInProgress.compareAndSet(false, true)) {
                        // 2026-10-24 存活探测: 先 post 探测心跳再短等, 区分"仍卡住(命中现场)"与"已恢复(补报)"
                        val probeHandled = AtomicBoolean(false)
                        mainHandler.post { lastTick.set(SystemClock.uptimeMillis()); probeHandled.set(true) }
                        Thread.sleep(600L)
                        val stillBlocked = !probeHandled.get()
                        // 2026-10-29 只落盘"命中现场"的卡死: 探测已恢复说明主线程此刻空闲,
                        // 栈里全是 nativePollOnce/Unsafe.park, 属于无意义的误报, 丢弃
                        if (stillBlocked) writeAnrFile(mainThread, idle, true)
                    }
                } else {
                    anrInProgress.set(false)
                    mainHandler.post { lastTick.set(SystemClock.uptimeMillis()) }
                }
            }
        }.apply { name = "anr-watchdog"; isDaemon = true }.start()
    }

    /** 屏幕是否处于交互态(亮屏)。息屏冻结期间主线程停摆不算 ANR; 查询失败保守返回 true 维持原判定。 */
    private fun isScreenInteractive(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isInteractive
        } catch (ignored: Exception) {
            true
        }
    }

    private fun writeAnrFile(mainThread: Thread, idleMs: Long, stillBlocked: Boolean) {
        try {
            val sb = StringBuilder()
            sb.append("type: ANR\n")
            sb.append("time: ").append(now()).append('\n')
            sb.append("app: ").append(versionName()).append(" (vc ").append(versionCode()).append(")\n")
            sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            sb.append("android: ").append(Build.VERSION.RELEASE).append(" / SDK ").append(Build.VERSION.SDK_INT).append('\n')
            sb.append("main blocked: ").append(idleMs).append("ms\n")
            sb.append("captured_while_blocked: ").append(stillBlocked).append("\n")
            sb.append("thread: main\n")
            sb.append("stack:\n")
            mainThread.stackTrace.forEach { sb.append("\tat ").append(it).append('\n') }
            sb.append("all threads:\n")
            Thread.getAllStackTraces().forEach { (t, st) ->
                sb.append("-- ").append(t.name).append(" (daemon=").append(t.isDaemon).append(") --\n")
                st.forEach { sb.append("\tat ").append(it).append('\n') }
            }
            sb.append("recent log:\n").append(recentLogs()).append('\n')
            sb.append(FrameStats.snapshot("main")).append('\n')
            val dir = File(filesDir, "crash")
            dir.mkdirs()
            val f = File(dir, "anr_" + System.currentTimeMillis() + ".txt")
            f.writeText(sb.toString())
            LogStore.e("ANR", "main blocked " + idleMs + "ms, wrote anr file")
        } catch (ignored: Exception) {
        }
    }

    private fun writeLocalCrash(text: String) {
        val dir = File(filesDir, "crash")
        dir.mkdirs()
        val f = File(dir, "crash_" + System.currentTimeMillis() + ".txt")
        f.writeText(text)
    }

    /** 手动触发待发日志上传(2026-11-17): 诊断面板导出帧统计后立刻走一次, 不必等下次冷启动 */
    fun requestUploadNow() {
        try { exportPendingCrashes() } catch (ignored: Throwable) { }
    }


    private fun exportPendingCrashes() {
        // 单后台线程: 先上传云端(成功删源), 再对剩余源文件导出公共副本(失败保留源, 下次冷启动重试上传)
        Thread {
            // 崩溃上报开关(2026-10-21): 关闭时跳过上传与导出, 崩溃日志仅留私有目录
            if (!CrashReportConfig.enabled(this)) return@Thread
            try {
                val dir = File(filesDir, "crash")
                val marked = getSharedPreferences("crash_export", MODE_PRIVATE)
                var files = dir.listFiles()?.filter { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_") || it.name.startsWith("frame_")) && it.name.endsWith(".txt") } ?: return@Thread
                if (files.isEmpty()) return@Thread
                // 1) 上传: 成功删源+标记; 失败保留源
                for (f in files) {
                    if (marked.getBoolean("uploaded_" + f.name, false)) continue
                    // 上次已被服务端拒(401/429): 不再重试, 只等导出, 避免每次冷启动白跑 4 次重试
                    if (marked.getBoolean("authfailed_" + f.name, false)) continue
                    if (uploadCrash(f)) {
                        marked.edit().putBoolean("uploaded_" + f.name, true).apply()
                        f.delete()
                    }
                }
                // 2) 剩余源(上传失败/未尝试)导出副本到公共 Download/nyral_crash 供用户手动取, 不删源
                files = dir.listFiles()?.filter { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_") || it.name.startsWith("frame_")) && it.name.endsWith(".txt") } ?: return@Thread
                for (f in files) {
                    val key = "done_" + f.name
                    if (marked.getBoolean(key, false)) continue
                    if (exportToDownload(f)) marked.edit().putBoolean(key, true).apply()
                }
            } catch (ignored: Exception) {
            }
        }.apply { name = "crash-export-upload"; isDaemon = true }.start()
    }

    /**
     * 崩溃现场前 N 条日志。
     * 2026-11-10: 原先取 LogStore.snapshot()(纯内存环形缓冲), 进程一死缓存全丢, 线上报告里
     * recent log 只剩本次冷启动的一行 ModelUpdater.init, 完全无法定位。
     * 改取 history()(以落盘文件为权威历史 + 内存合并), 才能看到上次运行最后做了什么。
     */
    private fun recentLogs(max: Int = 40): String {
        return try {
            val list = try { LogStore.history(null) } catch (e: Exception) { LogStore.snapshot(null) }
            list.takeLast(max).joinToString("\n") { sanitizeLogLine(it.line()) }
        } catch (e: Exception) { "log unavailable" }
    }

    // 上传前清洗(2026-10-21): 守住 never PII 承诺——打码邮箱 / SSH user@host / URL query 参数值 / 绝对路径
    private val emailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val userhostRegex = Regex("""[A-Za-z0-9_.\-]+@[A-Za-z0-9_.\-]+(?::\d+)?""")
    private val queryParamValueRegex = Regex("""([?&][A-Za-z0-9_\-]+\s*=\s*)[^&\s\"'<>]+""")
    private val absPathRegex = Regex("""(?:/[A-Za-z0-9_][A-Za-z0-9_.\-]*){2,}""")
    private fun sanitizeLogLine(line: String): String {
        var s = line
        s = emailRegex.replace(s) { "[redacted]" }
        s = userhostRegex.replace(s) { "[redacted]" }
        s = queryParamValueRegex.replace(s) { m -> m.groupValues[1] + "[redacted]" }
        s = absPathRegex.replace(s) { "[redacted]" }
        return s
    }

    /**
     * 弱网上传(2026-10-20): 放宽超时 + 最多 attempts 次尝试, 指数退避(2s/4s/8s);
     * 全部失败返回 false, 由调用方保留源文件, 下次冷启动继续重试。
     */
    private fun uploadCrash(f: File, attempts: Int = 4): Boolean {
        var last: Exception? = null
        for (i in 0 until attempts) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()
                val body = f.readText()
                val req = Request.Builder()
                    .url(UPLOAD_URL)
                    .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                    .header("X-Auth-Token", CRASH_TOKEN)
                    .header("X-Install-Id", installId)
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 200) return true
                    // 服务端拒绝(401 token 不匹配 / 429 超配额): 原地重试无意义, 停止重试但【保留】本地日志——
                    // 2026-11-06 修正: 原实现遇 401 直接 delete, 一旦包内 token 与服务端不一致(如本地构建占位符),
                    // 用户崩溃证据被永久丢弃且无从排查; 现标记后跳过重试, 由下方导出流程留一份到 Download 供人工取回
                    if (resp.code == 401 || resp.code == 429) {
                        LogStore.w("NyralApp", "崩溃上报被拒 HTTP " + resp.code + ", 保留本地副本: " + f.name)
                        getSharedPreferences("crash_export", MODE_PRIVATE).edit()
                            .putBoolean("authfailed_" + f.name, true).apply()
                        return false
                    }
                    last = RuntimeException("http " + resp.code)
                    Log.w("NyralApp", "upload crash http " + resp.code + " (attempt " + (i + 1) + "/" + attempts + ")")
                }
            } catch (e: Exception) {
                last = e
                Log.w("NyralApp", "upload crash failed (attempt " + (i + 1) + "/" + attempts + "): " + e.message)
            }
            if (i < attempts - 1) Thread.sleep(2000L shl i) // 2s, 4s, 8s 退避
        }
        Log.w("NyralApp", "upload crash give up after " + attempts + " attempts: " + (last?.message ?: "unknown"))
        return false
    }

    private fun exportToDownload(src: File): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, src.name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/nyral_crash")
                }
                val uri: Uri? = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri == null) return false
                contentResolver.openOutputStream(uri)?.use { os ->
                    src.inputStream().use { it.copyTo(os) }
                }
                true
            } else {
                // Android 9 及以下: 直接写公共 Download(需 WRITE_EXTERNAL_STORAGE, 尽力而为)
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "nyral_crash")
                if (!dir.exists()) dir.mkdirs()
                src.copyTo(File(dir, src.name), overwrite = true)
                true
            }
        } catch (e: Exception) {
            Log.w("NyralApp", "export crash failed: " + e.message)
            false
        }
    }


    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    private fun versionCode(): Int = try {
        if (Build.VERSION.SDK_INT >= 28) packageManager.getPackageInfo(packageName, 0).longVersionCode.toInt()
        else packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) { 0 }

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

}
