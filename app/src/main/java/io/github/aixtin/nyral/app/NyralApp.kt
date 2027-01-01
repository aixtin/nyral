package io.github.aixtin.nyral.app

import android.app.Activity
import android.app.Application
import com.umeng.commonsdk.UMConfigure
import com.umeng.message.PushAgent
import com.umeng.message.api.UPushRegisterCallback
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.os.SystemClock
import io.github.aixtin.nyral.Diag
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import com.umeng.umcrash.UMCrash
import io.github.aixtin.nyral.chat.applyBubbleTheme
import io.github.aixtin.nyral.debug.FrameStats
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.ObsEvent
import io.github.aixtin.nyral.debug.exportPendingCrashes
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.recentLogs
import io.github.aixtin.nyral.debug.versionCode
import io.github.aixtin.nyral.debug.versionName
import io.github.aixtin.nyral.debug.writeLocalCrash
import io.github.aixtin.nyral.gate.GateGlobal
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.model.ModelUpdater
import io.github.aixtin.nyral.settings.Agreements
import io.github.aixtin.nyral.settings.ThemeManager
import io.github.aixtin.nyral.settings.UmengConfig
import io.github.aixtin.nyral.tasks.TimerBootJobService
import io.github.aixtin.nyral.tasks.TimerReconciler
import io.github.aixtin.nyral.tasks.TimerRecovery
import io.github.aixtin.nyral.tools.BgProcs
import io.github.aixtin.nyral.tools.ProcGuard
import io.github.aixtin.nyral.tools.TermuxShell
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.MemGuard
import io.github.aixtin.nyral.SearchConfig
import io.github.aixtin.nyral.BuildConfig

/**
 * 全局崩溃兜底(2026-10-19)。
 * - 崩溃瞬间: 只做本地快写 filesDir/crash/crash_*.txt(毫秒级, 不赌系统回收前能否完成跨进程 IPC)。
 * - 下次冷启动: onCreate 早期把未导出的崩溃文件用 MediaStore 复制到公共 Download/nyral_crash/,
 *   使用者不用打开本 App, 用系统文件管理器即可取到并分享。
 * - 导出成功后删除私有源文件并打标记, 避免重复复制。
 */
class NyralApp : Application() {

    /** 主线程心跳超时阈值: 与系统 ANR 的 5s 对齐, 3s 会把 Markdown 排版这类正常重活误判成 ANR */
    private companion object {
        const val ANR_THRESHOLD_MS = 5000L
    }

    /** 崩溃报告匿名上报端点(零鉴权, 只收纯文本崩溃报告) */
    internal val UPLOAD_URL = "https://atin.asia/crash"

    /** 崩溃上报鉴权 token(构建时注入, 源码不含明文; 见 local.properties) */
    internal val CRASH_TOKEN = BuildConfig.CRASH_TOKEN

    /** 安装实例 ID(首次生成持久化; 服务端按此做 per-install 配额, 2026-10-21) */
    internal val installId: String by lazy {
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
        // 全局诊断日志(2026-12-12): 必须在所有初始化之前, 才能把启动阶段的行也落盘
        try { Diag.install(this) } catch (_: Throwable) {}
        VoiceSpeaker.attach(this)

        // 友盟统计SDK初始化
        // efs 插件改写过的友盟字节码在 Robolectric(JVM) 下过不了校验(VerifyError),
        // 真机 ART 正常; 这里兜住 Throwable, 保证单测冒烟与初始化互不拖垮
        try {
        // 合规延迟初始化：preInit 不采数，可在同意隐私政策前调用；
        // init/崩溃配置/推送注册等采数动作必须等使用者同意《隐私政策》后才执行
        UMConfigure.setLogEnabled(true)
        UMConfigure.preInit(this, "6b0e5160a0e89126de79fb8d", "github")
        val umengPrefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        if (umengPrefs.getBoolean("privacy_accepted", false) &&
            umengPrefs.getInt("policy_version", 0) >= Agreements.POLICY_VERSION
        ) {
            initUmengAfterConsent()
        }
        } catch (t: Throwable) {
            Diag.w("NyralApp", "umeng preinit skipped: " + t.javaClass.simpleName)
        }
        // 跟随系统深浅(2026-12-27): 每个 Activity 创建前先把语义色刷成当前主题,
        // 系统切深色后子页面默认重建, onCreate 里取色即新主题, 不串旧色
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(a: Activity, b: Bundle?) {
                runCatching { Ui.applyTheme(ThemeManager.current(a)) }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        GateGlobal.install(this)
        LogStore.init(this)
        // 语义模型状态全局初始化(2026-11-05): 此前仅配置页 init, 设置页等入口未经配置页时读到 app==null,
        // statusText() 兜底返回"未就绪", 造成"明明已下载却显示未下载"的误判
        ModelUpdater.init(this)
        // 搜索后端配置(2026-12-08): 全局初始化, 设置页/搜索路径都能读到 Tavily key
        SearchConfig.init(this)
        installCrashHandler()
        installAnrWatchdog()
        checkUnexplainedExit()
        installLifecycleMarkers()
        installOrientationLock()
        installPageScrim()
        exportPendingCrashes()
        // 2026-10-31: 回收上次运行遗留的本机脚本进程组(崩溃/被杀/断电后仍占 CPU 的场景)
        ProcGuard.sweepAsync(this)
        Thread { TermuxShell.sweepOld(); BgProcs.schedule(this) }.start()
        // ANR 修复(2026-12-11): 后台预热 slow_ball 偏好, 让 MainActivity 恢复悬浮球时
        // 主线程读开关不再等磁盘加载(12-10 上报 ANR 主线程卡 5078ms)。只在后台线程读, 不阻塞启动。
        SlowBall.prewarm(this)
        // 2026-11-10: 任务三层重排的 L2(冷启动)+L3(兜底 job 注册)。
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

    /** 系统深浅切换: 跟随模式下即时刷语义色; 主页自己处理重建(保草稿/不掐流式),
     *  子页面走默认重建 + onActivityPreCreated 刷色。手动锁定主题时什么都不做。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (ThemeManager.followSystem(this)) {
            val t = ThemeManager.current(this)
            Ui.applyTheme(t)
            applyBubbleTheme(t)
        }
    }

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // 2026-11-22 OOM 修复: 堆已满时, 下面 dump 用的 StringWriter/日志分配会二次 OOM,
            // 整个 try 被吞掉 -> 线上只剩空 UNEXPLAINED_EXIT, 病灶不可见。先腾缓存再记录。
            if (e is OutOfMemoryError) {
                try { MemGuard.trimAll() } catch (_: Throwable) {}
            }
            // 2026-12-12: 先把诊断日志队列同步落盘, 保证崩溃文件里的 recent log 是最新现场
            try { Diag.flushSync() } catch (_: Throwable) {}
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
    @Volatile
    private var umengInited = false

    /**
     * 使用者同意《隐私政策》后调用：执行友盟采数侧初始化（APM 配置 + init + 推送注册）。
     * 幂等：重复调用只生效一次。
     */
    fun initUmengAfterConsent() {
        if (umengInited) return
        if (!UmengConfig.enabled(this)) return  // 使用者关闭友盟开关: 跳过初始化, 不采集不上报
        umengInited = true
        try {
            Thread {
                // APM性能监控配置（必须在UMConfigure.init之前调用）
                val bundle = Bundle().apply {
                    putBoolean(UMCrash.KEY_ENABLE_CRASH_JAVA, true)
                    putBoolean(UMCrash.KEY_ENABLE_CRASH_NATIVE, true)
                    putBoolean(UMCrash.KEY_ENABLE_ANR, true)
                    putBoolean(UMCrash.KEY_ENABLE_PA, true)
                    putBoolean(UMCrash.KEY_ENABLE_LAUNCH, true)
                    putBoolean(UMCrash.KEY_ENABLE_MEM, true)
                    putBoolean(UMCrash.KEY_ENABLE_NET, true)
                    putBoolean(UMCrash.KEY_ENABLE_PAGE, true)
                    putBoolean(UMCrash.KEY_ENABLE_POWER, true)
                    putBoolean(UMCrash.KEY_ENABLE_CODE_LOG, true)
                    putBoolean(UMCrash.KEY_ENABLE_MEMLEAK, true)
                    putLong(UMCrash.KEY_PA_TIMEOUT_TIME, 2000L)
                }
                UMCrash.initConfig(bundle)

                UMConfigure.init(
                    this,
                    "6b0e5160a0e89126de79fb8d",
                    "github",
                    UMConfigure.DEVICE_TYPE_PHONE,
                    BuildConfig.UMENG_MESSAGE_SECRET
                )
            }.start()

            // 注册推送
            val mPushAgent = PushAgent.getInstance(this)
            mPushAgent.register(object : UPushRegisterCallback {
                override fun onSuccess(deviceToken: String) {
                    Diag.i("UmengPush", "deviceToken: " + deviceToken)
                }
                override fun onFailure(errCode: String, errDesc: String) {
                    Diag.e("UmengPush", "register failed: " + errCode + " " + errDesc)
                }
            })
            PushAgent.getInstance(this).onAppStart()
        } catch (t: Throwable) {
            umengInited = false
            Diag.w("NyralApp", "umeng init skipped: " + t.javaClass.simpleName)
        }
    }

    private fun checkUnexplainedExit() {
        try {
            val p = lifecyclePrefs
            val fg = p.getLong("last_foreground", 0L)
            val bg = p.getLong("last_background", 0L)
            if (fg <= 0L || fg <= bg) return
            val dir = File(filesDir, "crash")
            val hasLog = dir.listFiles()?.any { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_")) } ?: false
            if (hasLog) return
            // 2026-11-10: 系统权威裁决, 消灭"使用者划掉/后台清理"被当成异常退出的误报(线上 22 份里绝大多数是这类)
            var exitDetail = ""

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
     * 2026-11-10: 此前仅凭"到过前台且没经历后台过渡"就判定异常退出, 把使用者主动划掉任务、
     * 厂商后台清理都算成异常(线上 22/31 条属误报)。ApplicationExitInfo 是系统级权威记录,
     * 查询自身进程无需权限, 用它做最终裁决。
     */
    private fun lastExitInfo(): android.app.ApplicationExitInfo? {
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
            // 会把"还在前台"误记成已退后台, 进而影响异常退出判定; stopped 才等于"对使用者不可见"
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

    /** 手机形态(sw<600dp)全应用锁竖屏(2026-12-14): 此前只在 MainActivity 里锁, 设置页/子页面仍会
     *  跟随传感器旋转。统一挂到 Activity 创建回调, 每个页面在首帧布局前就是竖屏。 */
    private fun installOrientationLock() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                applyOrientationLock(activity)
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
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

    /**
     * 页面转场的层间暗遮罩(2026-12-18)。
     * 前进打开新页时, 给旧页窗口 decor 叠一层极淡的暗色视图并随转场淡出:
     * 它夹在新旧两层窗口之间, 让旧页有轻微被压下去的纵深感。
     * 只在前进方向叠加(返回时旧页重新 resume, 前一页正在 finishing, 自然跳过);
     * 遮罩不可点击、转场结束即移除, 不影响交互与常驻层级。
     */
    private fun installPageScrim() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var lastResumed: Activity? = null
            override fun onActivityResumed(activity: Activity) {
                val prev = lastResumed
                lastResumed = activity
                // 冷启动首页 / 同页重复 resume / 返回(前一页 finishing)都不加
                if (prev == null || prev === activity || prev.isFinishing) return
                try {
                    val decor = prev.window?.decorView as? ViewGroup ?: return
                    val scrim = View(prev)
                    scrim.background = android.graphics.drawable.ColorDrawable(0x0A000000)
                    decor.addView(scrim, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    scrim.animate().alpha(0f).setDuration(320L)
                        .withEndAction { (scrim.parent as? ViewGroup)?.removeView(scrim) }
                        .start()
                } catch (_: Throwable) {
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                // 防持有: 页面销毁时清掉引用
                if (lastResumed === activity) lastResumed = null
            }
        })
    }

    /** 手动触发待发日志上传(2026-11-17): 诊断面板导出帧统计后立刻走一次, 不必等下次冷启动 */
    fun requestUploadNow() {
        try { exportPendingCrashes() } catch (ignored: Throwable) { }
    }

}

/** 小于该宽度视为手机形态: 锁竖屏; 平板/折叠屏展开(sw>=600dp)跟随系统旋转 */
private const val PHONE_SMALLEST_WIDTH_DP = 600

/** 按当前配置决定屏幕方向: 手机锁竖屏, 平板/折叠屏展开放开。
 *  折叠屏展开/合上不会重建 Activity, MainActivity 在 onConfigurationChanged 里用同一函数重设。 */
internal fun applyOrientationLock(activity: Activity, config: Configuration = activity.resources.configuration) {
    activity.requestedOrientation =
        if (config.smallestScreenWidthDp < PHONE_SMALLEST_WIDTH_DP) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}
