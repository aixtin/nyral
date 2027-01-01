package io.github.aixtin.nyral.tasks

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.settings.ModeConfig
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 任务执行前台服务: AI 处理任务期间拉起(带常驻通知), 防止进程切后台后被系统回收。
 * 任务开始 -> start(); 任务结束/出错/使用者停止 -> stop()。
 * targetSdk 36 / Android 16: 接入 Live Updates(系统胶囊/流体云/超级岛)。
 *
 * Live Updates 关键点(参考官方规范):
 * - 必须用 NotificationCompat(setRequestPromotedOngoing), 原生 Builder 无此方法;
 * - TASK 场景用 ProgressStyle(API 36 无 MetricStyle), setProgressIndeterminate(true) 表示持续进行;
 * - 满足前置条件: setOngoing(true) / setContentTitle / 无 RemoteViews / 非 group summary / 非 colorized;
 * - setShortCriticalText(<=7字符) 控制状态栏胶囊文案;
 * - setDeleteIntent 防使用者划走通知后 Live Updates 复活;
 * - 通知渠道 importance 不可为 IMPORTANCE_MIN(当前 LOW 满足);
 * - 低版本 Android(<36) 安全降级为普通 ongoing 通知, 不影响现有逻辑。
 *
 * 2026-10-11 扩展: ACTION_TIMER_TASK 任务静默执行分支。
 * TimerWakeReceiver 到点拉起 -> runTimerTask: 复用 LocalEngine.chat 无 UI 链路(与 DebugServer /v1/chat 同源),
 * 回调只落库+审计不碰 UI, 完成后自动停前台服务。
 */
class TaskService : Service() {

    @Suppress("TooManyFunctions") // 生命周期+上岛状态(阶段/待确认/进度)同属任务通知一件事
    companion object {
        internal const val CHANNEL_ID = "task_running"
        internal const val NOTIF_ID = 1001
        internal const val NOTIF_DONE_ID = 1005
        // 第五批(2026-11-14): 失败告警独立渠道。完成通知是 IMPORTANCE_LOW(静默不打扰),
        // 但失败必须能被看见, 所以单独开 DEFAULT 渠道, 使用者可单独关掉它而不影响完成通知。
        internal const val CHANNEL_ALERT_ID = "task_alert"
        /** 一次性提醒渠道(2026-12-21): 提醒必须能响, 不能挤在静默的完成通知里, 使用者也可单独调它 */
        internal const val CHANNEL_REMINDER_ID = "timer_reminder"
        internal const val NOTIF_FAIL_ID = 1006
        /** fix(2026-11-15): 投递被丢弃的提示(固定 id, 不刷屏) */
        internal const val NOTIF_SKIP_ID = 1007

        /**
         * fix(2026-11-13): 定岗任务前台服务看门狗上限(30 分钟)。
         * 任务要跑完整 AI 链路(联网+工具), 正常 1~3 分钟; 但 LocalEngine.chat 经 chatLock 单飞,
         * 若主对话长时间不释放锁、或网络请求挂死, 后台线程会一直阻塞, TaskService 前台状态不退出,
         * 直到 dataSync 6 小时配额到期被系统杀进程(2026-11-13 08:00:10 线上崩溃即此路径,
         * 与 08:00 早报闹钟同一秒, 任务被打断)。故超过上限主动收摊, 只丢这一轮, 不连累进程。
         */
        internal const val TIMER_TASK_WATCHDOG_MS = 30 * 60 * 1000L

        /** 胶囊重试动作(通知 Action 携带, MainActivity.onNewIntent 处理) */
        const val ACTION_RETRY = "io.github.aixtin.nyral.action.RETRY_TASK"

        /** 任务唤醒动作(2026-10-11): TimerWakeReceiver 拉起后静默执行定时任务 */
        const val ACTION_TIMER_TASK = "io.github.aixtin.nyral.action.TIMER_TASK"
        const val EXTRA_TASK_ID = "task_id"
        /** 第二批(2026-11-14): 本次投递是否为"错过补跑", 决定提示语与通知标题 */
        const val EXTRA_CATCH_UP = "catch_up"
        /** fix(2026-11-15): 手动「立即执行」标记。手投不进定时闸门的早投递/slot 去重路径 */
        const val EXTRA_MANUAL = "manual"

        /**
         * 第三批(2026-11-14): 服务生命周期收敛为单实例状态机。
         * 旧实现用 fgStarted + pendingStop + pendingStopAt 三个散字段表达同一件事,
         * 曾因"补停标记与真实闹钟唤醒竞争"导致定时任务静默死亡(vc121), 状态无法静态推理。
         * IDLE=未启动/已销毁, STARTING=已请求启动未前台化, FOREGROUND=已前台化, STOPPING=前台化前被请求停止
         */
        enum class State { IDLE, STARTING, FOREGROUND, STOPPING }
        /** 当前生命周期状态 */
        @Volatile internal var state = State.IDLE
        /** STOPPING 登记时刻, 超过 5s 视为失效, 避免跨对话残留吞掉真实闹钟唤醒 */
        @Volatile internal var stoppingAt = 0L
        /** 兼容旧判据: 是否已完成前台化 */
        internal val fgStarted: Boolean get() = state == State.FOREGROUND
        /** fix(2026-11-13): 定岗看门狗投递用主线程 Handler */
        internal val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

        /**
         * fix(2026-11-14): 灵动岛上岛修复。
         * 服务存活实例: updateStage 必须经由服务自身 startForeground 更新通知。
         * 旧实现用 nm.notify 更新前台服务通知, ColorOS 会把通知按普通通知刷新, promoted 提升态丢失;
         * 定时任务只在启动时发布一次通知, 所以后台任务能上岛, 而使用者聊天在 thinking/tool 阶段更新后就不上岛。
         */
        @Volatile internal var instance: TaskService? = null
        /** 最近一次发布的阶段文案: 切后台重新申请提升时复用 */
        @Volatile internal var lastStage: String? = null
        /** 小胶囊短文案随阶段变(思考中/调用工具/待确认/下载中), 不再写死 */
        @Volatile internal var lastShortText: String? = null
        /** 真实进度百分比; -1 = 无真数字, 无限式, 不编进度 */
        @Volatile internal var lastProgressPercent: Int = -1
        /** 本阶段开始时刻(墙钟), 喂系统 chronometer 计时, 不用每秒重发通知 */
        @Volatile internal var stageStartedAtMs: Long = 0L
        /** 门禁/权限抽屉挂起深度与开始时刻; >0 时岛上显示待确认 */
        @Volatile internal var waitingDepth: Int = 0
        @Volatile internal var waitingSinceMs: Long = 0L
        private var savedStage: String? = null
        private var savedShortText: String? = null
        private var savedProgressPercent: Int = -1
        private var savedStageStartedAtMs: Long = 0L
        private val islandLock = Any()
        private var lastIslandPostAtMs: Long = 0L
        private var islandPostCount: Int = 0

        internal fun shortForStage(context: Context, stage: String): String = when {
            stage == context.getString(R.string.ts_stage_thinking) ->
                context.getString(R.string.ts_short_thinking)
            stage == context.getString(R.string.ts_stage_tool) ->
                context.getString(R.string.ts_short_tool)
            stage == context.getString(R.string.ts_stage_output) ->
                context.getString(R.string.ts_short_output)
            stage.contains(context.getString(R.string.ts_download_word)) ->
                context.getString(R.string.ts_short_downloading)
            // 意图标题+状态的阶段文案(2026-12-28): 小胶囊只留状态词, 展开看全句
            stage.endsWith(context.getString(R.string.tool_waiting_confirm)) ->
                context.getString(R.string.ts_short_waiting)
            stage.endsWith(context.getString(R.string.tool_running)) ->
                context.getString(R.string.ts_short_running)
            else -> context.getString(R.string.ts_short_text)
        }

        internal fun clearIslandState() {
            synchronized(islandLock) {
                lastStage = null
                lastShortText = null
                lastProgressPercent = -1
                stageStartedAtMs = 0L
                waitingDepth = 0
                waitingSinceMs = 0L
                savedStage = null
                savedShortText = null
                savedProgressPercent = -1
                savedStageStartedAtMs = 0L
                lastIslandPostAtMs = 0L
                islandPostCount = 0
            }
        }

        /**
         * AI 内容上岛的内部口子(2026-12-22 只留口子, 先不接入):
         * 不给模型暴露工具、不进提示词, 用途想清了再接。约束先钉死在代码里:
         * - 短文案 <=7 字, 展开文案 <=60 字, 超长截断;
         * - 限频: 两次至少隔 10 秒, 一轮任务最多 6 次, 防刷屏;
         * - 待确认(门禁/权限挂起)期间一律拒绝, 模型内容不能盖掉待确认;
         * - 只在任务真在跑时生效, 任务结束服务停、通知撤, 自动下岛, 不留残留。
         * 返回 true = 已上岛; false = 被约束拦下(调用方不要重试刷)。
         */
        @Suppress("ReturnCount", "UnusedParameter") // 没任务/待确认/限频/次数上限; context 留给接入时取文案
        internal fun islandPost(context: Context, shortText: String, detail: String): Boolean {
            val svc = instance ?: return false
            if (state != State.FOREGROUND) return false
            val now = System.currentTimeMillis()
            synchronized(islandLock) {
                if (waitingDepth > 0) return false
                if (islandPostCount >= 6) return false
                if (now - lastIslandPostAtMs < 10_000L) return false
                lastIslandPostAtMs = now
                islandPostCount++
                lastStage = detail.take(60)
                lastShortText = shortText.take(7)
                lastProgressPercent = -1
                stageStartedAtMs = now
            }
            svc.startForegroundCompat(lastStage)
            return true
        }

        /** 第三批(2026-11-14): 标记本次启动, 清掉可能残留的 STOPPING */
        internal fun markStarting() {
            stoppingAt = 0L
            state = State.STARTING
        }

        /** 启动前台服务(Android 8+ 需 startForegroundService, 兼容旧版走 startService) */
        fun start(context: Context) {
            markStarting()
            val intent = Intent(context, TaskService::class.java)

            context.startForegroundService(intent)

        }

        /**
         * fix(2026-11-09): 任务唤醒专用启动。
         * TimerWakeReceiver 原先直接 startForegroundService, 绕过了 start() 里的 pendingStop=false,
         * 导致上一轮对话在服务未前台化时登记的补停标记残留, 下一次真实闹钟被 onStartCommand 直接自停吞掉
         * (任务不执行、last_run 不变、且因不进 onDone 而不续期, 任务从此静默死亡)。
         */
        fun startTimerTask(context: Context, taskId: Long, catchUp: Boolean = false) {
            markStarting()
            val intent = Intent(context, TaskService::class.java)
                .setAction(ACTION_TIMER_TASK)
                .putExtra(EXTRA_TASK_ID, taskId)
                .putExtra(EXTRA_CATCH_UP, catchUp)

            context.startForegroundService(intent)

        }

        /** 停止前台服务 */
        fun stop(context: Context) {
            // 诊断插桩(2026-11-15): 记下谁在什么时候叫停, 定位"认领了 slot 但服务提前消失"
            try {
                val frames = Thread.currentThread().stackTrace.drop(2).take(6)
                    .joinToString(" <- ") { it.className.substringAfterLast('.') + "." + it.methodName }
                TimerTrace.write(context, "stop() state=" + state + " 来源: " + frames)
            } catch (_: Exception) {
            }
            // fix(2026-11-08): start() 后立刻失败(如未配置 Key 的即时 onError)会紧跟 stop(),
            // 此时服务实例可能还没创建: 直接 stopService 等于取消这次启动, 系统仍判定
            // “startForegroundService 后未 startForeground”, 约 10s 后主线程抛
            // ForegroundServiceDidNotStartInTimeException 闪退(线上 vc121 崩溃主因)。
            // 未前台化前只登记待停, 由 onStartCommand 补完前台化后立即自停。
            if (state != State.FOREGROUND) {
                state = State.STOPPING
                stoppingAt = SystemClock.elapsedRealtime()
            } else {
                context.stopService(Intent(context, TaskService::class.java))
            }
            // ColorOS/Android16 Live Updates: 通知被提升(promoted)后 stopForeground 不移除,
            // 必须显式 cancel 兜底, 否则任务已停但"任务执行中"通知残留, 使用者误以为取消没生效
            try {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
            } catch (_: Exception) {
            }
            synchronized(islandLock) { waitingDepth = 0; waitingSinceMs = 0L }
            ServiceNotifGroup.publishSummary(context)
        }

        /**
         * 更新任务阶段文案(同时刷新 Live Updates 胶囊/进度)。
         * 由 MainActivity 在思考/工具/作答等阶段切换时调用。
         *
         * fix(2026-11-14): 服务存活时一律走 startForeground 更新, 不再用 nm.notify。
         * nm.notify 会把前台服务通知按普通通知重发, ColorOS 上 promoted 提升态随之丢失
         * (定时任务只在启动时发布一次, 所以不受影响; 使用者聊天一更新阶段就不上岛)。
         */
        fun updateStage(context: Context, stage: String) {
            try {
                synchronized(islandLock) {
                    if (waitingDepth > 0) {
                        // 挂起等确认期间阶段变化只记账, 岛上继续显示待确认, 确认完再恢复
                        savedStage = stage
                        savedShortText = shortForStage(context, stage)
                        savedProgressPercent = -1
                        savedStageStartedAtMs = System.currentTimeMillis()
                        return
                    }
                    if (stage != lastStage) stageStartedAtMs = System.currentTimeMillis()
                    lastStage = stage
                    lastShortText = shortForStage(context, stage)
                    lastProgressPercent = -1
                }
                val svc = instance
                if (svc != null && state == State.FOREGROUND) {
                    svc.startForegroundCompat(stage)
                } else {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(context, stage).build())
                }
                ServiceNotifGroup.publishSummary(context)
            } catch (e: Exception) {
                Diag.e("TaskService", "updateStage 失败: ${e.message}")
            }
        }

        /**
         * 门禁/权限抽屉挂起上岛: 小胶囊换「待确认」, 展开文案写清等什么,
         * 已等时长由系统 chronometer 从 waitingSinceMs 起数, 不每秒重发通知。
         * 只在任务真在跑时生效, 没任务不凭空造岛。按钮在 buildNotification 里
         * 只给「回应用确认」, 岛上不能直接批准, 暗号必须落锤在抽屉上。
         */
        fun updateWaiting(context: Context, detail: String, shortRes: Int = R.string.ts_short_waiting) {
            // 门禁可能赶在前台服务就绪前命中(2026-12-28 真机实证: 胶囊停在运行中):
            // 服务没就绪也先记账并走普通通知刷新, 不能把等确认状态丢了。
            // 没任务在跑(lastStage 空且无挂起)仍不凭空造岛。
            if (instance == null && lastStage == null && waitingDepth == 0) return
            try {
                synchronized(islandLock) {
                    if (waitingDepth == 0) {
                        savedStage = lastStage
                        savedShortText = lastShortText
                        savedProgressPercent = lastProgressPercent
                        savedStageStartedAtMs = stageStartedAtMs
                        waitingSinceMs = System.currentTimeMillis()
                    }
                    waitingDepth++
                    lastStage = detail
                    lastShortText = context.getString(shortRes)
                    lastProgressPercent = -1
                }
                val svc = instance
                if (svc != null && state == State.FOREGROUND) {
                    svc.startForegroundCompat(detail)
                } else {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(context, detail).build())
                }
            } catch (e: Exception) {
                Diag.e("TaskService", "updateWaiting 失败: ${e.message}")
            }
        }

        /** 确认/授权结束: 恢复挂起前的阶段文案、短文案与进度 */
        fun clearWaiting(context: Context) {
            if (waitingDepth == 0) return
            try {
                var restored: String? = null
                synchronized(islandLock) {
                    if (waitingDepth > 0) waitingDepth--
                    if (waitingDepth == 0) {
                        waitingSinceMs = 0L
                        lastStage = savedStage
                        lastShortText = savedShortText
                        lastProgressPercent = savedProgressPercent
                        stageStartedAtMs = savedStageStartedAtMs
                        restored = savedStage
                        savedStage = null
                        savedShortText = null
                        savedProgressPercent = -1
                        savedStageStartedAtMs = 0L
                    }
                }
                if (waitingDepth == 0) {
                    val text = restored ?: context.getString(R.string.ts_content)
                    val svc = instance
                    if (svc != null && state == State.FOREGROUND) {
                        svc.startForegroundCompat(text)
                    } else if (restored != null) {
                        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(NOTIF_ID, buildNotification(context, text).build())
                    }
                }
            } catch (e: Exception) {
                Diag.e("TaskService", "clearWaiting 失败: ${e.message}")
            }
        }

        /**
         * 真实进度上岛: 下载/装包有真百分比才喂确定进度, 小胶囊带百分比;
         * percent 传 -1 表示总长未知, 保持无限式。没任务在跑时不造岛。
         */
        @Suppress("ReturnCount") // 没任务/没前台/待确认三条出口
        fun updateProgress(context: Context, stage: String, percent: Int) {
            val svc = instance ?: return
            if (state != State.FOREGROUND) return
            try {
                synchronized(islandLock) {
                    if (waitingDepth > 0) return
                    if (lastProgressPercent < 0 && stageStartedAtMs == 0L) {
                        stageStartedAtMs = System.currentTimeMillis()
                    }
                    lastStage = stage
                    lastProgressPercent = percent.coerceIn(-1, 100)
                    lastShortText = if (percent in 0..100) {
                        context.getString(R.string.ts_short_download_pct, percent)
                    } else {
                        context.getString(R.string.ts_short_downloading)
                    }
                }
                svc.startForegroundCompat(stage)
            } catch (e: Exception) {
                Diag.e("TaskService", "updateProgress 失败: ${e.message}")
            }
        }

        /**
         * fix(2026-11-14): 切后台重新申请 Live Updates 提升。
         * 应用在前台时系统会抑制 promoted 请求(前台不需要上岛), 且切后台不会自动重新评估;
         * MainActivity.onStop 时 Activity 已不可见, 此时重发一次通知让系统在后台上下文重新判定,
         * 使用者自己发起的长任务切后台后才有胶囊/流体云。
         */
        fun repromote(context: Context) {
            val svc = instance ?: return
            if (state != State.FOREGROUND) return
            try {
                svc.startForegroundCompat(lastStage ?: context.getString(R.string.ts_content))
                Diag.i("TaskService", "切后台重新申请 Live Updates 提升: ${lastStage ?: ""}")
            } catch (e: Exception) {
                Diag.e("TaskService", "repromote 失败: ${e.message}")
            }
        }

        /** 构建 Live Updates 通知; 非 API36 设备降级为普通 ongoing 通知 */
        @Suppress("LongMethod") // 通知组装一处看全: 按钮/计时/进度/胶囊文案
        fun buildNotification(context: Context, stage: String): NotificationCompat.Builder {
            val contentIntent = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // 防使用者划走通知后 Live Updates 复活: 划走即触发 receiver 自清理
            val deleteIntent = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, TaskDismissReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(context.getString(R.string.ts_running))
                .setContentText(stage)
                .setOngoing(true)
                .setContentIntent(contentIntent)
                .setDeleteIntent(deleteIntent)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            // 已运行/已等待时长走系统 chronometer: 系统自己一秒一数, 不用每秒重发通知耗电。
            // 等确认时从挂起时刻数(已等多久), 平时从本阶段开始数。
            val chronoStart = if (waitingDepth > 0) waitingSinceMs else stageStartedAtMs
            if (chronoStart > 0L) {
                builder.setWhen(chronoStart)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(false)
            }
            // 2026-11-14: 任务通知不并入 ServiceNotifGroup。
            // ColorOS 16 只把通知栏里独立展示的前台服务通知提升为实况大卡片, 组内 child 会被折叠。
            if (waitingDepth > 0) {
                // 待确认时岛上只给「回应用确认」: 不能在岛上直接批准, 暗号落锤在抽屉上
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        android.R.drawable.ic_dialog_alert,
                        context.getString(R.string.ts_action_open_confirm),
                        contentIntent
                    ).build()
                )
            } else {
            // 胶囊交互卡: 取消(广播后台静默停)+重试(拉起主界面重发最后一条使用者消息)
            val cancelPI = PendingIntent.getBroadcast(
                context, 1,
                Intent(context, TaskControlReceiver::class.java)
                .setAction(TaskControlReceiver.ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.ts_action_cancel),
                    cancelPI
                ).build()
            )
            val retryPI = PendingIntent.getActivity(
                context, 2,
                Intent(context, MainActivity::class.java)
                    .setAction(ACTION_RETRY)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_rotate,
                    context.getString(R.string.ts_action_retry),
                    retryPI
                ).build()
            )
            }
            if (Build.VERSION.SDK_INT >= 36) {
                // Android 16 Live Updates: 申请提升为系统胶囊(TASK 场景, 无限进度)
                builder.setRequestPromotedOngoing(true)
                // 2026-11-14: 同时挂老式 indeterminate 进度。
                // ColorOS 16(API 36.0) 的实况/流体云判定读的是 Notification.progress 老字段,
                // 只写 ProgressStyle 时系统不认, 通知栏大卡片和上岛都不出现。
                // 真实进度: 有真百分比喂确定进度(老字段+ProgressStyle 双写, ColorOS 读老字段),
                // 没真数字保持无限式, 不编进度让死条装活。
                val pct = lastProgressPercent
                if (pct in 0..100) builder.setProgress(100, pct, false)
                else builder.setProgress(0, 0, true)
                // 小胶囊短文案随阶段变(思考中/调用工具/待确认/下载中/下载42%), 都在 7 字内
                builder.setShortCriticalText(
                    lastShortText ?: shortForStage(context, stage)
                )
                val ps = NotificationCompat.ProgressStyle()
                if (pct in 0..100) {
                    ps.setProgressIndeterminate(false)
                    // ProgressStyle 必须给分段定义总长, 只 setProgress 不给段,
                    // 系统不知道满格是多少, 大胶囊的条一直整条亮着不动(2026-12-22 真机)
                    ps.setProgressSegments(
                        listOf(NotificationCompat.ProgressStyle.Segment(100))
                    )
                    ps.setStyledByProgress(true)
                    ps.setProgress(pct)
                } else {
                    ps.setProgressIndeterminate(true)
                }
                builder.setStyle(ps)
            } else if (lastProgressPercent in 0..100) {
                builder.setProgress(100, lastProgressPercent, false)
            }
            return builder
        }
    }

    override fun onCreate() {
        super.onCreate()
        // fix(2026-11-08): 前台化必须最先做, 其余 init 全部后移。
        // 原实现先跑 ApiConfig/MemoryApiConfig/ModeConfig.init(SharedPreferences + Keystore 解密,
        // 冷启动首读是 Binder 重活)再 startForeground, 叠加主线程其他重活即超系统 FGS 时限,
        // 抛 ForegroundServiceDidNotStartInTimeException 闪退(线上 6 次, 跨 4 品牌)。
        createChannel()
        instance = this
        startForegroundCompat()
        // 第三批(2026-11-14): STOPPING 表示本次启动在 onCreate 前已被请求停止, 保留标记交给 onStartCommand 补停
        if (state != State.STOPPING) state = State.FOREGROUND
        ApiConfig.init(this)
        MemoryApiConfig.init(this)
        ModeConfig.init(this)
        ServiceNotifGroup.register(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 幂等: onCreate 已启动前台, 重复调用 startForeground 无副作用
        startForegroundCompat()
        // 第三批(2026-11-14): 走到这里说明已前台化, STARTING -> FOREGROUND;
        // 若 onCreate 前就被 stop() 请求过则保持 STOPPING, 交给末尾补停分支收摊
        if (state == State.STARTING) state = State.FOREGROUND
        // fix(2026-11-09): 定时唤醒必须优先于 pendingStop 补停处理。
        // 旧实现先消费 pendingStop 再判断 ACTION_TIMER_TASK, 只要使用者做过一次普通对话
        // (对话结束 stop() 时服务已销毁 → fgStarted=false → 登记 pendingStop),
        // 下一次真实闹钟 100% 被自停吞掉: 任务不执行、不续期, UI 仍显示"启用中"。
        // fix(2026-11-14): 定时唤醒必须优先于 pendingStop 补停处理。
        if (intent?.action == ACTION_TIMER_TASK) {
            // 只清 STOPPING 残留(上一轮对话 stop() 晚到), 不得把已前台化的 FOREGROUND 打回 STARTING:
            // 一旦停在 STARTING, 执行结束时 onDone 里的 stop() 会误判"未前台化"而只登记 STOPPING,
            // 前台服务永不退出(真机 2026-11-14 17:56 实测复现: 任务已完成后 TaskService 仍 isForeground=true)
            stoppingAt = 0L
            state = State.FOREGROUND
            ServiceNotifGroup.publishSummary(this)
            val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
            val catchUp = intent.getBooleanExtra(EXTRA_CATCH_UP, false)
            val manual = intent.getBooleanExtra(EXTRA_MANUAL, false)
            // fix(2026-11-15): ACTION 分支入口第一件事就留痕。
            // 原先这里没有 trace, 出问题时只剩一条 "stop() 来源 onStartCommand",
            // 无从分辨是 task_id 没传到、被闸门拦了, 还是执行体自己退了。
            TimerTrace.write(this, "onStartCommand ACTION_TIMER_TASK task=" + taskId +
                " manual=" + manual + " catchUp=" + catchUp + " startId=" + startId)
            if (taskId <= 0L) {
                TimerTrace.write(this, "task_id 非法(" + taskId + "), 丢弃本次投递")
                notifyTimerSkipped(this, getString(R.string.notif_timer_skipped_bad_id, taskId))
            }
            if (taskId > 0) {
                val cronDesc = try {
                    TimerTaskDb(this).get(taskId)?.cronDesc.orEmpty()
                } catch (e: Exception) {
                    ""
                }
                // 第二批(2026-11-14): 投递闸门 —— 早投递栅栏 + slot 原子占位, 挡住"一天两次触发"
                val admitted = try {
                    TimerDispatch.admit(this, taskId, catchUp, manual)
                } catch (e: Exception) {
                    Diag.e("TimerTask", "投递闸门异常, 按放行处理: " + e.message)
                    true
                }
                if (!admitted) {
                    Diag.i("TimerTask", "投递被闸门拦截 task=" + taskId + " catchUp=" + catchUp)
                    TimerTrace.write(this, "投递被闸门拦截 task=" + taskId + " manual=" + manual + " catchUp=" + catchUp)
                    if (manual) notifyTimerSkipped(this, getString(R.string.notif_timer_skipped_disabled))
                    TimerScheduler.rescheduleNext(this, taskId, cronDesc)
                    TaskService.stop(this)
                    return START_NOT_STICKY
                }
                // fix(2026-11-14): 触发即续期 —— 本轮中断也不会永久失调度
                TimerScheduler.rescheduleNext(this, taskId, cronDesc)
                runTimerTask(taskId, catchUp, manual)
            } else TaskService.stop(this)
            return START_NOT_STICKY
        }
        // fix(2026-11-08): stop() 在实例创建前到达时只登记 pendingStop; 这里补完前台化后立即自停,
        // 保证“started 且已 startForeground”, 不留 FGS 超时判定
        // fix(2026-11-09): 补停只对 5s 内的登记有效, 过期残留一律忽略, 不再静默吞启动
        if (state == State.STOPPING && SystemClock.elapsedRealtime() - stoppingAt < 5000L) {
            val waited = SystemClock.elapsedRealtime() - stoppingAt
            state = State.IDLE
            Diag.w("TaskService", "pendingStop 补停(启动即停, 距登记 ${waited}ms)")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        state = State.FOREGROUND
        ServiceNotifGroup.publishSummary(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        destroyAll()
    }

    /**
     * fix(2026-11-13): Android 15(API35) 起 dataSync 型前台服务有 6 小时运行配额(单次/24h 累计),
     * 到期由 system_server 回调本方法; 若不在回调内主动停服, 系统直接抛
     * RemoteServiceException$ForegroundServiceDidNotStopInTimeException 杀掉整个进程。
     * 2026-11-13 08:00:10 线上崩溃即此路径(Process-Runtime 15493976ms, 与 08:00 早报闹钟同一秒),
     * 该轮早报任务被连带打断且未留存档。
     * 此处兜底: 记录审计 + 移除前台通知 + 自停, 保进程活着, 剩余工作交给看门狗与下次闹钟。
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int) {
        handleFgsTimeout(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}