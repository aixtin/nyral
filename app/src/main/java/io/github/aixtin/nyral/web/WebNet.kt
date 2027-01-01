package io.github.aixtin.nyral.web

import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import io.github.aixtin.nyral.tools.WebTools

/** WebTools 网络组: SSRF 防护 + IP 锁定连接(消除 DNS 重绑定 TOCTOU 窗口)。 */

/** 返回该地址的不安全类型描述, null 表示安全。
 *  注意: Java 的 isSiteLocalAddress 不识别 IPv6 ULA(fc00::/7), 需手动补判(类似 RFC1918 私网)。 */
private fun unsafeAddress(addr: InetAddress): String? {
    return when {
        addr.isLoopbackAddress -> "回环地址"
        addr.isLinkLocalAddress -> "链路本地地址"
        addr.isAnyLocalAddress -> "任意地址"
        addr.isSiteLocalAddress -> "站点本地地址"
        addr is Inet6Address && (addr.address[0].toInt() and 0xfe) == 0xfc -> "IPv6 ULA地址"
        else -> null
    }
}

/** SSRF 防护: 解析 host 得到全部 InetAddress 后逐项校验, 拒绝回环/链路本地/站点本地/任意地址/IPv6 ULA。
 *  基于字面量正则的旧实现会被 IPv6 / IP 编码(十进制/十六进制/八进制) / 0.0.0.0 变体 /
 *  DNS 重绑定(解析即内网) 绕过, 解析后校验可全部覆盖。命中返回原因, 否则 null。 */
internal fun ssrfBlocked(url: String): String? {
    if (!url.startsWith("http://") && !url.startsWith("https://")) return "URL必须以http://或https://开头"
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return "无法解析URL中的host"
    val rawHost = host.removePrefix("[").removeSuffix("]")
    val addresses = try {
        InetAddress.getAllByName(rawHost)
    } catch (e: Exception) {
        // 解析失败保守拦截: 连接阶段同样会失败, 同时避免攻击者利用解析失败开重绑定窗口
        return "DNS解析失败, 已拦截: ${e.message}"
    }
    for (addr in addresses) {
        val kind = unsafeAddress(addr) ?: continue
        return "不允许访问$kind ($host → ${addr.hostAddress})"
    }
    return null
}

/** 解析并校验后的连接目标 */
private data class PinnedTarget(
    val scheme: String,    // http / https
    val origHost: String,  // 原 host(IPv6 带括号)
    val port: Int,
    val ipHost: String,    // 可放入 URL 的已校验 IP(IPv6 带括号)
)

/** 解析+校验, 返回可 pin 的连接目标; 非法/被拦截返回 null */
private fun resolvePinned(url: String): PinnedTarget? {
    val u = try { java.net.URI(url) } catch (e: Exception) { return null }
    val host = u.host ?: return null
    val scheme = u.scheme
    val rawHost = host.removePrefix("[").removeSuffix("]")
    val port = if (u.port != -1) u.port else if (scheme.equals("https", true)) 443 else 80
    val addresses = try { InetAddress.getAllByName(rawHost) } catch (e: Exception) { return null }
    val ip = addresses.firstOrNull() ?: return null
    for (a in addresses) {
        if (unsafeAddress(a) != null) return null
    }
    val ipHost = if (ip is Inet6Address) "[${ip.hostAddress}]" else ip.hostAddress
    return PinnedTarget(scheme, host, port, ipHost)
}

/** 进程内共享客户端: 连接池复用, 各请求按需 newBuilder() 派生(pin DNS/调超时) */
private val webBaseClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(WebTools.CONNECT_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(WebTools.READ_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
        .build()
}

/** 构建 IP 锁定的 OkHttp 客户端: 先解析并校验全部地址(SSRF), 再把 DNS 钉到已校验 IP。
 *  HTTP/HTTPS 全程锁 IP, 消除 DNS 重绑定 TOCTOU 窗口(OkHttp 原生支持自定义 Dns,
 *  顺带补上了旧 HttpURLConnection 方案里 HTTPS 无法 pin 的缺口)。
 *  返回 null 表示被 SSRF 拦截或 URL 非法。 */
internal fun pinnedClient(url: String, readTimeoutMs: Int = WebTools.READ_TIMEOUT): OkHttpClient? {
    val t = resolvePinned(url) ?: return null
    val ip = try {
        java.net.InetAddress.getByName(t.ipHost.removePrefix("[").removeSuffix("]"))
    } catch (e: Exception) { return null }
    return webBaseClient.newBuilder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> = listOf(ip)
        })
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .build()
}
