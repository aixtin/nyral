package io.github.aixtin.nyral.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import io.github.aixtin.nyral.chat.classify
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.debug.touch
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tasks.WakeLockGate
import io.github.aixtin.nyral.R

/**
 * Termux 执行后端(2026-12-21): sh_run 传 env=termux 时, 借使用者手机上现成的 Termux
 * 跑正经 Linux 工具链(git/Python/Node)。Nyral 自己不打包任何 Linux 环境, 也不做
 * 引导界面——工具安安静静躺在工具表里, 没配好时返回值把缺哪一步说清, 由模型在
 * 聊天里教使用者配。保活是 Termux 和它使用者的事, 这里只负责检测、递命令、把话说清。
 *
 * 输出不走 Termux 官方的 Intent 回传(输出一大就截断), 而是让 Termux 直接写进共享
 * 工作目录的日志文件, 这边轮询读文件; 取消靠删存活标记文件当信号, Termux 那边的
 * 看守循环发现标记没了就自己杀掉整个进程组。这套日志文件与取消信号的设计思路
 * 参考过同类开源项目, 代码按 Nyral 的结构自己写的; 出处与许可证记在
 * THIRD_PARTY_NOTICES.md 的「思路参考」一节, 记功只留那一处。
 *
 * 装包命令在跑之前会先过 TermuxMirror: 下载源明显慢时弹窗问使用者换不换镜像,
 * 点头才切。普通命令不探速、不耽误。
 *
 * 安全边界不在这个文件里另开一套: 危险命令黑名单在 ScriptEngine 分流之前已经过完,
 * 审批门禁/票据/定时任务预授权都按 sh_run 这个工具名记账, 自动生效。这里没有
 * 任何免确认的口子, 只读命令也照弹确认框。
 */
object TermuxShell {
    const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val ACTION = "com.termux.RUN_COMMAND"
    private const val SERVICE = "com.termux.app.RunCommandService"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    // 等日志出现给 20 秒(2026-12-21): 冷启动的 Termux 第一次跑要初始化, 国产 ROM 还可能
    // 先弹自启动/跳转确认等使用者点一下, 10 秒常常人还没反应过来工具就先报失败了。再长就不值了
    // ——聊天会被一条工具调用吊住, 使用者隔一分钟才点的情况交给中间态返回值, 回来重新探。
    private const val NO_ANSWER_MS = 20_000L
    private const val TAIL_BYTES = 512L * 1024
    const val MAX_TIMEOUT_MS = 600_000L

    /** 发命令之前就能测出来的状态。没接单/超时/成功要跑起来才知道, 不在这里。 */
    enum class Precheck { NOT_INSTALLED, NO_INTERFACE, NEEDS_SETUP, STOPPED, READY }

    /**
     * 纯函数, 方便单测: 探测结果 -> 状态。
     * 2026-12-21 两处改: 一, 没授权和没「所有文件访问」并成 NEEDS_SETUP 一档——之前只报
     * 最靠前的一步, 使用者配完回来又蹦出下一步, 挤牙膏会挡下很多人; 现在缺哪几项在
     * 同一条清单里给全。二, 删掉靠进程 importance 猜的 BACKGROUND 预检: 真机实测
     * Nyral 明明在前台它也放行了、然后系统拦的是没在运行的 Termux, 猜测两头都不准,
     * 还会把模型的解释带偏。真发一次, 系统怎么回就怎么报。
     * STOPPED 是系统明确标记的「被强制停止/还没打开过」(FLAG_STOPPED), 这种状态
     * 别的 App 谁都拉不起来, 只能请使用者自己打开一次, 不用浪费十秒等。
     */
    internal fun classify(installed: Boolean, hasInterface: Boolean, permGranted: Boolean,
                          allFiles: Boolean, stopped: Boolean): Precheck = when {
        !installed -> Precheck.NOT_INSTALLED
        !hasInterface -> Precheck.NO_INTERFACE
        !permGranted || !allFiles -> Precheck.NEEDS_SETUP
        stopped -> Precheck.STOPPED
        else -> Precheck.READY
    }

    /**
     * 在 Termux 里粘贴的那一行, 一行办完三件事: 拿共享存储、允许外部应用调用、重载设置。
     * 幂等写法: allow-external-apps 那行在就改值, 不在才追加, 跑几遍都只有一行
     * (裸 >> 跑两遍就重复, 后面的值还未必生效)。termux-setup-storage 会弹系统权限窗,
     * 所以放最前面: 使用者点完允许, 后面的命令接着跑完。
     */
    internal const val SETUP_LINE = "termux-setup-storage; mkdir -p ~/.termux; " +
        "f=~/.termux/termux.properties; touch \$f; " +
        "grep -q '^allow-external-apps' \$f && sed -i 's/^allow-external-apps.*/allow-external-apps=true/' \$f " +
        "|| echo 'allow-external-apps=true' >> \$f; termux-reload-settings; echo NYRAL_SETUP_DONE"

    /** 状态锚点: 模型容易拿会话里之前的失败当现状, 每条状态都标明这是刚刚实测的。 */
    internal fun stamp(now: Long = System.currentTimeMillis()): String =
        "(刚刚在这台手机上实测, " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(now)) +
            "; 以这条为准, 会话或记忆里之前通不通都不算数)"

    /**
     * 把配置命令放进剪贴板, 使用者去 Termux 长按粘贴就行, 不用回聊天里复制长命令。
     * Android 10 以后只有前台 App 能碰剪贴板: 聊天里调用时 Nyral 就在前台, 一般能成;
     * 后台调用会被系统默默拒掉, 所以写完读回来核对, 没成就不许模型跟使用者说「已复制」。
     */
    internal fun copySetupLine(context: Context): Boolean = try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nyral-termux-setup", SETUP_LINE))
        cm.primaryClip?.getItemAt(0)?.text?.toString() == SETUP_LINE
    } catch (_: Exception) { false }

    /**
     * 粘贴那一行和重启这两步, 配置清单和冷状态共用一份。之前两处各写一份,
     * 冷状态那份在剪贴板没写成时把「粘贴那一行」整个吞了——步骤只剩打开、
     * 划掉、小窗, 命令孤零零挂在文末, 使用者照着做完配置还是没写进去。
     * 剪贴板成没成只改变命令怎么到他手里, 不许改变有没有这一步。
     */
    internal fun pasteStep(copied: Boolean): String =
        "打开 Termux, 把下面这一行粘贴进去回车" +
            (if (copied) "(这一行我已经放进剪贴板了, 到 Termux 里长按粘贴就行)"
             else "(剪贴板这次没写成, 你把这一行原样放进给他的消息里, 让他自己复制; 别跟他说已经复制好了, 也别因为剪贴板没成把这一步省了)") +
            ":\n" + SETUP_LINE + "\n" +
            "跑的时候 Termux 会飘一条英文提示(Please grant permissions on next screen)让你给它存储权限, 那是正常的招呼、不是报错, 别被它吓住; " +
            "跟着会弹存储权限窗, 点允许, 要是跳到设置页, 就把「允许管理所有文件」打开再返回 Termux。" +
            "权限弹窗各家各版本长得不一样、按钮位置也不同, 话说笼统一点, 别写死点哪儿。最后看见 NYRAL_SETUP_DONE 就是跑完了。" +
            "这一行同时办了共享存储和「允许外部应用调用」, 做过再跑一遍也没害。" +
            "这层意思要跟使用者说清: 允许外部应用调用意味着拿到授权的应用能在 Termux 里跑命令、能碰到他在 Termux 里存的东西, 只该为可信的应用开。"

    internal fun restartStep(): String =
        "看见 NYRAL_SETUP_DONE 之后, 把 Termux 从最近任务里划掉, 再重新打开。刚才写进去的「允许外部应用调用」得等 Termux 重新读一遍配置才生效: " +
            "有些手机上它会自己杀掉自己再拉起来, 那就不用你动手; 它要是不动, 就得亲手划掉后台再重开, 不然配置写了跟没写一样。" +
            "别按安卓版本跟使用者分话术, 咱们不知道中间版本是哪边的, 多划一次没坏处, 这一步就当默认动作说。" +
            "重新打开之后" + TermuxChannel.SMALL_WINDOW_HINT + "挂好之后回到 Nyral 跟你说一声, 你再真调一次。"

    /**
     * 没配好时给模型的一整张清单: 测得出的缺项标出来, 测不出的(Termux 私有目录里的
     * allow-external-apps 和存储)让使用者同一趟顺手办完, 命令幂等, 做过再做一遍也没害。
     * 目标是使用者只离开 Nyral 一次, 回来就能用, 不走一步挤一步。
     */
    internal fun setupChecklist(permGranted: Boolean, allFiles: Boolean, copied: Boolean,
                                permKnown: Boolean = true): String {
        val steps = mutableListOf<String>()
        if (!permGranted) steps.add("在 Nyral 里: 「设置 → 权限管理 → Termux 命令」点允许。" +
            (if (!permKnown) "(系统现在还不认这个权限, 多半是 Termux 比 Nyral 后装的; 授权窗弹不出来就覆盖安装一次 Nyral)" else ""))
        if (!allFiles) steps.add("在 Nyral 里: 「设置 → 权限管理 → 所有文件访问」打开。命令在 Termux 里跑出来的日志属主是 Termux, 没这个授权 Nyral 读不到结果。")
        steps.add(pasteStep(copied))
        steps.add(restartStep())
        return steps.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n") +
            "\n把上面全部步骤在同一条消息里一次说完, 别只说第一步、等他回来再挤下一步——他只需要离开 Nyral 一次。" +
            "也先给不折腾的退路: 他不想配的话, 这活儿你用默认后端凑合做, 别反复催。"
    }

    /** 从没跑通过时冷状态的话(跑通过的走 TermuxChannel, 不许再递清单): 配置一趟给全, 不说系统术语。 */
    internal fun coldMessage(detail: String, copied: Boolean,
                             suDenied: Boolean = ScriptEngine.suPresentButDenied): String =
        "[Termux 没接单: 它现在没在运行] " + stamp() + " " + detail +
            "先说清一个例外, 你自己核对: 如果这次对话里 env=termux 已经成功跑过命令, 配置肯定是好的(工具的落盘记录是新版本才开始记的, 空记录盖不过你刚干过的事), " +
            "那就跳过下面第 1 步里的粘贴命令, 只请他把 Termux 开成小窗挂着、回来跟你说一声, 重调时带上 \"termux_opened\":true; 别提清单, 更别说做过再跑一遍也没关系。" +
            "Nyral 没拿到 root 时这事没法绕: Termux 没在运行, 系统就不让别的 App 把它叫醒, 这跟 Nyral 在不在前台没关系, 也别跟使用者说「后台启动被拦」这类话。" +
            (if (suDenied) ScriptEngine.ROOT_NOT_GRANTED_HINT +
                "开了开关工具就能自己把 Termux 叫醒, 不用他每次留着通知。 " else "") +
            "请使用者一趟办完, 下面全部在同一条消息里说完:\n" +
            "1. " + pasteStep(copied) + "\n" +
            "2. " + restartStep() +
            "要是他说 Termux 明明在小窗里可见还是不通, 你先真调一次看工具怎么说, 别自己发明修复步骤。" +
            "他不想折腾的话这活儿走默认后端, 别在同一状态下反复重试 env=termux。" +
            "注意这条是中间态不是终局: 别跟使用者说「无法打开 Termux」或者「不通」, 使用者点完弹窗、打开 Termux 之后现状就变了, " +
            "他回来你必须真调一次重新探, 以新那条实测为准, 别让这条旧失败盖住后面所有对话。"

    /**
     * 装包的非交互默认值(2026-12-21, 清数据重装的真机测试撞出来的)。重装 Python 时
     * 卡在 openssl.cnf 的配置文件覆盖提示上: 包管理器等着人敲
     * Y/N, 这边 stdin 是 /dev/null、没有键盘。用自制的 1.0→2.0 测试包复现过,
     * 结果不是干等, 是 dpkg 在提示处吃到 EOF 直接报错, 包留在「解包了没配置完」的
     * 半成品状态, 后面的装包全跟着受影响。那次模型自己加了保留配置的参数重跑才完成,
     * 可普通使用者那儿的模型未必这么机灵, 这层该工具垫。
     *
     * 垫的是环境, 不改她写的命令文本——确认框里使用者看见的还是她原话, 另外有一句
     * 账(packageDefaultsNote)说清工具替这次执行垫了什么。三样东西:
     *  - DEBIAN_FRONTEND=noninteractive, debconf 那类提问不再等键盘;
     *  - APT_CONFIG 指向一个只写了三行的小文件: Assume-Yes(她忘了 -y 时 apt 不会
     *    问一句没人能答的 Y/n 就中止, 装什么确认框里使用者已经批过了), 加
     *    Dpkg::Options 的 --force-confdef/--force-confold(配置文件撞车时按默认走,
     *    默认拿不准就保留使用者改过的那份, 新版配置以 .dpkg-dist 留在旁边不丢)。
     *    真机核对过: Termux 的 pkg 是直接转手 apt 的 shell 脚本, apt 认 APT_CONFIG,
     *    而且它只是叠加、不会把使用者自己的 apt 配置顶掉(apt-config dump 行数只多不少);
     *  - 直接敲 dpkg 的命令 apt 的配置管不着, 给它包一层同名函数带上同样的两个
     *    force。查询类 dpkg(-L、--print-architecture)带 force 也照常, 真机验过。
     *
     * 她自己明确写了的就听她的: 命令或它要运行的脚本文件里出现 DEBIAN_FRONTEND、
     * APT_CONFIG、Dpkg::Options、force-conf*, 对应的那层就不垫。她哪天真想用新版
     * 配置覆盖(--force-confnew), 不会被咱们的默认值顶回去。绝对路径叫 dpkg 二进制
     * 绕得过函数那层, 那种写法她多半是故意的, 不追。
     */
    internal class PkgDefaults(val frontend: Boolean, val apt: Boolean, val dpkg: Boolean) {
        val any get() = frontend || apt || dpkg
        fun shell(): String {
            val b = StringBuilder()
            if (frontend) b.append("export DEBIAN_FRONTEND=noninteractive\n")
            if (apt) b.append(
                "if [ -z \"\$APT_CONFIG\" ]; then " +
                "printf 'APT::Get::Assume-Yes \"true\";\\nDpkg::Options:: \"--force-confdef\";\\n" +
                "Dpkg::Options:: \"--force-confold\";\\n' > \"\$HOME/.nyral-apt.conf\" 2>/dev/null && " +
                "export APT_CONFIG=\"\$HOME/.nyral-apt.conf\"; fi\n")
            if (dpkg) b.append("dpkg() { command dpkg --force-confdef --force-confold \"\$@\"; }; export -f dpkg\n")
            return b.toString()
        }
    }

    /** 她自己写了哪几样, 剩下的才垫。texts 是命令加上它会运行的脚本文件内容。
     * 认的是赋值不是字眼: 她 echo 一下 $DEBIAN_FRONTEND 看现状, 不该把默认值吓跑
     * (真机验的时候我的测试脚本就这么把自己绊了)。 */
    internal fun packageDefaults(texts: List<String>): PkgDefaults {
        val all = texts.joinToString("\n")
        val conf = all.contains("force-conf")
        return PkgDefaults(
            frontend = !Regex("DEBIAN_FRONTEND\\s*=").containsMatchIn(all),
            apt = !conf && !Regex("APT_CONFIG\\s*=").containsMatchIn(all) && !all.contains("Dpkg::Options") &&
                !all.contains("Assume-Yes"),
            dpkg = !conf)
    }

    /** 命令里有没有装包类的活儿(确认框那句账只在真装包时出现, 普通命令不加戏)。 */
    internal fun looksLikePackageWork(texts: List<String>): Boolean = texts.any { text ->
        val bare = text.replace(Regex("'[^'\\n]*'"), "''").replace(Regex("\"[^\"\\n]*\""), "\"\"")
        bare.split(Regex("[\\n;|&]+")).any { seg ->
            val toks = seg.trim().trim('(', ')', ' ').split(Regex("\\s+"))
                .map { it.trim('(', ')') }.filter { it.isNotEmpty() }
            var i = 0
            while (i < toks.size && Regex("[A-Za-z_][A-Za-z0-9_]*=.*").matches(toks[i])) i++
            val name = toks.getOrNull(i)?.substringAfterLast('/')
            // 只认真会改包的动作: list-installed、dpkg -L 这类查询不配在确认框里加戏
            // (真机看确认框时撞见的, 查个列表还跟使用者解释一遍配置文件撞车, 纯属唠叨)
            val rest = toks.drop(i + 1)
            when (name) {
                "dpkg" -> rest.any { it in setOf("-i", "--install", "-r", "--remove", "-P",
                    "--purge", "--configure", "--unpack", "--triggers-only") }
                "pkg" -> rest.firstOrNull()?.let { it == "add" || (it.startsWith("i") && !it.startsWith("inf")) ||
                    it.startsWith("rei") || it.startsWith("up") || it.startsWith("un") ||
                    it.startsWith("rem") || it == "rm" || it.startsWith("del") } == true
                "apt", "apt-get", "aptitude" -> rest.any { it in setOf("install", "reinstall",
                    "remove", "purge", "upgrade", "full-upgrade", "dist-upgrade", "build-dep",
                    "autoremove") }
                else -> false
            }
        }
    }

    /**
     * 确认框里的账: 命令文本没改, 可执行环境垫了默认值, 这事不能偷偷干。使用者批的
     * 是「装这个包」, 工具顺手替他决定了「配置文件撞车时保留他改过的那份」,
     * 这个决定得摆在明面上。她自己把参数写全了、工具一层都没垫时, 不出这句。
     */
    internal fun packageDefaultsNote(c: Context, texts: List<String>): String {
        if (!looksLikePackageWork(texts)) return ""
        val d = packageDefaults(texts)
        if (!d.any) return ""
        val parts = mutableListOf<String>()
        if (d.apt || d.dpkg) parts.add(c.getString(R.string.sec_pkg_keep_config))
        if (d.apt) parts.add(c.getString(R.string.sec_pkg_assume_yes))
        if (d.frontend) parts.add(c.getString(R.string.sec_pkg_defaults_answers))
        return c.getString(R.string.sec_pkg_note, parts.joinToString("; "))
    }

    /** 退出码标记: 带本次随机号, 脚本自己的输出撞不上。 */
    internal fun marker(id: String) = "__NYRAL_TERMUX_EXIT_${id}__"

    /** 从日志文本里抠退出码; 没跑完(标记还没写)返回 null。 */
    internal fun parseExit(log: String, id: String): Int? {
        val m = marker(id) + "="
        val i = log.lastIndexOf(m)
        if (i < 0) return null
        return log.substring(i + m.length).trim().takeWhile { it.isDigit() || it == '-' }.toIntOrNull()
    }

    /** 去掉退出码标记那一行, 剩下的才是脚本自己的输出。 */
    internal fun stripMarker(log: String, id: String): String {
        val i = log.lastIndexOf(marker(id))
        return (if (i < 0) log else log.substring(0, i)).trimEnd('\n')
    }

    /** 与 ProcGuard.cap 同款: 两万字符, 头尾各一半。 */
    internal fun cap(s: String, max: Int = 20000): String =
        if (s.length <= max) s else s.take(max / 2) + "\n...[输出过长, 共${s.length}字符, 已截断]...\n" + s.takeLast(max / 2)

    /** dpkg 锁被占是装包超时被杀的典型后遗症, 认出来就给对的处置, 别让模型去删锁文件。 */
    internal fun dpkgLockHint(out: String): String =
        if (out.contains("Could not get lock") || out.contains("dpkg frontend lock") ||
            out.contains("Unable to acquire the dpkg"))
            "\n[包管理锁还被占着, 多半是上次装包被中途终止留下的。不要删锁文件: 请使用者打开 Termux 的通知栏点「退出」, 再重新打开 Termux, 然后重试。]"
        else ""

    internal fun workDir() = File("/storage/emulated/0/Download/Nyral_work")
    internal fun execRoot() = File(workDir(), ".termux_exec")

    /** 启动巡检时顺手扫残留(超过一天的临时目录), 跟 ProcGuard 的巡检放一起调用。 */
    fun sweepOld() {
        try {
            val cut = System.currentTimeMillis() - 24L * 3600 * 1000
            execRoot().listFiles()?.filter { it.lastModified() < cut }?.forEach { it.deleteRecursively() }
        } catch (_: Exception) {}
    }



    /** 四档梯队(2026-12-21): 有 root 就用 root, 没 root 走官方正门; 没装时两边
     *  都进同一个现装提议(没 root 也有正门), 区别只在安装那一下谁来点。 */
    enum class Tier { ROOT_BRIDGE, ROOT_INSTALL_OFFER, OFFICIAL, NO_ENV }

    /** 纯函数: root 与 Termux 在不在 -> 走哪档。官方通道的细状态(没授权/后台等)由 classify 再分。 */
    internal fun chooseTier(root: Boolean, installed: Boolean): Tier = when {
        root && installed -> Tier.ROOT_BRIDGE
        root -> Tier.ROOT_INSTALL_OFFER
        installed -> Tier.OFFICIAL
        else -> Tier.NO_ENV
    }

    /**
     * 看守脚本(官方通道与 root 桥共用): set -m 让后台脚本自成进程组, 取消时能整组杀;
     * 存活标记没了就收口。脚本本体在共享目录文件里, 不拼进命令字符串, 免得引号打架。
     * envPrefix 给 root 桥补 Termux 的环境变量(官方通道里 Termux 自己会设好, 传空)。
     */
    internal fun watchScript(id: String, dir: File, envPrefix: String = "", script: String = ""): String {
        val d = dir.absolutePath
        // 装包默认值垫在这里一处: 官方通道和 root 桥共用这个看守, 登记的后台活儿
        // 也是经这里起的(setsid 的孩子继承这套环境), 三条路全盖住。脚本文件里藏的
        // 装包命令和她自己写的参数都算数, 所以连引用文件的内容一起看。
        val pkgEnv = packageDefaults(listOf(script) +
            ScriptRefs.collect(script, true).mapNotNull { it.content }).shell()
        return envPrefix + pkgEnv + """
            D='$d'
            export NYRAL_TASK_ID=$id
            cd '${workDir().absolutePath}' 2>/dev/null || cd "${'$'}HOME"
            set -m
            bash "${'$'}D/script.sh" > "${'$'}D/log" 2>&1 < /dev/null &
            P=${'$'}!
            while kill -0 ${'$'}P 2>/dev/null; do
              if [ ! -e "${'$'}D/alive" ]; then
                kill -TERM -${'$'}P 2>/dev/null; sleep 0.3; kill -KILL -${'$'}P 2>/dev/null
                echo stopped > "${'$'}D/stopped"; exit 0
              fi
              sleep 0.2
            done
            wait ${'$'}P; R=${'$'}?
            # 默认清场(2026-12-21): 命令正常返回也清掉它这个进程组的残余, nohup & 的
            # 死循环活不过命令。只清脚本这一个组, Termux 会话和使用者自己的进程不在组里。
            # setsid 逃出去的这里砍不到, 那归巡逻靠 NYRAL_TASK_ID 标记认。
            if kill -0 -${'$'}P 2>/dev/null; then
              kill -TERM -${'$'}P 2>/dev/null; sleep 0.3; kill -KILL -${'$'}P 2>/dev/null
            fi
            echo "${marker(id)}=${'$'}R" >> "${'$'}D/log"
        """.trimIndent() + "\n"
    }

    /** 建本次执行的临时目录(script.sh + 存活标记); 建不出来返回 null 和原因。 */
    internal fun prepareDir(script: String): Pair<File, String>? {
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = File(execRoot(), id)
        return try {
            if (!dir.mkdirs() && !dir.isDirectory) null
            else {
                File(dir, "script.sh").writeText(script)
                File(dir, "alive").writeText(id)
                dir to id
            }
        } catch (e: Exception) { null }
    }

    /**
     * 轮询日志等收口(两条通道共用): 退出码标记/取消/超时/石沉大海, 外加长命令的
     * 进度与无动静看门狗(TermuxWatch)。readLog 可注入, root 桥在没「所有文件访问」
     * 时靠 su 读; logBytes 读不到就传 null, 看门狗靠日志指纹判动静, 不靠大小。
     * 返回 reason, 调用方组装文案。看门狗排在超时前面: 安静两分钟的联网命令,
     * 带实测数字的中间态比干等到超时那句「执行超时」有用得多。
     */
    internal fun awaitLog(id: String, timeoutMs: Long, noAnswerMs: Long,
                          readLog: () -> String?, pollMs: Long = 200,
                          monitor: TermuxWatch.Monitor? = null,
                          logBytes: () -> Long? = { null },
                          onFirstLog: () -> Unit = {}): String {
        val start = System.currentTimeMillis()
        var seen = false
        BgProcs.activeTasks.add(id)
        try {
            while (true) {
                val now = System.currentTimeMillis()
                val el = now - start
                if (LocalEngine.cancelRequested) return "cancel"
                val log = readLog()
                if (log != null) {
                    if (!seen) { seen = true; onFirstLog() }
                    if (parseExit(log, id) != null) return "done"
                    if (monitor?.tick(now, log, logBytes()) == true) return "watchdog"
                    if (el > timeoutMs) return "timeout"
                } else if (el > noAnswerMs) return "no_answer"
                Thread.sleep(pollMs)
            }
        } finally { BgProcs.finishTask(id) }
    }

    /** 给一条命令配监督: 进度行文案走字符串资源, 判定逻辑全在 TermuxWatch。 */
    internal fun watchMonitor(context: Context, script: String, timeoutMs: Long,
                              patient: Boolean): TermuxWatch.Monitor =
        // 联网活儿藏在脚本文件里也算联网(sh fetch.sh 里 curl 大文件), 不然安静
        // 两分钟的下载没人停。读不到内容的脚本不硬算联网——那可能是编译,
        // 因为安静把它杀了更糟; 输出露出下载痕迹时 Monitor 自己会升级。
        TermuxWatch.Monitor(
            (listOf(script) + ScriptRefs.collect(script, true).mapNotNull { it.content })
                .joinToString("\n"),
            timeoutMs, patient, System.currentTimeMillis(),
            progressLabel = { el, detail -> context.getString(R.string.tool_termux_progress, el, detail) },
            quietLabel = { context.getString(R.string.tool_termux_quiet, it) },
            noOutputLabel = context.getString(R.string.tool_termux_no_output))

    /** 删存活标记当取消信号, 等看守写已停标记(最多 3 秒)。 */
    internal fun stopAndWait(dir: File, stoppedExists: () -> Boolean = { File(dir, "stopped").exists() }) {
        File(dir, "alive").delete()
        val t0 = System.currentTimeMillis()
        while (!stoppedExists() && System.currentTimeMillis() - t0 < 3000) Thread.sleep(100)
    }

    /**
     * 执行主体: 黑名单和门禁都已在外层过完。阻塞至结束/超时/取消, 返回工具结果文本。
     * 没配好时返回的是给模型看的状态说明(缺哪一步 + 可复制命令), 不是报错堆栈。
     */
    fun run(context: Context, script: String, timeoutMsRaw: Long, setup: String = "",
            silent: Boolean = false, userSaysOpened: Boolean = false,
            patient: Boolean = false, internal: Boolean = false): String {
        if (setup == "install") {
            // 现装跟换源一条规矩: 没人值守就不动。下载几百兆、装应用、配权限、
            // 弹界面, 哪样都不该在半夜的定时任务里自己发生; 任务勾了 sh_run
            // 批的是跑命令, 不是往手机里装东西。
            if (silent) return "[Termux 现装] 这是没人值守的静默任务, 我没下载、没安装、也没动任何配置——" +
                "现装 Termux 要使用者在场确认(下载量、安装那一下、后面的权限都得他知道), 任务勾了 sh_run 也替不了这一下。" +
                "这活儿先用默认后端能做多少做多少, 做不了就直说; 等使用者在聊天里点头了, 再带 setup=install 正式走。" +
                "也别绕开正式流程自己去下载 APK 凑。"
            val installLock = WakeLockGate.acquire(context, "termux-install",
                WakeLockGate.DOWNLOAD_SEGMENT_MS, WakeLockGate.DOWNLOAD_MAX_MS)
            try {
                return TermuxSetup.install(context, patient)
            } finally {
                installLock.release("Termux 现装结束")
            }
        }
        if (LocalEngine.cancelRequested) return "[Termux] 已停止: 收到停止指令, 脚本未执行"
        val info = try { context.packageManager.getPackageInfo(PKG, PackageManager.GET_PERMISSIONS) }
                   catch (_: Exception) { null }
        val root = try { ScriptEngine.isRootAvailable() } catch (_: Throwable) { false }
        // 没装就递提议, root 和没 root 同一个入口: 提议里先给不折腾的退路, 真需要
        // 工具链才提现装, 代价说清、使用者点头才带 setup=install 动手
        val tier = chooseTier(root, info != null)
        if (tier == Tier.ROOT_INSTALL_OFFER || tier == Tier.NO_ENV)
            return TermuxSetup.offer(context, root)
        // 通道只选一次, 换源流程的读配置/切换/验证和原命令全走同一条: root 桥预检
        // 失败降级官方正门的说明也只出现一次, 不会在每条内部命令上重复刷。
        var bridgeNote = ""
        var bridgeDown = false
        fun exec(cmd: String, ms: Long): String {
            if (root && info != null && !bridgeDown) {
                val r = TermuxRoot.run(context, cmd, ms, info, patient)
                if (r.result != null) return r.result
                // root 桥在预检阶段就走不通(降身份失败之类), 脚本还没跑过, 安全降级官方正门
                bridgeDown = true; bridgeNote = r.note
            }
            return officialRun(context, cmd, ms, userSaysOpened, patient)
        }
        // 装包前先看下载源(2026-12-21): 明显慢才弹窗问使用者换不换镜像, 同意才切,
        // 切完验证、失败回滚, 然后原命令照跑。脚本文件里藏的装包命令也算数——
        // ScriptRefs 本来就会把要运行的文件内容读出来过黑名单, 这里顺手一起看。
        val explicit = setup == "mirror"
        val packageWork = explicit || TermuxMirror.isPackageNetworkCommand(script) ||
            ScriptRefs.collect(script, true).any { it.content != null &&
                TermuxMirror.isPackageNetworkCommand(it.content) }
        var mirrorNote = ""
        if (packageWork) {
            val m = TermuxMirror.beforeCommand(context, explicit, silent, script.isNotBlank()) { c, ms -> exec(c, ms) }
            if (m.abort != null) return bridgeNote + m.abort
            mirrorNote = m.note
        }
        if (script.isBlank())
            return bridgeNote + mirrorNote.ifBlank { "[下载源] 检查完了, 没有需要动的。\n" }
        // 唤醒锁(2026-12-23): Termux 长命令拿, 命令结束放; 上限对齐命令 600 秒上限
        val cmdLock = WakeLockGate.acquire(context, "termux",
            timeoutMsRaw.coerceIn(60_000L, WakeLockGate.TERMUX_MAX_MS), WakeLockGate.TERMUX_MAX_MS)
        val result = try {
            bridgeNote + mirrorNote + exec(script, timeoutMsRaw)
        } finally {
            cmdLock.release("Termux 命令结束")
        }
        if (internal) return result
        // 像会留后台的命令之后排一轮巡逻扫描(清场砍不到的 setsid 逃逸者靠标记认);
        // 登记册有账就缀一句摘要, 她下次用 Termux 能看见自己还有什么在跑
        BgProcs.noteCommand(context, "termux", script)
        return result + BgProcs.summary(context)
    }

    internal fun officialRun(context: Context, script: String, timeoutMsRaw: Long,
                             userSaysOpened: Boolean = false, patient: Boolean = false): String {
        if (LocalEngine.cancelRequested) return "[Termux] 已停止: 收到停止指令, 脚本未执行"
        val pm = context.packageManager
        val info = try { pm.getPackageInfo(PKG, PackageManager.GET_PERMISSIONS) } catch (_: Exception) { null }
        val hasInterface = info?.permissions?.any { it.name == PERMISSION } == true
        val permGranted = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        val allFiles = Environment.isExternalStorageManager()
        val stoppedFlag = (info?.applicationInfo?.flags ?: 0) and
            android.content.pm.ApplicationInfo.FLAG_STOPPED != 0
        val identity = info?.let { TermuxChannel.Identity(it.packageName, it.firstInstallTime) }
        when (classify(info != null, hasInterface, permGranted, allFiles, stoppedFlag)) {
            Precheck.NOT_INSTALLED -> return "[Termux 未配置: 没装 Termux] " + stamp() + " 这台手机上没有 Termux, 命令没执行。" +
                "默认后端能干的活儿先干完, 别为了这一件事劝他装东西; 真需要正经工具链时, 带 env=termux 正常调一次本工具, " +
                "它会把现装的提议和代价递给你(有 root 没 root 都有正门), 使用者点头了走 setup=install。" +
                "安装包只走那个正式流程, 别绕开它自己去任何网站下载 APK 凑。不要反复重试。"
            Precheck.NO_INTERFACE -> return "[Termux 未配置: 这个版本没接口] " + stamp() + " 手机上装的 Termux 没有 RUN_COMMAND 接口, " +
                "这基本就是 Google Play 版, 官方把接口阉割了, 怎么配置都没用。告诉使用者: 想让你借 Termux 干活, 得先卸掉这个版本, " +
                "然后走本工具的正式现装流程(带 env=termux 调一次会递提议, 他点头后 setup=install, 装的是钉死版本、校验过签名的那一份), 别绕开它自己去别处下载安装包;" +
                "不想折腾的话, 这活儿你先用默认后端凑合。不要反复重试。"
            Precheck.NEEDS_SETUP -> {
                // 跑通过却少了授权: 里面配好的不用重做, 只补被收的那几项(TermuxChannel)
                identity?.let { TermuxChannel.load(context, it) }?.let {
                    return TermuxChannel.revokedMessage(permGranted, allFiles, it.provenAt)
                }
                // 安装顺序坑: Termux 比 Nyral 后装时, 系统可能压根不认这个权限, 授权窗弹不出来
                val permKnown = try { pm.getPermissionInfo(PERMISSION, 0); true } catch (_: Exception) { false }
                return "[Termux 未配置: 还差几项, 一趟配完] " + stamp() +
                    " Termux 装着, 命令先没执行。先核对你自己看得见的事实: 如果这次对话里 env=termux 已经成功跑过命令, " +
                    "Termux 里面那套配置肯定是好的(工具的落盘记录是新版本才开始记的, 空记录盖不过你刚干过的事), 这时只让他把清单里 Nyral 这边缺的授权补上、再把 Termux 开成小窗, " +
                    "清单里粘贴命令那步直接跳过、一个字都别提。没跑通过才照清单全走: 我测得出的缺项在清单里标了; Termux 里面那两项" +
                    "(共享存储、允许外部应用调用)我从外面看不见, 让他同一趟顺手办完, 别等他回来再发现还差一步:\n" +
                    setupChecklist(permGranted, allFiles, copySetupLine(context), permKnown)
            }
            Precheck.STOPPED -> return TermuxChannel.respond(context, identity,
                TermuxChannel.Failure.STOPPED,
                "系统把 Termux 标成了「已停止」(被强制停止过, 或者装完还没打开过), 这种状态谁都叫不醒它, 命令没发出去。",
                userSaysOpened, permGranted, allFiles)
            Precheck.READY -> {}
        }

        val timeoutMs = timeoutMsRaw.coerceIn(1000L, MAX_TIMEOUT_MS)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = File(execRoot(), id)
        try {
            if (!dir.mkdirs() && !dir.isDirectory)
                return "[Termux] 工作目录建不出来(${dir.absolutePath}), 命令没执行。先确认 Download/Nyral_work 还在、存储没满。"
            File(dir, "script.sh").writeText(script)
            File(dir, "alive").writeText(id)
        } catch (e: Exception) {
            return "[Termux] 写不进工作目录: ${e.message}。命令没执行。"
        }
        val log = File(dir, "log")
        val stopped = File(dir, "stopped")

        // 看守脚本: set -m 让后台脚本自成进程组, 取消时能整组杀; 存活标记没了就收口。
        // 脚本本体写在共享目录的文件里, 不拼进命令字符串, 免得引号打架。
        val wrapper = watchScript(id, dir, script = script)

        val intent = Intent(ACTION).apply {
            setClassName(PKG, SERVICE)
            putExtra("$PKG.RUN_COMMAND_PATH", BASH)
            putExtra("$PKG.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", wrapper))
            putExtra("$PKG.RUN_COMMAND_WORKDIR", workDir().absolutePath)
            putExtra("$PKG.RUN_COMMAND_BACKGROUND", true)
            putExtra("$PKG.RUN_COMMAND_SESSION_ACTION", "0")
            putExtra("$PKG.RUN_COMMAND_COMMAND_LABEL", "Nyral")
        }
        // 2026-12-21 真机钉死: 普通 startService 拉不起没在运行的 Termux——ColorOS 直接
        // "Background start not allowed"(被判后台的是 Termux, 不是明明在前台的 Nyral),
        // MIUI 自启动管理默默拒绝。RunCommandService 一创建就自己进前台(官方源码 onCreate
        // 就 startForeground), 所以用 startForegroundService 拉它是正当的, 系统也认。
        // 返回 null 说明系统当场就没接(自启动拦截常这样), 不用再干等十秒。
        try {
            if (context.startForegroundService(intent) == null) {
                dir.deleteRecursively()
                return TermuxChannel.respond(context, identity, TermuxChannel.Failure.LAUNCH_BLOCKED,
                    "命令递过去系统当场就没接, Termux 的进程没起来(国产 ROM 的自启动管理多半这么干)。",
                    userSaysOpened, permGranted, allFiles)
            }
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException 也在这儿: Nyral 自己在后台(定时任务)
            // 或者 Termux 冷着, 系统都可能这么回。两种情况给使用者的动作是同一个, 别断言是哪种。
            dir.deleteRecursively()
            return TermuxChannel.respond(context, identity, TermuxChannel.Failure.LAUNCH_BLOCKED,
                "系统没让这次把 Termux 拉起来(${e.javaClass.simpleName})。" +
                "要是这活儿是定时任务半夜跑的, 就别指望 Termux 了, 改默认后端或者等使用者在的时候再跑。",
                userSaysOpened, permGranted, allFiles)
        } catch (e: Exception) {
            dir.deleteRecursively()
            return "[Termux] 命令没递出去: ${e.message}。先确认 Termux 还能正常打开, 再试一次; 还不行就走默认后端。"
        }

        val monitor = watchMonitor(context, script, timeoutMs, patient)
        val reason = awaitLog(id, timeoutMs, NO_ANSWER_MS,
            readLog = { if (log.exists()) readTail(log) else null },
            monitor = monitor, logBytes = { if (log.exists()) log.length() else null },
            onFirstLog = {
                // 日志出现就证明官方通道通了(三样配置缺一样它都不会有), 当场落盘;
                // 脚本随后超时/被取消也不影响这个事实。root 桥不走这里, 它证明不了官方通道
                identity?.let { TermuxChannel.recordProven(context, it) }
            })

        fun finish(text: String): String {
            dir.deleteRecursively()
            return if (timeoutMsRaw > MAX_TIMEOUT_MS)
                text + "\n[timeout_ms 请求 ${timeoutMsRaw}ms, 已按 600s 上限执行]" else text
        }
        fun stopAndWait() {
            File(dir, "alive").delete()
            val t0 = System.currentTimeMillis()
            while (!stopped.exists() && System.currentTimeMillis() - t0 < 3000) Thread.sleep(100)
        }

        return when (reason) {
            "done" -> {
                val raw = readTail(log)
                val rc = parseExit(raw, id)
                val out = stripMarker(raw, id)
                finish("[Termux] exit=$rc\n${cap(out)}${dpkgLockHint(out)}")
            }
            "cancel" -> {
                stopAndWait()
                val out = if (log.exists()) stripMarker(readTail(log), id) else ""
                finish("[Termux] 已停止(使用者中断, 已请求 Termux 终止进程组)" +
                    if (out.isBlank()) "" else "\n[中断前输出]\n${cap(out)}")
            }
            "timeout" -> {
                stopAndWait()
                val out = stripMarker(readTail(log), id)
                finish("[Termux] 执行超时(>${timeoutMs}ms, 已请求 Termux 终止进程组)。" +
                    "需要更久就把 timeout_ms 报大一点(上限 600 秒); 装包记得带 -y, 别跑等着人敲键盘的命令。" +
                    (if (out.isBlank()) "" else "\n[中断前输出]\n${cap(out)}") + dpkgLockHint(out))
            }
            "watchdog" -> {
                stopAndWait()
                val out = stripMarker(readTail(log), id)
                val snap = monitor.snapshot
                finish((if (snap != null) TermuxWatch.stoppedMessage("Termux", snap, out)
                    else "[Termux] 长命令长时间没动静, 已停下来。") + dpkgLockHint(out))
            }
            else -> {
                // 石沉大海: 服务接了但没产出, 或者 ROM 默默吞了(后台冻结就是这样)。
                // 跑没跑通过决定话术: 没跑通过一趟清单全盖住, 跑通过先小窗、别重配
                dir.deleteRecursively()
                TermuxChannel.respond(context, identity, TermuxChannel.Failure.NO_ANSWER,
                    "命令递出去了, 等了二十秒日志还没动静, 这一条我已经干净取消了(临时目录删了, 它之后不会自己偷跑, 重新调用很安全)。",
                    userSaysOpened, permGranted, allFiles)
            }
        }
    }

    /** 只读日志尾部 512KB, 别把几个 G 的日志整读进内存。 */
    internal fun readTail(f: File): String = try {
        RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val from = (len - TAIL_BYTES).coerceAtLeast(0)
            r.seek(from)
            val buf = ByteArray((len - from).toInt())
            r.readFully(buf)
            String(buf, Charsets.UTF_8)
        }
    } catch (_: Exception) { "" }
}
