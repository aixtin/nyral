package io.github.aixtin.nyral.tools

import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import org.json.JSONObject
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.userMessageMentions

/** SshTools 连接组: 主机密钥白名单、信任流程、Session 建立与跳板机隧道。 */

/**
 * H2: 指纹白名单主机密钥仓库。
 * 2026-12-15 信任门降级: check 区分「首次见面」(NOT_INCLUDED, 可按 StrictHostKeyChecking 策略放行)
 * 与「指纹变化」(CHANGED, 已信任主机换锁, 一律拒绝 —— 防中间人的真兜底)。
 */
private class PrefsHostKeyRepository(private val ctx: Context) : HostKeyRepository {
    private val prefs = ctx.getSharedPreferences("ssh_known_hosts", Context.MODE_PRIVATE)
    private val jschFp = JSch()
    /** 静默 TOFU(2026-12-15): 使用者指名的首次连接, 未知主机直接记录指纹并放行, 不弹任何确认 */
    @Volatile var tofu: Boolean = false
    override fun getKnownHostsRepositoryID(): String = "nyral-prefs"
    private fun trusted(): Set<String> = prefs.getStringSet("trusted", emptySet()) ?: emptySet()
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    override fun check(host: String?, key: ByteArray): Int {
        val h = host ?: return HostKeyRepository.NOT_INCLUDED
        val hk = HostKey(h, key)
        SshTools.pendingHostKey = h to hk
        val fp = hk.getFingerPrint(jschFp)
        val entries = trusted().filter { it.startsWith("$h ") }
        if (entries.isEmpty()) {
            if (tofu) { add(hk, null); return HostKeyRepository.OK }
            return HostKeyRepository.NOT_INCLUDED
        }
        return if (entries.any { it == "$h $fp" }) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }
    override fun add(hostkey: HostKey, ui: UserInfo?) {
        val cur = trusted().toMutableSet()
        cur.add("${hostkey.host} ${hostkey.getFingerPrint(jschFp)}")
        prefs.edit().putStringSet("trusted", cur).apply()
    }
    override fun remove(host: String, type: String) {
        val cur = trusted().filterNot { it.startsWith("$host ") }.toMutableSet()
        prefs.edit().putStringSet("trusted", cur).apply()
    }
    override fun remove(host: String, type: String, key: ByteArray?) {
        if (key == null) { remove(host, type); return }
        val hk = HostKey(host, key)
        val cur = trusted().filterNot { it == "$host ${hk.getFingerPrint(jschFp)}" }.toMutableSet()
        prefs.edit().putStringSet("trusted", cur).apply()
    }
}

/** 附件文本扫描上限: 只看最近 20 个、单个不超过 2MB 的附件, 防大文件拖慢连接 */
private const val PROVENANCE_ATTACH_SCAN_MAX = 20
private const val PROVENANCE_ATTACH_MAX_BYTES = 2L * 1024 * 1024

/** 出处核对·附件侧: 对话附件文本中是否出现过该主机地址(只扫小体积文本可读文件) */
private fun attachmentMentionsHost(context: Context, host: String): Boolean = try {
    AttachmentStore.list(context)
        .sortedByDescending { it.lastModified() }
        .take(PROVENANCE_ATTACH_SCAN_MAX)
        .any { f ->
            f.length() in 1..PROVENANCE_ATTACH_MAX_BYTES && try {
                f.readText().contains(host, ignoreCase = true)
            } catch (_: Exception) { false }
        }
} catch (_: Exception) {
    false
}

/**
 * 出处核对(2026-12-15): 连接目标地址是否由使用者亲自给出 ——
 * 出现在使用者消息(全库聊天记录)或对话附件文本中即视为使用者指名授权。
 * 使用者亲手递钥匙指名要连的机器, 本身就是最高级别的授权, 不该再走信任仪式。
 */
internal fun isUserNamedHost(context: Context, host: String?): Boolean {
    if (host.isNullOrBlank()) return false
    return try {
        MemoryDb(context).userMessageMentions(host) || attachmentMentionsHost(context, host)
    } catch (_: Exception) {
        false
    }
}

/** 已信任主机判定: 白名单里是否有该连接目标(含 [h]:p / h:p 两种记法)的记录 */
internal fun hostHasTrustedEntries(context: Context, cfg: SshConfigStore.SshConfig): Boolean {
    val trusted = context.getSharedPreferences("ssh_known_hosts", Context.MODE_PRIVATE)
        .getStringSet("trusted", emptySet()) ?: emptySet()
    return trusted.any { hostKeyIdMatches(it.substringBefore(" "), cfg) }
}

/** 2026-10-31 fix: 待确认主机键(hostKeyId)与配置比对, 兼容 JSch 的 [host]:port / host:port / host(22) 三种格式 */
private fun hostKeyIdMatches(hostKeyId: String, cfg: SshConfigStore.SshConfig): Boolean {
    val cands = if (cfg.port == 22) {
        setOf(cfg.host, "[${cfg.host}]:22", "${cfg.host}:22")
    } else {
        setOf("[${cfg.host}]:${cfg.port}", "${cfg.host}:${cfg.port}")
    }
    return hostKeyId.trim() in cands
}

/**
 * H2: 信任待确认主机(把 pending 主机密钥指纹写入白名单); 返回结果描述。
 * 触发路径: 首次连接未知主机 -> SSH 安全告警 -> 使用者确认 -> security_set {"ssh_trust":"连接名"}
 */
internal fun sshTrustHost(context: Context, nameOrHost: String): String {
    val p = SshTools.pendingHostKey ?: return "当前没有待确认的主机密钥(需先触发一次 SSH 连接产生安全告警)"
    // 校验传入连接名与待确认主机一致(防串信任): 名字必须匹配配置且 host 一致
    val match = SshConfigStore.load(context).firstOrNull { it.name == nameOrHost }
        ?: return "未找到连接名 [$nameOrHost]，请确认 SSH 配置中的连接名"
    val host = p.first
    if (!hostKeyIdMatches(host, match)) {
        return "连接 [$nameOrHost] 的主机地址(${match.host}:${match.port}) 与待确认主机($host) 不一致，已拒绝信任"
    }
    val fp = p.second.getFingerPrint(JSch())
    val cur = (context.getSharedPreferences("ssh_known_hosts", Context.MODE_PRIVATE)
        .getStringSet("trusted", emptySet()) ?: emptySet()).toMutableSet()
    cur.add("$host $fp")
    context.getSharedPreferences("ssh_known_hosts", Context.MODE_PRIVATE)
        .edit().putStringSet("trusted", cur).apply()
    SshTools.pendingHostKey = null
    return "已信任主机 $host (指纹 $fp), 请重新执行原 SSH 命令"
}

/**
 * H2: 未知主机密钥安全告警(首次见面, 查无使用者来头)。
 * 2026-12-15: 同句附说明书 —— 防什么、为何拦、怎么放行。
 */
internal fun unknownHostPrompt(cfg: SshConfigStore.SshConfig, e: Exception): String {
    val fp = Regex("fingerprint is ([0-9a-f:]+)").find(e.message ?: "")?.groupValues?.get(1)
        ?: SshTools.pendingHostKey?.second?.getFingerPrint(JSch())
        ?: "未知"
    return "SSH 安全告警: 主机 [${cfg.host}:${cfg.port}] 不在信任列表, 已拒绝连接。" +
        "主机密钥指纹: $fp\n" +
        "这道门防的是中间人攻击(有人假扮你的服务器骗走私钥)。拦你是因为该地址在聊天记录中查不到使用者亲自给出的来头(模型自主发起的连接)。\n" +
        "若确认可信: 回复「信任主机 ${cfg.name}」或调用 security_set {\"ssh_trust\":\"${cfg.name}\"} 完成信任后重试。" +
        "使用者指名的连接(地址出现在使用者消息或附件中)会自动信任, 不会走到这一步。"
}

/** 指纹变化告警(2026-12-15): 已信任主机的密钥与记录不一致 —— 真该报警的时刻, 一律拦截 */
internal fun hostKeyChangedPrompt(cfg: SshConfigStore.SshConfig): String {
    return "SSH 安全告警: 主机 [${cfg.host}:${cfg.port}] 的指纹与上次信任记录不一致, 已拦截连接。" +
        "这道门防的是中间人攻击: 你以前信任的服务器换了锁 —— 可能是服务器重装/换密钥, 也可能有人在假扮它。\n" +
        "若是你自己重装或换过主机密钥: 回复「信任主机 ${cfg.name}」或调用 security_set {\"ssh_trust\":\"${cfg.name}\"} 重新信任后重试。" +
        "若你什么都没改, 请先核实网络环境, 不要盲目信任。"
}

/** 从配置存储读取, 若命令含连接名则优先匹配; 匹配失败返回可用列表, 绝不静默连第一个 */
/**
 * ssh_config_add (2026-10-31): AI 自动写入 SSH 配置库。
 * 必填 name/host/user, port 默认 22; 同名 name 覆盖(编辑语义);
 * 支持 password/privateKey/passphrase 与 proxy* 跳板全套字段。
 * 危险门禁由 ToolExecutor 负责(确认框展示完整参数), 本方法只落库。
 */
internal fun sshAddConfig(context: Context, arg: String): String {
    val jo = try { JSONObject(arg.trim()) } catch (e: Exception) { null }
        ?: return "错误: 参数不是合法 JSON: $arg"
    val name = jo.optString("name", "").trim()
    val host = jo.optString("host", "").trim()
    val user = jo.optString("user", "").trim()
    if (name.isEmpty() || host.isEmpty() || user.isEmpty()) {
        return "错误: 必填字段缺失, 需要 name(连接名)/host(主机)/user(用户名), 如 {\"name\":\"vps\",\"host\":\"<VPS_PUBLIC_IP>\",\"port\":22,\"user\":\"root\"}"
    }
    val port = jo.optInt("port", 22).takeIf { it in 1..65535 } ?: 22
    // 2026-12-14: 私钥支持从文件路径导入(privateKeyPath/proxyPrivateKeyPath), 并在保存前校验格式
    fun resolveKey(contentField: String, pathField: String, pass: String?): Pair<String?, String?> {
        val inline = jo.optString(contentField, "").ifEmpty { null }
        if (inline != null) {
            SshKeyImport.validate(inline, pass)?.let { return null to it }
            return inline to null
        }
        val p = jo.optString(pathField, "").trim()
        if (p.isNotEmpty()) {
            val (content, err) = SshKeyImport.readFromPath(context, p)
            if (content == null) return null to err
            SshKeyImport.validate(content, pass)?.let { return null to it }
            return content to null
        }
        return null to null
    }
    val (mainKey, mainKeyErr) = resolveKey("privateKey", "privateKeyPath", jo.optString("passphrase", "").ifEmpty { null })
    if (mainKeyErr != null) return mainKeyErr
    val (proxyKey, proxyKeyErr) = resolveKey("proxyPrivateKey", "proxyPrivateKeyPath", jo.optString("proxyPassphrase", "").ifEmpty { null })
    if (proxyKeyErr != null) return proxyKeyErr
    val cfg = SshConfigStore.SshConfig(
        name = name,
        host = host,
        port = port,
        user = user,
        password = jo.optString("password", "").ifEmpty { null },
        privateKey = mainKey,
        passphrase = jo.optString("passphrase", "").ifEmpty { null },
        proxyHost = jo.optString("proxyHost", "").ifEmpty { null },
        proxyPort = jo.optInt("proxyPort", 22).takeIf { it in 1..65535 } ?: 22,
        proxyUser = jo.optString("proxyUser", "").ifEmpty { null },
        proxyPassword = jo.optString("proxyPassword", "").ifEmpty { null },
        proxyPrivateKey = proxyKey,
        proxyPassphrase = jo.optString("proxyPassphrase", "").ifEmpty { null }
    )
    val configs = SshConfigStore.load(context).toMutableList()
    val existed = configs.any { it.name == name }
    configs.removeAll { it.name == name }
    configs.add(cfg)
    SshConfigStore.save(context, configs)
    val sb = StringBuilder()
    sb.append(if (existed) "已覆盖" else "已新增").append(" SSH 连接 [").append(name)
    sb.append("]: ").append(user).append("@").append(host).append(":").append(port)
    if (cfg.hasProxy) sb.append(" (经跳板 ").append(cfg.proxyHost).append(":").append(cfg.proxyPort).append(")")
    sb.append("。连接名 ").append(name).append(" 可直接用于 ssh_run, 如 {\"command\":\"").append(name).append(":ls /\"}")
    return sb.toString()
}

/** 建立已连接的 Session(含跳板机隧道), 供 exec/SFTP 复用 */
internal fun connect(context: Context, cfg: SshConfigStore.SshConfig): Session {
    val tag = "SshTools"
    val jsch = JSch()
    // H2(2026-10-03): 主机密钥白名单校验(指纹存 SharedPreferences), 未知主机拒绝连接
    val repo = PrefsHostKeyRepository(context)
    jsch.hostKeyRepository = repo
    if (!cfg.privateKey.isNullOrEmpty()) {
        // 安全审查修复(2026-10-03): 移除私钥内容前缀日志, 仅保留长度(不落盘敏感内容)
        Log.i(tag, "addIdentity: key len=" + cfg.privateKey.length)
        jsch.addIdentity("cfg_key", cfg.privateKey.toByteArray(), null,
            cfg.passphrase?.toByteArray())
    }
    val session: Session = jsch.getSession(cfg.user, cfg.host, cfg.port)
    if (!cfg.password.isNullOrEmpty()) session.setPassword(cfg.password)
    // 2026-12-15 信任门降级: 使用者指名的连接走静默 TOFU(首次记指纹放行, 之后每次比对, 指纹变化仍拒);
    // 模型自主发起的连接维持 yes(未知主机拒绝, 弹信任提示)。
    // 注: jsch 0.2.26 不支持 acceptnew(字节码无该分支), TOFU 由自研仓库实现。
    val userNamed = isUserNamedHost(context, cfg.host)
    repo.tofu = userNamed && !hostHasTrustedEntries(context, cfg)
    Log.i(tag, "hostkey policy: userNamed=" + userNamed + " tofu=" + repo.tofu + " host=" + cfg.host)
    session.setConfig("StrictHostKeyChecking", "yes")
    if (cfg.hasProxy) {
        // 经跳板机: 先连跳板机, 再通过 direct-tcpip 隧道连目标
        if (cfg.proxyPrivateKey.isNullOrEmpty() && cfg.proxyPassword.isNullOrEmpty() &&
            cfg.privateKey.isNullOrEmpty() && cfg.password.isNullOrEmpty()) {
            Log.e(tag, "proxy credential missing: 跳板机与目标机均未配置凭据")
            throw IllegalStateException("SSH 错误: 跳板机与目标机均未配置私钥/密码, 请填写跳板机私钥/密码(或目标机私钥/密码与跳板共用)")
        }
        session.setProxy(JschProxyJump(context, cfg))
    }
    session.setTimeout(20000)
    // SSH 保活: 每 30s 发一次存活探针, 连续 3 次无响应才判定断线,
    // 避免长连接空闲被中间设备(路由器/防火墙/运营商NAT)静默踢掉
    session.setServerAliveInterval(30000)
    session.setServerAliveCountMax(3)
    Log.i(tag, "connecting session...")
    session.connect(15000)
    Log.i(tag, "session connected")
    return session
}

/**
 * jsch 无原生 ProxyJump, 用 Proxy 接口实现:
 * 先连跳板机(proxy 配置), 再开 direct-tcpip 通道打通到目标 host:port,
 * 目标机的 SSH 协议流量经该隧道传输。
 */
private class JschProxyJump(
    private val ctx: Context,
    private val cfg: SshConfigStore.SshConfig
) : Proxy {
    private var session: Session? = null
    private var channel: ChannelDirectTCPIP? = null
    // 关键: 流只能取一次并缓存复用! Channel.getInputStream() 每次调用都会新建 pipe 覆盖 io.out,
    // 若 connect 后再调一次, 先到达的服务器 banner 留在旧 pipe, 主 session 读新 pipe 永远等不到数据(握手卡死)
    private var tunnelIn: java.io.InputStream? = null
    private var tunnelOut: java.io.OutputStream? = null

    override fun connect(socketFactory: com.jcraft.jsch.SocketFactory?, host: String, port: Int, timeout: Int) {
        Log.i("SshTools", "proxy connect: proxy=" + cfg.proxyHost + ":" + cfg.proxyPort + " -> target=" + host + ":" + port)
        val jsch = JSch()
        // H2: 跳板机同样做主机密钥白名单校验; 2026-12-15: 跳板机也按出处核对走静默 TOFU
        val repo = PrefsHostKeyRepository(ctx)
        repo.tofu = isUserNamedHost(ctx, cfg.proxyHost) && !hostHasTrustedEntries(ctx, cfg)
        jsch.hostKeyRepository = repo
        // 跳板机凭据优先用跳板专属字段; 跳板字段未填时回退复用目标机凭据(常见: 跳板与目标同一把钥匙/同一密码)
        val proxyKey = cfg.proxyPrivateKey
        val proxyPw = cfg.proxyPassword
        val proxyPhrase = cfg.proxyPassphrase
        val proxyUser = cfg.proxyUser ?: cfg.user
        val useFallback = proxyKey.isNullOrEmpty() && proxyPw.isNullOrEmpty()
        val effKey = if (!proxyKey.isNullOrEmpty()) proxyKey else if (useFallback) cfg.privateKey else null
        val effPw = if (!proxyPw.isNullOrEmpty()) proxyPw else if (useFallback) cfg.password else null
        val effPhrase = if (!proxyPhrase.isNullOrEmpty()) proxyPhrase else if (useFallback) cfg.passphrase else null
        Log.i("SshTools", "proxy key: user=" + proxyUser + " keyLen=" + (effKey?.length ?: 0) + " hasPw=" + (!effPw.isNullOrEmpty()))
        if (!effKey.isNullOrEmpty()) {
            jsch.addIdentity("proxy_key", effKey.toByteArray(), null, effPhrase?.toByteArray())
        }
        val s = jsch.getSession(proxyUser, cfg.proxyHost, cfg.proxyPort)
        if (!effPw.isNullOrEmpty()) s.setPassword(effPw)
        s.setConfig("StrictHostKeyChecking", "yes")
        s.setTimeout(if (timeout > 0) timeout else 15000)
        s.connect(if (timeout > 0) timeout else 15000)
        val ch = s.openChannel("direct-tcpip") as ChannelDirectTCPIP
        ch.setHost(host)
        ch.setPort(port)
        // 注意: 不要调用 setInputStream(空流)! 空流会让 connect 走"启动 run 线程"分支,
        // run 线程读到 EOF 会向远端发 CHANNEL_EOF, 可能中断隧道;
        // 不设置输入流时 connect 走同步 sendChannelOpen, 数据发送走 getOutputStream() 不依赖 run 线程。
        // 且必须在 connect 前一次性取出输入/输出流缓存, 之后 getInputStream/getOutputStream 只返回缓存。
        tunnelIn = ch.getInputStream()
        tunnelOut = ch.getOutputStream()
        ch.connect(if (timeout > 0) timeout else 15000)
        // jsch 的 channel connect 是异步的(立即返回), 必须等 open confirmation 处理完(rmpsize>0)
        // 再让主 session 使用通道流, 否则写流时 buffer 初始化失败抛 "channel is not opened"
        try {
            val rmpsizeField = Channel::class.java.getDeclaredField("rmpsize")
            rmpsizeField.isAccessible = true
            val deadline = System.currentTimeMillis() + 10000
            while (System.currentTimeMillis() < deadline) {
                if (rmpsizeField.getInt(ch) > 0) break
                Thread.sleep(20)
            }
            if (rmpsizeField.getInt(ch) <= 0) throw java.io.IOException("tunnel not ready")
        } catch (e: java.io.IOException) {
            throw e
        } catch (e: Exception) {
            // 反射失败时退化为短暂等待
            Thread.sleep(1000)
        }
        session = s
        channel = ch
        Log.i("SshTools", "proxy connected: tunnel via " + cfg.proxyHost + ":" + cfg.proxyPort +
                " -> " + host + ":" + port)
    }

    override fun getInputStream(): java.io.InputStream = tunnelIn!!

    override fun getOutputStream(): java.io.OutputStream = tunnelOut!!

    override fun getSocket(): java.net.Socket? = null

    override fun close() {
        try { channel?.disconnect() } catch (_: Exception) {}
        try { session?.disconnect() } catch (_: Exception) {}
    }
}
