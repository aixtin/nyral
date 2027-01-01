package io.github.aixtin.nyral.tasks

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.aixtin.nyral.Diag as Log
import java.util.Calendar
import java.util.TimeZone
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add

/**
 * 任务调度器(2026-10-11, v2 setAlarmClock 版):
 * Android M+ 用 AlarmManager.setAlarmClock(系统闹钟级)注册任务, 到点唤醒 TimerWakeReceiver,
 * 由它拉起 TaskService 静默执行。
 * setAlarmClock 豁免 Doze/App Standby/battery saver 攒批, 厂商代理层(如 ColorOS
 * OplusAlarmAdjustment 后台代理)对系统闹钟白名单放行, 避免后台任务被推迟到天级。
 * 代价: 系统状态栏/设置会展示"下一个闹钟", 点击跳转定时任务列表页。
 * cron_desc 支持两种格式: "每天 HH:mm"(每日重复)与 "一次 yyyy-MM-dd HH:mm"(2026-12-21 一次性提醒,
 * 可带 :ss)。一次性不新开数据库字段 —— 触发时刻本身就是槽位, 闹钟/闸门/补跑/台账全按槽位记账,
 * 文本里带全日期还能让任务列表直接可读; 时区/时间被改时按手机本地钟点重新解释, 正是提醒该有的语义。
 */
object TimerScheduler {

    private const val ACTION_WAKE = "io.github.aixtin.nyral.action.TIMER_WAKE"

    /** showIntent 固定 requestCode, 与 taskId 广播 requestCode 区分开 */
    private const val SHOW_REQUEST_CODE = 0x2001

    /** 期望触发时刻锚点(2026-11-10): PendingIntent 记录在 force-stop 后仍会残留, 单靠 FLAG_NO_CREATE 会误判"闹钟齐全" */
    private const val ANCHOR_PREFS = "timer_alarm_anchor"

    /** 锚点宽限: 到点被消费后若执行链没及时续期, 超过该时长即视为丢失, 允许自愈重排 */
    private const val ANCHOR_GRACE_MS = 10 * 60 * 1000L

    private fun anchorKey(taskId: Long) = "t:$taskId"

    private fun writeAnchor(context: Context, taskId: Long, at: Long) {
        context.getSharedPreferences(ANCHOR_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(anchorKey(taskId), at).apply()
    }

    private fun clearAnchor(context: Context, taskId: Long) {
        context.getSharedPreferences(ANCHOR_PREFS, Context.MODE_PRIVATE).edit()
            .remove(anchorKey(taskId)).apply()
    }

    private fun readAnchor(context: Context, taskId: Long): Long =
        context.getSharedPreferences(ANCHOR_PREFS, Context.MODE_PRIVATE)
            .getLong(anchorKey(taskId), 0L)

    /** 一次性触发(2026-12-21): "一次 2027-01-01 11:00", 秒可选。落库一律用这个规范形 */
    private val ONCE_RE = Regex("""一次(?:性)?\s*(\d{4})[-/](\d{1,2})[-/](\d{1,2})[ T]+(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    /** 工具入参的宽松形: 前缀可省, 模型直接传 "2027-01-01 11:00" 就行 */
    private val ONCE_INPUT_RE = Regex("""(?:一次(?:性)?\s*)?(\d{4})[-/](\d{1,2})[-/](\d{1,2})[ T]+(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    private val DAILY_INPUT_RE = Regex("""(?:每天\s*)?(\d{1,2}):(\d{2})""")

    fun isOnce(cronDesc: String): Boolean = cronDesc.trim().startsWith("一次")

    /** 一次性触发的日期时间分量 [年,月,日,时,分,秒]; 格式不对或日期不存在(如 2 月 30 号)返回 null */
    fun onceParts(cronDesc: String): IntArray? {
        val m = ONCE_RE.matchEntire(cronDesc.trim()) ?: return null
        return validParts(m)
    }

    private fun validParts(m: MatchResult): IntArray? {
        val v = intArrayOf(
            m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
            m.groupValues[4].toInt(), m.groupValues[5].toInt(),
            m.groupValues[6].toIntOrNull() ?: 0
        )
        return try {
            java.time.LocalDateTime.of(v[0], v[1], v[2], v[3], v[4], v[5])
            v
        } catch (e: Exception) {
            null
        }
    }

    /** 一次性触发的绝对时刻(手机本地时区解释墙上钟点); 非一次性或解析失败返回 null */
    fun onceAt(cronDesc: String, timeZone: TimeZone = TimeZone.getDefault()): Long? {
        val v = onceParts(cronDesc) ?: return null
        return java.time.LocalDateTime.of(v[0], v[1], v[2], v[3], v[4], v[5])
            .atZone(timeZone.toZoneId()).toInstant().toEpochMilli()
    }

    /**
     * 工具入参归一化(2026-12-21): "每天 09:00"/"09:00" -> 每日重复;
     * "2027-01-01 11:00"(可带"一次"前缀/T 分隔/秒) -> "一次 2027-01-01 11:00"。
     * 认不出来返回 null, 由工具层把两种格式一起报错给模型, 不猜。
     */
    fun normalizeTrigger(raw: String): String? {
        val t = raw.trim()
        ONCE_INPUT_RE.matchEntire(t)?.let { m ->
            val v = validParts(m) ?: return null
            val base = String.format(
                java.util.Locale.US, "一次 %04d-%02d-%02d %02d:%02d", v[0], v[1], v[2], v[3], v[4]
            )
            return if (v[5] > 0) base + String.format(java.util.Locale.US, ":%02d", v[5]) else base
        }
        DAILY_INPUT_RE.matchEntire(t)?.let { m ->
            val hh = m.groupValues[1].toInt()
            val mm = m.groupValues[2].toInt()
            if (hh !in 0..23 || mm !in 0..59) return null
            return String.format(java.util.Locale.US, "每天 %02d:%02d", hh, mm)
        }
        return null
    }

    /** 解析触发表达式 -> Calendar 目标时刻; 每日取下一次, 一次性取它本身(已过也原样返回); 失败返回 null */
    fun parseCron(cronDesc: String): Calendar? {
        if (isOnce(cronDesc)) {
            val at = onceAt(cronDesc) ?: run { Log.e("TimerScheduler", "一次性时刻无法解析: $cronDesc"); return null }
            return Calendar.getInstance().apply { timeInMillis = at }
        }
        val m = Regex("每天\\s*(\\d{1,2}):(\\d{2})").find(cronDesc.trim()) ?: run { Log.e("TimerScheduler", "表达式无法解析: $cronDesc"); return null }
        val hh = m.groupValues[1].toIntOrNull() ?: return null
        val mm = m.groupValues[2].toIntOrNull() ?: return null
        if (hh !in 0..23 || mm !in 0..59) return null
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hh)
            set(Calendar.MINUTE, mm)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            // 目标时刻已过 -> 顺延到明天
            if (timeInMillis <= System.currentTimeMillis()) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
    }

    /** 早投递栅栏(2026-11-14, 第二批): 系统允许的提前量, 早于此即判为"提前投递", 不算本 slot 的合法出发 */
    const val EARLY_SLACK_MS = 5_000L

    /** 下次触发时刻(毫秒): 今天的 HH:mm 未过则今天, 已过则明天; 表达式无法解析返回 0 */
    fun nextRunAt(cronDesc: String): Long = parseCron(cronDesc)?.timeInMillis ?: 0L

    /**
     * 从锚点所在自然日开始, 按指定时区的每日 HH:mm 逐日前移到 now 之后。
     * 每天从 LocalDate 与 HH:mm 重新解析，避免 DST gap 归一化污染后续日期。
     */
    internal fun nextDailyRunAt(
        cronDesc: String,
        anchor: Long,
        now: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val hm = hhmmOf(cronDesc) ?: return null
        val zone = timeZone.toZoneId()
        var date = java.time.Instant.ofEpochMilli(anchor).atZone(zone).toLocalDate()
        while (true) {
            // 每天从 LocalDate + HH:mm 重新解析，避免春季 02:30 被归一成 03:30 后污染后续日期。
            val candidate = date.atTime(hm.first, hm.second).atZone(zone).toInstant().toEpochMilli()
            if (candidate > now) return candidate
            date = date.plusDays(1)
        }
    }

    /** 解析 "每天 HH:mm" -> (时, 分); 失败返回 null */
    fun hhmmOf(cronDesc: String): Pair<Int, Int>? {
        val m = Regex("每天\\s*(\\d{1,2}):(\\d{2})").find(cronDesc.trim()) ?: return null
        val hh = m.groupValues[1].toIntOrNull() ?: return null
        val mm = m.groupValues[2].toIntOrNull() ?: return null
        if (hh !in 0..23 || mm !in 0..59) return null
        return hh to mm
    }

    /** now 所在自然日的目标时刻 */
    private fun targetOfDay(now: Long, hh: Int, mm: Int): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hh)
            set(Calendar.MINUTE, mm)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /**
     * 最近一个"已经到期"的 slot(2026-11-14, 第二批): 以固定的每日时刻为锚反推, 不再从 now 实时推算下一次。
     * 这是问题 2「一天两次触发」的根因修法 —— 07:52 被提前投递时归属的是"昨天 08:00"这个 slot,
     * 08:00 才是"今天 08:00", 两者互不冒充; 同一个 slot 被投递两次则第二次必然被占位挡住。
     */
    fun latestDueSlot(cronDesc: String, now: Long): Long {
        // 一次性只有一个槽位就是它本身; 还没到点就没有到期槽位(0), 补跑/对账据此跳过
        if (isOnce(cronDesc)) {
            val at = onceAt(cronDesc) ?: return 0L
            return if (now + EARLY_SLACK_MS >= at) at else 0L
        }
        val hm = hhmmOf(cronDesc) ?: return 0L
        val today = targetOfDay(now, hm.first, hm.second)
        if (now + EARLY_SLACK_MS >= today) return today
        return Calendar.getInstance().apply {
            timeInMillis = today
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis
    }

    /** 提前投递判定(2026-11-14, 第二批): now 比今天目标时刻早出 EARLY_SLACK_MS 以上 */
    fun isEarlyDelivery(cronDesc: String, now: Long): Boolean {
        if (isOnce(cronDesc)) {
            val at = onceAt(cronDesc) ?: return false
            return now + EARLY_SLACK_MS < at
        }
        val hm = hhmmOf(cronDesc) ?: return false
        return now + EARLY_SLACK_MS < targetOfDay(now, hm.first, hm.second)
    }

    /** slot 可读格式化, 仅供日志/审计 */
    fun fmtSlot(ts: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(ts))

    /** 注册/刷新任务闹钟; 成功即写入期望触发时刻锚点(2026-11-10) */
    fun schedule(context: Context, taskId: Long, cronDesc: String) {
        val cal = parseCron(cronDesc) ?: return
        // 已到期的一次性不排过去的闹钟(系统会立刻投递, 与补跑撞成双投递); 交给补跑链路带"迟到"标记执行
        if (isOnce(cronDesc) && cal.timeInMillis <= System.currentTimeMillis()) {
            Log.i("TimerScheduler", "一次性任务 $taskId 已到期($cronDesc), 不排闹钟, 交补跑")
            clearAnchor(context, taskId)
            return
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context, taskId)
        try {
            am.cancel(pi)

                // 系统闹钟级(无需 SCHEDULE_EXACT_ALARM 权限), 厂商代理不敢动
                val showPi = PendingIntent.getActivity(
                    context,
                    SHOW_REQUEST_CODE,
                    Intent(context, TimerTaskActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(
                    AlarmManager.AlarmClockInfo(cal.timeInMillis, showPi),
                    pi
                )

            writeAnchor(context, taskId, cal.timeInMillis)
        } catch (e: Exception) {
            // 兜底降级(2026-11-10 改): 有精确闹钟权限走 setExactAndAllowWhileIdle, 没有才退 inexact 窗口,
            // 抄 MacroDroid Lnq;.d(J,Z,PendingIntent) 的现场探测思路, 不对权限做任何假定
            try {
                val canExact = am.canScheduleExactAlarms()
                if (canExact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
                } else {
                    am.setWindow(AlarmManager.RTC_WAKEUP, cal.timeInMillis, 10 * 60 * 1000L, pi)
                }
                writeAnchor(context, taskId, cal.timeInMillis)
            } catch (e2: Exception) {
                Log.e("TimerScheduler", "schedule 失败: ${e2.message}")
                clearAnchor(context, taskId)
            }
        }
    }

    /** 取消任务闹钟 */
    fun cancel(context: Context, taskId: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context, taskId))
        clearAnchor(context, taskId)
    }

    /**
     * 闹钟是否仍在册(2026-11-10): 用 FLAG_NO_CREATE 探测 PendingIntent 是否还存在。
     * 语义刻意做窄: 返回 false => 一定没排(重启/进程被杀/被系统清理后 PendingIntent 记录消失);
     * 返回 true 只代表"排过", 不代表闹钟没被消费 —— 但足以区分"重启后全丢"这个主场景,
     * 且避免周期任务每次 tick 都无条件重置闹钟。
     */
    fun hasAlarm(context: Context, taskId: Long): Boolean {
        val intent = Intent(context, TimerWakeReceiver::class.java)
            .setAction(ACTION_WAKE)
            .putExtra("task_id", taskId)
        val exists = try {
            PendingIntent.getBroadcast(
                context,
                (taskId and 0x7FFFFFFF).toInt(),
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) != null
        } catch (e: Exception) {
            false
        }
        if (!exists) return false
        // 2026-11-10 修复: force-stop / 厂商清理只移除 AlarmManager 里的闹钟, PendingIntentRecord 仍残留,
        // 只看 FLAG_NO_CREATE 会误判"齐全"导致永不重排(红米实测 force-stop 后 dumpsys alarm=0 却报齐全)。
        // 故叠加期望触发时刻锚点: 锚点缺失(旧版遗留)或已过期超宽限 => 判定丢失, 交给上层重排。
        val anchor = readAnchor(context, taskId)
        if (anchor <= 0L) return false
        return System.currentTimeMillis() <= anchor + ANCHOR_GRACE_MS
    }

    private fun pendingIntent(context: Context, taskId: Long): PendingIntent {
        val intent = Intent(context, TimerWakeReceiver::class.java)
            .setAction(ACTION_WAKE)
            .putExtra("task_id", taskId)
        return PendingIntent.getBroadcast(
            context,
            (taskId and 0x7FFFFFFF).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 触发即续期(2026-11-14 fix): 以锚点为基准逐日前移, 保证本轮中断后下一轮仍被安排 */
    fun rescheduleNext(context: Context, taskId: Long, cronDesc: String = "") {
        // 一次性没有"下一次": 还没到点说明是早投递被闸门拦了, 按原时刻重排; 已到点就清锚点收摊,
        // 任务行由执行终态删除(中途被杀则留着, 补跑的僵尸判据会接管)
        if (isOnce(cronDesc)) {
            val at = onceAt(cronDesc) ?: return
            if (at > System.currentTimeMillis()) {
                writeAnchor(context, taskId, at)
                scheduleOnce(context, taskId, at)
            } else {
                clearAnchor(context, taskId)
            }
            return
        }
        val anchor = readAnchor(context, taskId)
        if (anchor <= 0L) {
            // 第二批(2026-11-14): 锚点缺失(被清/旧版遗留)时退化为按表达式重排,
            // 否则闸门拦截后既不执行也不再排, 任务会永久失调度
            if (cronDesc.isNotEmpty()) {
                Log.w("TimerScheduler", "续期: task=$taskId 锚点缺失, 按表达式重排")
                schedule(context, taskId, cronDesc)
            } else {
                Log.w("TimerScheduler", "续期跳过 task=$taskId: 锚点缺失且无表达式")
            }
            return
        }
        val now = System.currentTimeMillis()
        val next = if (cronDesc.isNotEmpty()) nextDailyRunAt(cronDesc, anchor, now) else null
        if (cronDesc.isNotEmpty() && next == null) {
            Log.w("TimerScheduler", "续期: task=$taskId 表达式无效, 按原锚点逐日降级")
        }
        var ts = next ?: anchor
        // 无表达式的旧调用及无效表达式保留原锚点自愈, 不让任务静默失调度。
        if (next == null) {
            while (ts <= now) ts += 86_400_000L
        }
        writeAnchor(context, taskId, ts)
        scheduleOnce(context, taskId, ts)
    }

    /** 单次注册闹钟(不写锚点), 供触发即续期使用 */
    private fun scheduleOnce(context: Context, taskId: Long, atMs: Long) {
        val pi = pendingIntent(context, taskId)
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

                val showPi = PendingIntent.getActivity(
                    context, SHOW_REQUEST_CODE,
                    Intent(context, TimerTaskActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, showPi), pi)

            Log.i("TimerScheduler", "续期到 ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(atMs))}")
        } catch (e: Exception) {
            Log.e("TimerScheduler", "续期失败 task=$taskId: ${e.message}")
        }
    }
}
