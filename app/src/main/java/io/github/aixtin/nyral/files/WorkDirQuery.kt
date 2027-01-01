package io.github.aixtin.nyral.files

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.update.markdown

// WorkDir 拆出: MediaStore 查询/枚举/定位域
/** File API 直读工作目录(需已授权 MANAGE_EXTERNAL_STORAGE), 作为 MediaStore 查询不可见时的兜底 */
internal fun workDirFileReadable(): Boolean = WorkDir.hasBroadFileAccess()

internal fun workDirCollection() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

/** 列工作目录文件: 名称 | 大小 | 修改时间 */
internal fun workDirList(context: Context, subDir: String = ""): String {
    // 有所有文件访问就 File 直读(2026-12-24): MediaStore 索引删文件后不更新, list 返回幽灵条目
    workDirFileListText(subDir)?.let {
        return it.replace(" 文件(File直读):", " 文件:")
    }
    // MediaStore 索引缺失自愈: adb push 等非 MediaStore 落盘的文件默认不在索引里,
    // 第一次查询为空时触发系统媒体扫描补索引后再查一次
    var result = workDirQueryList(context, subDir)
    if (result.isEmpty()) {
        WorkDir.rescan(context)
        result = workDirQueryList(context, subDir)
    }
    if (result.isEmpty()) {
        // 作用域存储 owner 过滤: MediaStore 查不到非本 App 创建的文件, 降级 File API 直读
        val fileResult = workDirFileListText(subDir)
        if (fileResult != null) return fileResult
    }
    return if (result.isEmpty()) "(工作目录为空)" else "工作目录 ${WorkDir.displaySubPath(subDir)} 文件:\n$result"
}

/** File API 直读列表(需 MANAGE_EXTERNAL_STORAGE); 无授权/失败返回 null */
internal fun workDirFileListText(subDir: String = ""): String? {
    if (!workDirFileReadable()) return null
    return try {
        val dir = java.io.File(WorkDir.displaySubPath(subDir))
        val files = dir.listFiles()?.filter { it.isFile } ?: return null
        if (files.isEmpty()) return null
        val sb = StringBuilder()
        val sdf = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
        for (f in files.sortedByDescending { it.lastModified() }) {
            val size = f.length()
            val sizeStr = if (size >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", size / 1024.0 / 1024.0)
                else if (size >= 1024) String.format(java.util.Locale.US, "%.1fKB", size / 1024.0)
                else "${size}B"
            sb.append("${f.name} | $sizeStr | ${sdf.format(java.util.Date(f.lastModified()))}\n")
        }
        "工作目录 ${WorkDir.displaySubPath(subDir)} 文件(File直读):\n${sb.toString().trim()}"
    } catch (_: Exception) {
        null
    }
}

internal fun workDirQueryList(context: Context, subDir: String = ""): String {
    val rel = WorkDir.relPath(subDir)
    val resolver = context.contentResolver
    val sb = StringBuilder()
    try {
        resolver.query(
            workDirCollection(),
            arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_MODIFIED),
            "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)",
            arrayOf(rel, "$rel/"),
            "${MediaStore.Downloads.DATE_MODIFIED} DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val size = c.getLong(1)
                val mod = c.getLong(2)
                val modStr = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                    .format(java.util.Date(mod * 1000))
                val sizeStr = if (size >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", size / 1024.0 / 1024.0)
                    else if (size >= 1024) String.format(java.util.Locale.US, "%.1fKB", size / 1024.0)
                    else "${size}B"
                sb.append("$name | $sizeStr | $modStr\n")
            }
        }
    } catch (e: Exception) {
        return "workdir_list 失败: ${e.message}"
    }
    return sb.toString().trim()
}

/** 枚举工作目录全部文件(名称+大小), 供 grep/stats 等批量工具复用 */
internal fun workDirEntries(context: Context, subDir: String = ""): List<WorkDir.Entry> {
    // 有所有文件访问就 File 直读(2026-12-24): 与 list 同口径, 防 stats 数幽灵条目
    if (workDirFileReadable()) {
        val dir = java.io.File(WorkDir.displaySubPath(subDir))
        val files = dir.listFiles()?.filter { it.isFile }
        if (files != null) return files.map { WorkDir.Entry(it.name, it.length()) }
    }
    val rel = WorkDir.relPath(subDir)
    val resolver = context.contentResolver
    val out = ArrayList<WorkDir.Entry>()
    try {
        resolver.query(
            workDirCollection(),
            arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE),
            "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)",
            arrayOf(rel, "$rel/"),
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                out.add(WorkDir.Entry(name, c.getLong(1)))
            }
        }
    } catch (_: Exception) {
    }
    // 作用域存储 owner 过滤兜底: MediaStore 只返回本 App 创建的文件, 用 File API 补齐其余
    if (out.isEmpty() && workDirFileReadable()) {
        try {
            val dir = java.io.File(WorkDir.displaySubPath(subDir))
            dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                if (out.none { it.name == f.name }) out.add(WorkDir.Entry(f.name, f.length()))
            }
        } catch (_: Exception) {
        }
    }
    return out
}

/** 按文件名+子目录定位已存在文件的 content uri(subDir 为空=根目录) */
internal fun workDirFindUri(context: Context, name: String, subDir: String = ""): Uri? {
    val resolver = context.contentResolver
    val rel = WorkDir.relPath(subDir)
    return try {
        resolver.query(
            workDirCollection(),
            arrayOf(MediaStore.Downloads._ID),
            "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?) AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf(rel, "$rel/", name),
            null
        )?.use { c ->
            if (c.moveToFirst()) ContentUris.withAppendedId(workDirCollection(), c.getLong(0)) else null
        }
    } catch (e: Exception) {
        null
    }
}

/**
 * 落盘 MIME(2026-11-15, 2026-12-26 补全): 必须与 DISPLAY_NAME 的后缀一致,
 * 否则 MediaProvider 会按 MIME 的规范扩展名补后缀——html 按 text/plain 落盘
 * 就被改名成 cat.html.txt, 改名校正也救不回来(校正时带的还是错 MIME)。
 * 旧映射只覆盖 md/json 等几个, html/css/js/java 全漏, 落到 AttachmentStore
 * 的 text/plain 兜底上。规矩: 规范扩展名对得上的给精确 MIME; 对不上的文本
 * 扩展名(ts/toml/gradle 等)给 application/octet-stream, 它没有规范扩展名,
 * 系统不会乱补后缀, 文件名原样落盘; 图片/音视频等走系统 MimeTypeMap。
 */
internal fun workDirMimeFor(name: String): String {
    val ext = name.substringAfterLast(".", "").lowercase()
    return when (ext) {
        "md", "markdown" -> "text/markdown"
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js" -> "text/javascript"
        "json" -> "application/json"
        "csv" -> "text/csv"
        "xml" -> "text/xml"
        "yml", "yaml" -> "text/yaml"
        "py" -> "text/x-python"
        "kt" -> "text/x-kotlin"
        "sh" -> "text/x-sh"
        "java" -> "text/x-java-source"
        "txt" -> "text/plain"
        in KNOWN_TEXT_EXTS -> "application/octet-stream"
        else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }
}

/**
 * 把条目 DISPLAY_NAME 校正为规范名(2026-11-15)。
 * 仅在目标名未被其它条目占用时执行, 避免触发 MediaProvider 的冲突去重再次改名。
 */
internal fun workDirRenameTo(resolver: android.content.ContentResolver, uri: Uri, safeName: String, subDir: String = "") {
    try {
        val actual = resolver.query(
            uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: return
        if (actual == safeName) return
        // 目标名已被别的条目占用时放弃改名, 否则会触发 MediaProvider 冲突去重再次改名
        val rel = WorkDir.relPath(subDir)
        val cnt = resolver.query(
            workDirCollection(),
            arrayOf(MediaStore.Downloads._ID),
            "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?) AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf(rel, "$rel/", safeName),
            null
        )?.use { c -> c.count } ?: return
        if (cnt > 0) return
        // 先对齐 MIME 再改 DISPLAY_NAME: 两者不一致时 MediaProvider 会按 MIME 重新补扩展名
        resolver.update(
            uri,
            ContentValues().apply {
                put(MediaStore.Downloads.MIME_TYPE, workDirMimeFor(safeName))
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            },
            null, null
        )
    } catch (_: Exception) {
    }
}

/**
 * 找"同一族"旧文件(2026-11-15): 规范化后与目标名相同的历史副本
 * (a.md / a.md.txt / a.md (1).txt 视为同一份), 取最近修改的一份用于覆盖写,
 * 从而终止 MediaStore 冲突去重造成的 (n) 副本堆积。
 */
internal fun workDirFindFamilyUri(context: Context, safeName: String, subDir: String = ""): Uri? {
    val rel = WorkDir.relPath(subDir)
    val target = workDirNormalizeName(safeName)
    if (target.isEmpty()) return null
    var bestUri: Uri? = null
    var bestMod = Long.MIN_VALUE
    try {
        context.contentResolver.query(
            workDirCollection(),
            arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.DATE_MODIFIED
            ),
            "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)",
            arrayOf(rel, "$rel/"),
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val n = c.getString(1) ?: continue
                if (n == safeName) continue // 精确同名会让位给 findUri
                if (workDirNormalizeName(n) != target) continue
                val mod = if (c.isNull(2)) 0L else c.getLong(2)
                if (mod >= bestMod) {
                    bestMod = mod
                    bestUri = ContentUris.withAppendedId(workDirCollection(), id)
                }
            }
        }
    } catch (_: Exception) {
    }
    return bestUri
}
