package io.github.aixtin.nyral.tools

import android.content.Context
import io.github.aixtin.nyral.chat.classify
import io.github.aixtin.nyral.debug.now
import io.github.aixtin.nyral.memory.add

/**
 * Termux 官方通道的记忆(2026-12-21 真机发现)。
 *
 * 同一个会话里 Termux 明明已经跑通过(写代码、编译、联网都验过), 它恰好被系统
 * 清掉之后, 冷状态的返回值把那张完整配置清单又递了一遍: 打开、长按
 * 粘贴剪贴板里那一行、别划通知、回来再调, 还补了句「做过再跑一遍也没关系」。
 * 使用者自然会问「每次打开 Termux 都要执行一次吗」。配置是一辈子一次的事,
 * 冷了只需要把 Termux 打开; 旧代码的毛病是它压根不记通道跑没跑通过, 四个冷
 * 状态出口共用一条无条件塞清单、还往剪贴板写命令的 coldMessage, 连模型自己
 * 知道的事实(几分钟前刚跑通)都被这条返回值盖过去了。
 *
 * 这里把「官方通道在这台手机上真跑通过」落盘记住, 冷状态再按证据分三档:
 *
 *  1. 跑通过、只是冷了: 只请使用者打开一次 Termux。明说配置还在、不用粘贴任何
 *     命令, 剪贴板也不碰, 并且明确禁止模型把配置清单再递一遍。
 *  2. 从没跑通过: 完整清单照旧。拉不起来到底是冷还是没配好, 从外面分不清,
 *     一次说完的清单这时是对的, 这条路一个字不改。
 *  3. 使用者亲口说已经打开了、重新实测还是不通: 这时才升级到配置清单, 并说清
 *     为什么这次要重跑——打开了还接不上, 就不是单纯被系统清掉能解释的了。
 *
 * 「使用者打开过没有」不靠猜。Nyral 自己的前后台标记太粗(进一趟设置页都会记成
 * 离开过), 时间间隔更说明不了问题; 唯一可信的来源是使用者在聊天里亲口说, 所以
 * 走 sh_run 的 termux_opened 参数, 工具返回值里把填法和分寸都写明了。这个
 * 参数也不直接下结论: 带上它工具照样先真发一次重新实测, 实测还是不通才升级,
 * 通了就直接干活。只有一个例外——系统还把 Termux 标成「已停止」时不升级,
 * 因为真打开过那个标记就会清掉, 没打开之前压根测不出配置好坏。
 *
 * 迁移洞(同一轮真机测试里接着暴露的): 落盘记忆只记新包之后的成功, 老使用者在
 * 新包之前跑通多少次它都不知道, 升级上来第一次冷状态照样吃全清单, 哪怕几分钟前还在用 Termux 干活。所以证据分
 * 三档: 有落盘记录是铁证; 没记录但 RUN_COMMAND 和所有文件访问两项授权都在,
 * 说明使用者多半走过配置(普通人不会平白给「Termux 命令」这个授权; 何况冷出口
 * 本来就只有授权齐全才走得到, classify 先把缺授权的拦去 NEEDS_SETUP 了),
 * 这种先只请小窗、打开实测不通再升级清单, 升级路径兜底, 只配了一半的机器
 * 最多多走一趟小窗、不会没人管; 授权不齐才给全清单。会话里的事实比落盘还
 * 优先: 这次对话里 env=termux 已经成功跑过, 那就是铁证, 返回值里写明不许
 * 空记录盖过眼前的事实。
 *
 * root 桥跑通过不算官方通道跑通过, 这里只在官方通道的日志真出现时记账。root
 * 桥不需要 allow-external-apps、不需要 RUN_COMMAND 授权、甚至不需要 Termux
 * 有共享存储, 它通了只能证明 Termux 的环境文件在, 证明不了官方通道配好了;
 * 让它冒充, 等 root 没了的那天, 冷状态就会对着一个从没配过的通道说「配置还在,
 * 打开就行」, 使用者打开了也接不上, 比现在这个坑更难查。
 */
object TermuxChannel {
    private const val PREFS = "nyral_termux_channel"

    /**
     * 小窗是在真机上验过的解法(2026-12-21), 不是猜的。有些国产 ROM
     * 里 Termux 一切到后台, 哪怕前台通知还留着, 系统也不把 RUN_COMMAND 递给它
     * (ColorOS 的 Hans 冻结就是这一类: 冻结中的应用收不到服务启动, 回到可见才
     * 解冻); 挂成小窗之后它在系统眼里还是可见的, 命令接得上, 使用者同时还能在
     * Nyral 里聊天。MIUI 没这个毛病——Termux 在后台闲了二十分钟照样接单,
     * 日志是 Background started FGS: Allowed——所以小窗是「最稳的请法」, 不是
     * 每台手机的必需品, 话术里给退路, 别说成铁律。
     *
     * Nyral 自己拉不了小窗: 公开接口里没有 windowing mode(ActivityOptions 只有
     * setLaunchBounds, 国产 ROM 的小窗是各家自己的实现, 不认这个), 反射硬闯
     * 隐藏 API 会埋雷, 不干。root 档也不需要——root 桥进 Termux 的命名空间直接
     * 跑, 压根不走 RUN_COMMAND, 前台后台都无所谓, 为它拉小窗是劫持屏幕。
     * 怎么开小窗各家入口不一样, 这里只说通用入口并注明略有不同, 不编菜单。
     */
    internal const val SMALL_WINDOW_HINT =
        "把 Termux 开成小窗挂在屏幕边上, 别让它整个切到后台: 有些手机里 Termux 一到后台, " +
        "哪怕通知留着, 系统也不把命令递给它, 小窗挂着它在系统眼里还是可见的, 命令接得上, " +
        "你同时还能在 Nyral 里继续聊。怎么开各家略有不同, 一般是在最近任务里长按 Termux 的图标或卡片, " +
        "找「小窗」「悬浮窗」或「自由窗口」; 实在找不到就先正常打开 Termux、留着它的前台通知别划掉, 回来试一次, " +
        "有些手机这样就够了。"

    /** 请使用者打开过一次的记录保留多久: 一夜过去还没下文, 就当新的一轮重新请。 */
    internal const val ASK_EPISODE_MS = 12L * 3600 * 1000

    /**
     * 安装身份: 包名加首次安装时间。覆盖升级两个都不变(配置也确实还在, 该记着);
     * 卸载重装、或者换成 ZeroTermux 这类同包名的另一个包, firstInstallTime 就
     * 对不上, 记忆自动失效——新装的那个 Termux 里什么都没配过, 旧账不能算它的。
     * 清 Termux 的数据这一手从外面看不见(firstInstallTime 不动), 那种情况靠
     * 「打开了实测还是不通」那一档兜住, 不在这里装作能测出来。
     */
    data class Identity(val pkg: String, val firstInstallTime: Long)

    /** 只留真用得上的: 身份在 load 里核对完就够了, 请他打开过的记录单独存取。 */
    data class Memory(val provenAt: Long)

    /** 冷状态的三种死法。STOPPED 是系统明说的, 其余两种从外面都分不清细因。 */
    enum class Failure { STOPPED, LAUNCH_BLOCKED, NO_ANSWER }

    enum class Action { JUST_OPEN, FULL_COLD, ESCALATE }

    /** 配没配过的证据强弱: 落盘记录 / 授权齐全的旁证 / 什么都没有。见文件头迁移洞。 */
    enum class Evidence { PROVEN, LIKELY, NONE }

    internal fun evidence(proven: Boolean, permGranted: Boolean, allFiles: Boolean): Evidence = when {
        proven -> Evidence.PROVEN
        permGranted && allFiles -> Evidence.LIKELY
        else -> Evidence.NONE
    }

    /** 纯函数, 单测钉死: 存着的身份和现在这个 Termux 是不是同一个。 */
    internal fun matches(savedPkg: String, savedInstall: Long, current: Identity): Boolean =
        savedPkg == current.pkg && savedInstall != 0L && savedInstall == current.firstInstallTime

    /**
     * 纯函数: 冷了该给哪一档话。
     * 一点证据都没有才给完整清单。跑通过和授权齐全(旁证)都先只请小窗——旁证
     * 推错了也没事, 使用者打开、带 termux_opened 实测还是不通, 升级清单那一档
     * 正好接住, 只配了一半的机器最多多走一趟小窗。被标成已停止不升级:
     * 真打开过标记就会清, 这时递配置命令使用者连粘贴的地方都没有。
     */
    internal fun action(evidence: Evidence, userSaysOpened: Boolean, failure: Failure): Action = when {
        evidence == Evidence.NONE -> Action.FULL_COLD
        failure == Failure.STOPPED -> Action.JUST_OPEN
        userSaysOpened -> Action.ESCALATE
        else -> Action.JUST_OPEN
    }

    /** 上一轮请他打开的那件事还算不算数: 同一轮里别反复催, 隔了一夜就重新请。 */
    internal fun askStillOpen(askedOpenAt: Long, now: Long): Boolean =
        askedOpenAt > 0 && now - askedOpenAt in 0..ASK_EPISODE_MS

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 读记忆; 身份对不上就顺手清掉, 免得旧 Termux 的账一直躺在那儿等着误事。 */
    internal fun load(context: Context, current: Identity): Memory? {
        val p = prefs(context)
        val provenAt = p.getLong("proven_at", 0L)
        if (provenAt <= 0L) return null
        if (!matches(p.getString("pkg", "").orEmpty(), p.getLong("first_install", 0L), current)) {
            p.edit().clear().apply()
            return null
        }
        return Memory(provenAt)
    }

    /**
     * 官方通道真跑通了才叫这个(日志文件出现就算: RUN_COMMAND、allow-external-apps、
     * 共享存储三样缺一样日志都不会有, 脚本自己退出码是几不相干)。同步落盘,
     * Nyral 进程随后被杀、换会话都还在; 顺带把「请他打开过」那笔清掉, 这轮结束了。
     */
    internal fun recordProven(context: Context, identity: Identity, now: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putString("pkg", identity.pkg)
            .putLong("first_install", identity.firstInstallTime)
            .putLong("proven_at", now)
            .remove("asked_open_at")
            .commit()
    }

    /** 请他打开过的记录单独绑安装身份: 旁证档没有落盘记忆, 同一轮别反复催这条也得成立。 */
    private fun loadAskedOpen(context: Context, identity: Identity?): Long {
        val p = prefs(context)
        if (identity == null) return 0L
        // 旧版只写了 asked_open_at 没写身份, 那笔是跟着落盘记忆走的, 记忆还在就认
        val askedPkg = p.getString("asked_pkg", "").orEmpty()
        if (askedPkg.isEmpty()) return if (load(context, identity) != null) p.getLong("asked_open_at", 0L) else 0L
        return if (matches(askedPkg, p.getLong("asked_install", 0L), identity))
            p.getLong("asked_open_at", 0L) else 0L
    }

    private fun recordAskedOpen(context: Context, identity: Identity?, now: Long) {
        prefs(context).edit().putLong("asked_open_at", now)
            .putString("asked_pkg", identity?.pkg ?: "")
            .putLong("asked_install", identity?.firstInstallTime ?: 0L).commit()
    }

    internal fun fmtProvenAt(provenAt: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(provenAt))

    /**
     * 冷状态的统一出口: 查记忆、定档、只在真需要清单时才碰剪贴板。
     * detail 只写这次实测到的事实(系统没接/等了二十秒没动静), 「为什么」由
     * 这里按档位解释——旧代码把「也可能是没允许外部应用调用」写死在 detail 里,
     * 对着跑通过的通道说这话就是误导。
     */
    internal fun respond(context: Context, identity: Identity?, failure: Failure, detail: String,
                         userSaysOpened: Boolean, permGranted: Boolean = true,
                         allFiles: Boolean = true): String {
        val memory = identity?.let { load(context, it) }
        return when (action(evidence(memory != null, permGranted, allFiles), userSaysOpened, failure)) {
            Action.FULL_COLD -> TermuxShell.coldMessage(
                detail + if (failure == Failure.NO_ANSWER)
                    "可能是 Termux 没在运行被系统挡了, 也可能是系统正弹着自启动/跳转确认等使用者点, " +
                        "也可能是它里面还没允许外部应用调用或者没拿共享存储, 从外面看一模一样, 别跟使用者断言是哪一种。"
                else "", TermuxShell.copySetupLine(context))
            Action.JUST_OPEN -> {
                val now = System.currentTimeMillis()
                val askedBefore = askStillOpen(loadAskedOpen(context, identity), now)
                if (!askedBefore) recordAskedOpen(context, identity, now)
                justOpenMessage(detail, memory?.provenAt, failure, userSaysOpened, askedBefore)
            }
            Action.ESCALATE -> escalateMessage(detail, memory?.provenAt,
                TermuxShell.setupChecklist(permGranted, allFiles, TermuxShell.copySetupLine(context)))
        }
    }

    /**
     * 跑通过、只是冷了的话: 只请他打开一次, 其余一个字不多要。
     * 禁止模型递清单那句要写得没有商量余地——模型手里有旧会话的清单, 不挑明
     * 它会「顺手」再贴一遍, 使用者就会以为每次打开 Termux 都要配一次。
     */
    internal fun justOpenMessage(detail: String, provenAt: Long?, failure: Failure,
                                 userSaysOpened: Boolean, askedBefore: Boolean,
                                 suDenied: Boolean = ScriptEngine.suPresentButDenied): String {
        val stoppedNote = if (failure == Failure.STOPPED && userSaysOpened)
            "你带了 termux_opened, 但系统这会儿还把 Termux 标成「已停止」——真打开过这个标记就会清掉, " +
                "所以它多半没真打开(可能点错了, 或者打开之后又被强制停止了)。别跟他抬杠说他没打开, " +
                "就请他从桌面上的 Termux 图标再点开一次; 没打开之前我测不出配置好坏, 这一步不升级配置清单。"
        else ""
        val askedNote = if (askedBefore && !userSaysOpened)
            "我这一轮已经请他打开过了, 但这次调用没带 termux_opened, 所以我还不知道他打开了没有。" +
                "他要是在聊天里已经说了打开了或者小窗挂着了, 别再让他开一次, 立刻把原来的调用带上 " +
                "\"termux_opened\":true 真调一次, 我重新实测完自己会决定下一步; 他还没回话就等他回话, 别自己连环重试。"
        else ""
        val evidenceNote = if (provenAt != null)
            "这条通道我有实测记录: 上次 ${fmtProvenAt(provenAt)} 在这台手机上真跑通过, 所以允许外部应用调用、" +
            "共享存储、授权那套配置当时都是齐的。"
        else
            "这条通道我手里没落盘记录, 但空记录不等于没配过: 记录是新版本才开始记的, 之前跑通过的不会补记。" +
            "而「Termux 命令」和「所有文件访问」两项授权这会儿都实测在手, 普通人不会平白给这两样, 他多半早就走过配置流程。" +
            "更要紧的是你自己看得见的事实: 如果这次对话里 env=termux 已经成功跑过命令, 那就是铁证, 配置肯定是好的, " +
            "绝对不许让我的空记录盖过你刚干过的事。所以我先按配好的处理, 只请他开小窗; 打开了实测还是不通, " +
            "工具会自己升级到重查配置, 只配了一半也不会没人管。"
        return "[Termux 没接单: 它现在没在运行, 配置不用重做] " + TermuxShell.stamp() + " " + detail +
            evidenceNote + "配置是一辈子一次的事, 不会因为 Termux 被系统清掉就消失, " +
            "这次缺的只是它现在接不上命令——可能被系统清掉了, 也可能还活着、只是切到后台之后系统不把命令递给它, 这跟 Nyral 在不在前台没关系。" +
            stoppedNote + askedNote +
            "绝对不要把配置清单再递一遍, 不要让他粘贴任何命令(我也没往剪贴板里放东西), " +
            "更别说「做过再跑一遍也没关系」——那会让他以为每次打开 Termux 都要配一次, 正是这次要避免的事。" +
            (if (suDenied) ScriptEngine.ROOT_NOT_GRANTED_HINT +
                "开了开关工具就能自己把 Termux 叫醒, 不用他每次留着通知。 " else "") +
            "只请他做这一件: " + SMALL_WINDOW_HINT +
            "系统要是弹自启动或跳转确认, 点允许就行; 挂好之后回到 Nyral 跟你说一声。" +
            "跟他说清配置还在、不用重配, 这次只是系统没让 Termux 接到命令。" +
            "他亲口说打开了之后, 你把原来的 env=termux 调用原样再真调一次, 并且加上 \"termux_opened\":true——" +
            "这个参数只在他亲口说打开了(最好是小窗挂着)时才能填, 你自己猜他打开了不算, 他没回话更不许填。" +
            "工具会重新实测: 通了就直接接着干活, 打开了还是不通它会自己升级处理, 不用你先下结论。" +
            "注意这条是中间态不是终局: 别跟使用者说「无法打开 Termux」或者「不通」, 也别在同一状态下反复重试;" +
            "他不想折腾的话这活儿走默认后端。"
    }

    /**
     * 打开了、实测还是不通的话: 这时清单才重新变得有道理, 而且必须把「为什么
     * 这次要重跑」说清, 不然使用者学到的还是「每次打开都要配」。
     */
    internal fun escalateMessage(detail: String, provenAt: Long?, checklist: String): String =
        "[Termux 没接单: 打开了还是不通, 这次才重查配置] " + TermuxShell.stamp() + " " + detail +
            (if (provenAt != null) "这条通道上次 ${fmtProvenAt(provenAt)} 真跑通过, 所以上一轮我只请他打开一次、没让他重配。"
            else "这条通道我没落盘记录(记录是新版本才开始记的), 上一轮因为两项授权都齐全, 我先按配过的处理、只请他开小窗, 没让他重配; " +
                "现在打开了实测还是不通, 那个推断要么本来就不成立(可能只配了一半), 要么配置后来坏了, 这时重查才有道理。") +
            "现在他说 Termux 已经打开了, 我刚重新真测了一次还是接不上。先分清一件事, 你从聊天里知道、我从外面看不见: " +
            "如果他只是打开看了一眼又切回 Nyral、Termux 现在没在小窗里可见, 先别递下面的清单——有些手机 Termux 一到后台系统就不递命令, " +
            "配置其实没坏, 请他按小窗挂好(" + SMALL_WINDOW_HINT + ")再让你调一次。" +
            "如果 Termux 已经在小窗里可见、实测还是不通, 那就不是系统拦后台能解释的了: " +
            "多半是它里面的配置被改过或者数据被清过(允许外部应用调用、共享存储), 或者权限被系统收了。" +
            "从外面我分不清是哪一种, 别跟使用者断言。" +
            "为什么这次要重跑那一行, 你要跟他说清: 正常情况配置一辈子只做一次, 这次是因为小窗可见、" +
            "实测还是不通, 才需要重查一遍, 不是每次打开 Termux 都要配。" +
            "下面这张清单在同一条消息里一次说完, 别走一步挤一步:\n" + checklist +
            "\n他办完回来, 带 \"termux_opened\":true 把原来的调用再真调一次重新实测, 以新那条为准, " +
            "别凭这条旧失败下结论。他要是说清单也做完了还是不行, 你先真调一次看工具怎么说, " +
            "别自己发明修复命令, 也别让他在 Termux 里乱试; 不想折腾了这活儿就走默认后端。"

    /**
     * 跑通过、但 Nyral 这边的授权被收了: 这是测得出来的, 不用等冷状态那一轮。
     * 只补被收的那几项, Termux 里面那一行不重跑——里面配没配过, 跑通过就是证据。
     */
    internal fun revokedMessage(permGranted: Boolean, allFiles: Boolean, provenAt: Long): String {
        val steps = mutableListOf<String>()
        if (!permGranted) steps.add("在 Nyral 里: 「设置 → 权限管理 → Termux 命令」重新点允许。")
        if (!allFiles) steps.add("在 Nyral 里: 「设置 → 权限管理 → 所有文件访问」重新打开。命令在 Termux 里跑出来的日志属主是 Termux, 没这个授权 Nyral 读不到结果。")
        steps.add(SMALL_WINDOW_HINT + "挂好之后回到 Nyral 跟你说一声。")
        return "[Termux 未配置: 授权被收了, 里面的配置不用重做] " + TermuxShell.stamp() +
            " 这条通道上次 ${fmtProvenAt(provenAt)} 真跑通过, Termux 里面那套配置(允许外部应用调用、共享存储)是配好的, " +
            "不用再粘贴任何命令, 我也没往剪贴板里放东西。这次我实测到的是 Nyral 这边的授权少了, " +
            "多半是系统回收了久未用的权限, 或者他自己关过。只补这几项, 在同一条消息里一次说完:\n" +
            steps.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n") +
            "\n别把完整配置清单递给他, 也别说「做过再跑一遍也没关系」——配置一辈子一次, 这次缺的只是授权。" +
            "他亲口说弄好了、Termux 也打开了之后, 带 \"termux_opened\":true 把原来的调用再真调一次重新实测; " +
            "打开了还是不通, 工具会自己升级处理。先给不折腾的退路: 他不想弄的话这活儿走默认后端, 别反复催。"
    }
}
