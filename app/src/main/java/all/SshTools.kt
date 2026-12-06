package io.github.aixtin.nyral

import android.content.Context
import android.util.Log
import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import org.json.JSONObject
import java.util.Vector

object SshTools {

    init {
        // Android JCE 无 Ed25519 算法(需 Java15+), 注册 BouncyCastle Provider 供 jsch 使用
        try {
            if (java.security.Security.getProvider("BC") == null) {
                java.security.Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())
            }
        } catch (_: Exception) {
        }
    }

    /** H2(2026-10-03): 待确认主机密钥缓存(check 回调写入, trustHost 消费) */
    @Volatile internal var pendingHostKey: Pair<String, HostKey>? = null

    /** R3-3(2026-10-04): 待确认主机指纹(确认 UI 展示用); 无待确认主机时返回 null */
    fun pendingFingerprint(): String? = pendingHostKey?.second?.getFingerPrint(JSch())

    fun trustHost(context: Context, nameOrHost: String): String = sshTrustHost(context, nameOrHost)
    fun addConfig(context: Context, arg: String): String = sshAddConfig(context, arg)
    fun run(context: Context, command: String): String = sshRun(context, command)
    fun runQuery(context: Context, command: String, grep: String?, grepCtx: Int, lines: String?): String =
        sshRunQuery(context, command, grep, grepCtx, lines)
    fun upload(context: Context, arg: String): String = sshUpload(context, arg)
    fun download(context: Context, arg: String): String = sshDownload(context, arg)
    fun ls(context: Context, arg: String): String = sshLs(context, arg)
}
