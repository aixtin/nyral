package io.github.aixtin.nyral.tools
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.files.DownloadWatch
import io.github.aixtin.nyral.files.ToolProgress
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.web.download

/**
 * Termux 长命令的进度与无动静看门狗(2026-12-21)。
 *
 * 起因很实际: 在 Termux 里装 Debian 时镜像从国外拉, 国内直连只有几十到
 * 几百 KB/s, 基本没动静; 代理一开, 速度一下飙到十几 MB/s。DownloadWatch
 * 只管 Nyral 自己下的文件, 命令内部的下载全是黑箱——工具只知道「命令还在跑」, 使用者
 * 看不见进展, 模型也拿不到任何信息, 没人开代理的话模型会对着黑箱等满整个超时, 最后
 * 只换来一句「执行超时」。
 *
 * 日志文件本来就在那儿, 监督循环每秒瞟一眼就够了: 最后的输出行刷到工具行现成的
 * 状态位(proot-distro/pkg/pip 自己的百分比和速度都在那行里, 原样带出来最有用),
 * 久了没新输出就把安静了多久亮出来。短命令不加戏, 前五秒不报。
 *
 * 看门狗只管联网类的命令, 这是刻意的:
 *  - 联网命令(装包、proot-distro、curl、pip、git clone 这类, 或者输出本身露了下载
 *    的痕迹)安静满两分钟, 或者百分比在九十秒的窗口里爬得按这速度还要二十分钟以上,
 *    就停下来把实测情况交回模型, 让模型跟使用者商量开代理、换镜像还是接着等。两分钟
 *    这个门槛是宽的: 正常慢网装包, 包与包之间 apt 都会说话, 真安静两分钟多半是
 *    单个大文件在细水长流或者连接已经死了。
 *  - 普通命令永远不因为安静被杀。编译、大文件处理本来就可能几分钟不说话, 从外面
 *    分不清它是在干活还是挂了; 这类活儿进度行会把「多久没新输出」亮给使用者看,
 *    要不要停由人点停止按钮, 工具没资格猜。
 *  - 使用者明确说过「慢也接着跑」的(continue_slow), 看门狗闭嘴, 只剩总超时和
 *    停止按钮。人家都拍板了, 工具没资格反复打断, 跟通用下载一个规矩。
 *
 * 判定全是纯逻辑, 时钟和日志都由调用方喂, 单测能把门槛钉死。进程组的生杀不在
 * 这里: 停还是走 TermuxShell.stopAndWait 那套删存活标记、看守整组杀, 不留僵尸。
 */
object TermuxWatch {
    internal const val REPORT_AFTER_MS = 5_000L
    internal const val REPORT_EVERY_MS = 2_000L
    internal const val QUIET_SHOW_MS = 20_000L
    internal const val SILENCE_MS = 120_000L
    internal const val CRAWL_WINDOW_MS = 90_000L
    internal const val CRAWL_ETA_SEC = 1_200.0
    // 离总超时只剩这点时间就不抢戏了, 超时那条话马上就来, 两条中间态打架没意义
    internal const val TIMEOUT_NEAR_MS = 20_000L

    enum class Trip { SILENCE, CRAWLING }

    /** 看门狗触发那一刻的实测情况, 停下来的返回值靠它说话, 不靠猜。 */
    class Snapshot(val trip: Trip, val elapsedMs: Long, val quietMs: Long,
                   val outputBytes: Long?, val lastLine: String,
                   val percent: Double?, val etaSec: Double?)

    // ===== 命令识别: 只有联网类的才值得看门狗 =====

    private val NETWORK_SCRIPT = Regex(
        """\b(proot-distro|debootstrap|mmdebstrap|aria2c|yt-dlp|curl|wget)\b""" +
            """|\b(pip3?|uv\s+pip)\s+(install|download)\b""" +
            """|-m\s+pip\s+(install|download)\b""" +
            """|\bgit\s+(clone|fetch|pull|submodule)\b""" +
            """|\b(npm|yarn|pnpm)\s+(install|ci|add|i)\b""" +
            """|\bcargo\s+(install|fetch)\b|\bgo\s+(get|install)\b|\bgo\s+mod\s+download\b""" +
            """|\bgem\s+install\b|\bcomposer\s+(install|require)\b""" +
            """|\b(hf|huggingface-cli)\s+download\b|\bollama\s+pull\b|\bdocker\s+pull\b""" +
            """|\bconda\s+(install|create)\b|\bpoetry\s+(install|add)\b""")

    /** 输出露了下载的痕迹也算联网: 脚本是 python3 fetch.py 这种, 名字上看不出来。 */
    private val NETWORK_OUTPUT = Regex(
        """(?i)\b(downloading|collecting|cloning into|receiving objects|resolving deltas|""" +
            """reading package lists|building dependency tree|fetched\s|get:\d+|""" +
            """proot-distro|extracting rootfs|installing.*rootfs)\b""" +
            """|[\d.]+\s*(KB|MB|kB|KiB|MiB)/s\b""")

    /**
     * 脚本像不像要联网拉东西。引号里的先掏空、注释行丢掉, echo "pip install x"
     * 不该把看门狗招来。装包那部分复用 TermuxMirror 的识别, 不另写一份。
     */
    internal fun looksNetwork(script: String): Boolean {
        if (TermuxMirror.isPackageNetworkCommand(script)) return true
        val bare = script.lineSequence()
            .filter { !it.trim().startsWith("#") }
            .joinToString("\n")
            .replace(Regex("""'[^'\n]*'"""), "''")
            .replace(Regex("""\"[^\"\n]*\""""), "\"\"")
        return NETWORK_SCRIPT.containsMatchIn(bare)
    }

    internal fun outputLooksNetwork(text: String): Boolean =
        NETWORK_OUTPUT.containsMatchIn(text.takeLast(4000))

    // ===== 日志文本: 进度行要的是人看得懂的最后一行 =====

    private val ANSI = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007]*\u0007""")

    /**
     * 最后一行有内容的输出。下载进度条靠 \r 原地刷新, 写进文件就是一长串 \r 分隔的
     * 段, 按 \r 和 \n 一起切才拿得到最新那段; ANSI 颜色码剥掉, 不然工具行上全是乱码。
     */
    internal fun lastLine(text: String): String =
        ANSI.replace(text, "").split('\n', '\r')
            .lastOrNull { it.isNotBlank() }?.trim().orEmpty()

    /** 工具行就那么宽, 进度行截到一眼能扫完; 百分比和速度一般在行尾, 所以保尾巴。 */
    internal fun shortLine(line: String, max: Int = 64): String =
        if (line.length <= max) line else "…" + line.takeLast(max - 1)

    /** 从进度行里抠百分比。curl 的 12.3%、pip/apt 的 45% 都认; 超过 100 的不是进度。 */
    internal fun percentOf(line: String): Double? =
        Regex("""(\d{1,3}(?:\.\d+)?)\s*%""").findAll(line).lastOrNull()
            ?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }

    /** 紧凑时长 0:45 / 3:20 / 1:02:03, 两种界面语言都看得懂, 不用为它造复数资源。 */
    internal fun fmtClock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** 人话时长, 给模型转述用的, 不用精确到秒。 */
    internal fun fmtHuman(ms: Long): String = when {
        ms < 90_000 -> "${ms / 1000} 秒"
        ms < 3600_000 -> {
            val m = ms / 60_000; val s = (ms % 60_000) / 1000
            if (s >= 10) "$m 分 $s 秒" else "$m 分钟"
        }
        else -> "约 %.1f 小时".format(java.util.Locale.US, ms / 3600_000.0)
    }

    /**
     * 一条命令的监督状态。调用方在轮询循环里喂日志, 这里决定报不报进度、看门狗
     * 触没触发。文案标签由调用方注入(界面语言), 这样纯逻辑不用碰 Context。
     */
    internal class Monitor(
        script: String,
        private val timeoutMs: Long,
        private val patient: Boolean,
        private val startedAt: Long,
        private val progressLabel: (String, String) -> String,
        private val quietLabel: (String) -> String,
        private val noOutputLabel: String,
        private val sink: (String) -> Unit = { ToolProgress.report(it) }
    ) {
        private var network = looksNetwork(script)
        private var firstLogAt = 0L
        private var lastGrowthAt = 0L
        private var fingerprint = ""
        private var lastReportAt = 0L
        private var lastTickAt = 0L
        private var outputBytes: Long? = null
        private var line = ""
        private var percent: Double? = null
        private val percentSamples = ArrayDeque<Pair<Long, Double>>()
        var snapshot: Snapshot? = null
            private set

        /**
         * 喂一次轮询结果。text 是日志尾部(null = 日志还没出现), bytes 是日志真实
         * 大小(读不到传 null, root 桥没文件权限时就是这样)。返回 true 表示看门狗
         * 触发了, 调用方该停进程组、把 snapshot 组装成返回值。
         */
        fun tick(now: Long, text: String?, bytes: Long?): Boolean {
            if (text == null) return false
            if (firstLogAt == 0L) { firstLogAt = now; lastGrowthAt = now }
            // 监督循环两百毫秒一轮, 这里一秒处理一次就够, 别把 512KB 日志反复切
            if (now - lastTickAt < 1_000 && snapshot == null) return false
            lastTickAt = now
            // 日志尾部封顶 512KB, 超了以后长度不动, 所以动静靠指纹判, 不靠长度
            val fp = (bytes?.toString() ?: text.length.toString()) + "|" + text.takeLast(200).hashCode()
            if (fp != fingerprint) {
                fingerprint = fp; lastGrowthAt = now
                if (!network && outputLooksNetwork(text)) network = true
                line = lastLine(text)
                percentOf(line)?.let { p ->
                    // 百分比明显往回跳是换了下一个文件, 旧样本作废, 别把两段下载拼成一段
                    if (percent != null && p < percent!! - 0.5) percentSamples.clear()
                    percent = p
                    if (percentSamples.lastOrNull()?.second != p) percentSamples.addLast(now to p)
                    while (percentSamples.size > 2 &&
                        percentSamples[1].first <= now - CRAWL_WINDOW_MS) percentSamples.removeFirst()
                }
            }
            if (bytes != null) outputBytes = bytes
            report(now)
            return judge(now)
        }

        private fun report(now: Long) {
            val el = now - startedAt
            if (el < REPORT_AFTER_MS || now - lastReportAt < REPORT_EVERY_MS) return
            lastReportAt = now
            val quiet = now - lastGrowthAt
            val detail = when {
                quiet >= QUIET_SHOW_MS -> quietLabel(fmtClock(quiet))
                line.isNotBlank() -> shortLine(line)
                else -> noOutputLabel
            }
            sink(progressLabel(fmtClock(el), detail))
        }

        private fun judge(now: Long): Boolean {
            if (patient || !network || snapshot != null) return snapshot != null
            val el = now - startedAt
            if (timeoutMs - el <= TIMEOUT_NEAR_MS) return false
            val quiet = now - lastGrowthAt
            if (quiet >= SILENCE_MS) {
                snapshot = Snapshot(Trip.SILENCE, el, quiet, outputBytes, line, percent, null)
                return true
            }
            // 输出在动但爬得离谱: 进度条每秒刷新, 安静判定永远不触发, 得看百分比本身。
            // 窗口九十秒, 按这段真实进度估剩余, 还要二十分钟以上就别在聊天里陪它耗了
            val p = percent ?: return false
            val first = percentSamples.firstOrNull() ?: return false
            val span = now - first.first
            if (span < CRAWL_WINDOW_MS || p >= 97.0) return false
            val delta = p - first.second
            val eta = if (delta <= 0.0) Double.POSITIVE_INFINITY
                else (100.0 - p) / delta * (span / 1000.0)
            if (eta > CRAWL_ETA_SEC) {
                snapshot = Snapshot(Trip.CRAWLING, el, quiet, outputBytes, line, p,
                    eta.takeIf { it.isFinite() })
                return true
            }
            return false
        }
    }

    /**
     * 停下来之后给模型的话: 实测数字在前, 可能的原因居中, 出路在后, 而且把
     * continue_slow 的填法写明。口径跟探速那套一致——不预设使用者在哪儿, 只说这条
     * 网络到那个源现在很慢, 开代理、换网络、换镜像都是他的选项, 不是咱们替他定的。
     */
    internal fun stoppedMessage(channel: String, s: Snapshot, output: String): String {
        val facts = StringBuilder()
        facts.append("这条命令跑了 ${fmtHuman(s.elapsedMs)}")
        when (s.trip) {
            Trip.SILENCE -> facts.append(", 最近 ${fmtHuman(s.quietMs)} 一点新输出都没有")
            Trip.CRAWLING -> {
                facts.append(", 输出一直在动, 但进度爬得离谱")
                s.percent?.let { facts.append("(现在约 ${"%.0f".format(it)}%") }
                s.etaSec?.let { facts.append(", 按最近一段的真实进度算还要 ${DownloadWatch.fmtEta(it)}") }
                if (s.percent != null) facts.append(")")
            }
        }
        s.outputBytes?.let { facts.append(", 日志一共 ${DownloadWatch.fmtBytes(it)}") }
        facts.append("。")
        if (s.lastLine.isNotBlank()) facts.append("它最后说的是: ${shortLine(s.lastLine, 160)}")
        return "[$channel 长命令先停下来了: 多半是网络太慢, 不是装不了] " + TermuxShell.stamp() + " " +
            facts + "\n我没让它对着黑箱等满整个超时, 已经把进程组干净停掉了, Termux 里没留东西继续下。" +
            "这种样子绝大多数是网络的事: 那个源离使用者现在的网络很远、直连细水长流, 或者连接半路死了没人知道;" +
            "少数情况是命令在等一个不会来的输入(标准输入我已经关了, 正经命令一般会自己报错退出)。" +
            "别跟使用者说「装不了」或者「失败了」, 把上面的实测数字告诉他, 问他想怎么办, 出路就这几条:\n" +
            "1. 换条路再来: 开代理、换个网络, 或者给这个工具指定更近的镜像(proot-distro、pip 这类都有自己的镜像选项, 你可以提议, 但别自作主张改人家的全局配置)。网络一变, 原样重跑往往就快了。\n" +
            "2. 慢也接着跑: 他明确点头了, 你把同一条 script 原样再调一次并加 \"continue_slow\":true, 看门狗这次闭嘴, 只剩总超时; timeout_ms 记得报够(上限 600 秒)。" +
            "重跑不是断点续跑, 不过 apt、pip、proot-distro 下好的包缓存一般还在, 通常不会从零开始。\n" +
            "3. 先不折腾: 这活儿换个做法, 或者等网络好的时候再说。\n" +
            "他没回话之前不要自己连环重试同一条命令, 同一条慢路重试多少遍都一样慢, 还白花他的时间。" +
            if (output.isBlank()) "" else "\n[停下前的输出]\n${TermuxShell.cap(output)}"
    }
}
