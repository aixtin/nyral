package io.github.aixtin.nyral.files

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.BuildConfig

/**
 * WorkDir: 手机本地工作目录 (Download/Nyral_work/)。
 *
 * 用途: AI 从服务器拉文件 -> 本地改(绕开 SSH 命令行嵌套转义/少字符坑) -> 改完传回。
 * 网页下载/ssh_download 落盘均在此目录, 对使用者公共可见可改(系统文件管理器可直接访问)。
 *
 * 实现: minSdk 31，统一用 MediaStore 写公共 Download 子目录(无需存储权限)。
 */
object WorkDir {

    /** MediaStore 相对路径(不带尾斜杠, 查询时用 LIKE 前缀匹配兼容带斜杠存储)。
     *  共存测试包(包名 .dbg 后缀)用独立工作目录, 不跟正式版共用日记本与文件。 */
    val RELATIVE: String
        get() = if (BuildConfig.APPLICATION_ID.endsWith(".dbg")) "Download/Nyral_work_dbg" else "Download/Nyral_work"
    val displayPath: String get() = "/storage/emulated/0/$RELATIVE/"

    /** 子目录分类(2026-09-21 三级目录): 使用者可见导出物按类落子目录, 根目录保留给 AI 工作区 */
    const val SUB_DIR_LOG_MAIN = "日志/主日志"
    const val SUB_DIR_LOG_MEM = "日志/辅日志"
    const val SUB_DIR_FILES = "文件"
    const val SUB_DIR_DOWNLOADS = "下载"
    const val SUB_DIR_SHOTS = "截图"
    /** AI 自己的日记本: 提示词常开块只给目录, 写法不规定 */
    const val SUB_DIR_DIARY = "diary"

    /**
     * 子目录围栏(2026-12-27): 放开工作目录内任意子目录(diary/works/下载/日志/主日志…),
     * 但只认相对路径——穿越(..)、绝对路径、反斜杠、空段、隐藏段(.开头)、过深过长一律拒绝。
     * 返回归一后的相对子目录(""=根), 不合法返回 null。为什么围栏下沉到 WorkDir:
     * 工具层 parseSubDir 与各公开入口共用同一把尺, 别的调用方拼错路径也出不了工作目录。
     */
    fun normalizeSubDir(raw: String): String? {
        val v = raw.trim().trim('/')
        if (v.isEmpty()) return ""
        if (v.length > 120 || v.contains('\\') || v.contains(':')) return null
        if (v.any { it.code < 0x20 || it.code == 0x7f }) return null
        val segs = v.split('/')
        if (segs.size > 4) return null
        for (seg in segs) {
            if (seg.isEmpty() || seg.length > 60) return null
            if (seg == "." || seg == ".." || seg.startsWith(".")) return null
            if (seg != seg.trim()) return null
        }
        return segs.joinToString("/")
    }

    /** 子目录相对路径: "" -> Download/Nyral_work; "下载" -> Download/Nyral_work/下载。不合法子目录退回根(入口已先行拦截) */
    fun relPath(subDir: String = ""): String {
        val sub = normalizeSubDir(subDir) ?: return RELATIVE
        return if (sub.isEmpty()) RELATIVE else "$RELATIVE/$sub"
    }

    /** 子目录显示路径: "" -> /storage/emulated/0/Download/Nyral_work/ ; "下载" -> .../下载/ */
    fun displaySubPath(subDir: String = ""): String =
        if (normalizeSubDir(subDir).isNullOrEmpty()) displayPath
        else "/storage/emulated/0/${relPath(subDir)}/"

    /**
     * 是否有"所有文件访问"授权。作用域存储下无此授权时:
     * - MediaStore 查询只返回 owner 为自身包名的文件(通过本 App MediaStore 创建), 
     *   adb push / 其它方式落盘的文件(owner=NULL)不可见;
     * - File API 直读公共目录也会被拒。
     * 授权途径: 设置->应用->特殊访问->所有文件访问; 或 adb shell appops set 包名 MANAGE_EXTERNAL_STORAGE allow。
     */
    fun hasBroadFileAccess(): Boolean =
        Environment.isExternalStorageManager()

    /**
     * 触发系统媒体扫描。注意: 这只能把文件补进 MediaStore 索引(索引缺失场景),
     * 无法解决"文件已在索引但 owner=NULL 导致 App 查询不可见"的作用域存储过滤问题,
     * 后者必须靠 MANAGE_EXTERNAL_STORAGE 授权 + File 直读兜底。保留此方法兼容旧逻辑。
     */
    fun rescan(context: Context, timeoutMs: Long = 4000): Boolean {
        val latch = CountDownLatch(1)
        val indexed = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            MediaScannerConnection.scanFile(
                context,
                arrayOf("/storage/emulated/0/Download/Nyral_work"),
                null
            ) { _, uri -> if (uri != null) indexed.set(true); latch.countDown() }
            // 2026-11-17: 主线程禁止同步等待——scanFile 回调经主线程 Handler 投递，
            // 主线程 await 时回调永远排队，只能等满 timeout 才返回，冷启动必触发 ANR
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            }
        } catch (_: Exception) {
            latch.countDown()
        }
        return indexed.get()
    }
    /** 文件条目: 名称 + 大小(字节) */
    data class Entry(val name: String, val size: Long)
    // ==== 导出目录(2026-11-02): 产物"保存"按钮专用, 与 AI 工作区(Nyral_work)分离 ====
    const val EXPORT_IMG_REL = "Pictures/Nyral"     // 图片: 相册可见
    const val EXPORT_FILE_REL = "Download/Nyral"    // 其他: 独立导出目录(使用者可直接管理)

    // ---- 公开 API 薄壳: 实现在 WorkDirQuery / WorkDirWrite / WorkDirExport ----
    /** 列工作目录文件: 名称 | 大小 | 修改时间 */
    fun list(context: Context, subDir: String = ""): String =
        normalizeSubDir(subDir)?.let { workDirList(context, it) } ?: "(子目录不合法: 只认工作目录内的相对子目录)"

    /** 枚举工作目录全部文件(名称+大小), 供 grep/stats 等批量工具复用 */
    fun entries(context: Context, subDir: String = ""): List<Entry> =
        normalizeSubDir(subDir)?.let { workDirEntries(context, it) } ?: emptyList()

    /** 文件名规范化: 去 MediaStore 冲突尾巴/纠正重复文本后缀 */
    fun normalizeName(raw: String): String = workDirNormalizeName(raw)

    /** 写文件(同名覆盖, 可指定子目录): 返回 true 成功 */
    fun write(context: Context, name: String, bytes: ByteArray, subDir: String = ""): Boolean =
        normalizeSubDir(subDir)?.let { workDirWrite(context, name, bytes, it) } ?: false

    /** 写文件并返回真实落盘名; 失败返回 null */
    fun writeNamed(context: Context, name: String, bytes: ByteArray, subDir: String = ""): String? =
        normalizeSubDir(subDir)?.let { workDirWriteNamed(context, name, bytes, it) }

    /** 回读某个文件在 MediaStore 里的真实 DISPLAY_NAME */
    fun actualName(context: Context, name: String, subDir: String = ""): String? =
        normalizeSubDir(subDir)?.let { workDirActualName(context, name, it) }

    /** 产物导出: 图片写 Pictures/Nyral, 其余写 Download/Nyral; 返回展示路径 */
    fun export(context: Context, name: String, bytes: ByteArray): String? =
        workDirExport(context, name, bytes)

    /** 读文件内容; 不存在返回 null */
    fun read(context: Context, name: String, subDir: String = ""): ByteArray? =
        normalizeSubDir(subDir)?.let { workDirRead(context, name, it) }

    /** 是否存在 */
    fun exists(context: Context, name: String): Boolean = workDirExists(context, name)

    /** 返回工作目录文件的 MediaStore content uri(不存在返回 null) */
    fun publicUri(context: Context, name: String): Uri? = workDirPublicUri(context, name)

    /** 敏感凭据文件识别(AI 工具安全护栏) */
    fun isSensitiveName(name: String): Boolean = workDirIsSensitiveName(name)

    /** 文件名清洗: 去路径分隔与非法字符 */
    fun sanitize(name: String): String = workDirSanitize(name)

    /** 冗余方法: 清理本地缓存目录(未用, 保留接口) */
    @Suppress("unused")
    fun legacyFile(context: Context): File? {
        return null
    }
}
