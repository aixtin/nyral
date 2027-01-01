package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import android.app.Application
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.chat.classify
import io.github.aixtin.nyral.files.DownloadWatch
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.tools.BgProcs
import io.github.aixtin.nyral.tools.RootSu
import io.github.aixtin.nyral.tools.ScriptEngine
import io.github.aixtin.nyral.tools.TermuxChannel
import io.github.aixtin.nyral.tools.TermuxMirror
import io.github.aixtin.nyral.tools.TermuxRoot
import io.github.aixtin.nyral.tools.TermuxSetup
import io.github.aixtin.nyral.tools.TermuxShell
import io.github.aixtin.nyral.tools.TermuxWatch
import io.github.aixtin.nyral.tools.parseReadOutput
import io.github.aixtin.nyral.tools.rollbackScript
import io.github.aixtin.nyral.tools.switchScript
import io.github.aixtin.nyral.web.cancelledDownloadMessage
import io.github.aixtin.nyral.web.slowDownloadMessage

/** Termux 后端(2026-12-21)的纯逻辑: 状态判定顺序、退出码标记、截断、dpkg 锁识别。 */
class TermuxShellTest {
    @Test fun precheckOrderReportsEarliestStep() {
        // 没装时其余全是 false 也只报没装; 顺序错了模型就会教使用者做无用功
        assertEquals(TermuxShell.Precheck.NOT_INSTALLED, TermuxShell.classify(false, false, false, false, false))
        assertEquals(TermuxShell.Precheck.NO_INTERFACE, TermuxShell.classify(true, false, false, false, false))
        // 没授权和没文件权限并成一档: 清单一次给全, 不走一步挤一步
        assertEquals(TermuxShell.Precheck.NEEDS_SETUP, TermuxShell.classify(true, true, false, false, false))
        assertEquals(TermuxShell.Precheck.NEEDS_SETUP, TermuxShell.classify(true, true, true, false, false))
        assertEquals(TermuxShell.Precheck.NEEDS_SETUP, TermuxShell.classify(true, true, false, true, true))
        // 配全了但被强制停止: 谁都叫不醒, 单独一档请使用者打开一次
        assertEquals(TermuxShell.Precheck.STOPPED, TermuxShell.classify(true, true, true, true, true))
        assertEquals(TermuxShell.Precheck.READY, TermuxShell.classify(true, true, true, true, false))
    }

    @Test fun setupChecklistIsOneTripAndIdempotent() {
        val full = TermuxShell.setupChecklist(permGranted = false, allFiles = false, copied = true)
        // 全部步骤同一次给全: 授权、文件、Termux 里那一行、退出重开留通知
        for (k in listOf("Termux 命令", "所有文件访问", "termux-setup-storage",
            "allow-external-apps=true", "剪贴板", "重新打开", "一次说完"))
            assertTrue("清单缺 $k", full.contains(k))
        // 已经配好的项不再让使用者重做
        val partial = TermuxShell.setupChecklist(permGranted = true, allFiles = false, copied = false)
        assertTrue(!partial.contains("Termux 命令」点允许"))
        assertTrue(partial.contains("所有文件访问"))
        // 幂等: 有那行就 sed 改值, 不是裸追加
        assertTrue(TermuxShell.SETUP_LINE.contains("grep -q"))
        assertTrue(TermuxShell.SETUP_LINE.contains("sed -i"))
        // 冷状态的话不许再把锅甩给 Nyral 在后台, 也不许说系统术语让模型照抄
        val cold = TermuxShell.coldMessage("十秒没动静。", copied = true)
        assertTrue(cold.contains("打开 Termux")); assertTrue(cold.contains("前台通知"))
        assertTrue(cold.contains("刚刚在这台手机上实测"))
        assertTrue(!cold.contains("Nyral 现在不在前台"))
    }

    @Test fun exitMarkerRoundTrip() {
        val log = "hello\nworld\n" + TermuxShell.marker("abc123") + "=0\n"
        assertEquals(0, TermuxShell.parseExit(log, "abc123"))
        assertEquals("hello\nworld", TermuxShell.stripMarker(log, "abc123"))
        assertEquals(100, TermuxShell.parseExit("err\n" + TermuxShell.marker("x") + "=100", "x"))
    }

    @Test fun unfinishedOrForeignMarkerIsNotDone() {
        assertNull(TermuxShell.parseExit("still running\n", "abc"))
        // 别的任务的标记/脚本自己打印的相似文本不能冒充本次退出
        assertNull(TermuxShell.parseExit(TermuxShell.marker("other") + "=0", "abc"))
    }

    @Test fun capKeepsHeadAndTail() {
        val s = "A".repeat(15000) + "B".repeat(15000)
        val c = TermuxShell.cap(s)
        assertTrue(c.contains("共30000字符"))
        assertTrue(c.startsWith("AAA")); assertTrue(c.endsWith("BBB"))
        assertEquals("short", TermuxShell.cap("short"))
    }

    @Test fun dpkgLockRecognized() {
        assertTrue(TermuxShell.dpkgLockHint("E: Could not get lock /data/data/com.termux/...").contains("不要删锁文件"))
        assertEquals("", TermuxShell.dpkgLockHint("all good"))
    }
}

/** 四档梯队(2026-12-21): 选档、root 桥预检解析、降身份判定、看守脚本。 */
class TermuxTiersTest {
    @Test fun tiersPickRootFirst() {
        assertEquals(TermuxShell.Tier.ROOT_BRIDGE, TermuxShell.chooseTier(true, true))
        assertEquals(TermuxShell.Tier.ROOT_INSTALL_OFFER, TermuxShell.chooseTier(true, false))
        assertEquals(TermuxShell.Tier.OFFICIAL, TermuxShell.chooseTier(false, true))
        assertEquals(TermuxShell.Tier.NO_ENV, TermuxShell.chooseTier(false, false))
    }

    @Test fun probeParsesKeyValues() {
        val m = TermuxRoot.parseProbe("bash=1\npid=13908\ndrop=uid=10278(u0_a278) gid=10278\n垃圾行\n")
        assertEquals("1", m["bash"]); assertEquals("13908", m["pid"])
        assertTrue(m["drop"]!!.startsWith("uid=10278"))
    }

    @Test fun dropMustReallyLeaveRoot() {
        // su 没真降时 id 还是 uid=0, 这种绝不能当成功, 不然人家文件属主全变 root
        assertTrue(TermuxRoot.droppedOk("uid=10278(u0_a278) gid=10278", 10278))
        assertEquals(false, TermuxRoot.droppedOk("uid=0(root) gid=0(root)", 10278))
        assertEquals(false, TermuxRoot.droppedOk("", 10278))
        // uid 前缀不能撞上更长的 uid
        assertEquals(false, TermuxRoot.droppedOk("uid=102780(x)", 10278))
    }
    @Test fun probeNeverCallsBlindnessUninitialized() {
        // 真机实景: 普通 su 看不见别家数据, 老环境被误报成从没打开过
        val ready = mapOf("bash" to "1", "pid" to "", "drop" to "uid=10558(u0_a558) gid=10558")
        assertEquals(TermuxRoot.ProbeState.READY, TermuxRoot.classifyProbe(ready, 10558, true))
        // su 没答话(超时/异常): 什么都不知道, 降级, 不许下结论
        assertEquals(TermuxRoot.ProbeState.NO_ANSWER, TermuxRoot.classifyProbe(emptyMap(), 10558, true))
        // 半瞎的 su 查不到 bash: 看不见不等于不存在
        assertEquals(TermuxRoot.ProbeState.NO_ANSWER,
            TermuxRoot.classifyProbe(mapOf("bash" to "0"), 10558, false))
        // 全局视图里明确没有, 才配说没初始化
        assertEquals(TermuxRoot.ProbeState.NOT_INITIALIZED,
            TermuxRoot.classifyProbe(mapOf("bash" to "0", "drop" to "uid=10558"), 10558, true))
        // bash 在但身份降不下去: 绝不以 root 跑人家的 Termux
        assertEquals(TermuxRoot.ProbeState.DROP_FAILED,
            TermuxRoot.classifyProbe(mapOf("bash" to "1", "drop" to "uid=0(root)"), 10558, true))
    }

    @Test fun rootSuGlobalViewAndFallback() {
        assertEquals(listOf("su", "-M", "-c", "id"), RootSu.argv("id", true).toList())
        assertEquals(listOf("su", "-c", "id"), RootSu.argv("id", false).toList())
        // 认了一直算数; 没认只记五分钟, 探那一下抽风不该瞎一整个进程周期
        assertTrue(RootSu.cacheFresh(true, 1L, 999_999_999L))
        assertTrue(RootSu.cacheFresh(false, 1_000L, 200_000L))
        assertEquals(false, RootSu.cacheFresh(false, 1_000L, 400_000L))
        assertEquals(false, RootSu.cacheFresh(null, 1_000L, 2_000L))
    }

    @Test fun watchScriptCarriesEnvAndMarker() {
        val w = TermuxShell.watchScript("abc", java.io.File("/storage/emulated/0/Download/Nyral_work/.termux_exec/abc"),
            TermuxRoot.envPrefix())
        assertTrue(w.contains("export PREFIX=/data/data/com.termux/files/usr"))
        assertTrue(w.contains("\nD='/storage/emulated/0/Download/Nyral_work/.termux_exec/abc'"))
        assertTrue(w.contains(TermuxShell.marker("abc")))
        assertTrue(w.contains("kill -KILL -"))
    }
}

/** 现装那档的纯逻辑: 探路估时、架构名、源表。 */
class TermuxSetupTest {
    @Test fun estimateUsesThroughputNotFirstByte() {
        // 首字节快但细水长流的源, 预计耗时应该输给首字节慢但吞吐高的
        val slow = TermuxSetup.estimateSec(100, 512 * 1024, 4000, 114_000_000)!!
        val fast = TermuxSetup.estimateSec(800, 512 * 1024, 200, 114_000_000)!!
        assertTrue(fast < slow)
        assertEquals(null, TermuxSetup.estimateSec(100, 1000, 4000, 114_000_000))
    }
    @Test fun debArchAndSources() {
        assertEquals("aarch64", TermuxSetup.debArch("arm64-v8a"))
        assertEquals("arm", TermuxSetup.debArch("armeabi-v7a"))
        assertTrue(TermuxSetup.APK_SOURCES.all { it.second.startsWith("https://") && it.second.endsWith("com.termux_1002.apk") })
        // 中科大路径里没有 apt/ 一段, 老教程常写错
        assertTrue(TermuxSetup.APT_SOURCES.first { it.first == "中科大" }.second.endsWith("/termux/termux-main"))
    }
}

/** 下载源弹窗(2026-12-21): 命令识别、阈值、配置边界、冷却、回滚判定、文案格式化。 */
class TermuxMirrorTest {
    @Test fun packageCommandsRecognized() {
        for (s in listOf(
            "pkg install -y python", "pkg i git", "pkg up", "pkg update", "pkg search node",
            "apt-get update", "DEBIAN_FRONTEND=noninteractive apt-get install -y curl",
            "apt update && apt full-upgrade -y", "cd /tmp; pkg reinstall openssl",
            "yes | pkg install python", "apt-get -o Acquire::Retries=1 install -y jq",
            "echo hi\npkg add nano", "\$PREFIX/bin/pkg install vim"))
            assertTrue("该认出来: $s", TermuxMirror.isPackageNetworkCommand(s))
    }

    @Test fun ordinaryCommandsNotProbed() {
        // 普通命令一毫秒都不该耽误; 引号和注释里的字样更不算
        for (s in listOf(
            "python3 -c 'print(1)'", "git status", "pkg list-installed", "pkg show python",
            "pkg info python", "pkg uninstall nano", "apt list --installed",
            "echo \"pkg install python\"", "# pkg install python\nls",
            "grep -r \"apt-get install\" .", "cat install.sh", "pip install requests"))
            assertEquals("不该触发: $s", false, TermuxMirror.isPackageNetworkCommand(s))
    }

    @Test fun offerThresholds() {
        // 够快绝不弹, 哪怕镜像快十倍
        assertEquals(false, TermuxMirror.shouldOffer(1_500_000.0, 15_000_000.0, false))
        // 中间地带要三倍: 两倍半不弹, 三倍弹
        assertEquals(false, TermuxMirror.shouldOffer(400_000.0, 1_000_000.0, false))
        assertTrue(TermuxMirror.shouldOffer(400_000.0, 1_200_000.0, false))
        // 慢到离谱时两倍就值得问(装 Python 等了几分钟的那台就在这一档)
        assertTrue(TermuxMirror.shouldOffer(80_000.0, 300_000.0, false))
        assertTrue(TermuxMirror.shouldOffer(180_000.0, 400_000.0, false))
        // 全都慢是网络的事, 换了白换就不弹
        assertEquals(false, TermuxMirror.shouldOffer(50_000.0, 200_000.0, false))
        // 当前连不上, 有能用的镜像就问
        assertTrue(TermuxMirror.shouldOffer(null, 800_000.0, false))
        assertEquals(false, TermuxMirror.shouldOffer(null, null, false))
        // 使用者自己开口查时门槛放低, 但没明显差距仍然不弹
        assertTrue(TermuxMirror.shouldOffer(2_000_000.0, 3_500_000.0, true))
        assertEquals(false, TermuxMirror.shouldOffer(2_000_000.0, 2_500_000.0, true))
    }

    @Test fun configBoundaries() {
        val p = "/data/data/com.termux/files/usr/etc/apt"
        val ok = TermuxMirror.checkConfig(mapOf("$p/sources.list" to
            "# The main termux repository:\ndeb https://packages.termux.org/apt/termux-main/ stable main\n"))
        assertEquals("https://packages.termux.org/apt/termux-main/", ok.main?.url)
        assertEquals(0, ok.extras)
        // 使用者自己配的源走同一个弹窗, 不因为不是默认源就区别对待
        val custom = TermuxMirror.checkConfig(mapOf(
            "$p/sources.list" to "deb https://mirrors.example.com/termux stable main\n",
            "$p/sources.list.d/root.list" to "deb https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-root root stable\n"))
        assertEquals("mirrors.example.com", TermuxMirror.hostOf(custom.main!!.url))
        assertEquals(1, custom.extras)
        // 看不懂就不动: 多条主源 / deb822 / 本地路径 / 没文件
        for (files in listOf(
            mapOf("$p/sources.list" to "deb https://a.example.com stable main\ndeb https://b.example.com stable main\n"),
            mapOf("$p/sources.list" to "deb https://a.example.com stable main\n",
                  "$p/sources.list.d/x.sources" to "Types: deb\nURIs: https://b.example.com\n"),
            mapOf("$p/sources.list" to "deb file:///sdcard/repo stable main\n"),
            emptyMap<String, String>())) {
            val c = TermuxMirror.checkConfig(files)
            assertNull(c.main); assertTrue(c.problem!!.isNotBlank())
        }
    }

    @Test fun switchKeepsEverythingElse() {
        val before = "# The main termux repository:\n" +
            "deb https://packages.termux.org/apt/termux-main/ stable main\n" +
            "# deb https://packages.termux.org/apt/termux-main/ stable main\n" +
            "deb-src https://packages.termux.org/apt/termux-main/ stable main\n"
        val after = TermuxMirror.switchedContent(before,
            "https://packages.termux.org/apt/termux-main/",
            "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main")
        assertTrue(after.contains("# The main termux repository:"))
        assertTrue(after.contains("deb https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main/ stable main"))
        assertTrue(after.contains("deb-src https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main/ stable main"))
        // 注释掉的那行是使用者自己的备忘, 不跟着换
        assertTrue(after.contains("# deb https://packages.termux.org/apt/termux-main/ stable main"))
    }

    @Test fun declineCooldownAndCacheWindow() {
        val t = 1_000_000_000L
        assertTrue(TermuxMirror.withinWindow("u", t, "u", t + 3600_000, TermuxMirror.DECLINE_COOLDOWN_MS))
        // 六小时后不再挡, 使用者没被永久锁死; 源变了冷却立刻不算数
        assertEquals(false, TermuxMirror.withinWindow("u", t, "u", t + TermuxMirror.DECLINE_COOLDOWN_MS + 1, TermuxMirror.DECLINE_COOLDOWN_MS))
        assertEquals(false, TermuxMirror.withinWindow("u", t, "other", t + 1000, TermuxMirror.DECLINE_COOLDOWN_MS))
        assertEquals(false, TermuxMirror.withinWindow("", 0, "u", t, TermuxMirror.CHECK_CACHE_MS))
    }

    @Test fun updateValidationAndRollbackDecision() {
        assertTrue(TermuxMirror.keepAfterUpdate(0, "whatever", "mirrors.tuna.tsinghua.edu.cn"))
        // 附加源本来坏着: 主源拉到了就保留, 不连坐
        assertTrue(TermuxMirror.keepAfterUpdate(100,
            "Get:1 https://mirrors.tuna.tsinghua.edu.cn stable InRelease [1 kB]\n" +
            "Err:2 https://broken.example.com root InRelease\nE: Failed to fetch https://broken.example.com/x",
            "mirrors.tuna.tsinghua.edu.cn"))
        // 新源自己没拉到 / 锁被占: 回滚
        assertEquals(false, TermuxMirror.keepAfterUpdate(100,
            "Err:1 https://mirrors.tuna.tsinghua.edu.cn stable InRelease\n" +
            "E: Failed to fetch https://mirrors.tuna.tsinghua.edu.cn/x", "mirrors.tuna.tsinghua.edu.cn"))
        assertEquals(false, TermuxMirror.keepAfterUpdate(100,
            "E: Could not get lock /data/data/com.termux/files/usr/var/lib/apt/lists/lock",
            "mirrors.tuna.tsinghua.edu.cn"))
        // 回滚只认自己生成的备份路径, 输出里混进命令也拼不进去
        assertTrue(TermuxMirror.rollbackScript(
            "/data/data/com.termux/files/usr/etc/apt/sources.list.nyral-bak-20261221-183000")!!
            .contains("NYRAL_ROLLED_BACK"))
        assertNull(TermuxMirror.rollbackScript("/etc/passwd; rm -rf /"))
        assertNull(TermuxMirror.rollbackScript("/data/data/com.termux/files/usr/etc/apt/sources.list"))
    }

    @Test fun internalScriptsAreFixedTemplates() {
        val s = TermuxMirror.switchScript("sources.list.nyral-bak-20261221-183000",
            "deb https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main/ stable main\n")
        // 先备份再写, 新内容走 base64, 配置里有什么字都变不成命令
        assertTrue(s.indexOf("cp -p") < s.indexOf("base64 -d"))
        assertTrue(!s.contains("mirrors.tuna"))
        assertTrue(s.contains("NYRAL_BACKUP="))
        val (files, arch) = TermuxMirror.parseReadOutput(
            "NYRAL_PREFIX=/x\nNYRAL_ARCH=aarch64\nNYRAL_FILE=/x/etc/apt/sources.list\n" +
            "deb https://a.example.com stable main\n\nNYRAL_END\n")
        assertEquals("aarch64", arch)
        assertTrue(files["/x/etc/apt/sources.list"]!!.contains("a.example.com"))
    }

    @Test fun speedWording() {
        assertEquals("连不上", TermuxMirror.fmtSpeed(null))
        assertEquals("82 KB/s", TermuxMirror.fmtSpeed(82_000.0))
        assertEquals("3.4 MB/s", TermuxMirror.fmtSpeed(3_400_000.0))
        assertEquals("3", TermuxMirror.fmtRatio(3.02))
        assertEquals("2.5", TermuxMirror.fmtRatio(2.5))
        assertEquals("41", TermuxMirror.fmtRatio(41.4))
        assertEquals("官方源 (packages.termux.org)",
            TermuxMirror.sourceLabel("https://packages.termux.org/apt/termux-main/"))
        // 认不出的源就报主机名, 不重复一遍
        assertEquals("mirrors.example.com", TermuxMirror.sourceLabel("https://mirrors.example.com/termux"))
        assertEquals(null, TermuxSetup.speedBps(0, 4000))
        assertTrue(TermuxSetup.speedBps(512 * 1024, 0)!! < 30_000_000)
    }

    @Test fun modelEditingSourcesGetsFlagged() {
        assertTrue(TermuxMirror.touchesSourceConfig("echo 'deb https://x stable main' > \$PREFIX/etc/apt/sources.list"))
        assertTrue(TermuxMirror.touchesSourceConfig("termux-change-repo"))
        assertEquals(false, TermuxMirror.touchesSourceConfig("cat \$PREFIX/etc/apt/sources.list"))
        assertEquals(false, TermuxMirror.touchesSourceConfig("pkg install -y python"))
    }
}

/** 没 root 正门(2026-12-21 晚): 提议口径、等使用者的时序、中间态话术、探速不带偏好。 */
class TermuxNonRootTest {
    @Test fun offerGivesNonRootADoorAndStatesCost() {
        val o = TermuxSetup.offerText(root = false, canInstall = false, bigPage = false)
        // 退路在前, 代价说全: 下载量、占地、亲手点一次、授权开关、装完还要配清单
        for (k in listOf("默认后端", "114MB", "将近一个 G", "系统安装器", "亲手",
            "授权页", "setup=install", "明确点头", "清单"))
            assertTrue("提议缺 $k", o.contains(k))
        // 授权已经开着就不许再吓唬人去开开关(实测了才说话)
        val ok = TermuxSetup.offerText(root = false, canInstall = true, bigPage = false)
        assertTrue(ok.contains("不用再开什么授权"))
        // root 档照旧, 但源的口径两档一致
        val r = TermuxSetup.offerText(root = true, canInstall = false, bigPage = true)
        assertTrue(r.contains("有 root 也不是空白支票")); assertTrue(r.contains("16KB"))
    }

    @Test fun sourceWordingBansBypassingNotWebsites() {
        for (o in listOf(TermuxSetup.offerText(false, true, false),
                TermuxSetup.offerText(true, true, false))) {
            // 同一份包、探速说话、不预设地域; GitHub 进不了候选是签名问题, 不是禁令
            assertTrue(o.contains("同一份安装包"))
            assertTrue(o.contains("官方快就走官方"))
            assertTrue(o.contains("不预设他在哪儿"))
            assertTrue(o.contains("不是一个签名"))
            assertTrue(o.contains("别绕开它自己去任何网站下载"))
            assertEquals(false, o.contains("不许去 GitHub"))
            assertEquals(false, o.contains("不要去 GitHub"))
        }
    }

    @Test fun probeSortingHasNoRegionalWeight() {
        // 排序只认预计总耗时: 官方读数快它就赢, 镜像快镜像赢, 列表顺序压不过速度
        val officialFast = TermuxSetup.estimateSec(200, 512 * 1024, 150, 113_880_067)!!
        val mirrorSlow = TermuxSetup.estimateSec(200, 512 * 1024, 3000, 113_880_067)!!
        assertTrue(officialFast < mirrorSlow)
        val mirrorFast = TermuxSetup.estimateSec(200, 512 * 1024, 150, 113_880_067)!!
        val officialSlow = TermuxSetup.estimateSec(900, 512 * 1024, 4000, 113_880_067)!!
        assertTrue(mirrorFast < officialSlow)
        // 候选全是同一个文件(同一签名), 官方真在表里参与探速
        assertTrue(TermuxSetup.APK_SOURCES.any { it.second.startsWith("https://f-droid.org/") })
        assertTrue(TermuxSetup.APK_SOURCES.all { it.second.endsWith("/com.termux_1002.apk") })
        // 包管理源同理: 官方和 Cloudflare 都在候选里, 换源弹窗能把人换回官方
        assertTrue(TermuxSetup.APT_SOURCES.any { it.second.contains("packages.termux.dev") })
        // 当前源够快绝不弹换源窗, 这次改动没把换源的门槛带偏
        assertEquals(false, TermuxMirror.shouldOffer(2_000_000.0, 20_000_000.0, false))
    }

    @Test fun userWaitTimingDoesNotJumpToConclusions() {
        val t = 1_000_000L
        // 安装器跳出来了(离开前台), 使用者在看警告: 没到超时就不收口
        val w = TermuxSetup.UserActionWaiter(t, 180_000)
        assertNull(w.update(t + 1_000, done = false, foreground = true, cancelled = false))
        assertNull(w.update(t + 2_000, false, foreground = false, cancelled = false))
        assertNull(w.update(t + 120_000, false, foreground = false, cancelled = false))
        // 装上了立刻算数, 哪怕人还没回来
        assertEquals(TermuxSetup.UserWait.DONE,
            w.update(t + 121_000, done = true, foreground = false, cancelled = false))
        // 回到 Nyral: 给八秒宽限(安装落盘可能慢半拍), 过了才报中间态, 不吊满三分钟
        val w2 = TermuxSetup.UserActionWaiter(t, 180_000)
        w2.update(t + 1_000, false, foreground = false, cancelled = false)
        assertNull(w2.update(t + 30_000, false, foreground = true, cancelled = false))
        assertNull(w2.update(t + 37_000, false, foreground = true, cancelled = false))
        assertEquals(TermuxSetup.UserWait.RETURNED,
            w2.update(t + 38_000, false, foreground = true, cancelled = false))
        // 回来宽限里装上了, 还是 DONE, 宽限不是摆设
        val w3 = TermuxSetup.UserActionWaiter(t, 180_000)
        w3.update(t + 1_000, false, foreground = false, cancelled = false)
        w3.update(t + 30_000, false, foreground = true, cancelled = false)
        assertEquals(TermuxSetup.UserWait.DONE,
            w3.update(t + 35_000, done = true, foreground = true, cancelled = false))
        // 系统界面压根没跳出来单独一档; 超时和停止各归各
        val w4 = TermuxSetup.UserActionWaiter(t, 180_000)
        assertEquals(TermuxSetup.UserWait.NOT_SHOWN,
            w4.update(t + 25_000, false, foreground = true, cancelled = false))
        val w5 = TermuxSetup.UserActionWaiter(t, 180_000)
        w5.update(t + 1_000, false, foreground = false, cancelled = false)
        assertEquals(TermuxSetup.UserWait.TIMEOUT,
            w5.update(t + 180_000, false, foreground = false, cancelled = false))
        assertEquals(TermuxSetup.UserWait.CANCELLED,
            TermuxSetup.UserActionWaiter(t, 180_000)
                .update(t + 1_000, false, foreground = false, cancelled = true))
    }

    @Test fun intermediateStatesForbidGivingUp() {
        for (wait in listOf(TermuxSetup.UserWait.RETURNED, TermuxSetup.UserWait.NOT_SHOWN,
                TermuxSetup.UserWait.TIMEOUT)) {
            val m = TermuxSetup.installerWaitingMessage(wait, "清华 TUNA 镜像", "")
            assertTrue(m.contains("不是失败"))
            assertTrue(m.contains("setup=install"))
            assertTrue(m.contains("重新实测"))
            assertTrue(m.contains("不用重下"))
            assertTrue(m.contains("刚刚在这台手机上实测"))
        }
        val u = TermuxSetup.unknownSourcesMessage(TermuxSetup.UserWait.RETURNED)
        // 授权这关在下载之前, 话要说清它不是静默安装的权力
        assertTrue(u.contains("一个字节都还没下"))
        assertTrue(u.contains("不是给了 Nyral 静默装东西的权力"))
        assertTrue(u.contains("允许安装应用"))
        assertTrue(TermuxSetup.KNOWN_PLUGINS.contains("com.termux.api"))
    }
}

/** 下载看门狗(2026-12-21): Termux 换源和通用下载报告共用的门槛, 宁宽不严。 */
class DownloadWatchTest {
    private fun judge(elapsed: Long = 60_000, speed: Double?, remaining: Long,
                      altEta: Double? = null, alt: Boolean = false, patient: Boolean = false) =
        DownloadWatch.judge(elapsed, speed, remaining, altEta, alt, patient)

    @Test fun normalSlowNetworksAreLeftAlone() {
        // 前三十秒不判, 哪怕读数难看(TCP 爬坡)
        assertEquals(DownloadWatch.Verdict.KEEP, judge(29_000, 10_000.0, 100_000_000, alt = true))
        // 114MB 在 200 KB/s 上约九分钟: 人家网络的常态, 有候选也不插手
        assertEquals(DownloadWatch.Verdict.KEEP, judge(speed = 200_000.0, remaining = 110_000_000,
            altEta = 30.0, alt = true))
        // 十多分钟但速度正常、候选没明显更好: 继续下, 别折腾
        assertEquals(DownloadWatch.Verdict.KEEP, judge(speed = 250_000.0, remaining = 200_000_000,
            altEta = 600.0, alt = true))
        assertEquals(DownloadWatch.Verdict.KEEP, judge(speed = null, remaining = 100_000_000))
    }

    @Test fun switchOnlyWhenItReallyPays() {
        // 当前还要约 18 分钟, 候选探速只要一分钟: 砍半还多, 换
        assertEquals(DownloadWatch.Verdict.SWITCH, judge(speed = 100_000.0, remaining = 110_000_000,
            altEta = 60.0, alt = true))
        // 候选只快一点(省不够两分钟/砍不到一半): 不换, 重连爬坡不值得
        assertEquals(DownloadWatch.Verdict.KEEP, judge(speed = 150_000.0, remaining = 110_000_000,
            altEta = 500.0, alt = true))
        // 细水长流(30 KB/s)或者预计超过 25 分钟: 有没试过的源就续传着试一次
        assertEquals(DownloadWatch.Verdict.SWITCH, judge(speed = 30_000.0, remaining = 50_000_000,
            altEta = 900.0, alt = true))
        assertEquals(DownloadWatch.Verdict.SWITCH, judge(speed = 100_000.0, remaining = 200_000_000,
            altEta = null, alt = true))
    }

    @Test fun webDownloadReportsInsteadOfSwitching() {
        // 只有一个地址: 同样的门槛, 处置是停下来报告, 不是自己找别的源
        assertEquals(DownloadWatch.Verdict.REPORT, judge(speed = 30_000.0, remaining = 50_000_000))
        assertEquals(DownloadWatch.Verdict.REPORT, judge(speed = 100_000.0, remaining = 200_000_000))
        // 使用者说过慢也接着下: 看门狗闭嘴
        assertEquals(DownloadWatch.Verdict.KEEP, judge(speed = 10_000.0, remaining = 200_000_000,
            patient = true))
        // 总长未知: 九十秒内不吭声, 拖久了还细水长流才报; 速度正常永远不报
        assertEquals(DownloadWatch.Verdict.KEEP, judge(60_000, 10_000.0, -1))
        assertEquals(DownloadWatch.Verdict.REPORT, judge(120_000, 10_000.0, -1))
        assertEquals(DownloadWatch.Verdict.KEEP, judge(600_000, 500_000.0, -1))
    }

    @Test fun trackerUsesRecentWindowNotOpeningBurst() {
        val t = 1_000_000L
        val tr = DownloadWatch.Tracker(0, t)
        // 开头五秒冲了 10MB, 后面细水长流 20 KB/s: 窗口滑过去之后读数必须说实话
        tr.onBytes(t + 5_000, 10_000_000)
        var got = 10_000_000L
        for (s in 6..60) { got += 20_000; tr.onBytes(t + s * 1000L, got) }
        val speed = tr.speedBps()!!
        assertTrue("滚动速度应接近 20KB/s, 实测 $speed", speed in 15_000.0..30_000.0)
        // 样本太短不给读数
        assertNull(DownloadWatch.Tracker(0, t).speedBps())
    }

    @Test fun slowMessageGivesNumbersAndChoices() {
        val m = slowDownloadMessage("big.zip", 20_000_000, 200_000_000, 30_000.0)
        for (k in listOf("big.zip", "断点", "continue_slow", "不是下载失败", "别自己默默重试"))
            assertTrue("慢速中间态缺 $k", m.contains(k))
        assertTrue(m.contains("小时") || m.contains("分钟"))
        assertTrue(cancelledDownloadMessage("a.bin", 5_000_000, -1).contains("断点"))
        assertEquals("108.6 MB", DownloadWatch.fmtBytes(113_880_067))
    }
}

/** root 三档(2026-12-21): 探不到 su 就安静, su 在但被拒才提管理器。 */
class RootWordingTest {
    @Test fun noSuMeansNoManagerTalk() {
        // 第一档: 压根没有 su(普通使用者/隐藏了 root 的使用者), 文案不许提管理器
        val o = TermuxSetup.offerText(root = false, canInstall = true, bigPage = false, suDenied = false)
        assertTrue(o.contains("Nyral 这次没拿到 root"))
        for (k in listOf("KernelSU", "Magisk", "Superuser"))
            assertEquals("没 su 时不该提 $k", false, o.contains(k))
        val cold = TermuxShell.coldMessage("十秒没动静。", copied = true, suDenied = false)
        assertEquals(false, cold.contains("Superuser"))
        assertTrue(cold.contains("刚刚在这台手机上实测"))
    }

    @Test fun suPresentButDeniedGetsTheHint() {
        // 第二档: su 明摆着在、调用被拒, 这时才说提前授权那句话
        val o = TermuxSetup.offerText(root = false, canInstall = true, bigPage = false, suDenied = true)
        assertTrue(o.contains("su 明摆着在, 但调用被拒绝了"))
        assertTrue(o.contains("KernelSU 或 Magisk 的 Superuser 页"))
        assertTrue(o.contains("回来你再真调一次重新探"))
        assertEquals(false, o.contains("这台手机也没 root"))
        val cold = TermuxShell.coldMessage("十秒没动静。", copied = true, suDenied = true)
        assertTrue(cold.contains("Superuser 页"))
    }

    @Test fun negativeRootProbeExpiresQuickly() {
        val t = 1_000_000L
        // 同一次调用里别反复喊 su, 但使用者开完开关回来必须能探到新的
        assertTrue(ScriptEngine.rootCacheFresh(false, t, t + 5_000))
        assertEquals(false, ScriptEngine.rootCacheFresh(false, t, t + 20_000))
        // 拿到过的一直算数; 从没探过的不算缓存
        assertTrue(ScriptEngine.rootCacheFresh(true, t, t + 86_400_000))
        assertEquals(false, ScriptEngine.rootCacheFresh(false, 0, t))
    }
}

/** 冷状态和没配好分开(2026-12-21 真机发现): 跑通过的通道冷了只请小窗, 不许再递清单。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], qualifiers = "zh")
class TermuxChannelTest {
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private val t = 1_797_000_000_000L

    @Test fun fourSituationsDecideRight() {
        // 冷 + 跑通过: 只请打开/小窗, 哪种死法都一样
        for (f in TermuxChannel.Failure.values())
            assertEquals(TermuxChannel.Action.JUST_OPEN,
                TermuxChannel.action(TermuxChannel.Evidence.PROVEN, false, f))
        // 迁移洞: 没落盘记录但两项授权齐全, 老使用者多半早就配过,
        // 冷了也只请小窗, 不许因为空记录就重递清单
        assertEquals(TermuxChannel.Evidence.LIKELY, TermuxChannel.evidence(false, true, true))
        for (f in TermuxChannel.Failure.values())
            assertEquals(TermuxChannel.Action.JUST_OPEN,
                TermuxChannel.action(TermuxChannel.Evidence.LIKELY, false, f))
        // 旁证推错了有兜底: 打开了实测还是不通, 升级清单, 只配一半的不会没人管
        assertEquals(TermuxChannel.Action.ESCALATE,
            TermuxChannel.action(TermuxChannel.Evidence.LIKELY, true, TermuxChannel.Failure.NO_ANSWER))
        assertEquals(TermuxChannel.Action.ESCALATE,
            TermuxChannel.action(TermuxChannel.Evidence.LIKELY, true, TermuxChannel.Failure.LAUNCH_BLOCKED))
        // 授权不齐: 一点证据都没有, 完整清单照旧, 带了 termux_opened 也一样
        assertEquals(TermuxChannel.Evidence.NONE, TermuxChannel.evidence(false, false, true))
        assertEquals(TermuxChannel.Evidence.NONE, TermuxChannel.evidence(false, true, false))
        assertEquals(TermuxChannel.Evidence.NONE, TermuxChannel.evidence(false, false, false))
        assertEquals(TermuxChannel.Evidence.PROVEN, TermuxChannel.evidence(true, false, false))
        for (f in TermuxChannel.Failure.values()) {
            assertEquals(TermuxChannel.Action.FULL_COLD,
                TermuxChannel.action(TermuxChannel.Evidence.NONE, false, f))
            assertEquals(TermuxChannel.Action.FULL_COLD,
                TermuxChannel.action(TermuxChannel.Evidence.NONE, true, f))
        }
        // 打开了、实测还是不通: 这时才升级
        assertEquals(TermuxChannel.Action.ESCALATE,
            TermuxChannel.action(TermuxChannel.Evidence.PROVEN, true, TermuxChannel.Failure.NO_ANSWER))
        assertEquals(TermuxChannel.Action.ESCALATE,
            TermuxChannel.action(TermuxChannel.Evidence.PROVEN, true, TermuxChannel.Failure.LAUNCH_BLOCKED))
        // 还被标着已停止不升级: 真打开过标记就会清, 没打开测不出配置
        assertEquals(TermuxChannel.Action.JUST_OPEN,
            TermuxChannel.action(TermuxChannel.Evidence.PROVEN, true, TermuxChannel.Failure.STOPPED))
        assertEquals(TermuxChannel.Action.JUST_OPEN,
            TermuxChannel.action(TermuxChannel.Evidence.LIKELY, true, TermuxChannel.Failure.STOPPED))
    }

    @Test fun reinstallInvalidatesMemory() {
        val cur = TermuxChannel.Identity("com.termux", 1234L)
        assertTrue(TermuxChannel.matches("com.termux", 1234L, cur))
        // 卸载重装/换 ZeroTermux: 包名一样, 首次安装时间对不上, 旧账不能算它的
        assertEquals(false, TermuxChannel.matches("com.termux", 1111L, cur))
        assertEquals(false, TermuxChannel.matches("", 0L, cur))
        assertEquals(false, TermuxChannel.matches("com.other", 1234L, cur))
    }

    @Test fun justOpenForbidsChecklistAndAsksSmallWindow() {
        val m = TermuxChannel.justOpenMessage("等了二十秒没动静。", t,
            TermuxChannel.Failure.NO_ANSWER, userSaysOpened = false, askedBefore = false,
            suDenied = false)
        // 小窗是主解法, 通知是退路; 配置命令一个字都不许出现
        for (k in listOf("小窗", "最近任务", "各家略有不同", "配置不用重做", "一辈子一次",
            "绝对不要把配置清单再递一遍", "termux_opened", "亲口说"))
            assertTrue("冷状态话缺 $k", m.contains(k))
        assertEquals(false, m.contains("termux-setup-storage"))
        assertEquals(false, m.contains("NYRAL_SETUP_DONE"))
        assertTrue(m.startsWith("[Termux 没接单"))
        // 同一轮已经请过: 不许再催使用者开一次, 先看他回没回话
        val again = TermuxChannel.justOpenMessage("x。", t, TermuxChannel.Failure.NO_ANSWER,
            false, askedBefore = true, suDenied = false)
        assertTrue(again.contains("别再让他开一次"))
        assertTrue(TermuxChannel.askStillOpen(t, t + 3600_000))
        assertEquals(false, TermuxChannel.askStillOpen(t, t + TermuxChannel.ASK_EPISODE_MS + 1))
    }

    @Test fun escalateChecksVisibilityBeforeConfig() {
        val m = TermuxChannel.escalateMessage("等了二十秒没动静。", t,
            TermuxShell.setupChecklist(true, true, copied = true))
        // 先分清小窗可见没有, 可见还不通才重查配置, 并且说清为什么这次要重跑
        assertTrue(m.indexOf("先别递下面的清单") < m.indexOf("termux-setup-storage"))
        for (k in listOf("小窗里可见", "为什么这次要重跑", "不是每次打开 Termux 都要配",
            "termux-setup-storage", "重新实测"))
            assertTrue("升级话缺 $k", m.contains(k))
        // 授权被收只补授权, 里面那一行不重跑
        val r = TermuxChannel.revokedMessage(permGranted = false, allFiles = true, t)
        assertTrue(r.contains("Termux 命令")); assertTrue(r.contains("小窗"))
        assertEquals(false, r.contains("termux-setup-storage"))
        assertEquals(false, r.contains("所有文件访问」重新打开"))
    }

    @Test fun likelyConfiguredAsksSmallWindowOnlyAndTrustsSession() {
        // 老使用者迁移档: 没记录、授权齐全。只请小窗, 配置命令一个字都不许出现,
        // 并且写清空记录盖不过会话里刚跑通过的事实
        val m = TermuxChannel.justOpenMessage("等了二十秒没动静。", null,
            TermuxChannel.Failure.NO_ANSWER, userSaysOpened = false, askedBefore = false,
            suDenied = false)
        for (k in listOf("小窗", "空记录不等于没配过", "新版本才开始记的", "两项授权",
            "这次对话里 env=termux 已经成功跑过", "铁证", "只配了一半也不会没人管",
            "绝对不要把配置清单再递一遍", "termux_opened"))
            assertTrue("旁证档话缺 $k", m.contains(k))
        assertEquals(false, m.contains("termux-setup-storage"))
        assertEquals(false, m.contains("NYRAL_SETUP_DONE"))
        // 打开了还是不通才升级, 并且说清上一轮为什么没让他重配
        val e = TermuxChannel.escalateMessage("等了二十秒没动静。", null,
            TermuxShell.setupChecklist(true, true, copied = true))
        for (k in listOf("只配了一半", "先别递下面的清单", "termux-setup-storage",
            "不是每次打开 Termux 都要配"))
            assertTrue("旁证升级话缺 $k", e.contains(k))
        // 全清单那条也得给会话事实留门: 刚跑通过就跳过粘贴那步
        val c = TermuxShell.coldMessage("十秒没动静。", copied = true, suDenied = false)
        assertTrue(c.contains("这次对话里 env=termux 已经成功跑过"))
        assertTrue(c.indexOf("跳过下面第 1 步") < c.indexOf("1. 打开 Termux"))
    }

    @Test fun packageDefaultsPadNoninteractiveUnlessSheWroteHerOwn() {
        // 清数据重装实证: openssl.cnf 覆盖提示在没键盘的环境里吃 EOF 报错, 包留半成品
        val d = TermuxShell.packageDefaults(listOf("pkg install python"))
        assertTrue(d.frontend && d.apt && d.dpkg)
        val sh = d.shell()
        for (k in listOf("DEBIAN_FRONTEND=noninteractive", "Assume-Yes", "--force-confdef",
            "--force-confold", "APT_CONFIG", "export -f dpkg"))
            assertTrue("默认值缺 $k", sh.contains(k))
        // 她自己写了就听她的: 想用新版配置覆盖, 工具不许把 confold 顶回去
        val hers = TermuxShell.packageDefaults(listOf("apt-get install -y -o Dpkg::Options::=--force-confnew openssl"))
        assertEquals(false, hers.apt); assertEquals(false, hers.dpkg); assertTrue(hers.frontend)
        val full = TermuxShell.packageDefaults(listOf("DEBIAN_FRONTEND=noninteractive apt-get install -y --force-confold python"))
        assertEquals(false, full.any); assertEquals("", full.shell())
        // 脚本文件里写的参数也算数
        assertEquals(false, TermuxShell.packageDefaults(listOf("bash x.sh", "export DEBIAN_FRONTEND=dialog")).frontend)
        assertTrue(TermuxShell.packageDefaults(listOf("echo \$DEBIAN_FRONTEND \$APT_CONFIG; pkg install x")).any)
        // 看守脚本真带上了这层环境(官方通道/root 桥/后台登记共用一处)
        val w = TermuxShell.watchScript("abc", java.io.File("/tmp/d"), script = "pkg install python")
        assertTrue(w.contains("DEBIAN_FRONTEND=noninteractive"))
        assertTrue(w.indexOf("DEBIAN_FRONTEND") < w.indexOf("script.sh"))
    }

    @Test fun confirmationNoteOnlyForPackageWork() {
        val n = TermuxShell.packageDefaultsNote(ctx, listOf("pkg install python"))
        for (k in listOf("命令本身一个字没改", "保留你改过的那份", ".dpkg-dist", "听它的"))
            assertTrue("确认框账缺 $k", n.contains(k))
        // 直接 dpkg 和卸载也算装包类; 普通命令、引号里的字眼不加戏
        assertTrue(TermuxShell.packageDefaultsNote(ctx, listOf("dpkg -i x.deb")).isNotEmpty())
        assertTrue(TermuxShell.packageDefaultsNote(ctx, listOf("pkg uninstall tree")).isNotEmpty())
        assertEquals("", TermuxShell.packageDefaultsNote(ctx, listOf("pkg list-installed | head")))
        assertEquals("", TermuxShell.packageDefaultsNote(ctx, listOf("dpkg -L bash")))
        assertEquals("", TermuxShell.packageDefaultsNote(ctx, listOf("python3 -c 'print(1)'")))
        assertEquals("", TermuxShell.packageDefaultsNote(ctx, listOf("echo \"pkg install python\"")))
        // 她把参数写全了, 工具一层没垫, 就不出这句账
        assertEquals("", TermuxShell.packageDefaultsNote(ctx,
            listOf("DEBIAN_FRONTEND=noninteractive apt-get install -y --force-confold python")))
    }

    @Test fun checklistWarnsAboutPermissionToastAndRestartsByDefault() {
        val c = TermuxShell.setupChecklist(true, true, copied = true)
        // 英文提示不是报错; 弹窗各版本不同不写死; 划掉重开是默认动作, 后面接小窗
        for (k in listOf("Please grant permissions", "正常的招呼", "不是报错", "允许管理所有文件",
            "各家各版本长得不一样", "从最近任务里划掉", "自己杀掉自己再拉起来", "多划一次没坏处",
            "默认动作"))
            assertTrue("清单缺 $k", c.contains(k))
        assertTrue(c.indexOf("NYRAL_SETUP_DONE 之后") < c.indexOf("小窗"))
        // 不按安卓版本分话术
        assertEquals(false, c.contains("安卓 12")); assertEquals(false, c.contains("安卓 17"))
        val cold = TermuxShell.coldMessage("十秒没动静。", copied = true, suDenied = false)
        // 冷状态和清单共用粘贴/重启两步: 同一份话术, 不再各写一份咬出分歧
        for (k in listOf("正常的招呼", "不是报错", "从最近任务里划掉", "自己杀掉自己再拉起来"))
            assertTrue("冷状态清单缺 $k", cold.contains(k))
        assertTrue(cold.indexOf("1. 打开 Termux") < cold.indexOf("2. 看见 NYRAL_SETUP_DONE"))
        assertTrue(cold.indexOf("2. 看见 NYRAL_SETUP_DONE") < cold.indexOf("把 Termux 开成小窗挂在屏幕边上"))
    }
}

/** Termux 长命令进度与看门狗(2026-12-21): 门槛、识别、编译不误杀、话术。 */
class TermuxWatchTest {
    private fun monitor(script: String, patient: Boolean = false, timeout: Long = 600_000,
                        sink: MutableList<String> = mutableListOf()) =
        TermuxWatch.Monitor(script, timeout, patient, 0L,
            progressLabel = { el, d -> "Termux $el · $d" },
            quietLabel = { "$it 没新输出" }, noOutputLabel = "还没输出",
            sink = { sink.add(it) })

    @Test fun networkCommandsRecognizedPlainOnesLeftAlone() {
        for (s in listOf("proot-distro install debian", "pkg install -y python",
            "pip install requests", "python3 -m pip install x", "curl -LO https://x/y.tgz",
            "git clone https://github.com/a/b", "npm install", "wget https://x/y"))
            assertTrue(s, TermuxWatch.looksNetwork(s))
        // 编译和本地活儿不招看门狗, 引号和注释里的字眼也不算
        for (s in listOf("gcc -O2 -o app main.c", "make -j4", "python3 crunch.py",
            "echo \"pip install x\"", "# curl https://x\nls", "tar xf a.tgz"))
            assertTrue(s, !TermuxWatch.looksNetwork(s))
        // 脚本名字看不出来, 输出露了下载痕迹也算
        assertTrue(TermuxWatch.outputLooksNetwork("Downloading debian-rootfs.tar.xz"))
        assertTrue(!TermuxWatch.outputLooksNetwork("compiling main.c\nlinking"))
    }

    @Test fun silenceStopsNetworkButNeverCompile() {
        val m = monitor("proot-distro install debian")
        assertTrue(!m.tick(1_000, "Downloading rootfs...\n", 22))
        assertTrue(!m.tick(60_000, "Downloading rootfs...\n", 22))
        assertTrue(!m.tick(119_000, "Downloading rootfs...\n", 22))
        assertTrue(m.tick(122_000, "Downloading rootfs...\n", 22))
        assertEquals(TermuxWatch.Trip.SILENCE, m.snapshot!!.trip)
        assertTrue(m.snapshot!!.quietMs >= 120_000)
        // 编译安静九分钟也只是进度行报一句, 工具没资格猜它挂了
        val c = monitor("gcc -O2 -o app huge.c")
        assertTrue(!c.tick(1_000, "", 0))
        assertTrue(!c.tick(300_000, "", 0))
        assertTrue(!c.tick(540_000, "", 0))
        // 使用者拍板接着跑, 联网命令安静多久都不打断
        val p = monitor("curl -LO https://x/y", patient = true)
        assertTrue(!p.tick(1_000, "  1%\n", 5))
        assertTrue(!p.tick(500_000, "  1%\n", 5))
        // 超时本身就快到了不抢戏(内部 apt-get update 只有 120 秒)
        val t = monitor("apt-get update", timeout = 120_000)
        assertTrue(!t.tick(1_000, "Hit:1 https://x\n", 18))
        assertTrue(!t.tick(121_000, "Hit:1 https://x\n", 18))
    }

    @Test fun crawlingPercentTripsSteadyProgressDoesNot() {
        // 进度条每秒刷新, 安静判定永远不触发; 九十秒只爬两个点、还要大半个钟头才停
        val m = monitor("curl -# -LO https://x/big.tgz")
        var tripped = false
        for (sec in 1..200) {
            val pct = 5.0 + sec * 2.0 / 90.0
            if (m.tick(sec * 1000L, "\r##### %5.1f%%".format(pct), sec * 40L)) { tripped = true; break }
        }
        assertTrue(tripped)
        assertEquals(TermuxWatch.Trip.CRAWLING, m.snapshot!!.trip)
        assertTrue(m.snapshot!!.etaSec!! > 1200)
        // 正常慢网: 九十秒爬二十个点, 几分钟就完, 不插手
        val ok = monitor("curl -# -LO https://x/big.tgz")
        for (sec in 1..300) {
            val pct = (sec * 20.0 / 90.0).coerceAtMost(99.0)
            assertTrue(!ok.tick(sec * 1000L, "\r##### %5.1f%%".format(pct), sec * 40L))
        }
        // 换了下一个文件百分比往回跳, 旧样本作废, 不能把两段下载拼成一段误判
        val two = monitor("pip install a b")
        assertTrue(!two.tick(1_000, "Downloading a 90%\n", 20))
        assertTrue(!two.tick(50_000, "Downloading a 95%\n", 40))
        assertTrue(!two.tick(60_000, "Downloading b 3%\n", 60))
        assertTrue(!two.tick(140_000, "Downloading b 40%\n", 80))
    }

    @Test fun progressShowsLastLineThenQuietTime() {
        val lines = mutableListOf<String>()
        val m = monitor("proot-distro install debian", sink = lines)
        m.tick(1_000, "Downloading rootfs\n", 19)
        m.tick(3_000, "Downloading rootfs\n", 19)
        assertTrue("前五秒不该加戏", lines.isEmpty())
        // \r 刷新的进度条取最新那段, ANSI 剥掉
        m.tick(8_000, "Downloading\n\r\u001B[32m## 12.3% 45 KB/s\u001B[0m", 60)
        assertTrue(lines.last().contains("12.3%") && lines.last().contains("45 KB/s"))
        assertTrue(!lines.last().contains("\u001B"))
        m.tick(40_000, "Downloading\n\r\u001B[32m## 12.3% 45 KB/s\u001B[0m", 60)
        assertTrue(lines.last().contains("没新输出"))
        assertEquals("3:20", TermuxWatch.fmtClock(200_000))
        assertEquals(12.3, TermuxWatch.percentOf("## 12.3% 45 KB/s")!!, 0.01)
        assertNull(TermuxWatch.percentOf("no percent here 300%"))
    }

    @Test fun stoppedMessageGivesNumbersAndChoices() {
        val s = TermuxWatch.Snapshot(TermuxWatch.Trip.SILENCE, 185_000, 122_000, 4096,
            "Downloading debian-rootfs.tar.xz", null, null)
        val msg = TermuxWatch.stoppedMessage("Termux", s, "Downloading debian-rootfs.tar.xz\n")
        for (k in listOf("不是装不了", "开代理", "镜像", "\"continue_slow\":true",
            "进程组干净停掉", "不要自己连环重试", "debian-rootfs"))
            assertTrue("中间态缺 $k", msg.contains(k))
        // 不预设使用者在哪儿
        assertTrue(!msg.contains("国内直连") && !msg.contains("翻墙"))
    }
}

/** 后台登记与巡逻(2026-12-21): 租约、满核判定、逃逸者、升权识别、扫描解析。 */
class BgProcsTest {
    private fun entry(longCompute: Boolean = false, leaseUntil: Long = 10L * 3600_000) =
        BgProcs.Entry("a1", 123, "termux", false, "测试", 0L, leaseUntil, longCompute,
            "/tmp/log", false, lastCpuTicks = 0, lastSampleAt = 0L, lastLogBytes = 0, lastGrowthAt = 0L)

    @Test fun leaseDefaultsAndCap() {
        assertEquals(120, BgProcs.leaseMinutes(0))
        assertEquals(120, BgProcs.leaseMinutes(-5))
        assertEquals(30, BgProcs.leaseMinutes(30))
        assertEquals(720, BgProcs.leaseMinutes(99999))
    }

    @Test fun hotNeedsSustainedFullCoreAndNoOutput() {
        val e = entry(); e.lastSampleAt = 60_000
        // 十分钟烧满一核、日志没长: 停
        assertEquals(BgProcs.Verdict.HOT, BgProcs.judgeEntry(e, 660_000, 0.97, 100))
        // 同样满核但日志在长(真在下东西/出结果): 不碰
        assertEquals(BgProcs.Verdict.KEEP, BgProcs.judgeEntry(e, 660_000, 0.97, 500_000))
        // 忙但没满: 不碰
        assertEquals(BgProcs.Verdict.KEEP, BgProcs.judgeEntry(e, 660_000, 0.5, 100))
        // 样本间隔太短不判, 刚起步的一阵风不算持续
        assertEquals(BgProcs.Verdict.KEEP, BgProcs.judgeEntry(e, 180_000, 1.0, 100))
        // 到期就是到期, 跟 CPU 无关
        assertEquals(BgProcs.Verdict.EXPIRED,
            BgProcs.judgeEntry(entry(leaseUntil = 600_000), 600_001, 0.0, 0))
        // 长计算: 满核一小时没产出还不动, 两小时没长过才动手
        val l = entry(longCompute = true); l.lastSampleAt = 60_000
        assertEquals(BgProcs.Verdict.KEEP, BgProcs.judgeEntry(l, 3600_000, 1.0, 0))
        l.lastSampleAt = 7000_000
        assertEquals(BgProcs.Verdict.HOT, BgProcs.judgeEntry(l, 7600_000, 1.0, 0))
        // CPU 区间换算: 100Hz 下十分钟烧满一核就是 60000 ticks
        assertEquals(1.0, BgProcs.cpuCores(0, 1000, 60000, 601_000, 100)!!, 0.01)
        assertNull(BgProcs.cpuCores(-1, 0, 60000, 600_000, 100))
    }

    @Test fun escapeeHotOrLongResidentGetsStopped() {
        val s = BgProcs.Suspect(9, "termux", "t1", "python3", 100, 0L,
            lastCpuTicks = 0, lastSampleAt = 60_000)
        assertEquals(BgProcs.Verdict.KEEP, BgProcs.judgeSuspect(s, 300_000, 0.1))
        assertEquals(BgProcs.Verdict.HOT, BgProcs.judgeSuspect(s, 660_000, 0.95))
        // 闲着的也别永久住下, 半小时宽限够使用者发现她忘了登记的服务了
        assertEquals(BgProcs.Verdict.ESCAPEE_IDLE, BgProcs.judgeSuspect(s, 1800_001, 0.0))
    }

    @Test fun escalationInCommandPositionOnly() {
        for (s in listOf("su -c id", "tsu", "sudo apt update", "cd /tmp && su -c 'x'",
            "nohup su -c loop &", "/data/data/com.termux/files/usr/bin/su"))
            assertTrue(s, BgProcs.escalates(s))
        for (s in listOf("echo su", "ls /su", "grep sudo file", "python3 su.py", "result=\$(id)"))
            assertTrue(s, !BgProcs.escalates(s))
        assertTrue(BgProcs.looksBackgrounding("nohup python3 x.py &"))
        assertTrue(BgProcs.looksBackgrounding("setsid sleep 9"))
        assertTrue(!BgProcs.looksBackgrounding("ls && echo ok"))
    }

    @Test fun scanParsingAndColdChannel() {
        val out = "[Termux] exit=0\nNYRAL_PROC 19083 19083 60000 12345 NYRAL_BG_ID=abc123 python3\n" +
            "NYRAL_PROC 19090 19083 12 12346 NYRAL_TASK_ID=t9 sh\nNYRAL_CLK=100\nNYRAL_SCAN_DONE\n"
        val (procs, clk) = BgProcs.parseScan(out)!!
        assertEquals(2, procs.size); assertEquals(100L, clk)
        assertEquals("NYRAL_BG_ID=abc123", procs[0].marker)
        assertEquals(60000L, procs[0].cpuTicks)
        // 通道冷了的返回值里没有扫描完成标记, 巡逻必须跳过而不是拿空表清册
        assertNull(BgProcs.parseScan("[Termux 没接单] 它现在没在运行"))
        assertTrue(BgProcs.SCAN_SCRIPT.contains("NYRAL_TASK_ID"))
    }
}
