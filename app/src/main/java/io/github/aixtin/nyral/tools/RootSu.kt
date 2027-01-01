package io.github.aixtin.nyral.tools

import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.now

/**
 * root 命令的视野(2026-12-21 真机发现)。
 *
 * 安卓给每个应用隔了一间屋子(挂载命名空间): Nyral 的视图里 /data/data/ 底下
 * 只有它自己和几个系统应用, 别家的数据目录被整个摘掉了。SukiSU/KernelSU/Magisk
 * 的 su 默认继承调用方的视图, 所以普通 su 拿到的是权限, 不是视野——身份是 root,
 * 眼睛还是 Nyral 的眼睛。实际撞上的情况: Termux 预检查不到 bash, 把「我看不见」
 * 误报成了「它没解压」, 一个用了很久的老环境被说成从没打开过。
 *
 * `su -M`(mount-master)是这三家都认的正门, 在全局视图里跑, 别家数据、共享
 * 存储、Nyral 自己的文件都看得见(真机逐项实测过)。这里的分寸是: 门禁
 * 弹出来、确认框把话说清, 使用者还点确认就是他自己的事——所以这里不另加锁,
 * 只管把眼睛给对。
 *
 * 不认 -M 的 su(老式 SuperSU 一类)探一次就记下来退回普通 su, 不每条命令都探。
 * 认了就一直算数; 没认只记五分钟, 因为探那一下超时或 su 当时抽风, 长得和
 * 「不认这个参数」一模一样, 不值得为一次抽风瞎一整个进程周期。
 *
 * `nsenter -t 1 -m` 借 init 的视图实测也通, 但没拿它当退路: 每条命令外面多裹
 * 一层, 引号、进程组、取消那套全得重新想, 而不认 -M 的 su 这年头基本绝迹了。
 * 退回普通 su 时调用方必须知道自己是半瞎的(globalView() 为 false), 看不见
 * 的东西不许报成不存在。
 */
object RootSu {
    @Volatile private var master: Boolean? = null
    @Volatile private var checkedAt = 0L

    /** 命令形态, 单独抽出来方便单测。 */
    internal fun argv(cmd: String, global: Boolean): Array<String> =
        if (global) arrayOf("su", "-M", "-c", cmd) else arrayOf("su", "-c", cmd)

    /** 缓存还算不算数: 认了一直算, 没认五分钟后再探(理由见类注释)。 */
    internal fun cacheFresh(ok: Boolean?, at: Long, now: Long): Boolean =
        ok != null && at > 0 && (ok || now - at < 300_000)

    /** 这台机器的 su 认不认全局视图。调用方都已确认拿到了 root, 这里只问方言。 */
    fun globalView(): Boolean {
        if (cacheFresh(master, checkedAt, System.currentTimeMillis())) return master == true
        synchronized(this) {
            if (cacheFresh(master, checkedAt, System.currentTimeMillis())) return master == true
            val ok = try {
                val p = ProcessBuilder("su", "-M", "-c", "id").redirectErrorStream(true).start()
                if (!p.waitFor(4000, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); false }
                else p.inputStream.readBytes().toString(Charsets.UTF_8).contains("uid=0")
            } catch (_: Exception) { false }
            master = ok; checkedAt = System.currentTimeMillis()
            return ok
        }
    }

    /** 一条 root 命令该怎么起: 认 -M 就带全局视图, 不认退回普通 su。 */
    fun command(cmd: String): Array<String> = argv(cmd, globalView())
}
