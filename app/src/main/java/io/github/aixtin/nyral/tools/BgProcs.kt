package io.github.aixtin.nyral.tools

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 后台进程的登记册和巡逻(2026-12-21)。三层一次做完, 因为少任何一层都会漏。
 *
 * 背景很实际: Agent 留下的死循环能在没人看管时烧上大半天。手机这边没人替
 * Nyral 收拾——Termux 故意不管后台子进程(Exit 都留着它们), 安卓的 phantom killer
 * 数的是进程个数, 够不着单核死循环, CPU 检查又豁免挂前台服务的 Termux, 国产 ROM
 * 的冻结只是暂停作案。所以三层自己做:
 *
 *  1. 默认清场在执行层: Termux 看守脚本和 ProcGuard 在命令正常返回时清掉这次命令
 *     的进程组残余(nohup & 的孩子活不过命令)。只清咱们自己的进程组, 使用者自己在
 *     Termux 里跑着的东西一根汗毛不碰。
 *  2. 登记带租约在这个文件: 她真想留后台就走 background 参数正式登记, 记 pid、
 *     干什么的、租约多久。默认两小时, 上限十二小时, 到期巡逻自动停。不登记的
 *     后台活不过命令, 这不是求她自觉, 是机制本身。
 *  3. 巡逻先斩后奏也在这个文件: 有登记或嫌疑时每十分钟醒一次, 靠通道采样
 *     /proc/<pid>/stat 的累计 CPU, 两次采样就是占用率。持续满核又没有产出在长,
 *     直接停掉再通知使用者把账说清。长计算放宽得多。
 *
 * 逃逸的口径说老实话: 这套治的是无心的死循环, 拦不住铁了心要绕的最高权限。
 * 命令带的环境标记(NYRAL_TASK_ID)会被 setsid/daemon 化的孩子继承, 巡逻靠它能
 * 认出没登记的逃逸者并报账; 但清掉环境再 daemon 化、或者在 Termux 里 su 上去
 * (使用者给 Termux 本身授了 root 的折腾党常见), Nyral 没 root 时连看都未必看得见,
 * 更别说杀。那几条路靠前面的门(确认框醒目挑明升权、黑名单连脚本文件一起扫)和
 * 后面的账(看得见就报, 杀不掉不假装杀了), 不在这里假装百分之百。
 *
 * 巡逻全是本地活儿, 不花使用者的 key。通道冷了问不到话就跳过这一轮——Termux 被
 * 冻结或杀掉时它里面的东西也烧不起来, 为巡逻去把使用者的小窗和通知搅动不值当。
 */
object BgProcs {
    internal const val DEFAULT_LEASE_MIN = 120
    internal const val MAX_LEASE_MIN = 12 * 60
    internal const val PATROL_MS = 10L * 60 * 1000
    // 满核的线: 一颗核的 85%。采样间隔本身就是持续时间——十分钟巡逻一次, 区间里
    // 平均 85% 就是实打实烧满了十分钟, 不是一阵风。间隔太短的样本不判, 免得
    // 手动连点巡逻把刚起步的正常活儿判死。
    internal const val HOT_CORES = 0.85
    internal const val HOT_MIN_INTERVAL_MS = 5L * 60 * 1000
    internal const val NO_GROWTH_BYTES = 1024L
    // 长计算: 满核本身是它的工作, 只有日志两小时没长过才轮得到巡逻动手
    internal const val LONG_QUIET_MS = 2L * 3600 * 1000
    // 没登记的逃逸者闲着也不该永久住下, 但给够宽限: 使用者可能正用着她忘了登记的服务
    internal const val ESCAPEE_IDLE_MS = 30L * 60 * 1000
    private const val FILE = "bg_procs.json"
    private const val NOTIF_ID = 42021

    /** 正在前台跑的命令 id。巡逻扫描会看见它们(和巡逻自己), 不能当逃逸者。 */
    val activeTasks: MutableSet<String> = ConcurrentHashMap.newKeySet()
    // 巡逻算账时扫描命令自己刚收口, 活动表里已经没它了, 快照里却还有它的看守和
    // sleep——真机上当场撞见过。刚结束三分钟内的命令也算活动, 真逃逸的下一轮还在
    private val recentTasks = ConcurrentHashMap<String, Long>()
    fun finishTask(id: String) {
        activeTasks.remove(id); recentTasks[id] = System.currentTimeMillis()
        recentTasks.entries.removeIf { System.currentTimeMillis() - it.value > 600_000 }
    }
    internal fun taskBusy(id: String, now: Long): Boolean =
        id in activeTasks || (recentTasks[id]?.let { now - it < 180_000 } == true)

    internal class Entry(
        var id: String, var pid: Int, var channel: String, var root: Boolean,
        var label: String, var startedAt: Long, var leaseUntil: Long,
        var longCompute: Boolean, var logPath: String, var escalated: Boolean,
        var startTicks: Long = -1, var lastCpuTicks: Long = -1, var lastSampleAt: Long = 0,
        var lastLogBytes: Long = 0, var lastGrowthAt: Long = 0
    )

    internal class Suspect(
        var pid: Int, var channel: String, var taskId: String, var comm: String,
        var startTicks: Long, var firstSeen: Long,
        var lastCpuTicks: Long = -1, var lastSampleAt: Long = 0
    )

    internal class Proc(val pid: Int, val pgrp: Int, val cpuTicks: Long,
                        val startTicks: Long, val marker: String, val comm: String)

    // ===== 纯判定, 单测钉门槛 =====

    internal fun leaseMinutes(requested: Int): Int =
        if (requested <= 0) DEFAULT_LEASE_MIN else requested.coerceIn(1, MAX_LEASE_MIN)

    /** 区间 CPU 占用, 单位是核数(1.0 = 烧满一颗)。样本对不上时返回 null, 不猜。 */
    internal fun cpuCores(prevTicks: Long, prevAt: Long, ticks: Long, now: Long,
                          clkTck: Long): Double? {
        if (prevTicks < 0 || prevAt <= 0 || clkTck <= 0 || now <= prevAt || ticks < prevTicks) return null
        return (ticks - prevTicks) * 1000.0 / clkTck / (now - prevAt)
    }

    enum class Verdict { KEEP, EXPIRED, HOT, ESCAPEE_IDLE }

    internal fun judgeEntry(e: Entry, now: Long, cores: Double?, logBytes: Long): Verdict {
        if (now >= e.leaseUntil) return Verdict.EXPIRED
        val c = cores ?: return Verdict.KEEP
        if (c < HOT_CORES || e.lastSampleAt <= 0 || now - e.lastSampleAt < HOT_MIN_INTERVAL_MS)
            return Verdict.KEEP
        return if (e.longCompute) {
            if (now - maxOf(e.lastGrowthAt, e.startedAt) >= LONG_QUIET_MS) Verdict.HOT else Verdict.KEEP
        } else {
            if (logBytes - e.lastLogBytes <= NO_GROWTH_BYTES) Verdict.HOT else Verdict.KEEP
        }
    }

    internal fun judgeSuspect(s: Suspect, now: Long, cores: Double?): Verdict {
        if (cores != null && cores >= HOT_CORES && s.lastSampleAt > 0 &&
            now - s.lastSampleAt >= HOT_MIN_INTERVAL_MS) return Verdict.HOT
        return if (now - s.firstSeen >= ESCAPEE_IDLE_MS) Verdict.ESCAPEE_IDLE else Verdict.KEEP
    }

    /** 命令像不像会留后台。像的才值得在它之后排一轮巡逻扫描, 普通命令不搅动通道。
     *  除了 shell 的 & 那套, 也认解释器里常见的脱钩写法(os.fork、Popen、新会话、
     *  detached): 脚本文件里用 Python 起的后台, 命令行上一个 & 都不会有。
     *  误报的代价只是一轮扫描, 所以这张表宁可宽一点; 但它终究是认写法, 现拼
     *  字符串、下载完现跑、二进制里面干的事认不全, 对外话术不许比这更满。 */
    internal fun looksBackgrounding(script: String): Boolean =
        Regex("""(^|[^&])&($|[^&])|\b(nohup|setsid|disown|daemon|tmux|screen|crontab|termux-job-scheduler)\b""" +
            """|\bos\.fork\s*\(|\bPopen\s*\(|start_new_session|detached\s*[:=]\s*true|\bdouble_?fork\b""")
            .containsMatchIn(script)

    /** 这条命令会不会留下没登记的后台: 命令本身、它运行的脚本文件一起看。
     *  之前只看命令行, `sh x.sh` 里藏的 nohup 循环连一轮巡逻都排不上, 模型却
     *  照着工具说明保证「巡逻盯着呢」。读不到内容的脚本也算像——看不见就先排
     *  一轮扫描, 扫描认的是进程身上的标记, 不靠猜脚本写了什么。 */
    internal fun mayLeaveBackground(script: String, termux: Boolean): Boolean =
        looksBackgrounding(script) || ScriptRefs.collect(script, termux)
            .any { it.content == null || looksBackgrounding(it.content) }

    /** 确认框里的后台账: 使用者批的不是一条跑完就走的命令, 这事得摆在明面上。
     *  只说事实——跑什么、租多久、日志在哪、到期和失控时谁来停。租约按实际
     *  生效的数写(超上限会被压下来), 不能把模型报的数原样抄给使用者。 */
    internal fun confirmNote(c: Context, label: String, leaseMinRaw: Int, longCompute: Boolean,
                             termux: Boolean): String {
        if (label.isBlank()) return ""
        val lease = leaseMinutes(leaseMinRaw)
        val capped = if (leaseMinRaw > MAX_LEASE_MIN)
            c.getString(R.string.sec_bg_capped, leaseMinRaw) else ""
        val where = c.getString(if (termux) R.string.sec_bg_where_termux else R.string.sec_bg_where_own)
        val patrol = c.getString(if (longCompute) R.string.sec_bg_patrol_long else R.string.sec_bg_patrol)
        return c.getString(R.string.sec_bg_note, label.take(60), lease, capped, patrol, where)
    }

    /**
     * Termux 里升权的写法(su/tsu/sudo 在命令位)。使用者给 Termux 本身授了 root 时,
     * 她一句 su 就绕开 Nyral 这边的全部设计, 所以确认框必须醒目挑明、风险按最高算。
     * 引号掏空再看, echo "su" 不算; su -c '...' 里面的东西黑名单照样整段扫。
     */
    internal fun escalates(script: String): Boolean {
        val bare = script.replace(Regex("""'[^'\n]*'"""), "''")
            .replace(Regex("""\"[^\"\n]*\""""), "\"\"")
        return bare.split(Regex("""[\n;|&]+""")).any { seg ->
            val toks = seg.trim().trim('(', ')').split(Regex("""\s+""")).filter { it.isNotEmpty() }
            var i = 0
            while (i < toks.size && (Regex("""[A-Za-z_][A-Za-z0-9_]*=.*""").matches(toks[i]) ||
                    toks[i] in setOf("command", "exec", "time", "nohup", "env", "then", "do", "else", "!", "setsid"))) i++
            toks.getOrNull(i)?.substringAfterLast('/') in setOf("su", "tsu", "sudo")
        }
    }

    internal fun escalationWarning(c: Context): String = c.getString(R.string.sec_termux_escalation)

    // ===== 登记册落盘 =====

    private fun fileOf(c: Context) = File(c.filesDir, FILE)

    @Synchronized
    internal fun load(c: Context): Triple<MutableList<Entry>, MutableList<Suspect>, MutableSet<String>> {
        val entries = mutableListOf<Entry>(); val suspects = mutableListOf<Suspect>()
        val pending = mutableSetOf<String>()
        try {
            val o = JSONObject(fileOf(c).readText())
            val arr = o.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { e ->
                entries.add(Entry(e.optString("id"), e.optInt("pid"), e.optString("channel"),
                    e.optBoolean("root"), e.optString("label"), e.optLong("startedAt"),
                    e.optLong("leaseUntil"), e.optBoolean("longCompute"), e.optString("logPath"),
                    e.optBoolean("escalated"), e.optLong("startTicks", -1),
                    e.optLong("lastCpuTicks", -1), e.optLong("lastSampleAt"),
                    e.optLong("lastLogBytes"), e.optLong("lastGrowthAt")))
            }
            val sa = o.optJSONArray("suspects") ?: JSONArray()
            for (i in 0 until sa.length()) sa.optJSONObject(i)?.let { s ->
                suspects.add(Suspect(s.optInt("pid"), s.optString("channel"), s.optString("taskId"),
                    s.optString("comm"), s.optLong("startTicks"), s.optLong("firstSeen"),
                    s.optLong("lastCpuTicks", -1), s.optLong("lastSampleAt")))
            }
            val pa = o.optJSONArray("pending") ?: JSONArray()
            for (i in 0 until pa.length()) pending.add(pa.optString(i))
        } catch (_: Exception) {}
        return Triple(entries, suspects, pending)
    }

    @Synchronized
    internal fun save(c: Context, entries: List<Entry>, suspects: List<Suspect>, pending: Set<String>) {
        try {
            val o = JSONObject()
            o.put("entries", JSONArray().also { a -> entries.forEach { e -> a.put(JSONObject()
                .put("id", e.id).put("pid", e.pid).put("channel", e.channel).put("root", e.root)
                .put("label", e.label).put("startedAt", e.startedAt).put("leaseUntil", e.leaseUntil)
                .put("longCompute", e.longCompute).put("logPath", e.logPath)
                .put("escalated", e.escalated).put("startTicks", e.startTicks)
                .put("lastCpuTicks", e.lastCpuTicks).put("lastSampleAt", e.lastSampleAt)
                .put("lastLogBytes", e.lastLogBytes).put("lastGrowthAt", e.lastGrowthAt)) } })
            o.put("suspects", JSONArray().also { a -> suspects.forEach { s -> a.put(JSONObject()
                .put("pid", s.pid).put("channel", s.channel).put("taskId", s.taskId)
                .put("comm", s.comm).put("startTicks", s.startTicks).put("firstSeen", s.firstSeen)
                .put("lastCpuTicks", s.lastCpuTicks).put("lastSampleAt", s.lastSampleAt)) } })
            o.put("pending", JSONArray(pending.toList()))
            fileOf(c).writeText(o.toString())
        } catch (_: Exception) {}
    }

    // ===== 登记启动 =====

    /**
     * 正式登记的后台活儿。脚本写成文件, 启动器用 setsid 把它放进自己的会话——
     * 命令返回时的进程组清场只清命令自己的组, 登记过的在自己的组里, 活得下来
     * 是机制给的, 不是运气。pid 起的时候就记下, daemon 在 ps 里露不露面都不怕。
     */
    fun start(c: Context, script: String, label: String, leaseMinRaw: Int,
              longCompute: Boolean, termux: Boolean, silent: Boolean): String {
        val id = UUID.randomUUID().toString().replace("-", "").take(8)
        val leaseMin = leaseMinutes(leaseMinRaw)
        val root = !termux && (try { ScriptEngine.isRootAvailable() } catch (_: Throwable) { false })
        val dir = if (termux) File(TermuxShell.workDir(), ".nyral_bg/$id")
                  else File(c.filesDir, "bg/$id")
        try {
            dir.mkdirs()
            File(dir, "script.sh").writeText(script)
        } catch (e: Exception) {
            return "[后台登记] 工作目录写不进去(${e.message}), 这条没起。先确认存储没满。"
        }
        val log = File(dir, "log")
        val shell = if (termux) "bash" else "sh"
        val launcher = "export NYRAL_BG_ID=$id\n" +
            "setsid $shell '${dir.absolutePath}/script.sh' > '${log.absolutePath}' 2>&1 < /dev/null &\n" +
            "echo NYRAL_BG_PID=\$!\n"
        val out = if (termux) TermuxShell.run(c, launcher, 60_000, silent = silent, internal = true)
                  else ProcGuard.runSh(c, launcher, 30_000)
        val pid = Regex("""NYRAL_BG_PID=(\d+)""").find(out)?.groupValues?.get(1)?.toIntOrNull()
            ?: return "[后台登记] 没起起来, 通道原话在下面, 照它说的处理, 别换 nohup & 硬凑——不登记的后台命令返回时就会被清场。\n$out"
        val now = System.currentTimeMillis()
        val e = Entry(id, pid, if (termux) "termux" else "local", root,
            label.ifBlank { "后台任务" }.take(60), now, now + leaseMin * 60_000L,
            longCompute, log.absolutePath,
            // 升权藏在脚本文件里也算: 登记册这笔账决定了停不干净时怎么跟使用者交代
            escalates(script) || ScriptRefs.collect(script, termux)
                .any { it.content != null && escalates(it.content) },
            lastGrowthAt = now)
        // 起的时候就采第一个样本, 不然巡逻第一轮没得比, 满核要多等一轮才判得出来
        sample(c, e.channel)?.firstOrNull { it.pid == pid }?.let { p ->
            e.startTicks = p.startTicks; e.lastCpuTicks = p.cpuTicks; e.lastSampleAt = now
        }
        val (entries, suspects, pending) = load(c)
        entries.add(e); save(c, entries, suspects, pending); schedule(c)
        return "[后台已登记] id=$id, pid=$pid, 「${e.label}」在${if (termux) " Termux" else if (root) " root shell" else "本机 shell"}里跑着, " +
            "租约 ${leaseMin} 分钟(到 ${clock(e.leaseUntil)}), 到期巡逻会自动停它, 不用你记着。" +
            (if (longCompute) "登记的是长计算, 巡逻对它放宽: 满核本身不算事, 日志两小时没长过才动手。" else
                "巡逻每十分钟看一眼: 持续烧满一颗核又没有产出在长, 它会先停掉再通知使用者, 所以死循环一般活不过一两轮巡逻" +
                "(通道冷着那轮会跳过, Termux 被系统清掉时它里面的东西也烧不起来; 脚本自己清掉环境标记再脱钩、或者 su 上去的进程, 巡逻未必看得见, 别跟使用者保证百分之百)。") +
            "\n日志在 ${log.absolutePath}, 想看进展就 tail 它。查还在跑什么带 \"background_list\":true, " +
            "自己停带 \"background_stop\":\"$id\"。跟使用者说清它在后台跑、租约到什么时候就行。" +
            if (e.escalated) "\n注意这条脚本里有升权(su/tsu/sudo): 登记册记的是启动它的那个进程, su 之后的东西 Nyral 没 root 时未必杀得掉, 巡逻看得见会报账, 别跟使用者保证能干净停掉。" else ""
    }

    fun list(c: Context): String {
        val (entries, suspects, _) = load(c)
        if (entries.isEmpty() && suspects.isEmpty())
            return "[后台登记册] 空的, 现在没有登记在跑的后台活儿。"
        val now = System.currentTimeMillis()
        val lines = entries.map { e ->
            "- id=${e.id} pid=${e.pid} 「${e.label}」(${e.channel}${if (e.root) "/root" else ""}" +
                "${if (e.longCompute) ", 长计算" else ""}) 跑了 ${TermuxWatch.fmtHuman(now - e.startedAt)}, " +
                "租约到 ${clock(e.leaseUntil)}(还剩 ${TermuxWatch.fmtHuman((e.leaseUntil - now).coerceAtLeast(0))}), 日志 ${e.logPath}"
        } + suspects.map { s ->
            "- 没登记的残留 pid=${s.pid} ${s.comm}(${s.channel}, 命令 ${s.taskId} 带出来的, " +
                "巡逻盯着它, 满核或住满半小时就停)"
        }
        return "[后台登记册] " + TermuxShell.stamp() + "\n" + lines.joinToString("\n") +
            "\n停哪个带 \"background_stop\":\"<id>\"。登记册是实测前的账, 进程可能已经自己跑完了, 巡逻下一轮会对账清掉。"
    }

    fun stop(c: Context, id: String): String {
        val (entries, suspects, pending) = load(c)
        val e = entries.firstOrNull { it.id == id }
            ?: return "[后台登记册] 没有 id=$id 这条。带 \"background_list\":true 看看现在都有什么, 别凭记忆猜 id。"
        // 先扫一眼拿实测组号再杀; 通道冷着扫不到就退回 pid(登记的是 setsid 组长, 通常就是它)
        val pgrp = sample(c, e.channel)?.firstOrNull { it.pid == e.pid }?.pgrp ?: e.pid
        val gone = kill(c, e.channel, e.root, e.pid, pgrp)
        entries.remove(e); save(c, entries, suspects, pending); schedule(c)
        return if (gone) "[后台已停] 「${e.label}」(id=$id, pid=${e.pid})的进程组停掉了, 登记册也清了。日志还留着在 ${e.logPath}。"
            else "[后台没停干净] 「${e.label}」(id=$id, pid=${e.pid})我发了终止, 但通道那边确认不了它真没了" +
                (if (e.escalated) "——这条脚本里有 su, root 的进程 Nyral 没 root 时确实杀不掉" else "——通道可能冷着") +
                "。登记册先清了, 但别跟使用者说停干净了: 请他打开 Termux 看一眼, 还在烧就他亲手杀, 或者等 Termux 小窗挂着时你再查一次。"
    }

    /** 下次用通道时缀在结果后面的登记册摘要。空册子一个字不加, 不刷存在感。 */
    fun summary(c: Context): String {
        val (entries, _, _) = load(c)
        if (entries.isEmpty()) return ""
        return "\n[后台登记册: " + entries.joinToString("; ") {
            "${it.id}「${it.label}」租约到 ${clock(it.leaseUntil)}"
        } + "。查细节带 background_list, 别忘了它们还占着手机]"
    }

    internal fun clock(ts: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(ts))

    /** 命令像会留后台时排一轮巡逻扫描(连它运行的脚本文件一起看)。普通命令不排, 通道不白搅动。 */
    fun noteCommand(c: Context, channel: String, script: String) {
        if (!mayLeaveBackground(script, channel == "termux")) return
        val (entries, suspects, pending) = load(c)
        if (pending.add(channel)) save(c, entries, suspects, pending)
        schedule(c)
    }

    // ===== 通道采样与杀 =====

    /**
     * 在通道里面扫带咱们标记的进程。§ 是美元符占位, 免得 Kotlin 字符串模板和
     * shell 变量打架。stat 的 comm 在括号里可能带空格, 所以从最后一个 ) 后面数
     * 字段: state=1 pgrp=3 utime=12 stime=13 starttime=20。root 下 /proc 全看得见;
     * 没 root 时 Termux 通道里看得见它自己身份的, su 上去的 root 进程 environ
     * 读不了, 扫不到就是扫不到, 报告里说清, 这里不装。
     */
    internal val SCAN_SCRIPT = """
        for d in /proc/[0-9]*; do
          p=§{d#/proc/}
          e=§(tr '\0' '\n' < §d/environ 2>/dev/null | grep -E '^(NYRAL_BG_ID|NYRAL_TASK_ID)=' | sort | head -1)
          [ -z "§e" ] && continue
          s=§(cat §d/stat 2>/dev/null) || continue
          [ -z "§s" ] && continue
          comm=§{s#*(}; comm=§{comm%)*}
          rest=§{s##*) }
          set -- §rest
          echo "NYRAL_PROC §p §3 §(( §{12} + §{13} )) §{20} §e §comm"
        done
        echo NYRAL_CLK=§(getconf CLK_TCK 2>/dev/null || echo 100)
        echo NYRAL_SCAN_DONE
    """.trimIndent().replace("§", "$")

    internal fun parseScan(out: String): Pair<List<Proc>, Long>? {
        if (!out.contains("NYRAL_SCAN_DONE")) return null
        val clk = Regex("""NYRAL_CLK=(\d+)""").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: 100L
        val procs = out.lineSequence().mapNotNull { l ->
            val m = Regex("""^NYRAL_PROC (\d+) (\d+) (\d+) (\d+) (\S+) ?(.*)$""").find(l.trim())
                ?: return@mapNotNull null
            Proc(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toLong(),
                m.groupValues[4].toLong(), m.groupValues[5], m.groupValues[6].ifBlank { "?" })
        }.toList()
        return procs to clk
    }

    private fun channelRun(c: Context, channel: String, root: Boolean, script: String): String =
        if (channel == "termux") TermuxShell.run(c, script, 60_000, internal = true)
        else ProcGuard.execOutFor(root, script)

    /** 通道冷了/问不到话返回 null, 巡逻跳过这一轮, 不拿旧账下结论。 */
    private fun sample(c: Context, channel: String): List<Proc>? {
        val root = channel == "local" && (try { ScriptEngine.isRootAvailable() } catch (_: Throwable) { false })
        return parseScan(channelRun(c, channel, root, SCAN_SCRIPT))?.first
    }

    /**
     * 杀进程组的脚本。组号用扫描时 /proc 里实测的 pgrp, 不能拿 pid 顶替:
     * 登记的活儿是 setsid 起的, 它自己就是组长, 两者一样; 逃逸者未必——
     * 组长早退了、它只是组里剩下的一个, 按 -$pid 杀会扑空, 它的同组兄弟
     * 全留下来。pgrp 不可信(<=1, 比如已经挂到 init 那组)就只杀 pid 本身,
     * 宁可漏掉兄弟, 不能把不相干的一组端了。验证也连组一起验。
     */
    internal fun killScript(pid: Int, pgrp: Int): String {
        val grp = if (pgrp > 1) pgrp else 0
        val term = (if (grp > 0) "kill -TERM -$grp 2>/dev/null; " else "") + "kill -TERM $pid 2>/dev/null"
        val kill = (if (grp > 0) "kill -KILL -$grp 2>/dev/null; " else "") + "kill -KILL $pid 2>/dev/null"
        val alive = if (grp > 0) "kill -0 $pid 2>/dev/null || kill -0 -$grp 2>/dev/null"
            else "kill -0 $pid 2>/dev/null"
        return "$term; sleep 0.3; $kill; sleep 0.2; " +
            "if $alive; then echo NYRAL_ALIVE; else echo NYRAL_GONE; fi"
    }

    /** 杀进程组并验证。返回 true 才算真没了, 确认不了就老实说确认不了。 */
    private fun kill(c: Context, channel: String, root: Boolean, pid: Int, pgrp: Int = pid): Boolean =
        channelRun(c, channel, root, killScript(pid, pgrp)).contains("NYRAL_GONE")

    // ===== 巡逻 =====

    /**
     * 一轮巡逻。对账(跑完的清册)、到期停、满核无产出先斩后奏、没登记的逃逸者
     * 盯住。返回这轮干了什么的人话, 通知和调试都用它。
     */
    @Synchronized
    fun patrol(c: Context): String {
        val (entries, suspects, pending) = load(c)
        val now = System.currentTimeMillis()
        val reports = mutableListOf<String>()
        val channels = (entries.map { it.channel } + suspects.map { it.channel } + pending).toSet()
        for (channel in channels) {
            val root = channel == "local" && (try { ScriptEngine.isRootAvailable() } catch (_: Throwable) { false })
            val scan = parseScan(channelRun(c, channel, root, SCAN_SCRIPT))
            if (scan == null) continue  // 通道冷着, 它里面的东西也烧不起来, 下一轮再说
            val (procs, clk) = scan
            pending.remove(channel)
            // 这一轮刚停掉的还在旧快照里, 别转头又把它们记成残留; 真没停干净的
            // 下一轮扫描还在, 那时再当残留盯, 一轮都不耽误
            val handledBg = mutableSetOf<String>()
            // 登记的: 对账 + 租约 + 满核
            for (e in entries.filter { it.channel == channel }.toList()) {
                val p = procs.firstOrNull { it.pid == e.pid &&
                    (e.startTicks < 0 || it.startTicks == e.startTicks) }
                if (p == null) { entries.remove(e); handledBg.add(e.id); continue }  // 自己跑完了, 清册不通知
                val logBytes = try { File(e.logPath).length() } catch (_: Exception) { e.lastLogBytes }
                if (logBytes > e.lastLogBytes + NO_GROWTH_BYTES) e.lastGrowthAt = now
                val cores = cpuCores(e.lastCpuTicks, e.lastSampleAt, p.cpuTicks, now, clk)
                when (judgeEntry(e, now, cores, logBytes)) {
                    Verdict.EXPIRED -> {
                        val gone = kill(c, channel, e.root, e.pid, p.pgrp); entries.remove(e); handledBg.add(e.id)
                        reports.add("「${e.label}」租约到了(${clock(e.leaseUntil)}), " +
                            if (gone) "已经停掉。日志在 ${e.logPath}。" else "但我确认不了它真停了, 你打开 Termux 看一眼。")
                    }
                    Verdict.HOT -> {
                        val gone = kill(c, channel, e.root, e.pid, p.pgrp); entries.remove(e); handledBg.add(e.id)
                        reports.add("「${e.label}」被巡逻停掉了: 它持续烧满一颗核(区间平均约 ${"%.0f".format((cores ?: 0.0) * 100)}%), " +
                            "日志却没在长, 这是死循环的样子, 不是正常干活。跑了 ${TermuxWatch.fmtHuman(now - e.startedAt)}, " +
                            (if (gone) "进程组已经干净停掉" else "但我确认不了它真停了, 你看一眼") +
                            ", 日志在 ${e.logPath}。真是在算大东西的话, 下次登记时说是长计算, 巡逻会放宽得多。")
                    }
                    else -> { e.startTicks = p.startTicks; e.lastCpuTicks = p.cpuTicks
                        e.lastSampleAt = now; e.lastLogBytes = logBytes }
                }
            }
            // 没登记的逃逸者: 带命令标记、命令已经不在跑、也不在登记册里
            val known = entries.filter { it.channel == channel }.map { it.pid }.toSet()
            val seenPids = mutableSetOf<Int>()
            for (p in procs) {
                if (p.pid in known) continue
                val bgId = p.marker.substringAfter("NYRAL_BG_ID=", "")
                if (p.marker.startsWith("NYRAL_BG_ID=") &&
                    (entries.any { it.id == bgId } || bgId in handledBg)) continue
                val taskId = p.marker.substringAfter("=", "")
                if (p.marker.startsWith("NYRAL_TASK_ID=") && taskBusy(taskId, now)) continue
                seenPids.add(p.pid)
                var s = suspects.firstOrNull { it.channel == channel && it.pid == p.pid &&
                    it.startTicks == p.startTicks }
                if (s == null) {
                    s = Suspect(p.pid, channel, taskId, p.comm, p.startTicks, now)
                    suspects.add(s)
                }
                val cores = cpuCores(s.lastCpuTicks, s.lastSampleAt, p.cpuTicks, now, clk)
                when (judgeSuspect(s, now, cores)) {
                    Verdict.HOT, Verdict.ESCAPEE_IDLE -> {
                        val gone = kill(c, channel, root, p.pid, p.pgrp); suspects.remove(s)
                        reports.add("巡逻停掉一个没登记的残留进程 ${p.comm}(pid=${p.pid}, 之前一条命令带出来的, " +
                            (if (cores != null && cores >= HOT_CORES)
                                "它持续烧满一颗核(约 ${"%.0f".format(cores * 100)}%)" else "它没登记却住了半个多小时") +
                            (if (gone) ", 已经干净停掉" else ", 但我确认不了它真停了, 你看一眼") +
                            "。想留后台的活儿下次正式登记, 有租约有账, 不会被巡逻当残留。")
                    }
                    else -> { s.lastCpuTicks = p.cpuTicks; s.lastSampleAt = now }
                }
            }
            suspects.removeAll { it.channel == channel && it.pid !in seenPids &&
                entries.none { e -> e.pid == it.pid } }
        }
        save(c, entries, suspects, pending)
        schedule(c)
        if (reports.isNotEmpty()) notify(c, reports.joinToString("\n"))
        return if (reports.isEmpty()) "[巡逻] 这一轮没什么要处理的。" else reports.joinToString("\n")
    }

    private fun notify(c: Context, msg: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(TaskService.CHANNEL_ID) == null)
                nm.createNotificationChannel(NotificationChannel(TaskService.CHANNEL_ID,
                    c.getString(R.string.ts_channel_name), NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, NOTIF_ID,
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            nm.notify(NOTIF_ID, NotificationCompat.Builder(c, TaskService.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(c.getString(R.string.notif_bg_patrol))
                .setContentText(msg.take(80))
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setAutoCancel(true).setContentIntent(pi).build())
        } catch (e: Exception) { Diag.w("BgProcs", "巡逻通知失败: ${e.message}") }
    }

    /**
     * 排下一轮: 有账才巡逻, 没账就撤闹钟, 不白醒。租约比巡逻间隔先到就按租约排,
     * 短租约不会被十分钟的粒度拖过头。精确闹钟顺带给了后台拉通道的合法身份。
     */
    fun schedule(c: Context) {
        try {
            val (entries, suspects, pending) = load(c)
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(c, 42021,
                Intent(c, BgPatrolReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (entries.isEmpty() && suspects.isEmpty() && pending.isEmpty()) { am.cancel(pi); return }
            val now = System.currentTimeMillis()
            val next = minOf(now + PATROL_MS,
                entries.minOfOrNull { it.leaseUntil + 2_000 } ?: Long.MAX_VALUE)
                .coerceAtLeast(now + 5_000)
            if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        } catch (e: Exception) { Diag.w("BgProcs", "排巡逻失败: ${e.message}") }
    }
}

/** 巡逻闹钟的接收器。通道调用可能几十秒, goAsync 之后去后台线程, 不占广播。 */
class BgPatrolReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        Thread {
            try { BgProcs.patrol(context.applicationContext) }
            catch (e: Exception) { Diag.w("BgProcs", "巡逻失败: ${e.message}") }
            finally { pending.finish() }
        }.start()
    }
}
