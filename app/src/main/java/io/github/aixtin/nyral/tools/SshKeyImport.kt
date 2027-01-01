package io.github.aixtin.nyral.tools

import android.content.Context
import com.jcraft.jsch.JSch
import java.io.File
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.AttachmentStore

/**
 * 2026-12-14: SSH 私钥导入与保存前校验。
 * 背景: 曾有服务器把 53 字节残钥落库, 连接时才报 invalid privatekey;
 * 且 JSch 对 OpenSSH 新格式(ed25519 等 OpenSSH 新格式私钥头)支持差,
 * 完整密钥也可能解析失败。故 add_config 保存前先用 JSch 试解析, 坏密钥当场报错。
 */
internal object SshKeyImport {

    /**
     * 从手机本地路径读取私钥文件(应用持有 MANAGE_EXTERNAL_STORAGE, 可直读公共存储)。
     * 2026-12-15: 支持 att:// 对话附件引用——上传的私钥落库为 .bin(二进制 mime),
     * attach_read 拒读, AI 也不应把私钥内容读进对话上下文; 路径导入是唯一通道。
     * 返回 (内容, null) 或 (null, 错误描述)。
     */
    fun readFromPath(context: Context, path: String): Pair<String?, String?> {
        if (path.startsWith("att://")) {
            val af = AttachmentStore.resolveByName(context, path.removePrefix("att://"))
                ?: return null to "错误: 对话附件不存在或未落盘: $path"
            val alen = try { af.length() } catch (_: Throwable) { -1L }
            if (alen !in 1..1_048_576L) {
                return null to "错误: 附件文件大小异常($alen 字节), 私钥应在 1MB 以内: $path"
            }
            return try { af.readText() to null } catch (e: Exception) {
                null to "错误: 附件读取失败: ${e.message}"
            }
        }
        val f = try { File(path) } catch (e: Exception) { return null to "错误: privateKeyPath 路径非法: $path" }
        if (!f.exists()) return null to "错误: privateKeyPath 文件不存在: $path"
        if (!f.isFile) return null to "错误: privateKeyPath 不是文件: $path"
        val len = try { f.length() } catch (_: Throwable) { -1L }
        if (len !in 1..1_048_576L) {
            return null to "错误: privateKeyPath 文件大小异常($len 字节), 私钥应在 1MB 以内: $path"
        }
        return try { f.readText() to null } catch (e: Exception) {
            null to "错误: privateKeyPath 读取失败: ${e.message}"
        }
    }

    /**
     * 保存前校验: 与 connect() 同样走 JSch.addIdentity 试解析, 能解析才允许落库。
     * 返回 null 表示通过, 否则为错误描述。
     */
    fun validate(key: String, passphrase: String?): String? {
        if (key.length < 100) {
            return "错误: 私钥内容过短(${key.length} 字符), 疑似不完整, 已拒绝保存。" +
                "请提供完整私钥; 若为 OpenSSH 新格式(ed25519 等), 请转 PEM: ssh-keygen -p -m PEM -f <keyfile>"
        }
        return try {
            val jsch = JSch()
            jsch.addIdentity("save_validate", key.toByteArray(), null, passphrase?.toByteArray())
            null
        } catch (e: Exception) {
            "错误: 私钥无法被 JSch 解析(${e.message}), 已拒绝保存。" +
                "若为 OpenSSH 新格式(ed25519 等), 请转 PEM: ssh-keygen -p -m PEM -f <keyfile>, 或改用 RSA 密钥"
        }
    }
}
