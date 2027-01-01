package io.github.aixtin.nyral.tools

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.rootExec
import io.github.aixtin.nyral.debug.versionCode
import io.github.aixtin.nyral.files.DownloadWatch
import io.github.aixtin.nyral.files.ToolProgress
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 没终端时现装官方 Termux(2026-12-21, 四档里最重的一档)。
 *
 * 规矩先说清: 有 root 不是空白支票。env=termux 第一次撞上「没装」时, 工具只把
 * 提议的素材递给模型(装什么、多大、中间会发生什么), 一个字节都不下; 使用者在聊天里
 * 明确点头之后, 模型带 setup=install 再调一次, 这才真动手, 而且确认框还会再拦一道。
 *
 * 源不写死, 下载源要看使用者的网络: 国内镜像对没外网的人快两三百倍,
 * 有外网时官方反而快。所以下载前花几秒探路, APK 源和包管理源分开实测
 * 真实吞吐(只看首字节会被「连得上但细水长流」的源骗), 挑预计总耗时最短的。
 *
 * 校验不靠下载源自证。镜像给的哈希只能证明传输没坏, 文件被换的话索引会一起换。
 * 信任锚点钉在 Nyral 本体里: 版本、大小、SHA-256、签名证书指纹, 2026-12-21 实际下载核实过
 * (哈希和 apksigner 证书都对得上)。对不上就不装, 换下一个源。
 *
 * bootstrap 让 Termux 自己解压。它的安装器要 Activity, 服务拉不起来这一步; root
 * 手动解压原理上行, 但官方还干 staging 改名、建链接、跑第二阶段, 照抄一半容易埋雷。
 * 打开界面几秒钟、提议时提前说清, 这不算打扰。装 Python 优先走官方 RUN_COMMAND
 * 通道, 因为那才是货真价实的 Termux 进程, 文件归属和 SELinux 上下文不会出错;
 * 官方通道配不上再退 root 桥。
 *
 * 真机边界: root 那条全自动现装链路还没在真机上完整跑过一遍, 需要一台能随便
 * 折腾的 root 测试机。源地址和 Packages 路径用 curl 验过, 锚点核过, 纯逻辑有单测;
 * pm install、授权、bootstrap 等待、apt 这些步还没拿到完整真机证据, 对外不能夸大。
 *
 * 没 root 的正门(2026-12-21 真机发现): 原来自动安装只有 root 档有,
 * 没 root 就退回「你自己装」, 工具说明书还把模型往自己下载 APK 的野路子上推, 模型真
 * 就去网上找安装包了, 慢还不可信。它想的路子其实对了——没 root 拉系统安装器、使用者
 * 点一下确认能行——所以现在前半截(探速、下载、校验)两档共用一份, 没 root 时把
 * 校验过的包递给系统安装器, 授权没开先送他去开, 安装完走官方通道的现成清单配
 * 权限、装 Python。中途每一步停下都是中间态: 工具轮询实测, 回来重新实测再接着走,
 * 缓存和断点都留着, 不重下不重装。下载中途有速度看门狗(DownloadWatch, 通用下载
 * 共用), 慢到离谱就换源续传, 不再死等。
 */
object TermuxSetup {
    // 钉住的版本与锚点(F-Droid 0.118.3, versionCode 1002; Termux 更新很慢, 发新版时
    // 维护者在电脑上核一遍再随 Nyral 发版更新这张表, 运行时不追未钉住的版本)
    private const val APK_NAME = "com.termux_1002.apk"
    private const val APK_SIZE = 113_880_067L
    private const val APK_SHA256 = "e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec"
    private const val CERT_SHA256 = "228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42"

    internal val APK_SOURCES = listOf(
        "F-Droid 官方" to "https://f-droid.org/repo/$APK_NAME",
        "清华 TUNA 镜像" to "https://mirrors.tuna.tsinghua.edu.cn/fdroid/repo/$APK_NAME",
        "南京大学镜像" to "https://mirror.nju.edu.cn/fdroid/repo/$APK_NAME",
    )
    // 中科大路径里没有 apt/ 一段, 网上老教程很多写错; 这六条来自 Termux 官方 wiki 当前版
    internal val APT_SOURCES = listOf(
        "官方" to "https://packages.termux.dev/apt/termux-main",
        "官方 Cloudflare" to "https://packages-cf.termux.dev/apt/termux-main",
        "清华 TUNA" to "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main",
        "南京大学" to "https://mirrors.nju.edu.cn/termux/apt/termux-main",
        "中科大" to "https://mirrors.ustc.edu.cn/termux/termux-main",
        "北外 BFSU" to "https://mirrors.bfsu.edu.cn/termux/apt/termux-main",
    )

    internal fun debArch(abi: String): String = when (abi) {
        "arm64-v8a" -> "aarch64"; "armeabi-v7a" -> "arm"; "x86_64" -> "x86_64"; "x86" -> "i686"
        else -> "aarch64"
    }

    /** 探路结果 -> 预计下完 totalBytes 的秒数; 读太少/太慢判不可用返回 null。纯函数方便单测。 */
    internal fun estimateSec(firstByteMs: Long, readBytes: Long, readMs: Long, totalBytes: Long): Double? {
        if (readBytes < 64 * 1024 || readMs <= 0) return null
        val bps = readBytes * 1000.0 / readMs
        return firstByteMs / 1000.0 + totalBytes / bps
    }

    private fun pageSize(): Long = try { Os.sysconf(OsConstants._SC_PAGESIZE) } catch (_: Exception) { 4096 }

    /**
     * 第一档答复: 只递提议素材, 不下任何东西。root 和没 root 都有正门, 区别只在
     * 安装那一下谁来点——有 root 静默装, 没 root 拉系统安装器请使用者亲手确认。
     * 代价在提议时就说全(下载量、占地、中间要他动几次手), 别等装一半才挤牙膏。
     */
    fun offer(context: Context, root: Boolean): String =
        offerText(root, try { context.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false },
            pageSize() >= 16384, ScriptEngine.suPresentButDenied)

    /** 纯文案, 方便单测钉住关键口径: 同一份安装包、探速选源、不许绕开正式流程。 */
    internal fun offerText(root: Boolean, canInstall: Boolean, bigPage: Boolean,
                           suDenied: Boolean = false): String {
        val big = if (bigPage)
            "还有个风险要说清: 这台手机是 16KB 内存页, 官方 Termux 现在对它支持不好, 有报告说第一次启动就崩。" +
                "可以试, 跑不起来你会停下来告诉他, 不会硬凑。\n" else ""
        // 源这件事一次说对: 候选全是同一份 F-Droid 签名的安装包, 谁快用谁。
        // 不是「某个网站不许去」, 是安装包只能有一份、签名必须对得上钉死的锚点。
        val sourceLine = "下载源不用他操心, 工具会先按他现在的网络实测 F-Droid 官方和几个镜像的真实速度, 谁快走谁" +
            "(候选全是同一份安装包、同一个签名, 官方快就走官方, 镜像快就走镜像, 不预设他在哪儿), 下完还会校验大小、哈希和签名证书, 对不上就不装。"
        val head = "[Termux 未配置: 没装" + (if (root) ", Nyral 拿到了 root" else ", Nyral 这次没拿到 root") + "] " +
            TermuxShell.stamp() + " 命令没执行。你有两条路, 先跟使用者商量, 别自己做主:\n" +
            "1) 不折腾: 这活儿先用默认后端(不传 env)凑合, 做不到就直说做不到。默认后端能干完的活儿就直接干完, 别为了这一件事劝他装东西。\n" +
            "2) 真需要正经工具链、或者他自己问起来时, 你可以提议现装官方 Termux 并把 Python 配好, 以后 git/Python/Node 就都有了。提议时把账说清: "
        val middle = if (root)
            sourceLine + "总共下载两百多兆、占地将近一个 G(Python 拖的编译器那一串是大头), 全程几分钟看网速; " +
                "中间 Termux 的黑色界面会自动跳出来几秒钟解压环境, 不用他碰, 屏幕别锁; 你还会顺手配齐权限, 让你能往 Termux 里发命令、Termux 能读写手机存储。\n"
        else
            sourceLine + "Termux 本体约 114MB, 加上后面装 Python 总共下载两百多兆、占地将近一个 G(Python 拖的编译器那一串是大头), 全程几分钟看网速。" +
                "Nyral 没拿到 root, 所以安装那一下得他亲手来: 下载校验完, 系统安装器会自动跳出来, 他点一次安装确认就行" +
                (if (canInstall) "(这台手机已经允许 Nyral 拉起安装, 不用再开什么授权)"
                 else "(这台手机还没允许 Nyral 安装应用, 工具会先把系统的授权页打开, 他打开那个开关就行, 只用开这一次)") +
                "。装完他还要打开 Termux 一次让它解压环境, 再按工具给的一张清单配三四项权限和一行命令, 一趟办完; 回来之后装 Python 还是你来。屏幕别锁。" +
                (if (suDenied) ScriptEngine.ROOT_NOT_GRANTED_HINT +
                    "开了开关的话工具会改走 root 那档, 不开就照上面系统安装器这条走, 两条都是正门。" else "") + "\n"
        return head + middle + big +
            "他明确点头了, 你再带 {\"env\":\"termux\",\"setup\":\"install\"} 调一次本工具(shell 脚本可留空), 正式流程会自己探速、下载、校验" +
            (if (root) "并一次跑完。" else "并拉起系统安装器; 中途需要他动手的地方, 工具会停下来把现状和下一步说清, 他办完回来你再带 setup=install 调一次接着走, 不会重下也不会重装。") +
            "他没点头或者含糊, 就别装" + (if (root) ", 有 root 也不是空白支票" else "") + "。不要反复催, 不要在使用者没这个需求时主动提。\n" +
            "还有一条: Termux 的安装包只走这个正式流程, 别绕开它自己去任何网站下载 APK 凑(用 web download 下也算绕)。" +
            "原因不是某个网站不能去, 是正式流程下的是钉死版本的那一份, 哈希和签名证书都对得上才装; 你自己找的包没这层校验, " +
            "不同渠道的 Termux 签名还互不相同(比如 GitHub 版和 F-Droid 版就不是一个签名), 混着装迟早跟插件或更新打架。"
    }

    private class Probe(val name: String, val url: String, val est: Double?, val bps: Double? = null)

    /**
     * 一次探速的原始读数(2026-12-21 抽出来共享): 现装那档拿它估总耗时, 换源弹窗
     * (TermuxMirror)拿它比当前源和镜像谁快。探速只写这一套, 两边别各测各的,
     * 不然同一个源在两个流程里测出两个说法。
     */
    internal class SpeedProbe(val name: String, val url: String, val bytes: Long,
                              val firstByteMs: Long, val readMs: Long) {
        /** 读取段的真实吞吐(字节/秒); 一个字节都没读到返回 null, 那是连不上或超时。 */
        val bps: Double? get() = speedBps(bytes, readMs)
    }

    /** 纯函数: 读了多少、读了多久 -> 吞吐。读太快时 readMs 可能贴到 0, 垫 20ms 免得测出天文数字。 */
    internal fun speedBps(bytes: Long, readMs: Long): Double? =
        if (bytes <= 0) null else bytes * 1000.0 / readMs.coerceAtLeast(20)

    /**
     * 探一个源: Range 读前 512KB 测真实吞吐(只看首字节会被「连得上但细水长流」骗),
     * 总预算 deadlineMs 封顶, 连接和单次读取的超时都压在预算里面, 慢源拖不垮整条命令。
     */
    internal fun probeOne(name: String, url: String, deadlineMs: Long = 5000): SpeedProbe {
        var n = 0L; var first = -1L
        val t0 = System.currentTimeMillis()
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            val sock = (deadlineMs / 2).coerceIn(800, 3000).toInt()
            c.connectTimeout = sock; c.readTimeout = sock
            c.setRequestProperty("Range", "bytes=0-${512 * 1024 - 1}")
            c.setRequestProperty("User-Agent", "Nyral-Termux mirror-checker")
            c.instanceFollowRedirects = true
            c.inputStream.use { ins ->
                val buf = ByteArray(32 * 1024)
                while (n < 512 * 1024 && System.currentTimeMillis() - t0 < deadlineMs) {
                    val r = ins.read(buf)
                    if (r < 0) break
                    if (first < 0) first = System.currentTimeMillis() - t0
                    n += r
                }
            }
            c.disconnect()
        } catch (_: Exception) {}
        val readMs = System.currentTimeMillis() - t0 - (if (first < 0) 0 else first)
        return SpeedProbe(name, url, n, if (first < 0) 0 else first, readMs)
    }

    /** 一组源并行探速, 整组一起等, 最慢的那个也拖不过预算加一点收尾。 */
    internal fun probeSpeeds(sources: List<Pair<String, String>>, deadlineMs: Long = 5000): List<SpeedProbe> {
        if (sources.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(sources.size)
        return try {
            sources.map { (name, url) -> pool.submit(Callable { probeOne(name, url, deadlineMs) }) }
                .mapIndexed { i, f ->
                    try { f.get(deadlineMs + 3000, TimeUnit.MILLISECONDS) }
                    catch (_: Exception) { SpeedProbe(sources[i].first, sources[i].second, 0, 0, 0) }
                }
        } finally { pool.shutdownNow() }
    }

    /**
     * 一组源并行探路: 只按预计下完 totalBytes 的总耗时排序, 读太少的不算数。
     * 没有地域加权、没有写死顺序: 官方在国外网络快就排第一, 镜像在国内快就
     * 镜像排第一, 探速结果说话。列表顺序只在预计耗时分毫不差时才起作用
     * (稳定排序), 明显更慢的源永远赢不了。
     */
    private fun probeAll(sources: List<Pair<String, String>>, totalBytes: Long): List<Probe> =
        probeSpeeds(sources).map { Probe(it.name, it.url,
            estimateSec(it.firstByteMs, it.bytes, it.readMs.coerceAtLeast(1), totalBytes), it.bps) }
            .filter { it.est != null }.sortedBy { it.est }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(128 * 1024)
            while (true) { val r = ins.read(buf); if (r < 0) break; md.update(buf, 0, r) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- 下载: 探速选源、看门狗盯中途、换源续传、校验锚点 ----
    //
    // 候选全是同一份 F-Droid 签名的安装包, 所以换源能安全续传: 字节是同一份文件
    // 的字节, 最后整包哈希加签名证书兜底, 拼错一个字节都过不了校验。这也是
    // GitHub 版进不了候选的原因——它的签名跟 F-Droid 版不同, 不是快慢问题,
    // 是「只能有一份安装包」的问题。探速不带地域偏好: F-Droid 官方跟镜像一起
    // 实测、按预计总耗时排序, 国外网络官方快它就自然排第一, 代码里没有加权。

    private fun installDir(context: Context) = File(context.cacheDir, "install").apply { mkdirs() }
    private fun apkFile(context: Context) = File(installDir(context), "termux-1002.apk")
    private fun partFile(context: Context) = File(installDir(context), "termux-1002.apk.part")

    private fun verified(context: Context, f: File): Boolean =
        f.isFile && f.length() == APK_SIZE && sha256(f) == APK_SHA256 && certOk(context, f)

    /** source 非空表示安装包已校验好躺在 apkFile; error 非空是直接能返回给模型的话。 */
    private class Fetch(val source: String?, val note: String = "", val error: String? = null)
    private class Attempt(val kind: String, val detail: String = "", val speedBps: Double? = null)

    /**
     * 下一个源下一次, 能续传就续传。kind: complete/slow/failed/cancelled。
     * 看门狗的门槛在 DownloadWatch 里, 这里只负责喂读数和照判定收口;
     * altEtaSec 是最好候选按探速下完剩余部分的预计秒数, 换源值不值它说了算。
     */
    private fun downloadAttempt(context: Context, p: Probe, part: File,
                                altBps: Double?, hasAlternative: Boolean,
                                patient: Boolean = false): Attempt {
        var resume = if (part.isFile && part.length() in 1 until APK_SIZE) part.length() else 0L
        if (part.isFile && part.length() >= APK_SIZE) { part.delete(); resume = 0L }
        val c = try {
            (URL(p.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000; readTimeout = 60000; instanceFollowRedirects = true
                // 续传要的是原始字节: 压缩过的响应区间对不上文件偏移
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "Nyral-Termux installer")
                if (resume > 0) setRequestProperty("Range", "bytes=$resume-")
            }
        } catch (e: Exception) { return Attempt("failed", e.message.orEmpty()) }
        try {
            when (val code = c.responseCode) {
                206 -> {
                    val start = Regex("bytes\\s+(\\d+)-").find(c.getHeaderField("Content-Range").orEmpty())
                        ?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                    if (start != resume) return Attempt("failed", "续传区间对不上(start=$start)")
                }
                200 -> resume = 0L // 源忽略了 Range: 这次只能从头写, 如实走, 别把全量拼到断点后面
                else -> return Attempt("failed", "HTTP $code")
            }
            var got = resume
            val startedAt = System.currentTimeMillis()
            val tracker = DownloadWatch.Tracker(got, startedAt)
            val reporter = DownloadWatch.Reporter(context, R.string.tool_dl_termux, APK_SIZE, startedAt)
            var lastJudge = 0L
            c.inputStream.use { ins ->
                java.io.FileOutputStream(part, resume > 0).use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        if (LocalEngine.cancelRequested) return Attempt("cancelled")
                        val r = ins.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r); got += r
                        if (got > APK_SIZE) return Attempt("failed", "下到的比钉死的包还大")
                        val now = System.currentTimeMillis()
                        tracker.onBytes(now, got)
                        reporter.maybeReport(now, got, tracker.speedBps())
                        if (now - lastJudge >= 2_000) {
                            lastJudge = now
                            val remaining = APK_SIZE - got
                            val altEta = altBps?.takeIf { it > 0 }?.let { remaining / it }
                            // SWITCH 和 REPORT 都得停: 前者还有源可换, 后者是最后一个源
                            // 也慢到离谱。之前只认 SWITCH, 最后一个源细水长流时会一直
                            // 死等到天亮, 看门狗等于白装。使用者明确说过慢也接着下的,
                            // patient 让判定恒为 KEEP, 那是他自己的决定。
                            if (DownloadWatch.judge(tracker.elapsedMs(now), tracker.speedBps(),
                                    remaining, altEta, hasAlternative, patient)
                                    != DownloadWatch.Verdict.KEEP)
                                return Attempt("slow", "", tracker.speedBps())
                        }
                    }
                }
            }
            return if (part.length() == APK_SIZE) Attempt("complete")
                else Attempt("failed", "连接提前结束了(下了 ${DownloadWatch.fmtBytes(part.length())})")
        } catch (e: Exception) {
            // 断流/读取超时都在这儿: 已下的字节留在 part 里, 下一个源续着下
            return Attempt("failed", e.message.orEmpty().ifBlank { e.javaClass.simpleName })
        } finally { c.disconnect() }
    }

    /**
     * 把钉死的那份安装包弄到手并校验过。之前下好校验过的缓存直接用(安装器那步
     * 没走完时再叫, 不该让人把 114MB 重下一遍); 断点也留着, 换个网络再叫能续。
     * 每个源最多试一次, 换源的插曲记进 note, 结果里要跟模型说清发生过什么。
     */
    private fun fetchApk(context: Context, patient: Boolean = false): Fetch {
        val apk = apkFile(context); val part = partFile(context)
        if (verified(context, apk)) return Fetch("之前下载并校验好的缓存, 这次没重下")
        apk.delete()
        val probes = probeAll(APK_SOURCES, APK_SIZE)
        if (probes.isEmpty())
            return Fetch(null, error = "[Termux 现装] 网络到不了任何一个下载源(F-Droid 官方、清华、南大都探过了, " +
                "全是同一份安装包的地址)。建议使用者换 Wi-Fi 或检查代理后再叫你, 不要无限重试, 也不要绕开正式流程自己去别处找安装包。")
        val notes = mutableListOf<String>()
        var sawSlow = false; var sawBadVerify = false
        for ((i, p) in probes.withIndex()) {
            if (LocalEngine.cancelRequested)
                return Fetch(null, error = "[Termux 现装] 已停止(使用者中断), 没装任何东西。" +
                    (if (part.isFile && part.length() > 0) "已下的 ${DownloadWatch.fmtBytes(part.length())} 留成断点了, 以后再叫你能续着下。" else ""))
            val rest = probes.drop(i + 1)
            val altBps = rest.mapNotNull { it.bps }.maxOrNull()
            val a = downloadAttempt(context, p, part, altBps, rest.isNotEmpty(), patient)
            when (a.kind) {
                "complete" -> {
                    if (verified(context, part)) {
                        part.renameTo(apk)
                        return Fetch(p.name, notes.joinToString(""))
                    }
                    // 拼完校验不过: 这份字节不能信了, 删干净, 下一个源从头下
                    sawBadVerify = true; part.delete()
                    notes.add("${p.name} 下完的包跟内置校验锚点对不上, 已经删掉" +
                        (rest.firstOrNull()?.let { ", 换${it.name}从头下" } ?: "") + "。")
                }
                "slow" -> {
                    sawSlow = true
                    val eta = a.speedBps?.takeIf { it > 0 }
                        ?.let { DownloadWatch.fmtEta((APK_SIZE - part.length()) / it) }
                    notes.add("${p.name}中途慢了下来(最近一段约 ${TermuxMirror.fmtSpeed(a.speedBps)}" +
                        (eta?.let { ", 照这个速度还要 $it" } ?: "") + "), " +
                        (rest.firstOrNull()?.let { "我换了${it.name}续传, 已下的 ${DownloadWatch.fmtBytes(part.length())} 没丢" }
                            ?: "已经没有别的源可换了") + "。")
                }
                "cancelled" -> return Fetch(null, error = "[Termux 现装] 已停止(使用者中断), 没装任何东西。" +
                    (if (part.isFile && part.length() > 0) "已下的 ${DownloadWatch.fmtBytes(part.length())} 留成断点了, 以后再叫你能续着下。" else ""))
                else -> notes.add("${p.name}没下成(${a.detail})" +
                    (rest.firstOrNull()?.let { ", 换${it.name}" + (if (part.isFile && part.length() > 0) "续传" else "") } ?: "") + "。")
            }
        }
        val trail = if (notes.isEmpty()) "" else "过程是这样: " + notes.joinToString("")
        return Fetch(null, error = when {
            sawBadVerify && !sawSlow ->
                "[Termux 现装] 下载下来的文件跟内置的校验锚点对不上(几个源都试了), 已经删掉, 没装。" +
                "这要么是源出了问题, 要么是 Termux 发了新版而 Nyral 里的锚点还没更新。跟使用者如实说, 别绕过校验硬装。" + trail
            else ->
                "[Termux 现装] 这次没把安装包下完, 没装任何东西。" + trail +
                (if (part.isFile && part.length() > 0)
                    "已下的 ${DownloadWatch.fmtBytes(part.length())}/${DownloadWatch.fmtBytes(APK_SIZE)} 留成断点了, 不用从头来。" else "") +
                "跟使用者说清是网络的事, 把上面的实测速度告诉他: 换个 Wi-Fi、检查代理, 或者等网络好点再叫你带 setup=install 接着下。" +
                (if (sawSlow && !patient) "他要是明确说慢也接着下, 你再带 {\"env\":\"termux\",\"setup\":\"install\",\"continue_slow\":true} 调一次, 会从断点续传、这次不再因为慢停下来; 他没这么说就别自己带。" else "") +
                "别在同一网络下立刻反复重试, 也不要绕开正式流程自己去别处找安装包。"
        })
    }

    // ---- 等使用者在系统界面里动手: 轮询实测, 中间态不许抢跑下结论 ----
    //
    // 没 root 时有两下必须使用者亲手来(开安装授权、在安装器里点确认), 工具把人
    // 送到系统界面之后就看不见他了。这套等待只认实测: 目标状态到了就是到了;
    // 使用者离开又回到 Nyral、状态还没变, 多半是他取消了或者没找到按钮, 宽限
    // 几秒就停下来报中间态, 别把聊天吊满三分钟; 系统界面压根没跳出来(Nyral
    // 一直在前台)单独一档, 那是 ROM 拦了跳转, 话术不一样。哪一档都不许模型
    // 说「装不了」——现状随时会变, 回来重新实测才算数, 跟冷启动是一组规矩。

    internal enum class UserWait { DONE, RETURNED, NOT_SHOWN, TIMEOUT, CANCELLED }

    /** 纯状态机, 单测把时序钉死; 真等待循环只负责喂实测读数。 */
    internal class UserActionWaiter(private val startedAt: Long, private val timeoutMs: Long) {
        private var leftForeground = false
        private var returnedAt = 0L
        fun update(now: Long, done: Boolean, foreground: Boolean, cancelled: Boolean): UserWait? {
            if (done) return UserWait.DONE
            if (cancelled) return UserWait.CANCELLED
            if (!foreground) { leftForeground = true; returnedAt = 0L }
            if (leftForeground && foreground) {
                if (returnedAt == 0L) returnedAt = now
                // 回来八秒状态还没变: 安装落盘的宽限够了, 再等只是吊着聊天
                else if (now - returnedAt >= 8_000) return UserWait.RETURNED
            }
            if (!leftForeground && now - startedAt >= 25_000) return UserWait.NOT_SHOWN
            if (now - startedAt >= timeoutMs) return UserWait.TIMEOUT
            return null
        }
    }

    private fun ownForeground(): Boolean = try {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    } catch (_: Exception) { true }

    private fun waitForUser(timeoutMs: Long, done: () -> Boolean): UserWait {
        val waiter = UserActionWaiter(System.currentTimeMillis(), timeoutMs)
        while (true) {
            waiter.update(System.currentTimeMillis(), done(), ownForeground(),
                LocalEngine.cancelRequested)?.let { return it }
            Thread.sleep(500)
        }
    }

    /** 安装器那步没走完时的话: 中间态, 数字和下一步都给全, 安装包缓存留着不重下。 */
    internal fun installerWaitingMessage(wait: UserWait, source: String, note: String): String {
        val what = when (wait) {
            UserWait.RETURNED -> "使用者已经回到 Nyral 了, 但我刚重新实测过, Termux 还没装上——他可能点了取消, 也可能安装器里有个警告或倒计时把他拦住了"
            UserWait.NOT_SHOWN -> "系统安装器好像没跳出来(Nyral 一直在前台), 有些国产 ROM 会拦这种跳转, 或者把安装确认收进了通知里"
            UserWait.CANCELLED -> "使用者按了停止, 我没再等下去"
            else -> "我等了三分钟, 安装器那边还没落定, 使用者可能还在看系统的安全提示, 也可能走开了"
        }
        return "[Termux 现装: 还差安装确认这一步] " + TermuxShell.stamp() +
            " 安装包已经下好并校验过了(走$source)。" + note + what + "。" +
            "这不是失败, 更不许你跟使用者说「装不了」或者「我没有安装权限」——Nyral 没拿到 root 时安装本来就得使用者亲手点那一下, 现状随时会变。" +
            "你把情况如实告诉他, 请他确认一下: 还想装的话你再带 setup=install 调一次, 工具会先重新实测(他要是刚在别处把 Termux 装好了, 它会直接接着配, 不会重装), " +
            "没装上就把系统安装器再拉起来, 安装包用的是校验好的缓存, 不用重下 114MB。" +
            "安装器里要是弹安全警告, 让他看清是 Termux 再点继续/安装; 他不想装了就到此为止, 别反复催, 这活儿走默认后端。"
    }

    /** 未知来源授权没开成时的话: 一次说清去哪开, 开完回来接着走, 一个字节都还没下。 */
    internal fun unknownSourcesMessage(wait: UserWait?): String {
        val what = when (wait) {
            UserWait.RETURNED -> "使用者已经回到 Nyral 了, 但我刚重新实测过, 那个开关还没打开"
            UserWait.NOT_SHOWN -> "系统的授权页好像没跳出来, 有些国产 ROM 会拦这种跳转"
            UserWait.CANCELLED -> "使用者按了停止, 我没再等下去"
            null -> "我没能把系统的授权页打开"
            else -> "我等了两分钟, 授权页那边还没落定"
        }
        return "[Termux 现装: 还差安装授权这一步] " + TermuxShell.stamp() + " " + what + "。我一个字节都还没下, 也没装任何东西。" +
            "这一步是这样的: Nyral 没拿到 root 时, 想把安装包递给系统安装器, 得先在系统里允许 Nyral 安装应用, 这是 Android 的规矩, 只用开这一次, " +
            "而且以后每次安装系统还是会让使用者亲手点确认, 不是给了 Nyral 静默装东西的权力。这层意思跟使用者说清, 别让他觉得在交什么危险权限。" +
            "请他去系统设置里找到 Nyral 的应用信息, 打开「允许安装应用」/「安装未知应用」那个开关(各家 ROM 叫法不一样, 就在应用信息页里), " +
            "或者他点头你再带 setup=install 调一次, 工具会把那个授权页重新打开。他回来之后你必须重新实测再往下走, 别凭这条旧消息说装不了;" +
            "他不想开就算了, 这活儿走默认后端, 别反复催。"
    }

    private fun certOk(context: Context, apk: File): Boolean = try {
        val info = context.packageManager.getPackageArchiveInfo(
            apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        info?.signingInfo?.apkContentsSigners?.any { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) } == CERT_SHA256
        } == true
    } catch (_: Exception) { false }

    private fun root(cmd: String, ms: Long = 30000) = TermuxRoot.rootExec(cmd, ms)

    // Termux 官方插件: 跟主程序共用身份, 签名对不上安装必失败。root 能把 com.termux.*
    // 全列出来; 没 root 受包可见性限制, 只能逐个问清单里声明过的这几个(见 Manifest queries)
    internal val KNOWN_PLUGINS = listOf("com.termux.api", "com.termux.boot", "com.termux.float",
        "com.termux.styling", "com.termux.tasker", "com.termux.widget", "com.termux.x11")

    private fun installed(context: Context): Boolean =
        try { context.packageManager.getPackageInfo(TermuxShell.PKG, 0); true } catch (_: Exception) { false }

    /**
     * 使用者点头后的现装, 也是中途停下之后接着走的同一个入口。确认框在外层还会再拦
     * 一道; 这里每步都先重新实测现状再决定干什么, 所以重复调用是安全的: 已经装上
     * 就接着配, 安装包缓存还在就不重下, 授权开好了就直接往下。模型不用记进度,
     * 使用者办完一步回来, 带 setup=install 再调一次就行。
     */
    fun install(context: Context, patient: Boolean = false): String {
        val root = try { ScriptEngine.isRootAvailable() } catch (_: Throwable) { false }
        if (installed(context)) return continueInstalled(context, root, fresh = false, downloadLine = "")
        val plugins = if (root)
            root("pm list packages com.termux. 2>/dev/null", 8000)
                .lines().map { it.removePrefix("package:").trim() }.filter { it.startsWith("com.termux.") }
        else KNOWN_PLUGINS.filter {
            try { context.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
        }
        if (plugins.isNotEmpty())
            return "[Termux 现装] 先停一下: 手机里还残留着 Termux 的插件(${plugins.joinToString()}), " +
                "插件跟主程序共用身份, 签名对不上安装就会失败。跟使用者说清, 问他这些插件还要不要, 不要替他卸。"
        val free = try { StatFs("/data").availableBytes } catch (_: Exception) { Long.MAX_VALUE }
        if (free < 1_200_000_000L)
            return "[Termux 现装] 空间不够: 这套东西占地将近一个 G, 手机现在只剩约 ${free / 1_000_000}MB。跟使用者说清, 腾出地方再叫你。"

        // ---- 没 root 先过授权这关, 再下载: 别让人下完 114MB 才发现还差个开关 ----
        if (!root && !try { context.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false }) {
            val launched = try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) { false }
            if (!launched) return unknownSourcesMessage(null)
            ToolProgress.report(context.getString(R.string.termux_wait_unknown))
            val wait = waitForUser(120_000) {
                try { context.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false }
            }
            if (wait != UserWait.DONE) return unknownSourcesMessage(wait)
        }

        val fetch = fetchApk(context, patient)
        if (fetch.error != null) return fetch.error
        val source = fetch.source.orEmpty()
        return if (root) installRoot(context, source, fetch.note)
            else installViaSystem(context, source, fetch.note)
    }

    /** 没 root 的安装: 把校验过的包递给系统安装器, 使用者亲手点确认, 这边轮询实测。 */
    private fun installViaSystem(context: Context, source: String, note: String): String {
        val apk = apkFile(context)
        val uri = Uri.parse("content://" + context.packageName + ".files/install/" + apk.name)
        val launched = try {
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            true
        } catch (_: Exception) { false }
        if (!launched)
            return "[Termux 现装: 还差安装确认这一步] " + TermuxShell.stamp() +
                " 安装包已经下好并校验过了(走$source), 但我没能把系统安装器拉起来, 这台 ROM 多半拦了跳转。" + note +
                "这不是装不了: 安装包缓存在 Nyral 里不用重下, 请使用者先看看通知栏有没有安装提示, 没有的话他点头你再带 setup=install 调一次, " +
                "工具会重新实测再拉一次安装器。还不行就把这个情况如实告诉他, 别绕开正式流程自己找别的包。"
        ToolProgress.report(context.getString(R.string.termux_wait_installer))
        val wait = waitForUser(180_000) { installed(context) }
        if (wait != UserWait.DONE) return installerWaitingMessage(wait, source, note)
        return continueInstalled(context, root = false, fresh = true,
            downloadLine = "安装包走$source, 哈希和签名都校验过才递给安装器的。" + note)
    }

    // ---- 现装的续走记账 ----
    //
    // root 现装在 pm install 之后还有解压、配源、授权、装 Python 一串, 哪一步
    // 都可能被网络、界面被划掉、使用者按停止打断。之前这些出口只留一句「以后再叫
    // 你配也行」, 可再叫 setup=install 时 continueInstalled 看见「已经装着」
    // 就直接打发走, Python 永远装不上, 确认框还承诺会装好。现在装上本体的那
    // 一刻先记一笔「这份 Termux 是现装装了一半的」, 记账绑首次安装时间: 使用者
    // 自己原有的环境没有这笔账, 续走时绝不重写他的源配置; 卸了重装的身份对
    // 不上, 旧账自动作废。真全好了才销账。

    /** 记账和现在这份 Termux 对不对得上。saved=0 是装完当场还查不到包信息时记的,
     *  那时手机上这份只能是刚装的, 认它; 没记过账返回 false。 */
    internal fun pendingMatches(saved: Long, currentInstall: Long): Boolean =
        saved == 0L || (saved > 0 && saved == currentInstall)

    private fun setupPrefs(context: Context) =
        context.getSharedPreferences("nyral_termux_setup", Context.MODE_PRIVATE)

    private fun markPending(context: Context, installTime: Long) {
        setupPrefs(context).edit().putLong("pending_install", installTime)
            .putBoolean("pending", true).commit()
    }

    private fun clearPending(context: Context) {
        setupPrefs(context).edit().clear().commit()
    }

    private fun pendingFor(context: Context, info: android.content.pm.PackageInfo): Boolean {
        val p = setupPrefs(context)
        if (!p.getBoolean("pending", false)) return false
        if (pendingMatches(p.getLong("pending_install", -1), info.firstInstallTime)) return true
        clearPending(context)  // 卸了重装, 旧账别算到新环境头上
        return false
    }

    /**
     * Termux 已经在手机上了, 接着把剩下的走完。每条路都先重新实测, 只补缺的:
     * 现装装了一半的(root, 有记账)回现装后半截续走; 使用者原有的环境只探通道和
     * Python, 环境没解压就打开界面让它自己解压, Python 缺了走正常装包通道补
     * (下载源慢时换源弹窗会自己出来问, 不替他改源配置), 全齐了才说不用配。
     * 没 root 没配好就原样递官方通道那张清单, 不新造话术。
     */
    private fun continueInstalled(context: Context, root: Boolean, fresh: Boolean,
                                  downloadLine: String): String {
        // 装上了, 114MB 的安装包缓存和断点就没用了, 别占着人家空间
        apkFile(context).delete(); partFile(context).delete()
        if (root) {
            val info = try { context.packageManager.getPackageInfo(TermuxShell.PKG, PackageManager.GET_PERMISSIONS) }
                catch (_: Exception) { null }
            if (info != null && pendingFor(context, info))
                return finishRootSetup(context, info,
                    "这是之前那次现装的续走: 本体已经装上, 我重新实测了到哪一步, 只补缺的, 不重下也不重装。")
        }
        var probe = if (root) TermuxShell.run(context, "echo NYRAL_PROBE_OK", 30_000, internal = true)
            else TermuxShell.officialRun(context, "echo NYRAL_PROBE_OK", 30_000)
        if (root && probe.contains("还没初始化")) {
            // 装了但从没打开过: 使用者已经点头让工具配好, 打开界面让它自己解压,
            // 别把这一步又推回给他。解压不出来就停下说清, 再叫 setup=install 还能续。
            bootstrap(context)?.let { return it }
            probe = TermuxShell.run(context, "echo NYRAL_PROBE_OK", 30_000, internal = true)
        }
        if (!probe.contains("NYRAL_PROBE_OK") || !probe.contains("exit=0")) {
            return "[Termux 现装: 本体装上了, 还差配置] " + TermuxShell.stamp() + " " + downloadLine +
                (if (fresh) "系统安装器那步走完了, 我重新实测过, Termux 确实在手机上了。" +
                    "接下来他第一次打开 Termux 时, 黑色界面会自己解压一会儿环境, 让他等提示符出来再粘贴清单里那一行, 别中途划掉。\n"
                 else "我重新实测过, Termux 在手机上, 不用重装, 只是这会儿还没接上, 下面这条说清了差什么。\n") +
                probe + "\n[接着怎么走] 他按上面说的办完回来之后, 你再带 {\"env\":\"termux\",\"setup\":\"install\"} 调一次: " +
                "工具会重新实测, 通了就自己把缺的 Python 补好, 没通就把还差哪项说清。别凭上面这条旧状态下结论, 他回来现状就变了。"
        }
        val channel = if (root) "root 桥" else "官方通道"
        val ver0 = TermuxShell.run(context, "python3 -c 'import sys; print(sys.version)'", 30_000, internal = true)
        if (ver0.contains("exit=0")) {
            clearPending(context)
            return "[Termux 现装] 都好了。 " + downloadLine +
                "Termux 在手机上, $channel 我刚实测过能跑命令, Python 也已经有了, 这次什么都没动:\n${ver0.take(300)}\n" +
                "以后正经工具链直接 env=termux, 不用再配。"
        }
        val ins = TermuxShell.run(context,
            "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y python", 600_000)
        val ver = TermuxShell.run(context, "python3 -c 'import sys; print(sys.version)'", 30_000, internal = true)
        if (!ver.contains("exit=0"))
            return "[Termux 现装] Termux 本体能用, $channel 也通, 但 Python 没装上或没装完。" + downloadLine +
                "安装输出尾巴: ${ins.takeLast(700)}\n" +
                "不要自动跑各种修复命令, 那是越修越坏的典型场景。多半是网络的事就跟使用者说清, 换个网络再带 setup=install 叫你接着装也行, 它会重新实测、只补 Python 这一项, 环境不用重装。"
        clearPending(context)
        return "[Termux 现装] 装好了。 " + downloadLine +
            "$channel 通了, 缺的 Python 走 Termux 自己的包管理补完并验证过能跑:\n${ver.take(300)}\n" +
            (if (ins.contains("[下载源]")) "下载源那边发生过的事在这儿, 汇报时提一句:\n" +
                ins.substringBefore("[Termux]").take(500) + "\n" else "") +
            "以后正经工具链直接 env=termux, 不用再配。"
    }

    /** 打开 Termux 界面让它自己解压环境; 解压好了返回 null, 没好返回能直接交回模型的话。 */
    private fun bootstrap(context: Context): String? {
        if (root("test -x /data/data/com.termux/files/usr/bin/bash && echo y", 6000).contains("y")) return null
        try {
            context.startActivity(Intent().setClassName(TermuxShell.PKG, "com.termux.app.TermuxActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            root("am start -n com.termux/com.termux.app.TermuxActivity >/dev/null 2>&1", 8000)
        }
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 90_000) {
            if (LocalEngine.cancelRequested)
                return "[Termux 现装] 已停止(使用者中断)。Termux 本体已经装上, 环境可能还在解压; 以后带 setup=install 再叫一次, 工具会重新实测、从缺的那步接着走, 不用重来。"
            if (root("test -x /data/data/com.termux/files/usr/bin/bash && echo y", 6000).contains("y")) {
                Thread.sleep(3000) // bash 在了不等于第二阶段跑完, 真就绪靠后面探活
                return null
            }
            Thread.sleep(500)
        }
        return "[Termux 现装] 本体装上了, 但等了 90 秒它自己的环境还没解压出来。" +
            (if (pageSize() >= 16384) "这台是 16KB 内存页, 很可能就是那个已知的崩溃。" else "可能是界面被划掉了, 或者系统拦了后台启动。") +
            "请使用者自己点开 Termux 看一眼是什么样, 把情况告诉你, 别循环反复拉界面; 他打开了、提示符出来之后, 带 setup=install 再叫一次就能从这儿接着走。"
    }

    /** root 档的安装那一下。装上就记账, 后半截交给 finishRootSetup, 中断了能续。 */
    private fun installRoot(context: Context, source: String, note: String): String {
        val apk = apkFile(context)
        val tmp = "/data/local/tmp/nyral-termux.apk"
        val pmOut = root("cp '${apk.absolutePath}' $tmp && chmod 644 $tmp && pm install -r --user 0 $tmp; rm -f $tmp", 180_000)
        if (!pmOut.contains("Success"))
            return "[Termux 现装] 安装没成功, 系统原话: ${pmOut.trim().take(300)}。跟使用者翻译成人话, 别换着花样重试。" +
                "校验过的安装包还缓存在 Nyral 里, 问题弄清了再叫你不用重下。"
        apk.delete(); partFile(context).delete()
        val info = try { context.packageManager.getPackageInfo(TermuxShell.PKG, PackageManager.GET_PERMISSIONS) }
            catch (_: Exception) { null }
        // 先记账再往下走: 哪怕当场查不到包信息, 这份也是刚装的, 续走时认得出来
        markPending(context, info?.firstInstallTime ?: 0L)
        if (info == null)
            return "[Termux 现装] 系统说装上了, 但当场查不到这个包, 状态有点怪。让使用者看一眼桌面上有没有 Termux; " +
                "在的话带 setup=install 再叫一次, 工具记得这是现装装了一半的, 会从解压环境接着走, 不会重装。"
        return finishRootSetup(context, info,
            "官方 Termux 0.118.3(F-Droid 签名, 下载走$source)。" + note)
    }

    /**
     * 现装的后半截: 解压环境、配源授权、装 Python。第一次和中断后的入口是同一个,
     * 每步先实测: 环境解压过了不重拉界面, 源配过了(备份在)不重写——使用者在中断
     * 期间自己修好的源不能被续走盖回去, Python 有了不重装。只有探活和 Python
     * 都验过才销账、才许说装好了。
     */
    private fun finishRootSetup(context: Context, info: android.content.pm.PackageInfo,
                                downloadLine: String): String {
        val uid = info.applicationInfo?.uid ?: -1
        bootstrap(context)?.let { return it }

        val prefix = "/data/data/com.termux/files/usr"
        val home = "/data/data/com.termux/files/home"
        val configured = root("test -e $prefix/etc/apt/sources.list.nyral-bak && echo y", 6000).contains("y")
        var aptName = "上次配好的源"
        if (!configured) {
            val arch = debArch(Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
            val aptProbes = probeAll(APT_SOURCES.map { it.first to "${it.second}/dists/stable/main/binary-$arch/Packages" },
                110_000_000L)
            val aptBase = APT_SOURCES.firstOrNull { it.first == aptProbes.firstOrNull()?.name }?.second
                ?: APT_SOURCES[0].second
            aptName = aptProbes.firstOrNull()?.name ?: "官方(探路全不通, 先按官方写)"
            root("""
                cp -n $prefix/etc/apt/sources.list $prefix/etc/apt/sources.list.nyral-bak 2>/dev/null
                echo 'deb $aptBase stable main' > $prefix/etc/apt/sources.list
                chown $uid:$uid $prefix/etc/apt/sources.list 2>/dev/null
                restorecon $prefix/etc/apt/sources.list 2>/dev/null
            """.trimIndent(), 30000)
        }
        // 授权和外部调用开关都是幂等的, 续走时补一遍不伤什么
        root("""
            mkdir -p $home/.termux
            grep -q '^allow-external-apps=true' $home/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> $home/.termux/termux.properties
            chown $uid:$uid $home/.termux $home/.termux/termux.properties 2>/dev/null
            restorecon $home/.termux/termux.properties 2>/dev/null
            pm grant ${context.packageName} com.termux.permission.RUN_COMMAND 2>/dev/null
            pm grant com.termux android.permission.READ_EXTERNAL_STORAGE 2>/dev/null
            pm grant com.termux android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null
            am force-stop com.termux
        """.trimIndent(), 30000)
        // 把使用者带回 Nyral, 别把他晾在 Termux 的黑界面上
        root("am start -n ${context.packageName}/.MainActivity >/dev/null 2>&1", 8000)
        Thread.sleep(1500)

        // ---- 装 Python: 官方通道优先(真 Termux 进程), 配不上退 root 桥 ----
        fun inTermux(script: String, ms: Long): String {
            val official = TermuxShell.officialRun(context, script, ms)
            return if (official.startsWith("[Termux 未配置") || official.startsWith("[Termux 没接单"))
                TermuxRoot.run(context, script, ms, info).result ?: official
            else official
        }
        val probe = inTermux("id; echo NYRAL_PROBE_OK", 30000)
        if (!probe.contains("NYRAL_PROBE_OK"))
            return "[Termux 现装] 本体和环境都装好了, 但探活没通, 先没装 Python。探活回话: ${probe.take(400)}\n" +
                "跟使用者如实说装到哪一步了, 让他手动打开 Termux 看看能不能正常用; 能用之后带 setup=install 再叫一次, 工具记得这是装了一半的, 会从探活接着走。"
        var ver = inTermux("python3 -c 'import sys; print(sys.version)'", 30000)
        if (!ver.contains("exit=0")) {
            val upd = inTermux("export DEBIAN_FRONTEND=noninteractive; apt-get update", 300_000)
            if (!upd.contains("exit=0"))
                return "[Termux 现装] Termux 本体能用, 但 apt-get update 没成(源: $aptName), Python 还没装。报错摘要: ${upd.takeLast(500)}\n" +
                    "多半是网络的事, 跟使用者说清; 换个网络再带 setup=install 叫你, 工具会重新实测、只补 Python, 环境和源配置都不重来。"
            val ins = inTermux("export DEBIAN_FRONTEND=noninteractive; apt-get install -y python", 600_000)
            ver = inTermux("python3 -c 'import sys; print(sys.version)'", 30000)
            if (!ver.contains("exit=0"))
                return "[Termux 现装] Termux 本体能用, Python 没装上或没装完(源: $aptName)。安装输出尾巴: ${ins.takeLast(600)}\n" +
                    "不要自动跑各种修复命令, 那是越修越坏的典型场景。跟使用者说清错在哪, 问他要不要你继续查; 要续就带 setup=install 再叫, 不用重装环境。"
        }
        clearPending(context)
        return "[Termux 现装] 装好了。" + downloadLine +
            "包管理源是$aptName, 权限配齐了(Nyral 能发命令、Termux 能读写存储), Python 验证过能跑:\n${ver.take(300)}\n" +
            "跟使用者汇报这几样就行, 以后正经工具链直接 env=termux, 不用再配。"
    }
}
