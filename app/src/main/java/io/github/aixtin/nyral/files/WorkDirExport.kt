package io.github.aixtin.nyral.files

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.update

// WorkDir 拆出: 导出/读取域

/** 工作目录文件整读上限(2026-11-10): 超限按读取失败处理, 避免 OOM */
private const val WORKDIR_MAX_BYTES = 64L * 1024 * 1024

/**
 * 产物导出: 图片写 Pictures/Nyral(系统相册可见), 其余写 Download/Nyral。
 * 同名覆盖; 经 MediaStore 插入天然入索引, 不存在工作目录的扫描漏检问题。返回展示路径, 失败返回 null。
 */
internal fun workDirExport(context: Context, name: String, bytes: ByteArray): String? {
    val safeName = workDirSanitize(name)
    if (safeName.isEmpty()) return null
    // 与工作目录写入同一套 MIME(2026-12-26): text/plain 落 html 会被系统叠成 .html.txt
    val mime = workDirMimeFor(safeName)
    val rel = if (mime.startsWith("image/")) WorkDir.EXPORT_IMG_REL else WorkDir.EXPORT_FILE_REL
    val disp = "/storage/emulated/0/$rel/"
    return try {
        val resolver = context.contentResolver
        val uri = MediaStore.Files.getContentUri("external_primary")
        val existing = resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID),
            "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?) AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(rel, "$rel/", safeName), null
        )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(uri, c.getLong(0)) else null }
        if (existing != null) {
            // 同名覆盖: "wt" 截断写
            resolver.openOutputStream(existing, "wt")?.use { it.write(bytes) } ?: return null
        } else {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val newUri = resolver.insert(uri, values) ?: return null
            try {
                resolver.openOutputStream(newUri)?.use { it.write(bytes) } ?: return null
            } finally {
                resolver.update(newUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }
        disp
    } catch (e: Exception) {
        null
    }
}

/** 读文件内容; 不存在返回 null(索引/owner过滤时先重扫, 再 File 直读兜底) */
internal fun workDirRead(context: Context, name: String, subDir: String = ""): ByteArray? {
    val n = workDirSanitize(name)
    var uri = workDirFindUri(context, n, subDir)
    if (uri == null) {
        WorkDir.rescan(context)
        uri = workDirFindUri(context, n, subDir)
    }
    if (uri != null) {
        return try {
            // 2026-11-10: 整读加封顶, 超限按读取失败处理, 不赌堆大小(长度未知时保持原行为)
            val declared = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            } catch (e: Exception) { -1L }
            if (declared > WORKDIR_MAX_BYTES) null
            else context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
    }
    // 作用域存储 owner 过滤兜底: 用 File API 直读(需 MANAGE_EXTERNAL_STORAGE)
    if (workDirFileReadable()) {
        return try {
            java.io.File(WorkDir.displaySubPath(subDir), n)
                .takeIf { it.isFile && it.length() <= WORKDIR_MAX_BYTES }?.readBytes()
        } catch (e: Exception) {
            null
        }
    }
    return null
}

/** 是否存在(索引/owner过滤时先重扫, 再 File 直读兜底) */
internal fun workDirExists(context: Context, name: String): Boolean {
    val n = workDirSanitize(name)
    var found = workDirFindUri(context, n) != null
    if (!found) {
        WorkDir.rescan(context)
        found = workDirFindUri(context, n) != null
    }
    if (!found && workDirFileReadable()) {
        try {
            found = java.io.File(WorkDir.displayPath, n).isFile
        } catch (_: Exception) {
        }
    }
    return found
}

/** 返回工作目录文件的 MediaStore content uri(不存在返回 null); 供文件 Provider 打开上传文件 */
internal fun workDirPublicUri(context: Context, name: String): Uri? {
    val n = workDirSanitize(name)
    var uri = workDirFindUri(context, n)
    if (uri == null) { WorkDir.rescan(context); uri = workDirFindUri(context, n) }
    return uri
}

/**
 * 敏感凭据文件识别(AI 工具安全护栏, 2026-09-15):
 * 命中任一模式即禁止 AI 读取/外传, 防 prompt injection 诱导外泄。
 * 模式: 常见密钥/证书/凭据文件(大小写不敏感)。
 */
internal fun workDirIsSensitiveName(name: String): Boolean {
    val n = name.trim()
    if (n.isEmpty()) return false
    val lower = n.lowercase()
    val patterns = listOf(
        "keys.txt", "key.txt", "secret", "credential", "passwd", "password",
        ".pem", ".key", ".jks", ".keystore", ".p12", ".pfx", ".cer", ".crt",
        "id_rsa", "id_ecdsa", "id_ed25519", ".ssh", "site_auth.json",
        ".env", "token", "apikey", "api_key", "auth.json"
    )
    return patterns.any { lower.contains(it) }
}

/** 文件名清洗: 去路径分隔与非法字符 */
internal fun workDirSanitize(name: String): String {
    val s = name.replace(Regex("[\\\\/:*?\"<>|\n\r]"), "_")
        .replace(Regex("[\u0000-\u001f]"), "")
        .trim()
    // B8 修复(2026-10-20): 显式拒绝路径穿越名(../. 与空名)
    return if (s.isEmpty() || s == "." || s == "..") "" else s
}
