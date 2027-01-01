package io.github.aixtin.nyral.web

import java.net.URL
import okhttp3.Request
import io.github.aixtin.nyral.browser.close
import io.github.aixtin.nyral.tools.WebTools

/** WebTools 下载抓取: 网页内容下载(与 WebDownload 落盘组分开, 同包)。 */

internal fun download(url: String, ua: String = WebTools.UA, extraHeaders: Map<String, String> = emptyMap()): String? {
    var current = url
    var hs = extraHeaders
    var redirects = 0
    while (redirects <= 5) {
        // M2 修复(2026-10-20): 抓取路径与下载路径统一走 IP 锁定连接, 消除 DNS 重绑定 TOCTOU 窗口
        val client = pinnedClient(current)
            ?: return "错误: 目标被 SSRF 拦截: $current"
        val b = Request.Builder().url(current)
            .header("User-Agent", ua)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
        for ((k, v) in hs) b.header(k, v)
        val resp = client.newCall(b.build()).execute()
        try {
            val code = resp.code
            if (code in 300..399) {
                val loc = resp.header("Location") ?: return null
                val prev = current
                current = if (loc.startsWith("http")) loc else {
                    val base = URL(prev)
                    URL(base, loc).toString()
                }
                // SSRF 加固: 重定向目标同样检查
                if (ssrfBlocked(current) != null) return "错误: 重定向目标被 SSRF 拦截: $current"
                // Cookie 跨域防护: 重定向到非同域时丢弃显式 Cookie, 防止跨域泄漏
                hs = dropCookieIfCrossDomain(prev, current, hs)
                redirects++
                continue
            }
            val stream = resp.body?.byteStream() ?: return null
            // 修复: 多字节 UTF-8(中文)跨 read 块边界时按块 String() 解码会产生乱码,
            // 先累积字节再整体转字符串
            val byteOut = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            stream.use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > WebTools.MAX_BYTES) break
                    byteOut.write(buf, 0, n)
                }
            }
            val text = byteOut.toString("UTF-8")
            return if (total > WebTools.MAX_BYTES) text + "\n[下载超过2MB已截断]" else text
        } finally {
            resp.close()
        }
    }
    return null
}

