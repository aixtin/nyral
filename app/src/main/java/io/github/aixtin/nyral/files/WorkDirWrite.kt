package io.github.aixtin.nyral.files

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.model.copyTo
import io.github.aixtin.nyral.update.markdown

// WorkDir 拆出: 工作目录写入域
/** 已知文本类扩展名(2026-11-15): 用于纠正模型误叠的重复后缀 a.md.txt -> a.md */
internal val KNOWN_TEXT_EXTS = setOf(
    "txt", "md", "markdown", "log", "csv", "json", "xml", "html", "htm",
    "css", "js", "mjs", "ts", "java", "kt", "kts", "c", "cpp", "cc", "h",
    "hpp", "sh", "bash", "zsh", "py", "rb", "php", "go", "rs", "sql",
    "yml", "yaml", "toml", "ini", "cfg", "conf", "env", "properties",
    "bat", "cmd", "ps1", "gradle", "lock"
)

/**
 * 文件名规范化(2026-11-15): 命名归一化下沉到 WorkDir 层, 使 workdir_write / file_export /
 * ssh_download 等所有写入入口一致生效。
 *  1) 去掉 MediaStore 冲突去重尾巴: "报告 (1).md" -> "报告.md"
 *  2) 纠正模型误叠的重复文本后缀: "早报-2026-11-15.md.txt" -> "早报-2026-11-15.md"
 */
internal fun workDirNormalizeName(raw: String): String {
    var n = raw.trim()
    if (n.isEmpty()) return n
    n = n.replace(Regex("\\s*\\(\\d+\\)(?=\\.[^.]+$)"), "")
    if (n.length > 4 && n.lowercase().endsWith(".txt")) {
        val head = n.substring(0, n.length - 4)
        val dot = head.lastIndexOf('.')
        if (dot > 0 && head.substring(dot + 1).lowercase() in KNOWN_TEXT_EXTS) n = head
    }
    return n
}

/**
 * 写文件(同名覆盖, 可指定子目录如 "下载"/"文件"; 空=根目录): 返回 true 成功, false 失败
 * 2026-12-04: 写入方式抽成 workDirWriteWith, 内存字节版与本地文件流式版共用同一套
 * MediaStore 查找/覆盖/改名逻辑, 下载续传时不必把整个文件读进内存。
 */
internal fun workDirWrite(context: Context, name: String, bytes: ByteArray, subDir: String = ""): Boolean =
    workDirWriteWith(context, name, subDir) { out -> out.write(bytes) }

/** 从本地文件流式写入工作目录(下载 .part 收尾用) */
internal fun workDirWriteFromFile(context: Context, name: String, src: java.io.File, subDir: String = ""): Boolean =
    workDirWriteWith(context, name, subDir) { out -> src.inputStream().use { it.copyTo(out) } }

@Suppress("ReturnCount", "NestedBlockDepth", "CyclomaticComplexMethod") // MediaStore 查找/覆盖/改名每步都可能早退
private fun workDirWriteWith(context: Context, name: String, subDir: String,
                             writeTo: (java.io.OutputStream) -> Unit): Boolean {
    val safeName = workDirSanitize(workDirNormalizeName(name))
    if (safeName.isEmpty()) return false
    val resolver = context.contentResolver
    val rel = WorkDir.relPath(subDir)
    val outDir = WorkDir.displaySubPath(subDir)
    return try {
        var existing = workDirFindUri(context, safeName, subDir)
        if (existing == null) {
            WorkDir.rescan(context)
            existing = workDirFindUri(context, safeName, subDir)
        }
        // 2026-11-15: 精确同名不存在时, 找规范化后同名的历史副本(a.md.txt / a (1).md)覆盖,
        // 避免每次写入都被 MediaStore 冲突去重再生成一份新副本
        if (existing == null) existing = workDirFindFamilyUri(context, safeName, subDir)
        if (existing != null) {
            // 2026-11-15: 覆盖前先把 MIME_TYPE 对齐规范名后缀, 否则后续改名会被 MediaProvider 按旧 MIME 打回
            runCatching {
                resolver.update(existing, ContentValues().apply {
                    put(MediaStore.Downloads.MIME_TYPE, workDirMimeFor(safeName))
                }, null, null)
            }
            // "wt" 会先截断旧内容, 覆盖前流式备份, 失败时尽力恢复
            val backup = workDirBackup(context, existing) ?: return false
            var written = false
            var restored = false
            try {
                resolver.openOutputStream(existing, "wt")?.use { o -> writeTo(o) } ?: return false
                written = true
            } finally {
                if (!written) restored = workDirRestore(context, existing, backup)
                if (written || restored) backup.delete()
            }
            // 2026-11-15: 命中的是同族旧副本(a.md.txt / a.md (2).txt)时, 覆盖后一并改回规范名
            workDirRenameTo(resolver, existing, safeName, subDir)
            return true
        }
        // owner 过滤兜底: 文件在磁盘但 MediaStore 查不到(非本 App 创建), 已授权时同目录临时文件原子替换
        if (workDirFileReadable()) {
            val f = java.io.File(outDir, safeName)
            if (f.isFile && workDirWriteFile(f, writeTo)) return true
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, workDirMimeFor(safeName))
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(workDirCollection(), values) ?: return false
        var published = false
        try {
            resolver.openOutputStream(uri)?.use { o -> writeTo(o) } ?: return false
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            published = true
        } finally {
            // 新条目只有完整写完才发布; 写失败或未发布成功时删除临时项
            if (!published) runCatching { resolver.delete(uri, null, null) }
        }
        // 2026-11-15: 落盘名校正。MediaProvider 可能按 MIME 补扩展名或冲突去重改名,
        // 这里把 DISPLAY_NAME 强制改回规范化后的期望名, 保证使用者看到的文件名可预期
        workDirRenameTo(resolver, uri, safeName, subDir)
        true
    } catch (e: Exception) {
        false
    }
}

private fun workDirBackup(context: Context, uri: android.net.Uri): java.io.File? {
    val backup = try {
        java.io.File.createTempFile("workdir_", ".bak", context.cacheDir)
    } catch (e: Exception) {
        return null
    }
    var ok = false
    return try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        input.use { ins -> backup.outputStream().use { out -> ins.copyTo(out) } }
        ok = true
        backup
    } catch (e: Exception) {
        null
    } finally {
        if (!ok) backup.delete()
    }
}

private fun workDirRestore(context: Context, uri: android.net.Uri, backup: java.io.File): Boolean {
    return try {
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: return false
        output.use { out -> backup.inputStream().use { ins -> ins.copyTo(out) } }
        true
    } catch (e: Exception) {
        false
    }
}

private fun workDirWriteFile(target: java.io.File, writeTo: (java.io.OutputStream) -> Unit): Boolean {
    val dir = target.parentFile ?: return false
    val tmp = try {
        java.io.File.createTempFile(".workdir_", ".tmp", dir)
    } catch (e: Exception) {
        return false
    }
    var committed = false
    return try {
        tmp.outputStream().use { out -> writeTo(out) }
        if (!tmp.renameTo(target)) return false
        committed = true
        true
    } catch (e: Exception) {
        false
    } finally {
        if (!committed) tmp.delete()
    }
}

/**
 * 写文件并返回真实落盘名(2026-11-15): MediaProvider 可能按 MIME 补扩展名/冲突改名,
 * renameTo 也可能因同族冲突放弃纠正, 所以写完回读 DISPLAY_NAME 才算数。
 * 失败返回 null; 回读不到时退回规范化后的期望名。
 */
internal fun workDirWriteNamed(context: Context, name: String, bytes: ByteArray, subDir: String = ""): String? {
    if (!workDirWrite(context, name, bytes, subDir)) return null
    val safeName = workDirSanitize(workDirNormalizeName(name))
    return workDirActualName(context, safeName, subDir) ?: safeName
}

/** 回读某个文件在 MediaStore 里的真实 DISPLAY_NAME */
internal fun workDirActualName(context: Context, name: String, subDir: String = ""): String? {
    val safeName = workDirSanitize(workDirNormalizeName(name))
    if (safeName.isEmpty()) return null
    val uri = workDirFindUri(context, safeName, subDir) ?: workDirFindFamilyUri(context, safeName, subDir) ?: return null
    return try {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }
}
