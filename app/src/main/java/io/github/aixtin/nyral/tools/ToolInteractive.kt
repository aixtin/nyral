package io.github.aixtin.nyral.tools

import android.content.Context
import org.json.JSONObject
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.gate.PermGate
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.saveSession
import io.github.aixtin.nyral.model.AskUserConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tasks.TimerKeepAliveService
import io.github.aixtin.nyral.tasks.TimerRecovery
import io.github.aixtin.nyral.tasks.TimerScheduler
import io.github.aixtin.nyral.tasks.TimerTaskDb
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.bubble

internal fun ToolExecutor.askUser(context: Context, argRaw: String): String {
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { return "参数格式错误(需 JSON: question/options/allow_custom)" }
    val q = j.optString("question").trim()
    if (q.isEmpty()) return "请指定 question(要向使用者确认的问题)"
    val opts = ArrayList<String>()
    val arr = j.optJSONArray("options")
    if (arr != null) for (i in 0 until arr.length()) {
        val o = arr.optString(i).trim()
        if (o.isNotEmpty()) opts.add(o)
    }
    if (opts.size < 2) return "请提供至少 2 个候选选项(options)"
    val allowCustom = j.optBoolean("allow_custom", true)
    // 总开关: 使用者关闭澄清后, AI 不得再弹窗, 自行判断继续
    if (!AskUserConfig.enabled(context)) {
        return "[ask_user 已关闭] 使用者开启了「无需澄清」模式, 请基于已有信息自行判断继续, 不要再次调用 ask_user"
    }
    val cb = LocalEngine.onAskUser
    if (cb == null) {
        return "[ask_user] 需要向你确认: $q (当前无界面可弹窗, AI 请基于已有信息自行判断继续)"
    }
    // 超时/取消兜底(2026-10-31): 使用者不响应时不再永久挂起整轮(此前停止按钮软停也断不开该阻塞)。
    // 桥接回调在独立线程等待, 主等待循环 200ms 粒度轮询 取消/超时(2分钟)。
    val latch = java.util.concurrent.CountDownLatch(1)
    val answer = java.util.concurrent.atomic.AtomicReference<String>()
    Thread {
        try { answer.set(cb(q, opts, allowCustom)) } catch (e: Exception) { answer.set("[ask_user 异常] ${e.message}") }
        latch.countDown()
    }.apply { isDaemon = true; name = "nyral-askuser"; start() }
    val deadline = System.currentTimeMillis() + 120_000L
    while (true) {
        if (LocalEngine.cancelRequested) return "[已停止] ask_user 等待被使用者中断"
        if (latch.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) break
        if (System.currentTimeMillis() > deadline) {
            return "[ask_user 超时] 使用者 2 分钟内未响应, 请基于已有信息自行判断继续, 不要再次调用 ask_user"
        }
    }
    return answer.get() ?: "[ask_user 无返回]"
}

/**
 * AI 创建任务(2026-10-13): 分析 goal 后列出危险工具授权清单+用途,
 * 弹 task_create 壳(共用弹窗底座)由使用者打包批准; 批准后创建任务并预授权, 拒绝零残留。
 * 权限生命周期=任务生命周期: 删除/停用任务时授权同步回收(阶段3)。
 */
internal fun ToolExecutor.timerTaskCreate(context: Context, argRaw: String, silent: Boolean): String {
    // 静默创建强制拒绝: 定时任务创建必须使用者当面确认, 无人值守场景不允许
    if (silent) {
        return "【安全确认】静默定时任务不允许创建新定时任务(创建必须使用者当面确认)。请直接在当前轮执行目标, 不要调用 timer_task_create。"
    }
    val j = try { JSONObject(argRaw.trim()) } catch (e: Exception) { return "参数格式错误(需 JSON: name/goal/cron/allow_tools)" }
    val name = j.optString("name", "").trim()
    val goal = j.optString("goal", "").trim()
    // 一次性提醒(2026-12-21): at 传绝对日期时间, cron 传每日重复; cron 里直接写日期时间也认,
    // 模型不用先想清楚该用哪个键, 一次调用就办成
    val at = j.optString("at", "").trim()
    val cron = j.optString("cron", "").trim()
    val fullCron = TimerScheduler.normalizeTrigger(at.ifEmpty { cron })
    if (name.isEmpty() || goal.isEmpty()) return "请填写 name(任务名) 与 goal(任务目标)"
    val nowText = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date())
    if (fullCron == null) return "触发时间格式错误。一次性提醒用 at=\"2027-01-01 11:00\"(某天某时, 只响一次); " +
        "每日重复用 cron=\"每天 09:00\"。现在是 $nowText, 请按这个格式重新调用 timer_task_create。"
    val onceAt = TimerScheduler.onceAt(fullCron)
    if (onceAt != null && onceAt <= System.currentTimeMillis()) {
        return "这个时间已经过去了: 你定的是 $fullCron, 现在是 $nowText(手机本地时间)。" +
            "没有创建任务。请跟使用者确认他真正想要的日期时间(比如是不是明天或下周的同一时刻), 确认后再重新调用。"
    }
    // 解析授权清单: key 必须命中 ALLOW_CATALOG(严格校验, 不静默过滤), 越权/未知名直接报错让 AI 修正
    val reqs = ArrayList<Pair<String, String>>()  // (key, reason)
    val arr = j.optJSONArray("allow_tools")
    if (arr != null) for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val k = SecurityConfig.normalizeAllowKey(o.optString("key", "").trim())
        val r = o.optString("reason", "").trim()
        if (k.isEmpty()) return "参数错误: allow_tools 第 ${i + 1} 项缺少 key"
        if (k !in SecurityConfig.ALLOW_CATALOG) {
            return "参数错误: allow_tools key \"$k\" 不在授权目录 ALLOW_CATALOG 中, 请改用以下合法 key 之一: ${SecurityConfig.ALLOW_CATALOG.keys.joinToString(", ")}。请修正参数后重新调用 timer_task_create。"
        }
        if (reqs.none { it.first == k }) {
            reqs.add(k to r)
        }
    }
    val keys = reqs.joinToString(",") { it.first }
    // 组装 task_create 壳正文: 任务概要 + 权限清单(用途仅展示不落库)
    // 落库的时间描述是中文规范形, 确认框里按界面语言重新说一遍, 不把存储格式甩给使用者
    val trigger = if (onceAt != null)
        context.getString(R.string.sec_task_once,
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(onceAt)))
    else context.getString(R.string.sec_task_daily,
        TimerScheduler.hhmmOf(fullCron)?.let { "%02d:%02d".format(it.first, it.second) } ?: fullCron)
    val sb = StringBuilder()
    sb.append(context.getString(R.string.sec_task_head, name, trigger, goal))
    if (reqs.isEmpty()) {
        sb.append(context.getString(R.string.sec_task_no_auth))
    } else {
        sb.append(context.getString(R.string.sec_task_auth_head, reqs.size))
        reqs.forEachIndexed { i, (k, r) ->
            sb.append("  ${i + 1}. $k — ")
                .append(if (r.isBlank()) context.getString(R.string.sec_task_no_reason) else r).append('\n')
        }
    }
    sb.append(context.getString(R.string.sec_task_footer))
    val approved = SecurityUi.request(
        context,
        tool = "timer_task_create",
        arg = argRaw.take(200),
        risk = SecurityConfig.RiskLevel.HIGH,
        template = "task_create",
        title = context.getString(R.string.sec_task_title),
        body = sb.toString(),
        allowLabel = context.getString(R.string.req_allow_task),
        rejectLabel = context.getString(R.string.req_reject),
        decision = { }
    )
    if (approved != true) {
        return "【安全确认】使用者拒绝或未确认创建定时任务「$name」, 未产生任何数据残留。请停止创建, 直接向使用者说明。"
    }
    // 权限抽屉(2026-12-22): 按任务内容算缺项, 底部抽屉格子去授权, 模型在此挂起等结果。
    // 不许模型传话; 放行档也照样弹(放行≠系统权限); 取消=任务不建, 跳过=照建。
    val act = (context as? android.app.Activity) ?: SecurityUi.foregroundActivity()
    var permNote = ""
    if (act != null) {
        val (missing, forbidden) = PermGate.timerNeeds(act, goal + " " + name, reqs.map { it.first })
        val outcome = PermGate.blocking(
            context = act,
            specs = missing,
            titleFor = { n -> act.getString(R.string.perm_drawer_task_title, n) },
            skipLabel = act.getString(R.string.perm_drawer_skip_create),
            cancelLabel = act.getString(R.string.perm_drawer_cancel_task),
            forbiddenNames = forbidden.map { it.name }
        )
        if (outcome.kind == PermGate.Kind.CANCELLED) {
            return "【权限】使用者在权限抽屉取消了任务「$name」" +
                (if (outcome.missing.isEmpty()) "" else "（还缺：${outcome.missing.joinToString("、")}）") +
                "，任务未创建。请停止，不要绕路、不要降级替代，直接向使用者说明。" +
                PermGate.outcomeNote(outcome)
        }
        permNote = PermGate.outcomeNote(outcome)
    }
    val created = try {
        val db = TimerTaskDb(context)
        val id = db.insert(name, goal, fullCron, keys)
        val sessionId = MemoryDb(context).saveSession(name, emptyList(), kind = MemoryDb.KIND_TIMER)
        db.bindSession(id, sessionId)
        TimerScheduler.schedule(context, id, fullCron)
        if (onceAt != null && onceAt <= System.currentTimeMillis()) {
            TimerRecovery.sweepCatchUpAsync(context, "once_created_due")
        }
        SecurityConfig.audit(context, "timer_task_register", "$name / $goal / $keys", "user", "bubble")
        TimerKeepAliveService.ensure(context)
        true
    } catch (e: Exception) {
        Diag.e("TimerTaskCreate", "创建失败: ${e.message}")
        false
    }
    return if (!created) {
        "定时任务创建失败(内部异常), 未产生残留。请检查日志后重试或改用普通轮次执行。"
    } else {
        "定时任务「$name」已创建并预授权(" +
            (if (reqs.isEmpty()) "无危险工具"
            else reqs.joinToString("、") { "${it.first}(${it.second})" }) + "), $fullCron " +
            (if (onceAt != null) "执行一次(到点先弹提醒通知, 响完任务自动删除; 关机错过会在醒来后补响并说明迟到)" else "静默执行") +
            "; 删除/停用任务时授权同步回收。" + permNote
    }
}
