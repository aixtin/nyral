package io.github.aixtin.nyral.model

import android.content.Context
import android.content.SharedPreferences
import io.github.aixtin.nyral.Diag as Log
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.memory.MemoryEmbedder
import io.github.aixtin.nyral.tools.connect
import io.github.aixtin.nyral.web.download
import io.github.aixtin.nyral.R

/**
 * 语义模型热更新器。
 * - 从多源拉取已签名 manifest(ECDSA P-256, 公钥内置 res/raw/nyral_model_pub.der)
 * - 断点续传(Range)+MD5 校验下载模型文件, 主源失败自动切备用源
 * - 状态持久化, 配置页可查看/手动重试; 下载完成自动通知 MemoryEmbedder.reloadAll()
 */
object ModelUpdater {

    const val ST_NOT_DOWNLOADED = 0
    const val ST_DOWNLOADING = 1
    const val ST_READY = 2
    const val ST_FAILED = 3

    internal const val TAG = "ModelUpdater"
    internal val MANIFEST_URLS = listOf(
        "https://gitee.com/aixtin/nyral-models/releases/download/v1/manifest.json",
        "https://raw.githubusercontent.com/aixtin/nyral/main/models/bge/v1/manifest.json"
    )
    /** 分片通道: Gitee 附件 CDN 实测忽略 Range(回 200 全量), 单文件断流只能从 0 重来,
     *  故按 4MB 切片独立下载, 弱网/反复开关 App 只重下未完成的那一片 */
    internal const val PART_CHUNK = 4L * 1024 * 1024
    internal const val PART_BASE = "https://gitee.com/aixtin/nyral-models/releases/download/v1/"
    internal const val COPY_BUF = 64 * 1024
    private const val PREF = "model_updater"
    private const val K_VERSION = "version"
    private const val K_READY = "ready"
    private const val K_LAST_FAIL = "last_fail_ts"
    /** 连续失败次数: 用于分级退避, 下载成功即清零 */
    private const val K_FAIL_COUNT = "fail_count"
    /** 断点分片最大重试次数(单次连接层), 超过交给外层退避与网络回调 */
    internal const val MAX_ATTEMPTS = 8

    @Volatile internal var app: Context? = null
    @Volatile var state = ST_NOT_DOWNLOADED
        private set
    @Volatile var version = 0
        private set
    @Volatile var progress = 0
        private set
    @Volatile var lastError = ""
        internal set
    @Volatile private var currentTask = ""
    private val running = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "model-updater").apply { isDaemon = true } }

    fun init(context: Context) {
        if (app != null) return
        LogStore.i(LogStore.MEM, "ModelUpdater.init from ${context.javaClass.simpleName}")
        app = context.applicationContext
        val p = prefs()
        version = p.getInt(K_VERSION, 0)
        state = if (p.getBoolean(K_READY, false)) ST_READY else ST_NOT_DOWNLOADED
        // 冷启动自愈: 热更模型从未落地 -> 后台自动拉取(使用者无需知道该模型存在)
        // 注意: v2.9.7 前 assets 内置兜底会让 MemoryEmbedder.isReady() 恒为 true, 归档路径永远等不到,
        // 因此自动下载必须在 Application 初始化时发起, 不能依赖归档流程触发。
        registerNetworkCallback()
        if (state != ST_READY) {
            // 2026-11-10: 从未失败过时 K_LAST_FAIL=0, 直接 epoch 相减会算出 1794247362441ms(56年) 的假值;
            // 用 MAX 表示"无失败记录/等待无限久", 与原来"不受退避限制"的语义一致
            val lastFail = p.getLong(K_LAST_FAIL, 0L)
            val waited = if (lastFail <= 0L) Long.MAX_VALUE else System.currentTimeMillis() - lastFail
            val backoff = backoffMs(p.getInt(K_FAIL_COUNT, 0))
            val part = partFile()
            val hasPart = part.exists() && part.length() > 0
            // 存在断点分片说明上次被中途打断(关 App / 断流), 不套长退避, 直接续传
            if (hasPart || waited >= backoff) {
                val waitedText = if (waited == Long.MAX_VALUE) "无失败记录" else "${waited}ms"
                LogStore.i(LogStore.MEM, "冷启动触发模型下载(断点=${hasPart}, 退避=${backoff}ms, 已等=${waitedText})")
                ensureDownloaded()
            } else {
                LogStore.i(LogStore.MEM, "模型下载退避中, 还需 ${(backoff - waited) / 1000}s, 联网或手动重试可提前")
            }
        }
    }

    /** 连续失败次数 -> 退避窗口 60s/5min/30min/2h/24h: 不再"失败一次锁一整天" */
    private fun backoffMs(fails: Int): Long = when {
        fails <= 0 -> 0L
        fails == 1 -> 60_000L
        fails == 2 -> 5 * 60_000L
        fails == 3 -> 30 * 60_000L
        fails == 4 -> 2 * 60 * 60_000L
        else -> 24 * 60 * 60_000L
    }

    private fun partFile(): File = File(app!!.filesDir, "bge_model.onnx.part")

    /** 网络恢复即自动续传: 除冷启动外多一条自愈路径, 使用者不必反复开关 App */
    private fun registerNetworkCallback() {
        val ctx = app ?: return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
            val req = android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    if (state == ST_READY || running.get()) return
                    val p = prefs()
                    // 2026-11-10: 从未失败过时 K_LAST_FAIL=0, 直接 epoch 相减会算出 1794247362441ms(56年) 的假值;
                    // 用 MAX 表示"无失败记录/等待无限久", 与原来"不受退避限制"的语义一致
                    val lastFail = p.getLong(K_LAST_FAIL, 0L)
                    val waited = if (lastFail <= 0L) Long.MAX_VALUE else System.currentTimeMillis() - lastFail
                    if (waited < backoffMs(p.getInt(K_FAIL_COUNT, 0))) return
                    LogStore.i(LogStore.MEM, "网络已恢复, 触发模型续传")
                    ensureDownloaded()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "注册网络回调失败", e)
        }
    }

    /** 失败文案是否属于"网络暂时不通"(大小写无关): 这类不惩罚退避, 等网络回来即可 */
    internal fun isOfflineText(msg: String): Boolean {
        val m = msg.lowercase()
        return m.contains("unable to resolve host") || m.contains("network is unreachable") ||
            m.contains("failed to connect") || m.contains("connect timed out") ||
            m.contains("connection abort") || m.contains("connection reset") ||
            m.contains("no address associated with hostname") || m.contains("timeout")
    }

    /** 判定"暂时没网"类失败: 不计入退避, 等网络回来即可 */
    internal fun isOffline(e: Throwable): Boolean {
        var c: Throwable? = e
        while (c != null) {
            val n = c.javaClass.simpleName
            if (n.contains("UnknownHost") || n.contains("ConnectException") ||
                n.contains("NoRouteToHost") || n.contains("SocketTimeout") || n.contains("SocketException") ||
                n.contains("SSLException") || n.contains("EOFException")
            ) return true
            if (isOfflineText(c.message ?: "")) return true
            c = c.cause
        }
        return try {
            val cm = app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            caps == null || !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (ex: Exception) {
            false
        }
    }

    fun isReady(): Boolean = state == ST_READY

    private fun prefs(): SharedPreferences =
        app!!.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun statusText(): String {
        val a = app ?: return "not ready"
        return when (state) {
            ST_DOWNLOADING -> a.getString(R.string.mu_downloading, progress, currentTask ?: "") +
                partFile().let { if (it.exists()) " ${it.length() / 1048576}MB" else "" }
            ST_READY -> a.getString(R.string.mu_ready, version)
            ST_FAILED -> a.getString(R.string.mu_failed)
            else -> a.getString(R.string.mu_not_downloaded)
        }
    }

    /** 检查并下载(后台线程); force=true 强制重新拉 manifest 比对版本 */
    fun ensureDownloaded(force: Boolean = false) {
        if (app == null) return
        if (running.get()) return
        if (!force && state == ST_READY) return
        executor.execute {
            if (!running.compareAndSet(false, true)) return@execute
            try {
                downloadAll()
            } finally {
                running.set(false)
            }
        }
    }

    private fun downloadAll() {
        val ctx = app ?: return
        state = ST_DOWNLOADING
        progress = 0
        lastError = ""
        notifyChanged()
        try {
            val manifest = fetchVerifiedManifest() ?: throw RuntimeException("manifest 拉取或签名校验失败: $lastError")
            val files = manifest.getJSONArray("files")
            // 总字节数用于按字节推进进度(而非按文件个数跳变)
            var totalBytes = 0L
            for (i in 0 until files.length()) totalBytes += files.getJSONObject(i).getLong("size")
            var doneBytes = 0L
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val remoteName = f.getString("name")
                val localName = localNameOf(remoteName)
                val urls = jsonArrayToList(f.getJSONArray("urls"))
                val md5 = f.getString("md5")
                val size = f.getLong("size")
                currentTask = localName
                notifyChanged()
                val target = File(ctx.filesDir, localName)
                val base = doneBytes
                val ok = downloadFileWithResume(target, urls, md5, size) { downloaded ->
                    val p = if (totalBytes > 0) (((base + downloaded) * 100) / totalBytes).toInt() else 0
                    val np = p.coerceIn(0, 100)
                    if (np != progress) {
                        progress = np
                        notifyChanged()
                    }
                }
                if (!ok) throw RuntimeException("下载失败: $remoteName")
                doneBytes += size
            }
            progress = 100
            notifyChanged()
            version = manifest.getInt("version")
            prefs().edit().putInt(K_VERSION, version).putBoolean(K_READY, true)
                .remove(K_LAST_FAIL).remove(K_FAIL_COUNT).apply()
            state = ST_READY
            currentTask = ""
            Log.i(TAG, "模型就绪 v$version")
            // 通知所有 MemoryEmbedder 实例重新加载
            MemoryEmbedder.reloadAll()
        } catch (e: Exception) {
            Log.e(TAG, "下载失败", e)
            lastError = e.message ?: "未知错误"
            state = ST_FAILED
            val p = prefs()
            if (isOffline(e)) {
                // 离线不记失败次数: 否则没网时启动一次就被罚退避一整天, 反复开关也不会重试
                p.edit().remove(K_LAST_FAIL).apply()
                LogStore.i(LogStore.MEM, "网络不可达, 保留断点 ${partFile().length()}B, 联网后自动续传")
            } else {
                val fails = p.getInt(K_FAIL_COUNT, 0) + 1
                p.edit().putInt(K_FAIL_COUNT, fails).putLong(K_LAST_FAIL, System.currentTimeMillis()).apply()
                LogStore.i(LogStore.MEM, "下载失败第 $fails 次, 退避 ${backoffMs(fails) / 1000}s")
            }
        }
        notifyChanged()
    }

    private fun notifyChanged() {
        // 预留: 设置页等 UI 可注册刷新(当前用进入页面时读取状态的方式)
    }
}
