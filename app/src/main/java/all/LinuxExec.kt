@file:Suppress(
    "InvalidPackageDeclaration", // all/ 目录沿用 io.github.aixtin.nyral 包名, 与同目录既有文件一致
    "TooManyFunctions", // 安装/状态/执行/清理集中在本文件, 属有意聚合
    "LongMethod", "CyclomaticComplexMethod", "ReturnCount", // exec 是进程生命周期编排, 拆碎反而难读
    "MagicNumber", // 超时/缓冲区/信号都是就地字面量, 抽成常量反而要来回翻
    "TooGenericExceptionCaught", // 进程操作出任何异常都只能降级成错误文本, 不按类型分支
    "LoopWithTooManyJumpStatements"
)

package io.github.aixtin.nyral

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 2026-12-04: 本机 Linux 工位 (proot + Alpine rootfs)
 *
 * 定位: 给 AI 一块本地能执行的地板, 用来干一次性小活 —— 装包、写脚本、抓数据,
 * 不必每次都绕 SSH 借远端的手。不是常驻服务: 每次调用起一个进程, 用完即退。
 *
 * 边界: 容器只能看到 rootfs + workspace + /proc。App 的其它私有目录不进挂载表,
 * 所以它搞坏的上限是自己那块 rootfs —— 删掉重解压约 1-2 秒, 不心疼。
 */
internal object LinuxExec {
    private const val ROOTFS_REL = "linux/rootfs"
    private const val WORK_REL = "linux/workspace"
    private const val TMP_REL = "linux/tmp"
    private const val ASSET_ROOTFS = "alpine.tgz"
    internal const val DEFAULT_TIMEOUT = 60
    private const val MAX_TIMEOUT = 600
    private const val MAX_OUT = 40000
    private const val DNS_PRIMARY = "223.5.5.5"
    private const val DNS_BACKUP = "119.29.29.29"

    // apk 源: 官方 dl-cdn 在国内实测传到一半就卡死, 症状是 apk add 直接超时, 毫无线索
    private const val APK_MIRROR = "mirrors.aliyun.com"

    private fun nativeDir(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir)
    private fun rootfs(ctx: Context) = File(ctx.filesDir, ROOTFS_REL)
    private fun work(ctx: Context) = File(ctx.filesDir, WORK_REL)
    private fun tmp(ctx: Context) = File(ctx.filesDir, TMP_REL)

    /** Alpine 主次版本号 (3.20.3 -> 3.20), apk 源路径要用; 读不到返回 null */
    private fun alpineVersion(root: File): String? {
        val f = File(root, "etc/alpine-release")
        if (!f.exists()) return null
        val v = runCatching { f.readText().trim() }.getOrNull().orEmpty()
        return if (v.count { it == '.' } >= 1) v.substringBeforeLast('.') else null
    }

    /**
     * 环境是否就绪: 认 /bin/busybox 这个实体文件。
     * 不能用 /bin/sh —— Alpine 里它是绝对符号链接 /bin/busybox, File.exists() 会在 Android 宿主上
     * 解析该绝对路径并失败, 于是解压明明成功也会被判成"缺 /bin/sh"。
     */
    fun ready(ctx: Context): Boolean = File(rootfs(ctx), "bin/busybox").exists()

    fun status(ctx: Context): String {
        val root = rootfs(ctx)
        val nd = nativeDir(ctx)
        val proot = File(nd, "libproot.so")
        if (!proot.exists()) return "本地环境不可用: 找不到 proot 二进制 (${proot.absolutePath})"
        if (!File(root, "bin/busybox").exists()) return "本地环境未安装。首次调用 linux_exec 会自动解压, 也可用 linux_env(action=reset) 现在装"
        val ver = File(root, "etc/alpine-release").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        return buildString {
            appendLine("本地 Linux 已就绪")
            appendLine("发行版: Alpine ${ver.ifEmpty { "(未知)" }}")
            appendLine("rootfs: ${root.absolutePath} (${dirSize(root) / 1024 / 1024} MB)")
            appendLine("工作区: ${work(ctx).absolutePath} → 容器内 /workspace")
        }.trim()
    }

    fun reset(ctx: Context): String {
        val root = rootfs(ctx)
        root.deleteRecursively()
        work(ctx).deleteRecursively()
        tmp(ctx).deleteRecursively()
        val err = install(ctx)
        return err ?: status(ctx)
    }

    /**
     * 解压 rootfs 并做最小初始化。返回 null 表示成功。
     * 用系统 toybox tar —— 比在 Kotlin 里手写 tar 解析可靠, 且 /system/bin 天然可执行。
     */
    private fun install(ctx: Context): String? {
        val root = rootfs(ctx)
        runCatching {
            root.mkdirs()
            work(ctx).mkdirs()
            tmp(ctx).mkdirs()
        }
        val tgz = File(ctx.cacheDir, ASSET_ROOTFS)
        try {
            ctx.assets.open(ASSET_ROOTFS).use { i ->
                tgz.outputStream().use { o -> i.copyTo(o, 64 * 1024) }
            }
        } catch (e: Exception) {
            return "释放 rootfs 失败: ${e.message}"
        }
        if (tgz.length() < 1024) return "rootfs 资源异常(${tgz.length()} 字节)"
        val p = try {
            ProcessBuilder("/system/bin/tar", "-xPzf", tgz.absolutePath, "-C", root.absolutePath)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            tgz.delete()
            return "无法启动解压进程: ${e.message}"
        }
        val log = runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")
        val fin = runCatching { p.waitFor(120, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!fin) {
            p.destroyForcibly()
            tgz.delete()
            return "解压超时"
        }
        if (p.exitValue() != 0) {
            tgz.delete()
            return "解压失败 rc=${p.exitValue()}: ${log.take(200)}"
        }
        tgz.delete()
        if (!File(root, "bin/busybox").exists()) return "解压后缺少 /bin/busybox, rootfs 包可能损坏"
        // Android 没有 /etc/resolv.conf (DNS 走 netd), 容器里得自己写一份
        File(root, "etc").mkdirs()
        File(root, "etc/resolv.conf").writeText("nameserver $DNS_PRIMARY\nnameserver $DNS_BACKUP\n")
        // 默认源换国内镜像, 否则装包在某些网络下会挂死在传输上
        alpineVersion(root)?.let { v ->
            File(root, "etc/apk/repositories").writeText(
                "https://$APK_MIRROR/alpine/v$v/main\nhttps://$APK_MIRROR/alpine/v$v/community\n"
            )
        }
        return null
    }

    /** 在容器里执行一条命令。cmd 直接交给 /bin/sh -c, 支持管道与重定向 */
    fun exec(ctx: Context, cmd: String, timeoutSec: Int): ExecResult {
        val t0 = System.currentTimeMillis()
        val root = rootfs(ctx)
        val nd = nativeDir(ctx)
        if (!File(nd, "libproot.so").exists()) {
            return ExecResult("本地环境不可用: 缺少 proot 二进制", -1, 0, 0, 0, cause = "env")
        }
        if (!File(root, "bin/busybox").exists()) {
            val err = install(ctx)
            if (err != null) {
                return ExecResult("本地环境准备失败: $err", -1, 0, 0, 0, cause = "env")
            }
        }

        // resolv.conf 是 rootfs 里的静态文件 (不在挂载表内), 旧环境可能缺, 缺了容器里就解析不了域名
        val resolv = File(root, "etc/resolv.conf")
        if (!resolv.exists()) {
            runCatching {
                resolv.parentFile?.mkdirs()
                resolv.writeText("nameserver $DNS_PRIMARY\nnameserver $DNS_BACKUP\n")
            }
        }
        val to = timeoutSec.coerceIn(1, MAX_TIMEOUT)
        val pb = ProcessBuilder(
            File(nd, "libproot.so").absolutePath,
            "-r", root.absolutePath,
            "-0",
            "-w", "/workspace",
            "-b", work(ctx).absolutePath + ":/workspace",
            "-b", "/proc:/proc",
            "/bin/sh", "-c",
            "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; " +
                "export HOME=/workspace; " +
                cmd
        )
        // 清空继承来的环境变量: 不把 App 侧的 token/密钥路径带进容器
        val env = pb.environment()
        env.clear()
        env["PATH"] = "/system/bin:/system/xbin"
        env["LD_LIBRARY_PATH"] = nd.absolutePath
        env["PROOT_LOADER"] = File(nd, "libproot-loader.so").absolutePath
        env["PROOT_TMP_DIR"] = tmp(ctx).absolutePath
        env["HOME"] = work(ctx).absolutePath
        env["TERM"] = "dumb"
        env["LANG"] = "C.UTF-8"

        val p = try {
            pb.start()
        } catch (e: Exception) {
            return ExecResult(
                "无法启动本地容器: ${e.message}\n(若是 EACCES/avc denied, 说明系统不允许从私有目录执行, 需要换部署方式)",
                -1, System.currentTimeMillis() - t0, 0, 0, cause = "exec"
            )
        }
        val outBuf = StringBuilder()
        val errBuf = StringBuilder()
        val tOut = Thread { runCatching { outBuf.append(p.inputStream.bufferedReader().readText()) } }
        val tErr = Thread { runCatching { errBuf.append(p.errorStream.bufferedReader().readText()) } }
        tOut.isDaemon = true
        tErr.isDaemon = true
        tOut.start()
        tErr.start()

        val done = runCatching { p.waitFor(to.toLong(), TimeUnit.SECONDS) }.getOrDefault(false)
        if (!done) {
            runCatching { p.destroyForcibly() }
            killStrays(root.absolutePath)
            runCatching { p.waitFor(2, TimeUnit.SECONDS) }
        }
        // proot 的子进程 (apk/curl 之类) 经常比父进程活得久, 会一直占着 rootfs 里的 apk 数据库锁,
        // 下一次调用就报 Resource temporarily unavailable; 所以退出后按 rootfs 路径扫一遍清理
        killStrays(root.absolutePath)
        tOut.join(2000)
        tErr.join(2000)

        val dur = System.currentTimeMillis() - t0
        val out = outBuf.toString()
        val err = errBuf.toString()
        val code = if (!done) -1 else runCatching { p.exitValue() }.getOrDefault(-1)
        val cause = when {
            !done -> "timeout"
            code == 0 -> "ok"
            code == 126 -> "exec"
            code == 127 -> "notfound"
            else -> "rc"
        }
        val body = buildString {
            if (out.isNotEmpty()) append(out)
            if (err.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("[stderr]\n").append(err)
            }
        }.ifBlank { "(无输出)" }

        return ExecResult(
            text = clipOut(body),
            exit = code,
            durMs = dur,
            outBytes = out.toByteArray().size,
            errBytes = err.toByteArray().size,
            timedOut = !done,
            cause = cause
        )
    }

    /** 扫 /proc 清掉本 App 残留的容器进程 (proot 及 apk/curl 子进程), 它们会占住 rootfs 里的锁 */
    private fun killStrays(rootPath: String) {
        val me = android.os.Process.myPid()
        val marks = arrayOf(rootPath, "libproot.so", "apk add", "apk update")
        val dirs = File("/proc").listFiles() ?: return
        for (d in dirs) {
            val pid = d.name.toIntOrNull() ?: continue
            if (pid == me) continue
            val raw = runCatching { File(d, "cmdline").readBytes() }.getOrNull() ?: continue
            if (raw.isEmpty()) continue
            val line = String(raw).replace('\u0000', ' ')
            if (marks.any { line.contains(it) }) {
                runCatching { android.os.Process.sendSignal(pid, 9) }
            }
        }
    }

    /** 头尾截断: 超阈值时保留开头和结尾, 中间给省略提示 (与 ssh_run 的成本模型一致) */
    private fun clipOut(s: String): String {
        val bytes = s.toByteArray()
        if (bytes.size <= MAX_OUT) return s
        val head = s.take(12000)
        val tail = s.takeLast(6000)
        return "$head\n\n... [省略 ${bytes.size - 18000} 字节, 共 ${bytes.size} 字节; 用 grep/head/tail 精确定位] ...\n\n$tail"
    }

    private fun dirSize(dir: File): Long {
        var sum = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        var guard = 0
        while (stack.isNotEmpty() && guard < 20000) {
            val f = stack.removeLast()
            guard++
            if (f.isDirectory) f.listFiles()?.forEach { stack.addLast(it) } else sum += f.length()
        }
        return sum
    }
}
