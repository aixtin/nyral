package io.github.aixtin.nyral.files

import android.content.Context
import java.util.Locale
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.tasks.TaskService
import io.github.aixtin.nyral.tools.TermuxMirror
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.Diag

/**
 * 下载监督(2026-12-21): Termux 现装和通用 web download 共用的一套速度看门狗。
 *
 * 起因是同一件事撞了两回。Termux 那边探速挑了源, 下载中途却没人盯着: 连接没断、
 * 数据细细地流, 单次读取超时永远不触发, 一百多兆能死等几十分钟。通用下载更干脆,
 * 界面上连速度都看不见, 模型一调就被吊住, 使用者不知道是快好了还是早卡死了。
 *
 * 这套逻辑只回答一个问题: 按最近一段的真实吞吐算, 这次下载还要不要继续等。
 * 答案分三种, 处置归调用方——Termux 有候选源, 慢了自己换源续传; web download
 * 只有一个地址, 慢到离谱就停下来把实测数字报给模型, 让它跟使用者商量, 不许它
 * 自己去别处找文件。看门狗本身不碰网络也不碰文件, 纯判定方便单测把门槛钉死。
 *
 * 门槛宁宽不严, 正常慢网不能误杀:
 *  - 前 30 秒不判。TCP 还在爬坡, 探速的突发速度也会骗人, 这段时间读数不算数。
 *  - 预计 10 分钟内能下完的, 多慢都不插手。一百多兆在 200 KB/s 上就是这个量级,
 *    那是人家网络的常态, 不是事故。
 *  - 有候选源时, 候选预计能把剩余时间砍到一半以下、且实打实省两分钟以上才换。
 *    换源本身要重连、要重新爬坡, 省几十秒的事不值得折腾, 更不能让探速时
 *    一阵风的读数把正在稳稳下的连接踹掉。
 *  - 速度掉到 48 KB/s 以下还剩十多分钟, 那已经不是慢网, 是源在细水长流吊着人;
 *    预计超过 25 分钟同理。这两种情况有候选就换着试一次(续传, 已下的不丢),
 *    没候选就停下来报告。使用者明确说过「慢也接着下」的, 调用方传 patient,
 *    看门狗就闭嘴——人家都拍板了, 工具没资格反复打断。
 *
 * 完全断流不归这里管: read 阻塞时看门狗的代码根本跑不到, 那头靠 socket 读取
 * 超时(两边都是 60 秒)抛异常, 调用方按断点保留处理。
 */
object DownloadWatch {
    internal const val GRACE_MS = 30_000L
    internal const val WINDOW_MS = 20_000L
    internal const val ETA_KEEP_SEC = 600.0        // 十分钟内下得完, 不插手
    internal const val ETA_HOPELESS_SEC = 1500.0   // 超过二十五分钟, 别在聊天里死等
    internal const val AWFUL_BPS = 48_000.0        // 细水长流的线: 正常慢网也在它几倍以上
    internal const val SWITCH_SAVE_SEC = 120.0     // 换源至少要真省出两分钟
    // 总长不知道时没法估剩余, 只能看速度本身: 拖过九十秒还只有 32 KB/s 上下,
    // 不管文件多大都值得停下来报一句, 小文件正常情况这时早下完了
    internal const val UNKNOWN_JUDGE_MS = 90_000L
    internal const val UNKNOWN_AWFUL_BPS = 32_000.0

    enum class Verdict { KEEP, SWITCH, REPORT }

    /**
     * 纯判定。remainingBytes 传 -1 表示总长未知; altEtaSec 是最好候选源按探速
     * 预计下完剩余部分的秒数(没探过/没候选传 null); hasAlternative 表示还有
     * 没试过的源, 哪怕它的探速不算出色, 绝望时也值得续传着试一次。
     */
    internal fun judge(elapsedMs: Long, speedBps: Double?, remainingBytes: Long,
                       altEtaSec: Double?, hasAlternative: Boolean,
                       patient: Boolean = false): Verdict {
        if (patient) return Verdict.KEEP
        val speed = speedBps ?: return Verdict.KEEP
        if (speed <= 0) return Verdict.KEEP
        if (remainingBytes < 0) {
            return if (elapsedMs >= UNKNOWN_JUDGE_MS && speed < UNKNOWN_AWFUL_BPS)
                if (hasAlternative) Verdict.SWITCH else Verdict.REPORT
            else Verdict.KEEP
        }
        if (elapsedMs < GRACE_MS || remainingBytes == 0L) return Verdict.KEEP
        val eta = remainingBytes / speed
        if (eta <= ETA_KEEP_SEC) return Verdict.KEEP
        // 候选明显更好才提前换: 剩余砍半以下(给重连爬坡留 15 秒余量)且真省两分钟
        if (hasAlternative && altEtaSec != null &&
            altEtaSec + 15 < eta / 2 && eta - altEtaSec >= SWITCH_SAVE_SEC)
            return Verdict.SWITCH
        if (speed < AWFUL_BPS || eta > ETA_HOPELESS_SEC)
            return if (hasAlternative) Verdict.SWITCH else Verdict.REPORT
        return Verdict.KEEP
    }

    /**
     * 滚动吞吐: 只看最近 WINDOW_MS 下了多少, 开头那阵突发不许替后面的细水长流
     * 打掩护。样本按时间记累计字节, 读循环每次读到数据都可以喂, 内部自己节流。
     */
    internal class Tracker(startBytes: Long, private val startedAt: Long) {
        private val samples = ArrayDeque<Pair<Long, Long>>().apply { add(startedAt to startBytes) }

        fun onBytes(now: Long, totalBytes: Long) {
            val last = samples.lastOrNull()
            if (last != null && now - last.first < 500) {
                samples.removeLast()
            }
            samples.addLast(now to totalBytes)
            // 窗口外的只留最靠近窗口边缘的一个当锚点, 其余丢掉, 免得下几十分钟攒一堆
            while (samples.size > 2 && samples[1].first <= now - WINDOW_MS) samples.removeFirst()
        }

        /** 最近一段的吞吐(字节/秒); 样本跨度太短读数不稳, 返回 null 让判定再等会。 */
        fun speedBps(): Double? {
            val first = samples.firstOrNull() ?: return null
            val last = samples.lastOrNull() ?: return null
            val span = last.first - first.first
            if (span < 5_000) return null
            return (last.second - first.second) * 1000.0 / span
        }

        fun elapsedMs(now: Long): Long = now - startedAt
    }

    /** 人话大小: 进度行和返回值共用, 别一处 MB 一处字节数。 */
    internal fun fmtBytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", n / 1073741824.0)
    }

    internal fun fmtEta(sec: Double): String = when {
        sec < 90 -> "约 ${Math.round(sec)} 秒"
        sec < 3600 -> "约 ${Math.round(sec / 60)} 分钟"
        else -> String.format(Locale.US, "约 %.1f 小时", sec / 3600)
    }

    /**
     * 进度上报节流: 前一秒不报(小文件早下完了, 别给界面加戏), 之后每秒一行。
     * 原先压三秒, 十几秒的下载盯着岛看前段全是静止的, 还以为没接上(2026-12-22)。
     * 文案是给使用者看的, 走字符串资源; label 由调用方给(「下载中」/「下载 Termux」)。
     */
    internal class Reporter(private val context: Context, private val labelRes: Int,
                            private val totalBytes: Long, private val startedAt: Long) {
        private var lastAt = 0L
        fun maybeReport(now: Long, gotBytes: Long, speedBps: Double?) {
            if (now - startedAt < 1_000 || now - lastAt < 1_000) return
            lastAt = now
            val size = if (totalBytes > 0) "${fmtBytes(gotBytes)}/${fmtBytes(totalBytes)}"
                else fmtBytes(gotBytes)
            val speed = speedBps?.let { " · " + TermuxMirror.fmtSpeed(it) }.orEmpty()
            val text = context.getString(labelRes, size + speed)
            ToolProgress.report(text)
            // 真实进度上岛: 总长已知喂百分比, 未知保持无限式; 节流与工具行共用(1 秒一更)
            val pct = if (totalBytes > 0) {
                (gotBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
            } else -1
            Diag.i("DownloadWatch", "进度上报 got=$gotBytes total=$totalBytes pct=$pct")
            TaskService.updateProgress(context, text, pct)
        }
    }
}

/**
 * 工具执行中的进度通道(2026-12-21): 之前工具一跑起来界面就只剩「运行中」,
 * 下载这种几分钟的活儿使用者完全看不见进展。引擎在执行工具的那个线程上挂一个
 * sink, 工具深处调 report 就能把一行状态刷到工具行上; 没挂 sink 的场合
 * (调试端点、静默任务)自动变空操作, 工具代码不用关心自己被谁调用。
 * 用 ThreadLocal 是因为工具是同步跑在引擎线程上的, 并发的另一轮聊天不会串行。
 */
object ToolProgress {
    private val sink = ThreadLocal<((String) -> Unit)?>()

    fun <T> withSink(s: (String) -> Unit, block: () -> T): T {
        val old = sink.get()
        sink.set(s)
        try { return block() } finally { sink.set(old) }
    }

    fun report(text: String) {
        try { sink.get()?.invoke(text) } catch (_: Exception) {}
    }
}
