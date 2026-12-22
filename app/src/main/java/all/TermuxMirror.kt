package io.github.aixtin.nyral

import android.content.Context
import android.os.Build
import java.net.URL
import java.util.Base64
import java.util.Locale

/**
 * Termux 下载源慢时, 弹窗问使用者要不要换更快的镜像(2026-12-21)。
 *
 * 起因很实际: 一台无 root 机器用官方默认源装 Python 等了几分钟, 成功是成功了,
 * 体验很差。这里不能写死「现成环境不碰」或「默认源才许动」——使用者自己配的
 * 源慢了也一样值得问一句, 弹窗本身就是边界: 说清现在多慢、想换到哪、大概快多少,
 * 他点头才切, 他说不用了就照旧用原来的源把原命令跑完, 一段时间内不再唠叨。
 *
 * 几个刻意的取舍:
 *  1. 只在真要联网装包之前探(pkg install / apt update 这类), 普通命令一毫秒都不耽误。
 *     先探当前源一个, 够快就收工, 连镜像都不探; 明显慢才并行探镜像。探速用
 *     TermuxSetup 那套真实吞吐, 单源三秒封顶, 结果按源地址缓存半小时。
 *  2. 弹窗走现有的 SecurityUi 底座(前台底部面板、后台通知、两分钟超时、审计全共用),
 *     不新造通道, 也不因为使用者把门禁调到放行档就跳过——换源是改人家环境, 点头才算数。
 *     只有静默定时任务不弹: 没人值守时弹窗只会白等两分钟, 那种活儿照旧跑。
 *  3. 配置看不懂就不动。sources.list 里正好一条主源才有把握换; 多条主源、deb822
 *     的 .sources、本地路径源这类, 返回值里如实跟模型说清, 让它转述, 绝不猜着改。
 *     sources.list.d 里的附加源(root/x11 那类)不动, 弹窗里也会说明。
 *  4. 换完立刻 apt-get update 验证, 主源没拉到东西就自动回滚到备份。附加源本来
 *     就坏着的话, 主源验证通过仍然保留, 不能让旧毛病把新源也拖回去。
 *
 * 内部脚本(读配置/切换/回滚)全是固定模板, 唯一拼进去的镜像地址来自写死的源表,
 * 新配置内容走 base64, 模型传的东西一个字都进不来, 所以这条路不构成黑名单的旁门。
 * 原命令还是外层那条: 黑名单、脚本文件扫描、确认门禁一样没少。
 */
object TermuxMirror {
    // 当前源到这个速度就不打扰使用者了: 1.5 MB/s 装一百兆也就一分多钟, 换源省的
    // 时间抵不上弹窗打断一次。低于 200 KB/s 算慢到离谱, 快一倍就值得问;
    // 中间地带要镜像快三倍以上才弹, 免得网络抖一下就跳出来。
    internal const val FAST_ENOUGH_BPS = 1_500_000.0
    internal const val AWFUL_BPS = 200_000.0
    internal const val MIN_CANDIDATE_BPS = 250_000.0
    private const val PROBE_DEADLINE_MS = 3000L
    // 拒绝后六小时内不再问同一个源(跟 Termux 自己轮换镜像的节奏一个量级):
    // 同一次折腾里不会反复弹, 过半天网络可能已经变了, 也不会把使用者永久锁死。
    // 落盘存, 进程被杀也记得; 源地址变了冷却自动不算数。够快/没更快的结论只记
    // 在内存里半小时, 进程没了就重新探, 那点开销不值得落盘。
    internal const val DECLINE_COOLDOWN_MS = 6L * 3600 * 1000
    internal const val CHECK_CACHE_MS = 30L * 60 * 1000
    private const val PREFS = "nyral_termux_mirror"

    @Volatile private var cachedKey = ""
    @Volatile private var cachedAt = 0L

    /** note 是拼到原命令结果前面的说明(给模型转述); abort 非空表示 Termux 本身没跑起来, 直接返回它。 */
    class Outcome(val note: String = "", val abort: String? = null)

    // ===== 命令识别: 只有真要联网拉包的命令才值得探速 =====

    private val APT_NETWORK = setOf("update", "install", "reinstall", "upgrade", "full-upgrade",
        "dist-upgrade", "download", "source", "build-dep", "changelog")
    private val OPTS_WITH_VALUE = setOf("-o", "-t", "-c", "-a", "--option", "--target-release",
        "--config-file", "--host-architecture", "--default-release")
    private val WRAPPERS = setOf("command", "exec", "time", "nohup", "env", "sudo", "then", "do", "else", "!")

    /**
     * 脚本里有没有要联网的装包命令。按 shell 分隔符切段, 只认段首命令位, 引号里的
     * 内容先掏空——echo "pkg install python" 和注释不该触发探速。pkg 的子命令按
     * 它自己的前缀匹配写(真机上看的源码: add/i* 装、rei* 重装、se* 搜索会先更新
     * 缓存、up* 是 upgrade; inf* 是 show 不算, un* 卸载不算)。
     */
    internal fun isPackageNetworkCommand(script: String): Boolean {
        val bare = script.replace(Regex("'[^'\\n]*'"), "''").replace(Regex("\"[^\"\\n]*\""), "\"\"")
        for (seg in bare.split(Regex("[\\n;|&]+"))) {
            val s = seg.trim().trim('(', ')', ' ')
            if (s.isEmpty() || s.startsWith("#")) continue
            val toks = s.split(Regex("\\s+")).map { it.trim('(', ')') }.filter { it.isNotEmpty() }
            var i = 0
            while (i < toks.size && (Regex("[A-Za-z_][A-Za-z0-9_]*=.*").matches(toks[i]) ||
                    toks[i] in WRAPPERS)) i++
            if (i >= toks.size) continue
            val name = toks[i].substringAfterLast('/')
            if (name !in setOf("pkg", "apt", "apt-get", "aptitude")) continue
            var j = i + 1
            while (j < toks.size && toks[j].startsWith("-") && toks[j] != "-") {
                j += if (toks[j] in OPTS_WITH_VALUE) 2 else 1
            }
            val sub = toks.getOrNull(j)?.trim('"', '\'') ?: continue
            if (sub.startsWith("#")) continue
            val hit = if (name == "pkg")
                sub == "add" || (sub.startsWith("i") && !sub.startsWith("inf")) ||
                    sub.startsWith("rei") || sub.startsWith("se") || sub.startsWith("up")
            else sub in APT_NETWORK
            if (hit) return true
        }
        return false
    }

    /**
     * 模型自己的命令是不是在直接改下载源配置。正常换源走工具的弹窗, 不该出现这种
     * 命令; 真出现了(比如使用者要配一个表外的镜像), 确认框顶部要把话挑明, 让使用者
     * 知道自己批的是什么, 而不是混在一串 shell 里批过去。只读 cat 不算。
     */
    internal fun touchesSourceConfig(script: String): Boolean {
        if (script.contains("termux-change-repo")) return true
        if (!script.contains("sources.list")) return false
        return listOf(">", "sed -i", "tee", "cp ", "mv ", "rm ", "install -", "dd ")
            .any { script.contains(it) }
    }

    // ===== 配置识别: 看不懂就不动 =====

    internal class SourceEntry(val file: String, val isSrc: Boolean, val url: String,
                               val suite: String, val components: List<String>)

    internal class ConfigCheck(val main: SourceEntry?, val extras: Int, val problem: String?)

    /** 解析一个 .list 文件里的生效行; 注释、空行、认不出的行都跳过, [trusted=yes] 这类选项括号先摘掉。 */
    internal fun parseSources(file: String, content: String): List<SourceEntry> =
        content.lineSequence().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
            val toks = line.replace(Regex("\\[[^\\]]*\\]"), " ")
                .split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (toks.size < 3 || (toks[0] != "deb" && toks[0] != "deb-src")) return@mapNotNull null
            SourceEntry(file, toks[0] == "deb-src", toks[1], toks[2], toks.drop(3))
        }.toList()

    /**
     * 这份配置能不能安全换主源。正好一条主源、地址是 http(s)、套件和组件都在,
     * 才有把握; 其余情况给出一句人话原因。附加源(sources.list.d)只数个数, 不碰。
     * ZeroTermux 这类分叉只要配置还是这个形态就一样走; 形态不一样自然落进「不动」。
     */
    internal fun checkConfig(files: Map<String, String>): ConfigCheck {
        val mainPath = files.keys.firstOrNull { it.endsWith("/etc/apt/sources.list") }
            ?: return ConfigCheck(null, 0, "没找到 sources.list")
        if (files.any { it.key.endsWith(".sources") && it.value.contains("Types:") })
            return ConfigCheck(null, 0, "配置里有 deb822 形态的 .sources 文件, 这种形态我还没把握安全改")
        val all = files.flatMap { (f, c) -> parseSources(f, c) }
        val mains = all.filter { it.file == mainPath && !it.isSrc }
        val extras = all.count { it.file != mainPath && !it.isSrc }
        if (mains.isEmpty()) return ConfigCheck(null, extras, "sources.list 里没有生效的主源")
        if (mains.size > 1) return ConfigCheck(null, extras,
            "sources.list 里有 ${mains.size} 条主源, 分不清哪条该换")
        val m = mains[0]
        if (!m.url.startsWith("https://") && !m.url.startsWith("http://"))
            return ConfigCheck(null, extras, "主源不是网络地址(${m.url})")
        if (m.suite.isBlank() || m.components.isEmpty())
            return ConfigCheck(null, extras, "主源那行缺套件或组件, 形态不完整")
        return ConfigCheck(m, extras, null)
    }

    /**
     * 换源后的文件内容: 只替换生效行(deb 和同地址的 deb-src)里的地址,
     * 注释、空行、选项括号原样留着。使用者手写的东西能少动就少动。
     */
    internal fun switchedContent(content: String, oldUrl: String, newUrl: String): String {
        val dest = newUrl.trimEnd('/') + "/"
        return content.lineSequence().map { line ->
            val t = line.trim()
            if ((t.startsWith("deb ") || t.startsWith("deb\t") || t.startsWith("deb-src")) &&
                line.contains(oldUrl)) line.replaceFirst(oldUrl, dest) else line
        }.joinToString("\n").trimEnd('\n') + "\n"
    }

    // ===== 探速与判定 =====

    internal fun hostOf(url: String): String = try { URL(url).host ?: url } catch (_: Exception) { url }

    internal fun packagesUrl(base: String, suite: String, component: String, arch: String): String =
        base.trimEnd('/') + "/dists/$suite/$component/binary-$arch/Packages"

    /** 源的人话名字; 认不出的就用主机名, 别给人家的源乱起名字。 */
    internal fun sourceName(url: String): String = when (hostOf(url)) {
        "packages.termux.org", "packages.termux.dev" -> "官方源"
        "packages-cf.termux.org", "packages-cf.termux.dev" -> "官方 Cloudflare"
        "mirrors.tuna.tsinghua.edu.cn" -> "清华 TUNA"
        "mirrors.nju.edu.cn", "mirror.nju.edu.cn" -> "南京大学"
        "mirrors.ustc.edu.cn" -> "中科大"
        "mirrors.bfsu.edu.cn" -> "北外 BFSU"
        "deb.kcubeterm.me", "grimler.se", "termux.mentality.rip", "termux.librehat.com" -> "Termux 社区镜像"
        else -> hostOf(url)
    }

    /** 弹窗里一个源的写法: 名字带主机名, 名字就是主机名时不重复一遍。 */
    internal fun sourceLabel(url: String): String {
        val n = sourceName(url); val h = hostOf(url)
        return if (n == h) h else "$n ($h)"
    }

    /**
     * 值不值得弹这个窗。自动触发时门槛高: 当前够快绝不弹, 镜像本身太慢也不弹
     * (全都慢是网络的事, 换了也白换); 当前连不上、慢到离谱时快一倍就问, 中间
     * 地带要快三倍。使用者自己开口让查(setup=mirror)时门槛放低, 明显快一截就问。
     */
    internal fun shouldOffer(currentBps: Double?, candidateBps: Double?, explicit: Boolean): Boolean {
        val cand = candidateBps ?: return false
        if (explicit) {
            if (cand < 100_000) return false
            val cur = currentBps ?: return true
            return cand >= cur * 1.5 && cand - cur >= 100_000
        }
        if (cand < MIN_CANDIDATE_BPS) return false
        val cur = currentBps ?: return true
        if (cur >= FAST_ENOUGH_BPS) return false
        return if (cur < AWFUL_BPS) cand >= cur * 2 else cand >= cur * 3
    }

    internal fun fmtSpeed(bps: Double?): String = when {
        bps == null -> "连不上"
        bps < 1000 -> "${bps.toInt()} B/s"
        bps < 950_000 -> "${Math.round(bps / 1000)} KB/s"
        else -> String.format(Locale.US, "%.1f MB/s", bps / 1_000_000)
    }

    internal fun fmtRatio(ratio: Double): String =
        if (ratio >= 10) Math.round(ratio).toString()
        else String.format(Locale.US, "%.1f", ratio).removeSuffix(".0")

    /** 同一个源、同一段时间窗内就算数; 源变了或者时间过了, 冷却和缓存都不挡。 */
    internal fun withinWindow(savedKey: String, savedAt: Long, key: String, now: Long, windowMs: Long): Boolean =
        savedKey == key && savedAt > 0 && now - savedAt in 0 until windowMs

    /**
     * apt-get update 验证算不算过。退出码 0 当然过; 非 0 时看主源自己拉到没有——
     * 附加源本来坏着也会让整条命令报错, 那不是新源的错, 不该连坐回滚。
     * 主源一行 Get/Hit 都没有(比如锁被占、连不上), 就当没验过, 回滚。
     */
    internal fun keepAfterUpdate(exit: Int?, out: String, host: String): Boolean {
        if (exit == 0) return true
        val lines = out.lineSequence().toList()
        val hostErr = lines.any { (it.startsWith("E:") || it.startsWith("Err:") ||
            it.contains("Failed to fetch")) && it.contains(host) }
        val hostOk = lines.any { (it.startsWith("Get:") || it.startsWith("Hit:")) && it.contains(host) }
        return hostOk && !hostErr
    }

    // ===== 内部脚本(固定模板, 模型传的东西进不来) =====

    internal const val READ_SCRIPT = """
        P="${'$'}{PREFIX:-/data/data/com.termux/files/usr}"
        echo "NYRAL_ARCH=${'$'}(dpkg --print-architecture 2>/dev/null)"
        for f in "${'$'}P/etc/apt/sources.list" "${'$'}P"/etc/apt/sources.list.d/*.list "${'$'}P"/etc/apt/sources.list.d/*.sources; do
          [ -f "${'$'}f" ] || continue
          echo "NYRAL_FILE=${'$'}f"
          cat "${'$'}f"
          echo
          echo "NYRAL_END"
        done
    """

    /** 读配置的输出解析: 文件表 + 架构。 */
    internal fun parseReadOutput(out: String): Pair<Map<String, String>, String> {
        val files = linkedMapOf<String, String>()
        var arch = ""; var cur: String? = null; val buf = StringBuilder()
        for (line in out.lineSequence()) {
            when {
                line.startsWith("NYRAL_ARCH=") -> arch = line.removePrefix("NYRAL_ARCH=").trim()
                line.startsWith("NYRAL_FILE=") -> { cur = line.removePrefix("NYRAL_FILE=").trim(); buf.setLength(0) }
                line == "NYRAL_END" -> { cur?.let { files[it] = buf.toString() }; cur = null }
                cur != null -> buf.append(line).append('\n')
            }
        }
        return files to arch
    }

    /** 切换脚本: 先备份, 新内容走 base64 落临时文件再灌回原文件(保住属主和权限), 任何一步失败都停。 */
    internal fun switchScript(backupName: String, newContent: String): String {
        val b64 = Base64.getEncoder().encodeToString(newContent.toByteArray(Charsets.UTF_8))
        return """
            P="${'$'}{PREFIX:-/data/data/com.termux/files/usr}"
            F="${'$'}P/etc/apt/sources.list"
            B="${'$'}P/etc/apt/$backupName"
            [ -e "${'$'}B" ] && B="${'$'}B-${'$'}${'$'}"
            cp -p "${'$'}F" "${'$'}B" || exit 11
            printf %s '$b64' | base64 -d > "${'$'}F.nyral-tmp" || exit 12
            cat "${'$'}F.nyral-tmp" > "${'$'}F" || { cat "${'$'}B" > "${'$'}F"; exit 13; }
            rm -f "${'$'}F.nyral-tmp"
            echo "NYRAL_BACKUP=${'$'}B"
        """.trimIndent()
    }

    /** 回滚脚本: 备份路径只认自己生成的那种形态, 输出里混进别的东西也拼不进命令。 */
    internal fun rollbackScript(backupPath: String): String? {
        if (!Regex("/data/data/[A-Za-z0-9_.]+/files/usr/etc/apt/sources\\.list\\.nyral-bak-[A-Za-z0-9_\\-]+")
                .matches(backupPath)) return null
        return "cat '$backupPath' > \"\${PREFIX:-/data/data/com.termux/files/usr}/etc/apt/sources.list\" && echo NYRAL_ROLLED_BACK"
    }

    internal fun execExit(result: String): Int? =
        Regex("exit=(-?\\d+)").find(result.lineSequence().firstOrNull().orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()

    internal fun execOutput(result: String): String =
        result.substringAfter('\n', "")

    /** Termux 本身没跑起来的那几种回话: 原命令也不用再跑了, 这条说明就是答案。 */
    internal fun didntRun(result: String): Boolean =
        listOf("[Termux 未配置", "[Termux 没接单", "[Termux 还没初始化", "[Termux 现装")
            .any { result.startsWith(it) || result.contains("\n$it") }

    // ===== 主流程 =====

    /**
     * 装包命令跑之前过一遍: 读当前源、探速、必要时弹窗、同意了才切并验证。
     * exec 是 TermuxShell 的通道(官方或 root 桥, 这边不关心); 返回的 note 拼到
     * 原命令结果前面, 模型照着转述就行, 不用它自己猜发生过什么。
     */
    fun beforeCommand(context: Context, explicit: Boolean, silent: Boolean,
                      hasCommand: Boolean = true, exec: (String, Long) -> String): Outcome {
        if (silent) return Outcome(if (explicit)
            "[下载源] 这是没人值守的静默任务, 我没弹窗也没动下载源——换源要使用者当面点头。等使用者在的时候再提。\n" else "")
        val read = exec(READ_SCRIPT, 30_000)
        if (didntRun(read)) return Outcome(abort = read)
        if (execExit(read) != 0) return Outcome(if (explicit)
            "[下载源] 没读到 Termux 的源配置(回话: ${read.take(200)}), 这次没动它。跟使用者如实说, 别自己去改 sources.list。\n" else "")
        val (files, archRaw) = parseReadOutput(execOutput(read))
        val arch = if (Regex("[A-Za-z0-9_\\-]+").matches(archRaw)) archRaw
            else TermuxSetup.debArch(Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
        val check = checkConfig(files)
        val now = System.currentTimeMillis()
        if (check.main == null) {
            val key = "cfg:" + files.values.joinToString().hashCode()
            if (!explicit && withinWindow(cachedKey, cachedAt, key, now, CHECK_CACHE_MS)) return Outcome()
            cachedKey = key; cachedAt = now
            return Outcome("[下载源] 我看了 Termux 的源配置, ${check.problem}, 没把握安全改, 所以一个字都没动。" +
                "使用者要是嫌慢, 把这个情况告诉他, 让他自己在 Termux 里调整; 你不要自己改 sources.list。\n")
        }
        val main = check.main
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!explicit) {
            if (withinWindow(prefs.getString("declined_url", "").orEmpty(),
                    prefs.getLong("declined_at", 0), main.url, now, DECLINE_COOLDOWN_MS))
                return Outcome("[下载源] 现在用的还是 ${sourceLabel(main.url)}; 使用者之前说过不用换, 冷却期里我没再弹弹窗, " +
                    "这次照旧用它。你也别跟使用者反复提换源, 除非他自己问起来。\n")
            if (withinWindow(cachedKey, cachedAt, main.url, now, CHECK_CACHE_MS)) return Outcome()
        }

        val component = main.components.firstOrNull() ?: "main"
        val cur = TermuxSetup.probeOne(sourceName(main.url),
            packagesUrl(main.url, main.suite, component, arch), PROBE_DEADLINE_MS)
        if (!explicit && (cur.bps ?: 0.0) >= FAST_ENOUGH_BPS) {
            cachedKey = main.url; cachedAt = now
            return Outcome()
        }
        val candidates = TermuxSetup.APT_SOURCES.filter { hostOf(it.second) != hostOf(main.url) }
        val probes = TermuxSetup.probeSpeeds(
            candidates.map { it.first to packagesUrl(it.second, main.suite, component, arch) },
            PROBE_DEADLINE_MS)
        val best = probes.filter { it.bps != null }.maxByOrNull { it.bps!! }
        val bestBase = candidates.firstOrNull { it.first == best?.name }?.second
        if (best == null || bestBase == null || !shouldOffer(cur.bps, best.bps, explicit)) {
            cachedKey = main.url; cachedAt = now
            val speedLine = probes.joinToString("、") { "${it.name} ${fmtSpeed(it.bps)}" }
            return Outcome(when {
                explicit -> "[下载源] 查过了: 现在的 ${sourceLabel(main.url)} 实测 ${fmtSpeed(cur.bps)}; " +
                    "镜像那边是 $speedLine。没有明显更快的, 我没换, 也没弹窗打扰使用者。把这个结果告诉他就行。\n"
                // 非显式且当前源够快的在上面就收工了, 能走到这儿的只剩慢或连不上
                else ->
                    "[下载源] 现在的 ${sourceLabel(main.url)} 实测 ${fmtSpeed(cur.bps)}, 不算快, 但探过的镜像也没明显更快" +
                        "($speedLine), 多半是这会儿网络本身的事。我没换源也没弹窗; 装得慢就跟使用者如实说, 别自己改 sources.list 碰运气。\n"
            })
        }

        // ---- 弹窗: 现有底座, 人话文案, 按钮就是「换到更快的源 / 不用了」 ----
        val ratio = if (cur.bps != null && cur.bps!! > 0) best.bps!! / cur.bps!! else 0.0
        val body = (if (cur.bps == null)
            context.getString(R.string.termux_mirror_body_dead,
                sourceLabel(main.url), "${best.name} (${hostOf(bestBase)})", fmtSpeed(best.bps))
        else context.getString(R.string.termux_mirror_body,
            sourceLabel(main.url), fmtSpeed(cur.bps), "${best.name} (${hostOf(bestBase)})",
            fmtSpeed(best.bps), fmtRatio(ratio))) +
            if (check.extras > 0) context.getString(R.string.termux_mirror_extras) else ""
        val approved = SecurityUi.request(
            context,
            tool = context.getString(R.string.termux_mirror_who),
            arg = "Termux 主源 ${main.url} -> $bestBase (实测 ${fmtSpeed(cur.bps)} -> ${fmtSpeed(best.bps)})",
            risk = SecurityConfig.RiskLevel.MEDIUM,
            template = "confirm",
            title = context.getString(if (explicit) R.string.termux_mirror_title_explicit
                else R.string.termux_mirror_title),
            body = body,
            allowLabel = context.getString(R.string.termux_mirror_allow),
            rejectLabel = context.getString(R.string.termux_mirror_reject),
            // 不签票据: 这次点头只管这一次切换, 不能变成以后换源的通行证
            decision = { }
        )
        if (approved == null)
            return Outcome("[下载源] 现在的源慢(${fmtSpeed(cur.bps)}), 但弹窗通道这会儿不可用, 我没换, 照旧跑原命令。\n")
        if (!approved) {
            prefs.edit().putString("declined_url", main.url)
                .putLong("declined_at", System.currentTimeMillis()).apply()
            return Outcome("[下载源] 我探到现在的 ${sourceLabel(main.url)} 只有 ${fmtSpeed(cur.bps)}, " +
                "${best.name} 有 ${fmtSpeed(best.bps)}, 弹窗问过了, 使用者说不用了(或者没响应)。源没动, 下面就是照旧用原源跑的结果。" +
                "六小时内我不会再为这个源弹弹窗; 你也别在聊天里反复劝, 使用者自己改主意了会说的。\n")
        }
        if (LocalEngine.cancelRequested)
            return Outcome("[下载源] 使用者点了停止, 源我没换。\n")

        // ---- 同意了才切: 备份 -> 写入 -> apt-get update 验证 -> 不对劲自动回滚 ----
        val mainContent = files[main.file].orEmpty()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
        val switched = exec(switchScript("sources.list.nyral-bak-$stamp",
            switchedContent(mainContent, main.url, bestBase)), 30_000)
        val backup = Regex("NYRAL_BACKUP=(\\S+)").find(switched)?.groupValues?.get(1).orEmpty()
        if (execExit(switched) != 0 || backup.isEmpty())
            return Outcome("[下载源] 使用者同意换源了, 但切换没写进去(回话: ${switched.take(300)})。" +
                "原来的配置应该还是原样, 下面照旧跑原命令。跟使用者如实说没换成, 别自己动手改 sources.list。\n")
        val upd = exec("export DEBIAN_FRONTEND=noninteractive; apt-get update -o Acquire::Retries=1", 120_000)
        if (!keepAfterUpdate(execExit(upd), execOutput(upd), hostOf(bestBase))) {
            val rb = rollbackScript(backup)?.let { exec(it, 30_000) }.orEmpty()
            val rolled = rb.contains("NYRAL_ROLLED_BACK")
            cachedKey = main.url; cachedAt = System.currentTimeMillis()
            return Outcome("[下载源] 使用者同意后我切到了 ${best.name}, 但 apt-get update 验证没过" +
                "(探速时它是 ${fmtSpeed(best.bps)}, 真更新却没拉到东西, 多半是镜像这会儿不稳或者还在同步)。" +
                (if (rolled) "我已经自动换回原来的 ${sourceLabel(main.url)} 了, 备份留着在 $backup。"
                 else "更麻烦的是自动回滚也没成功, 备份在 $backup, 请使用者自己把备份拷回 sources.list, 或者他点头你再帮他拷。") +
                "下面是照旧(或按现状)跑原命令的结果。跟使用者如实说这一串, 别换个镜像再试一轮。\n" +
                "[验证输出尾巴]\n${execOutput(upd).takeLast(400)}\n")
        }
        cachedKey = bestBase.trimEnd('/') + "/"; cachedAt = System.currentTimeMillis()
        val extrasNote = if (execExit(upd) != 0)
            "提醒一句: apt-get update 整体报错了, 但新主源自己拉取正常, 报错多半来自附加源(我没动过附加源), 值得跟使用者提一句。" else ""
        return Outcome("[下载源] 已经换好了。原来的 ${sourceLabel(main.url)} 实测 ${fmtSpeed(cur.bps)}, " +
            "使用者在弹窗里点头后, 我切到了 ${best.name} (${hostOf(bestBase)}, 实测 ${fmtSpeed(best.bps)}" +
            (if (ratio > 0) ", 大概快 ${fmtRatio(ratio)} 倍" else "") + "), apt-get update 验证通过。" +
            "原配置备份在 $backup, 想换回去把备份拷回 sources.list 就行。" +
            (if (check.extras > 0) "附加源没动。" else "") + extrasNote +
            (if (hasCommand) "下面就是用新源跑的原命令, 你不用重新调。" else "") +
            "跟使用者汇报时提一句换了源和备份位置就好。\n")
    }
}
