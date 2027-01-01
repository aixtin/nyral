package io.github.aixtin.nyral.files

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.model.copyTo
import io.github.aixtin.nyral.update.markdown
import io.github.aixtin.nyral.works.ArtifactStore

/** 同目录暂存实体和 meta 后成对提交; 任一步失败都尽力恢复旧版本并清理临时文件 */
internal fun writeAttachmentAtomically(
    target: File,
    metaTarget: File,
    metaText: String,
    writeTo: (OutputStream) -> Unit
) {
    val dir = target.parentFile ?: throw IOException("附件缺少父目录")
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
        throw IOException("无法创建附件目录: ${dir.path}")
    }
    val dataTmp = File.createTempFile(".attachment_", ".tmp", dir)
    var metaTmp: File? = null
    var dataBackup: File? = null
    var metaBackup: File? = null
    var dataInstalled = false
    var metaInstalled = false
    var committed = false
    try {
        dataTmp.outputStream().use { out -> writeTo(out) }
        val newMeta = File.createTempFile(".attachment_meta_", ".tmp", dir)
        metaTmp = newMeta
        newMeta.outputStream().use { out -> out.write(metaText.toByteArray(Charsets.UTF_8)) }

        // 新旧内容都已完整落盘后才动旧版本; 备份保留到两个新文件均提交成功
        if (target.exists()) {
            val backup = File(dir, ".attachment_${UUID.randomUUID()}.bak")
            if (!target.renameTo(backup)) throw IOException("无法备份附件: ${target.name}")
            dataBackup = backup
        }
        if (metaTarget.exists()) {
            val backup = File(dir, ".attachment_meta_${UUID.randomUUID()}.bak")
            if (!metaTarget.renameTo(backup)) throw IOException("无法备份附件 meta: ${metaTarget.name}")
            metaBackup = backup
        }
        if (!dataTmp.renameTo(target)) throw IOException("无法提交附件: ${target.name}")
        dataInstalled = true
        if (!newMeta.renameTo(metaTarget)) throw IOException("无法提交附件 meta: ${metaTarget.name}")
        metaInstalled = true
        committed = true
    } finally {
        if (!committed) {
            if (metaInstalled) metaTarget.delete()
            if (dataInstalled) target.delete()
            dataBackup?.renameTo(target)
            metaBackup?.renameTo(metaTarget)
        }
        dataTmp.delete()
        metaTmp?.delete()
        if (committed) {
            dataBackup?.delete()
            metaBackup?.delete()
        }
    }
}

/**
 * 附件持久化存储: 保存到 app 私有目录 files/attachments/。
 * 数据自托管, 不依赖外部存储/第三方服务; 消息记录里只存 att://<fileName> 引用,
 * 重启/切会话后附件文件仍在, 可点击查看。
 */
object AttachmentStore {
    private const val DIR = "attachments"

    /** 写入附件文件, 返回唯一 fileName(引用 key) */
    fun save(context: Context, name: String, mime: String, bytes: ByteArray, metaJson: String? = null): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|()\\[\\] ]"), "_")
            .ifBlank { "attachment" }
        val fileName = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().substring(0, 8)}_$safeName"
        writeAttachmentAtomically(
            File(dir, fileName), File(dir, "$fileName.meta.json"), mimeMetaJson(mime, metaJson)
        ) { out -> out.write(bytes) }
        return fileName
    }

    /** 流式写入附件文件(不整文件进内存, 修复大视频 OOM); meta 规则同 save() */
    fun saveStream(context: Context, name: String, mime: String, input: InputStream, metaJson: String? = null): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|()\\[\\] ]"), "_")
            .ifBlank { "attachment" }
        val fileName = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().substring(0, 8)}_$safeName"
        writeAttachmentAtomically(
            File(dir, fileName), File(dir, "$fileName.meta.json"), mimeMetaJson(mime, metaJson)
        ) { out -> input.copyTo(out) }
        return fileName
    }

    /** 统一 meta: 优先保留调用方完整 metaJson, 否则使用最小 mime 记录 */
    private fun mimeMetaJson(mime: String, metaJson: String?): String =
        if (!metaJson.isNullOrBlank()) metaJson else """{"mime":"$mime"}"""

    /** 按引用 key 取文件; 防路径穿越只取纯文件名 */
    fun fileOf(context: Context, fileName: String): File? {
        val base = File(context.filesDir, DIR)
        val f = File(base, File(fileName).name)
        if (f.exists() && f.parentFile?.absolutePath == base.absolutePath) return f
        return null
    }

    /** 2026-12-15: 按显示名解析附件(落库文件名含时间戳/UUID前缀, AI 常按显示名或 att://显示名 引用)。
     *  依次尝试: 精确文件名 → meta 原名匹配 → 去前缀后缀匹配(存储名形如 ts_uuid_显示名); 多同名取最新。 */
    fun resolveByName(context: Context, ref: String): File? {
        fileOf(context, ref)?.let { return it }
        val dir = File(context.filesDir, DIR)
        if (!dir.isDirectory) return null
        // 多同名(重发同文件)取最新一份: 按修改时间倒序, 同刻再按落库名倒序(时间戳前缀)
        val files = (dir.listFiles() ?: return null)
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
        for (f in files) {
            if (f.name.endsWith(".meta.json")) continue
            if (displayName(context, f.name) == ref) return f
        }
        for (f in files) {
            if (f.name.endsWith(".meta.json")) continue
            if (f.name.endsWith("_$ref") || f.name == ref) return f
        }
        return null
    }

    /**
     * 分块读取附件文本(供 AI attach_read 工具按需读取, 避免超大附件全文进上下文)。
     * 仅限 UTF-8 文本类(发送时超预算附件已落盘 *.txt); 二进制/非 UTF-8 返回 null。
     */
    fun readTextChunk(context: Context, fileName: String, offset: Int = 0, limit: Int = 4000): String? {
        val f = fileOf(context, fileName) ?: return null
        val bytes = try { f.readBytes() } catch (e: Exception) { return null }
        val text = try { String(bytes, Charsets.UTF_8) } catch (e: Exception) { return null }
        if (offset >= text.length) return null
        val start = offset.coerceAtLeast(0)
        val end = (start + limit.coerceIn(1, 50000)).coerceAtMost(text.length)
        return text.substring(start, end)
    }

    /** 附件文本总字符数(供 attach_read 汇报剩余量) */
    fun textLength(context: Context, fileName: String): Int {
        val f = fileOf(context, fileName) ?: return -1
        return try {
            String(f.readBytes(), Charsets.UTF_8).length
        } catch (e: Exception) { -1 }
    }

    /** 读取附件 meta(与附件同名的 *.meta.json), 不存在返回 null */
    fun metaOf(context: Context, fileName: String): String? {
        val f = fileOf(context, "$fileName.meta.json") ?: return null
        return try { f.readText() } catch (e: Exception) { null }
    }

    /** 附件显示名: 优先取 meta 中的原名(落库文件名含时间戳/UUID 前缀), 无 meta 回退文件名 */
    fun displayName(context: Context, fileName: String): String {
        val meta = metaOf(context, fileName)
        if (meta.isNullOrBlank()) return fileName
        return try {
            org.json.JSONObject(meta).optString("name").takeIf { it.isNotBlank() } ?: fileName
        } catch (e: Exception) { fileName }
    }

    /** 按文件名推断 mime */
    fun mimeOf(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        // 常见文本/代码扩展名: 系统 MimeTypeMap 对 sh/py 等返回 null, 显式映射为 text/plain
        val textExts = setOf(
            "txt", "md", "markdown", "log", "csv", "json", "xml", "html", "htm",
            "css", "js", "mjs", "ts", "java", "kt", "kts", "c", "cpp", "cc", "h",
            "hpp", "sh", "bash", "zsh", "py", "rb", "php", "go", "rs", "sql",
            "yml", "yaml", "toml", "ini", "cfg", "conf", "env", "properties",
            "bat", "cmd", "ps1", "gradle", "lock"
        )
        if (ext in textExts) return "text/plain"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    /** 读取端 mime: 优先用落盘时记录的 meta.mime(真实格式), 避免扩展名非标准(如转发视频 .bin/.wechat)被误判为 octet-stream */
    fun mimeOf(context: Context, fileName: String): String {
        val meta = metaOf(context, fileName)
        if (meta != null) {
            try {
                val m = org.json.JSONObject(meta).optString("mime")
                if (m.isNotEmpty() && m != "null") return m
            } catch (_: Exception) {}
        }
        return mimeOf(fileName)
    }

    /** 附件清单(不含 .meta.json, 按名与附件配对): 按修改时间倒序 */
    fun list(context: Context): List<File> {
        val dir = File(context.filesDir, DIR)
        return dir.listFiles()?.filter {
            it.isFile && !it.name.endsWith(".meta.json") && !it.name.startsWith(".attachment_")
        }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    /** 删除附件及其配对 meta(同生共死), 返回是否成功; source 标记删除来源(user/user_batch/ai...) */
    fun delete(context: Context, fileName: String, source: String = "user"): Boolean {
        val f = fileOf(context, fileName) ?: return false
        // 删除前快照: 写审计日志(2026-11-04, 使用者不可删, 仅文件管理器私有目录)
        val metaJson = metaOf(context, fileName)
        val disp = try {
            val n = org.json.JSONObject(metaJson).optString("name")
            if (n.isNotBlank()) n else fileName
        } catch (e: Exception) { fileName }
        val size = f.length()
        val mime = mimeOf(context, fileName)
        val isArtifact = ArtifactStore.metaOf(context, fileName) != null
        val ok = try { f.delete() } catch (e: Exception) { false }
        if (ok) {
            try { fileOf(context, "$fileName.meta.json")?.delete() } catch (e: Exception) { }
            FileAuditStore.append(context, org.json.JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("fileName", fileName)
                put("displayName", disp)
                put("size", size)
                put("mime", mime)
                put("isArtifact", isArtifact)
                put("source", source)
            })
        }
        return ok
    }
}

/**
 * 极简文件 Provider(免 androidx): 让系统查看器通过 content:// 打开 app 私有目录里的附件。
 * authorities = <package>.files
 */
class LocalFileProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val path = uri.path ?: return null
        val ctx = context ?: return null
        // 拍照暂存(2026-11-03 抽屉拍照接入): content://<pkg>.files/camera/<文件名>
        // 相机的兜底输出(MediaStore 插入失败时): ACTION_IMAGE_CAPTURE 经 EXTRA_OUTPUT 写入 cacheDir/camera/
        if (path.startsWith("/camera/")) {
            val name = Uri.decode(path.removePrefix("/camera/"))
            // 防路径穿越: 仅允许纯文件名
            if (name.isEmpty() || name != java.io.File(name).name) return null
            val f = java.io.File(ctx.cacheDir, "camera/$name")
            val write = mode.contains("w")
            if (!f.exists()) {
                if (!write) return null
                f.parentFile?.mkdirs()
                try { f.createNewFile() } catch (e: Exception) { return null }
            }
            return ParcelFileDescriptor.open(
                f,
                if (write) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY
            )
        }
        // 工作目录文件(content://<pkg>.files/work/<文件名>): 供浏览器上传 file input 使用
        if (path.startsWith("/work/")) {
            val name = Uri.decode(path.removePrefix("/work/"))
            // 防路径穿越: 仅允许纯文件名, 拒绝 ../、绝对路径与编码分隔符
            if (name.isEmpty() || name.contains('/') || name == ".." || name.contains("../") || java.io.File(name).name != name) return null
            val msUri = WorkDir.publicUri(ctx, name)
            if (msUri != null) {
                return runCatching { ctx.contentResolver.openFileDescriptor(msUri, "r") }.getOrNull()
            }
            // 兜底: MANAGE_EXTERNAL_STORAGE 已授权时 File 直读
            return runCatching {
                ParcelFileDescriptor.open(
                    java.io.File(WorkDir.displayPath, name), ParcelFileDescriptor.MODE_READ_ONLY)
            }.getOrNull()
        }
        // 待安装的 APK(content://<pkg>.files/install/<文件名>, 2026-12-21): 没 root 现装
        // Termux 时把校验过的安装包递给系统安装器, 由使用者亲手点确认。只读、只要
        // cacheDir/install/ 里纯文件名的 .apk, 授权靠 Intent 的 GRANT_READ 临时给,
        // Provider 本身不导出, 别的应用拿不到这个目录里的东西。
        if (path.startsWith("/install/")) {
            val f = installApkOf(ctx, path) ?: return null
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val fileName = uri.lastPathSegment ?: return null
        val f = AttachmentStore.fileOf(ctx, fileName) ?: return null
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** /install/<文件名> -> cacheDir/install/ 下的 APK; 名字带路径、不是 .apk、文件不在, 一律 null。 */
    private fun installApkOf(ctx: android.content.Context, path: String): java.io.File? {
        val name = Uri.decode(path.removePrefix("/install/"))
        if (name.isEmpty() || name.contains('/') || name != java.io.File(name).name ||
            !name.endsWith(".apk", true)) return null
        val f = java.io.File(ctx.cacheDir, "install/$name")
        return if (f.isFile) f else null
    }

    override fun getType(uri: Uri): String {
        val path = uri.path ?: return ""
        if (path.startsWith("/install/")) return "application/vnd.android.package-archive"
        val name = if (path.startsWith("/work/")) Uri.decode(path.removePrefix("/work/"))
                   else uri.lastPathSegment ?: ""
        return AttachmentStore.mimeOf(name)
    }

    // 拍照暂存路径返回文件名/大小, 供附件发送端 OpenableColumns.DISPLAY_NAME 解析文件名
    override fun query(uri: Uri, projection: Array<String>?, selection: String?,
                       selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val path = uri.path ?: return null
        val ctx = context ?: return null
        // 系统安装器会先 query 文件名和大小再读内容, /install/ 跟拍照暂存走同一套回话
        val (name, f) = when {
            path.startsWith("/camera/") -> {
                val n = Uri.decode(path.removePrefix("/camera/"))
                n to java.io.File(ctx.cacheDir, "camera/$n")
            }
            path.startsWith("/install/") -> {
                val apk = installApkOf(ctx, path) ?: return null
                apk.name to apk
            }
            else -> return null
        }
        val cols = if (projection != null) projection else arrayOf(
            android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
        val mc = android.database.MatrixCursor(cols, 1)
        val row = cols.map { col ->
            when (col) {
                android.provider.OpenableColumns.DISPLAY_NAME -> name
                android.provider.OpenableColumns.SIZE -> if (f.exists()) f.length() else 0L
                else -> null
            }
        }
        mc.addRow(row)
        return mc
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
}
