package io.github.aixtin.nyral.tools

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Environment
import java.io.File
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.debug.rootExec

/**
 * Termux 的 root 桥(2026-12-21)。使用者给了 root, 这条路就该用上。
 *
 * 起因很实际: 一台机器上 allow-external-apps 没开, 官方通道超时, 模型自己用 root
 * 钻进 Termux 的挂载命名空间把 Python 借出来了。使用者都把 root 交给 Nyral 了,
 * 这条路不该堵, 该转正——但转正要比模型临场发挥讲究:
 *
 *  1. 身份降回去。进命名空间之后降回 Termux 应用自己的 UID 再执行, 不然脚本写出
 *     的缓存和文件属主全是 root, 时间长了会硌住人家自己的包管理。降不下去就不跑,
 *     降级官方正门, 绝不悄悄以 root 身份跑使用者的 Termux。
 *  2. 先预检再执行。bash 在不在、降身份通不通、命名空间进不进得去, 全在脚本
 *     真正开跑之前测完。预检失败时脚本一次都没跑过, 降级官方通道才是安全的;
 *     要是跑到一半失败再重跑, 装包这类活儿就会干两遍。
 *  3. 收口和官方通道同一套。看守脚本、存活标记、进程组整组杀、日志尾部、截断、
 *     dpkg 锁识别全共用 TermuxShell 的, 超时/取消不留残留。
 *
 * 这条路顺带绕开了官方通道的几个前置条件: RUN_COMMAND 授权、allow-external-apps、
 * 前台限制、Google Play 版没接口——root 眼里这些都不存在。没「所有文件访问」时
 * 日志靠 su 读, 所以那一步也不用使用者去开。审批门禁和黑名单在外层, 一样都不少;
 * 确认框会写明是用 root 借的 Termux 环境。
 *
 * 真机验收撞出两个坑, 都已修掉: 普通 su 继承 Nyral 的
 * 挂载视图, 别家数据整个看不见, 预检把「看不见」误报成「没解压」(现在走
 * RootSu 的全局视图, 结论也分清了没答话和明确没有); nsenter 后面少了 --,
 * 它会把内层 su 的 -c 当自己的参数报错, 进命名空间那条路真执行时必死。
 * 还有一条顺手测出来的: 降回 Termux 身份后, 在全局视图里够不着共享存储
 * (那是 root 的 FUSE 视图, 它的身份没份), 所以递脚本之前先探它读不读得到
 * 共享目录, 读不到就把这次的脚本和日志中转进 Termux 自己的 tmp, 不硬闯。
 */
object TermuxRoot {
    private const val PREFIX = "/data/data/com.termux/files/usr"
    private const val HOME = "/data/data/com.termux/files/home"
    private const val BASH = "$PREFIX/bin/bash"
    private const val NO_ANSWER_MS = 15_000L

    /** result 非空 = 桥走通了(或给出了终局答复); result 为空 = 预检没过, 调用方降级并带上 note。 */
    class Outcome(val result: String?, val note: String = "")

    /** Termux 的环境变量。官方通道里 Termux 自己设, root 桥是外人进门, 得自己带齐。 */
    internal fun envPrefix(): String = """
        export PREFIX=$PREFIX
        export HOME=$HOME
        export PATH=$PREFIX/bin:$PREFIX/bin/applets:/system/bin
        export TMPDIR=$PREFIX/tmp
        export LANG=en_US.UTF-8
        export TERM=xterm-256color
        export ANDROID_DATA=/data
        export ANDROID_ROOT=/system
        export EXTERNAL_STORAGE=/storage/emulated/0
    """.trimIndent() + "\n"

    /** 降身份的命令形态。Magisk/KernelSU 的 su 都认 `su <uid> -c`, 单独抽出来方便单测和以后换。 */
    // 2026-12-24: su drop loses supplementary groups; shared storage needs them
    internal fun dropCmd(uid: Int, inner: String): String {
        val appId = uid % 100000
        val g = listOf(3003, 9997, 20000 + appId, 50000 + appId).joinToString(" ") { "-G $it" }
        return "su $uid -g $uid $g -c '$inner'"
    }

    /** 预检输出解析: 每行 key=value, 认不出的行丢掉。 */
    internal fun parseProbe(out: String): Map<String, String> =
        out.lineSequence().mapNotNull { l ->
            val i = l.indexOf('=')
            if (i <= 0) null else l.take(i).trim() to l.substring(i + 1).trim()
        }.toMap()

    /** 降身份算不算成功: id 输出里必须是 Termux 的 uid, 还是 uid=0 就说明 su 没真降。 */
    internal fun droppedOk(idOut: String, uid: Int): Boolean =
        Regex("""uid=$uid\b""").containsMatchIn(idOut)

    /** 预检的四种下场。没答话和明确没有必须分开: 前者脚本还没跑, 降级官方通道
     *  是安全的; 只有全局视图里明确查不到 bash, 才配说环境没解压。 */
    enum class ProbeState { READY, NOT_INITIALIZED, NO_ANSWER, DROP_FAILED }

    internal fun classifyProbe(probe: Map<String, String>, uid: Int, global: Boolean): ProbeState = when {
        probe["bash"] == null -> ProbeState.NO_ANSWER          // su 超时/异常, 什么都不知道
        probe["bash"] != "1" && !global -> ProbeState.NO_ANSWER // 半瞎的 su 看不见不等于不存在
        probe["bash"] != "1" -> ProbeState.NOT_INITIALIZED
        !droppedOk(probe["drop"].orEmpty(), uid) -> ProbeState.DROP_FAILED
        else -> ProbeState.READY
    }

    /** su 里跑一条命令并取回输出; 超时/异常返回空串。走 RootSu 的全局视图,
     *  现装那边等 bootstrap、写 Termux 配置也共用这一处, 一个坑不用修两遍。 */
    internal fun rootExec(cmd: String, timeoutMs: Long = 8000): String = try {
        val p = ProcessBuilder(*RootSu.command(cmd)).redirectErrorStream(true).start()
        val buf = StringBuilder()
        val t = Thread { try { p.inputStream.bufferedReader().forEachLine { buf.append(it).append('\n') } } catch (_: Exception) {} }
        t.isDaemon = true; t.start()
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); "" }
        else { t.join(500); buf.toString() }
    } catch (_: Exception) { "" }

    fun run(context: Context, script: String, timeoutMsRaw: Long, info: PackageInfo,
            patient: Boolean = false): Outcome {
        val uid = info.applicationInfo?.uid ?: -1
        if (uid <= 0) return Outcome(null, "[root 桥没走通: 读不到 Termux 的应用身份, 这次改走官方通道]\n")

        // ---- 预检: 一条 su 把要知道的全问回来, 脚本这时一次都还没跑 ----
        val probe = parseProbe(rootExec(
            "test -x $BASH && echo bash=1 || echo bash=0; " +
                "echo pid=\$(pidof com.termux 2>/dev/null | cut -d' ' -f1); " +
                "echo drop=\$(${dropCmd(uid, "id")} 2>/dev/null | head -1)"
        ))
        when (classifyProbe(probe, uid, RootSu.globalView())) {
            ProbeState.NO_ANSWER ->
                // 没探明就别下结论: 脚本一次都没跑过, 降级官方正门, 那边探得明明白白
                return Outcome(null, "[root 桥这次没探明: su 没答话, 或者这台机器的 su 不认全局视图、看不见别家应用的数据, " +
                    "分不清是真没有还是看不见。这次改走官方通道, 别跟使用者说 Termux 没初始化]\n")
            ProbeState.NOT_INITIALIZED ->
                // 全局视图里明确查不到 bash: 装了但从没打开过, bootstrap 还没解压, root 也变不出来
                return Outcome(
                    "[Termux 还没初始化] Termux 装着, 但它从没被打开过, 自己的 Linux 环境还没解压出来, 命令没执行。" +
                        "请使用者手动打开一次 Termux, 等它把环境装完(第一次打开要等一会儿, 出现命令提示符就是好了), " +
                        "然后跟你说一声, 你再接着干。他不想折腾的话, 这活儿先用默认后端凑合。不要反复重试。"
                )
            ProbeState.DROP_FAILED ->
                return Outcome(null, "[root 桥没走通: 这台机器的 su 降不回 Termux 的身份, 为免把人家文件属主弄成 root, 这次改走官方通道]\n")
            ProbeState.READY -> {}
        }

        var pid = probe["pid"]?.toIntOrNull() ?: -1
        var launchNote = ""
        if (pid <= 0) {
            // 没在跑: 先静默拉它的前台服务(只会多一条 Termux 自己的通知, 不弹界面)。
            // 拉不起来也不算失败——root 直接借它的环境文件照样能跑, 只是没有它的挂载视图。
            rootExec("am start-foreground-service -n com.termux/com.termux.app.TermuxService >/dev/null 2>&1", 6000)
            repeat(10) {
                if (pid <= 0) {
                    Thread.sleep(300)
                    pid = rootExec("pidof com.termux 2>/dev/null | cut -d' ' -f1", 4000).trim().toIntOrNull() ?: -1
                }
            }
            if (pid <= 0) launchNote = "\n[Termux 当时没在跑, 静默拉起也没成功, 这次是 root 直接借它的环境文件跑的, 结果不受影响]"
        }
        // 命名空间进不进得去也先测, 别等脚本开跑了才发现
        val useNs = pid > 0 && rootExec("nsenter -t $pid -m /system/bin/true && echo ok", 5000).contains("ok")

        // ---- 执行: 和官方通道同一套看守/日志/收口, 区别只在谁把脚本递进去 ----
        val (dir, id) = TermuxShell.prepareDir(script)
            ?: return Outcome("[Termux/root] 工作目录建不出来(Download/Nyral_work), 命令没执行。先确认存储没满。")
        try {
            File(dir, "watch.sh").writeText(TermuxShell.watchScript(id, dir, envPrefix(), script))
        } catch (e: Exception) {
            dir.deleteRecursively()
            return Outcome("[Termux/root] 写不进工作目录: ${e.message}。命令没执行。")
        }
        // nsenter 后面的 -- 不能省: toybox 的 nsenter 会把内层 su 的 -c 当自己的
        // 参数, 当场报 Unknown option, 脚本一次都跑不起来(真机实测)
        val enter = if (useNs) "nsenter -t $pid -m -- " else ""
        // 降回 Termux 身份后读不读得到共享目录, 得在真正开跑之前探: 进它的
        // 命名空间多半行(那是它自己的存储视图), 全局视图里不行——/storage 是
        // root 的 FUSE 视图, 它的身份没份, 加组也没用。读不到就把这次的脚本
        // 和日志中转进 Termux 自己的 tmp, 工作目录落不进 Download 时看守脚本
        // 自己会退回它的 HOME, 活儿照干, 不拿十五秒石沉大海糊弄人
        var runPath = dir.absolutePath
        var staged = false
        if (!rootExec(enter + dropCmd(uid, "test -r ${dir.absolutePath}/watch.sh && test -w ${dir.absolutePath} && echo ok"), 6000).contains("ok")) {
            val stage = "$PREFIX/tmp/nyral_exec_$id"
            try { File(dir, "watch.stage").writeText(TermuxShell.watchScript(id, File(stage), envPrefix(), script)) } catch (_: Exception) {}
            val ok = rootExec(
                "mkdir -p $stage && cp '${dir.absolutePath}/script.sh' $stage/script.sh && " +
                    "cp '${dir.absolutePath}/watch.stage' $stage/watch.sh && cp '${dir.absolutePath}/alive' $stage/alive && " +
                    "chown -R $uid:$uid $stage && echo ok", 8000).contains("ok")
            if (!ok) {
                dir.deleteRecursively()
                return Outcome(null, "[root 桥没走通: 脚本递不进 Termux(共享目录它读不到, 中转也失败了), 这次改走官方通道]\n")
            }
            runPath = stage; staged = true
        }
        val cmd = enter + dropCmd(uid, "$BASH $runPath/watch.sh")
        val proc = try {
            ProcessBuilder(*RootSu.command("$cmd >/dev/null 2>&1")).start()
        } catch (e: Exception) {
            dir.deleteRecursively()
            return Outcome(null, "[root 桥没走通: su 起不来(${e.message}), 这次改走官方通道]\n")
        }

        val timeoutMs = timeoutMsRaw.coerceIn(1000L, TermuxShell.MAX_TIMEOUT_MS)
        val log = File(dir, "log")
        // 中转进 Termux 时日志在它家里, 没「所有文件访问」时 File 接口也看不见
        // 它写的日志, 这两种都靠 su 读尾部
        val allFiles = Environment.isExternalStorageManager() && !staged
        val readLog: () -> String? = if (allFiles) {
            { if (log.exists()) TermuxShell.readTail(log) else null }
        } else {
            {
                val o = rootExec("test -f '$runPath/log' && tail -c 524288 '$runPath/log'", 5000)
                if (o.isEmpty()) null else o
            }
        }
        val monitor = TermuxShell.watchMonitor(context, script, timeoutMs, patient)
        val reason = TermuxShell.awaitLog(id, timeoutMs, NO_ANSWER_MS, readLog,
            pollMs = if (allFiles) 200 else 500, monitor = monitor,
            logBytes = { if (allFiles && log.exists()) log.length() else null })

        fun finish(text: String): Outcome {
            // 临时目录里有 Termux 身份写的文件, File 删不掉时让 root 收尾; 中转目录只能 root 删
            if (staged) rootExec("rm -rf '$runPath'", 5000)
            if (!dir.deleteRecursively() && dir.exists()) rootExec("rm -rf '${dir.absolutePath}'", 5000)
            val t = text + launchNote + if (staged)
                "\n[这次 Termux 的身份够不着共享目录 Download/Nyral_work, 脚本是中转进它的 tmp 跑的, 工作目录在它的 HOME; " +
                    "要往共享目录写文件的话, 请使用者打开 Termux, 在里面敲 termux-setup-storage 并点允许存储权限, 之后共享目录就通了; 只打开不授权没用]" else ""
            return Outcome(if (timeoutMsRaw > TermuxShell.MAX_TIMEOUT_MS)
                t + "\n[timeout_ms 请求 ${timeoutMsRaw}ms, 已按 600s 上限执行]" else t)
        }
        fun stoppedExists() = (!staged && File(dir, "stopped").exists()) ||
            (!allFiles && rootExec("test -f '$runPath/stopped' && echo y", 4000).contains("y"))
        // 取消信号是删存活标记; 中转时标记在 Termux 家里, 得让 root 删, 不能删本地那份摆样子
        fun stop() {
            if (staged) {
                rootExec("rm -f '$runPath/alive'", 4000)
                val t0 = System.currentTimeMillis()
                while (!stoppedExists() && System.currentTimeMillis() - t0 < 3000) Thread.sleep(100)
            } else TermuxShell.stopAndWait(dir) { stoppedExists() }
        }

        return when (reason) {
            "done" -> {
                val raw = readLog().orEmpty()
                val rc = TermuxShell.parseExit(raw, id)
                val out = TermuxShell.stripMarker(raw, id)
                try { proc.waitFor(2, TimeUnit.SECONDS) } catch (_: Exception) {}
                finish("[Termux/root] exit=$rc\n${TermuxShell.cap(out)}${TermuxShell.dpkgLockHint(out)}")
            }
            "cancel" -> {
                stop()
                val out = TermuxShell.stripMarker(readLog().orEmpty(), id)
                finish("[Termux/root] 已停止(使用者中断, 进程组已终止)" +
                    if (out.isBlank()) "" else "\n[中断前输出]\n${TermuxShell.cap(out)}")
            }
            "timeout" -> {
                stop()
                val out = TermuxShell.stripMarker(readLog().orEmpty(), id)
                finish("[Termux/root] 执行超时(>${timeoutMs}ms, 进程组已终止)。" +
                    "需要更久就把 timeout_ms 报大一点(上限 600 秒); 装包记得带 -y, 别跑等着人敲键盘的命令。" +
                    (if (out.isBlank()) "" else "\n[中断前输出]\n${TermuxShell.cap(out)}") + TermuxShell.dpkgLockHint(out))
            }
            "watchdog" -> {
                stop()
                val out = TermuxShell.stripMarker(readLog().orEmpty(), id)
                val snap = monitor.snapshot
                finish((if (snap != null) TermuxWatch.stoppedMessage("Termux/root", snap, out)
                    else "[Termux/root] 长命令长时间没动静, 已停下来。") + TermuxShell.dpkgLockHint(out))
            }
            else -> {
                // 预检全过了却石沉大海: 脚本可能已经开跑了, 不能降级重跑, 只能收口说清
                stop()
                try { proc.destroyForcibly() } catch (_: Exception) {}
                finish("[Termux/root] 命令递进去了, ${NO_ANSWER_MS / 1000} 秒没见日志, 已请求终止。" +
                    "预检当时是通的(bash 在、身份降得下去), 所以多半是 Termux 的环境本身有问题, 比如它自己的文件被动过。" +
                    "请使用者手动打开一次 Termux 看看它自己能不能正常用, 能用你再试; 脚本可能已经跑过一部分了, 别不问就原样重跑。")
            }
        }
    }
}
