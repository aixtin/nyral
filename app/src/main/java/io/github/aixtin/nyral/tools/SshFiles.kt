package io.github.aixtin.nyral.tools

import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import com.jcraft.jsch.ChannelSftp
import org.json.JSONObject
import java.util.Vector
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.web.download

/** SshTools 文件组: SFTP 上传/下载/列目录。 */

/** 解析 SFTP 类工具入参: JSON 或 k:v 兼容 */
private fun parseJson(arg: String): JSONObject {
    val t = arg.trim()
    return if (t.startsWith("{")) {
        try { JSONObject(t) } catch (e: Exception) { JSONObject() }
    } else JSONObject()
}

/**
 * SFTP 上传: 本地工作目录文件 -> 远端
 * 参数: {"conn":"连接名","local":"工作目录文件名","remote":"远端绝对路径"}
 */
internal fun sshUpload(context: Context, arg: String): String {
    val p = parseJson(arg)
    val conn = p.optString("conn").ifEmpty { p.optString("conn_name") }
    val local = p.optString("local").ifEmpty { p.optString("file") }
    val remote = p.optString("remote").ifEmpty { p.optString("path") }
    if (conn.isEmpty() || local.isEmpty() || remote.isEmpty())
        return "错误: 参数需含 conn(连接名)/local(工作目录文件名)/remote(远端路径), 如 {\"conn\":\"vps\",\"local\":\"a.txt\",\"remote\":\"/tmp/a.txt\"}"
    val cfg = pickConfig(SshConfigStore.load(context), conn + ":")
        ?: return "未找到连接: $conn"
    if (WorkDir.isSensitiveName(local))
        return "错误: 安全拦截 — 敏感凭据文件($local)禁止 AI 上传, 如需上传请由使用者在手机端手动操作"
    val bytes = WorkDir.read(context, local)
        ?: return "错误: 工作目录不存在该文件: $local (可用 workdir_list 查看)"
    if (bytes.isEmpty()) return "错误: 文件内容为空: $local"
    if (bytes.size > 200 * 1024 * 1024) return "错误: 文件超过 200MB 上限"
    val tag = "SshTools"
    return try {
        val session = connect(context, cfg)
        val sftp = session.openChannel("sftp") as ChannelSftp
        sftp.connect(15000)
        try {
            sftp.put(java.io.ByteArrayInputStream(bytes), remote)
        } finally {
            sftp.disconnect()
            session.disconnect()
        }
        Log.i(tag, "upload done: $local -> $remote (${bytes.size} bytes)")
        "上传成功: $local -> $remote (${bytes.size} 字节)"
    } catch (e: Exception) {
        Log.e(tag, "upload FAILED", e)
        "上传失败: ${e.message}"
    }
}

/**
 * SFTP 下载: 远端 -> 本地工作目录
 * 参数: {"conn":"连接名","remote":"远端绝对路径","local":"可选本地文件名(默认取远端文件名)"}
 */
internal fun sshDownload(context: Context, arg: String): String {
    val p = parseJson(arg)
    val conn = p.optString("conn").ifEmpty { p.optString("conn_name") }
    val remote = p.optString("remote").ifEmpty { p.optString("path") }
    val localRaw = p.optString("local")
    if (conn.isEmpty() || remote.isEmpty())
        return "错误: 参数需含 conn(连接名)/remote(远端路径), 如 {\"conn\":\"vps\",\"remote\":\"/tmp/a.txt\"}"
    val cfg = pickConfig(SshConfigStore.load(context), conn + ":")
        ?: return "未找到连接: $conn"
    val localName = if (localRaw.isNotBlank()) localRaw else
        remote.substringAfterLast('/').ifEmpty { "download.bin" }
    val tag = "SshTools"
    return try {
        val session = connect(context, cfg)
        val sftp = session.openChannel("sftp") as ChannelSftp
        sftp.connect(15000)
        val out = java.io.ByteArrayOutputStream()
        try {
            sftp.get(remote, out)
        } finally {
            sftp.disconnect()
            session.disconnect()
        }
        val bytes = out.toByteArray()
        if (bytes.size > 200 * 1024 * 1024) return "错误: 文件超过 200MB 上限"
        if (!WorkDir.write(context, localName, bytes, WorkDir.SUB_DIR_DOWNLOADS))
            return "错误: 写入工作目录失败: $localName"
        Log.i(tag, "download done: $remote -> $localName (${bytes.size} bytes)")
        "下载成功: $remote -> ${WorkDir.displaySubPath(WorkDir.SUB_DIR_DOWNLOADS)}$localName (${bytes.size} 字节)"
    } catch (e: Exception) {
        Log.e(tag, "download FAILED", e)
        "下载失败: ${e.message} (stage=sftp)"
    }
}

/**
 * SFTP 列目录: 只列一级, 区分目录/文件
 * 参数: {"conn":"连接名","path":"远端目录(默认 ~)"}
 */
internal fun sshLs(context: Context, arg: String): String {
    val p = parseJson(arg)
    val conn = p.optString("conn").ifEmpty { p.optString("conn_name") }
    val path = p.optString("path").ifEmpty { p.optString("dir") }.ifEmpty { "." }
    if (conn.isEmpty()) return "错误: 缺少 conn(连接名)"
    val cfg = pickConfig(SshConfigStore.load(context), conn + ":")
        ?: return "未找到连接: $conn"
    val tag = "SshTools"
    return try {
        val session = connect(context, cfg)
        val sftp = session.openChannel("sftp") as ChannelSftp
        sftp.connect(15000)
        val sb = StringBuilder("[${cfg.name}: $path]\n")
        try {
            val list = sftp.ls(path) as? Vector<*>
            if (list == null) return "错误: 无法列目录 $path"
            @Suppress("UNCHECKED_CAST")
            for (e in list as List<ChannelSftp.LsEntry>) {
                val name = e.filename
                if (name == "." || name == "..") continue
                val isDir = e.attrs.isDir()
                val size = if (isDir) "" else e.attrs.getSize().toString()
                val mod = try {
                    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                        .format(java.util.Date(e.attrs.getMTime().toLong() * 1000L))
                } catch (_: Exception) { "" }
                sb.append(if (isDir) "[D] " else "    ").append(name)
                    .append(if (isDir) "/" else "").append(" | ").append(size).append(" | ").append(mod).append("\n")
            }
        } finally {
            sftp.disconnect()
            session.disconnect()
        }
        val r = sb.toString().trim()
        if (r.endsWith("]")) "目录为空: $path" else r
    } catch (e: Exception) {
        Log.e(tag, "ls FAILED", e)
        "ls 失败: ${e.message}"
    }
}
