package io.github.aixtin.nyral

import android.content.Context
import java.net.SocketException
import java.net.URL
import org.json.JSONObject
import okhttp3.Request

/** WebTools 下载组: 文件下载落盘 + 粗略 HTML 转文本。 */

/**
 * 参数: {"url":"https://...","name":"可选保存文件名","headers":{"Cookie":"...","Referer":"..."}}
 * 返回: 下载结果, "下载成功"即已落盘, 无需再验证
 * 下载 URL 内容并保存到手机工作目录 Download/Nyral_work/(二进制安全)。
 * 未指定 name 时从 URL 末尾或 Content-Disposition 推断文件名。
 */

internal fun webSave(context: Context, arg: String): String {
    val json = try { JSONObject(arg) } catch (e: Exception) { null }
    val url = json?.optString("url")?.takeIf { it.isNotBlank() } ?: arg.trim()
    val givenName = json?.optString("name").orEmpty().trim()
    ssrfBlocked(url)?.let { return "错误: $it" }
    if (givenName.isNotEmpty() && givenName.contains('/')) {
        return "错误: 保存文件名不能含路径分隔符, 只能填文件名"
    }
    val headers = mergeHeaders(context, url, parseHeaders(json))
    var lastErr: String? = null
    // 下载中断(SocketException)自动重试 1 次: ddos-guard 等防护墙常先重置连接再允许访问
    for (attempt in 1..2) {
        val r = saveOnce(context, url, givenName, headers)
        if (r.success) return r.msg
        lastErr = r.msg
        if (r.retryable && attempt == 1) {
            android.util.Log.w("Nyral", "web_download interrupted, retry #1")
            try { Thread.sleep(800) } catch (_: InterruptedException) {}
            continue
        }
        break
    }
    return "错误: $lastErr"
}

/** 单次下载尝试; retryable=true 表示连接被重置可重试, false 为确定性失败无需重试 */
/** 2026-12-04: 下载失败原因码, 让模型知道是 DNS/连接/证书/超时/断流还是写盘问题 */
private fun dlCause(e: Throwable): String {
    val m = (e.message ?: "").lowercase()
    return when {
        e is java.net.UnknownHostException -> "dns"
        e is javax.net.ssl.SSLException -> "tls"
        m.contains("timeout") || m.contains("timed out") -> "timeout"
        m.contains("reset") || m.contains("broken pipe") || m.contains("eof") -> "reset"
        else -> "io"
    }
}

private const val HTTP_SERVER_ERROR_MIN = 500

private data class DlResult(
    val success: Boolean, val msg: String, val retryable: Boolean = false,
    val code: Int = 0, val got: Long = 0, val total: Long = -1, val stage: String = "")

private fun saveOnce(context: Context, url: String, givenName: String, headers: Map<String, String>): DlResult {
    var current = url
    var hs = headers
    var redirects = 0
    while (redirects <= 5) {
        val client = pinnedClient(current, WebTools.READ_TIMEOUT * 2)
            ?: return DlResult(false, ssrfBlocked(current)?.let { "目标被 SSRF 拦截: $it" } ?: "打开连接失败(URL非法或解析失败)")
        val resp = try {
            val b = Request.Builder().url(current)
                .header("User-Agent", WebTools.UA)
                .header("Accept", "*/*")
            for ((k, v) in hs) b.header(k, v)
            // 手动跟随重定向: 每跳做 SSRF 复查 + Cookie 跨域防护(客户端已 followRedirects(false))
            client.newCall(b.build()).execute()
        } catch (e: SocketException) {
            return DlResult(false, "下载被服务器中断(${e.message}) stage=connect cause=" + dlCause(e),
                retryable = true, stage = "connect")
        } catch (e: Exception) {
            return DlResult(false, (e.message ?: "未知错误") + " stage=connect cause=" + dlCause(e), stage = "connect")
        }
        try {
            val code = resp.code
            if (code in 300..399) {
                val loc = resp.header("Location") ?: return DlResult(false, "重定向无 Location")
                val prev = current
                current = if (loc.startsWith("http")) loc else {
                    runCatching { URL(URL(prev), loc).toString() }.getOrNull()
                        ?: return DlResult(false, "重定向目标解析失败")
                }
                // SSRF 加固: 重定向目标同样复查
                if (ssrfBlocked(current) != null) return DlResult(false, "重定向目标被 SSRF 拦截: $current")
                // Cookie 跨域防护: 跨域丢弃原 Cookie, 并按 site_auth 为新域重新注入
                hs = mergeHeaders(context, current, dropCookieIfCrossDomain(prev, current, hs))
                redirects++
                continue
            }
            if (code !in 200..299) {
                val httpCause = if (code >= HTTP_SERVER_ERROR_MIN) "http_5xx" else "http_4xx"
                return DlResult(false, "HTTP $code (stage=status cause=$httpCause)", code = code, stage = "status")
            }
            val disposition = resp.header("Content-Disposition")
            var name = givenName
            if (name.isEmpty()) {
                // 依次尝试: Content-Disposition filename -> URL 路径末段
                name = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").find(disposition.orEmpty())
                    ?.groupValues?.get(1)?.trim()
                    ?: current.substringAfterLast('/').substringBefore('?').ifEmpty { "download" }
            }
            name = WorkDir.sanitize(name).ifEmpty { "download" }
            val contentLen = resp.header("Content-Length")?.toLongOrNull() ?: -1
            if (contentLen > 100L * 1024 * 1024)
                return DlResult(false, "文件超过 100MB 上限 ($contentLen 字节, stage=precheck cause=size)",
                    code = code, total = contentLen, stage = "precheck")
            var got = 0L
            val bytes = try {
                val ins = resp.body?.byteStream()
                    ?: return DlResult(
                        false, "响应无内容(got=0, stage=body)",
                        code = code, total = contentLen, stage = "body"
                    )
                val bos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                ins.use { st ->
                    while (true) {
                        val n = st.read(buf)
                        if (n <= 0) break
                        got += n
                        if (got > 100L * 1024 * 1024) {
                            return DlResult(false, "文件超过 100MB 上限(got=$got stage=body cause=size)",
                                code = code, got = got, total = contentLen, stage = "body")
                        }
                        bos.write(buf, 0, n)
                    }
                }
                bos.toByteArray()
            } catch (e: SocketException) {
                val tot = if (contentLen > 0) contentLen.toString() else "?"
                return DlResult(false, "下载被服务器中断(${e.message}) got=$got/$tot stage=body cause=" + dlCause(e) +
                    "，已自动重试一次",
                    retryable = true, code = code, got = got, total = contentLen, stage = "body")
            }
            if (bytes.isEmpty())
                return DlResult(false, "响应无内容(got=0, stage=body cause=empty)",
                    code = code, total = contentLen, stage = "body")
            if (!WorkDir.write(context, name, bytes, WorkDir.SUB_DIR_DOWNLOADS))
                return DlResult(false, "写入工作目录失败: $name (got=${bytes.size} stage=write cause=disk)",
                    code = code, got = got, total = contentLen, stage = "write")
            val tot = if (contentLen > 0) ", total=$contentLen" else ""
            val okMsg = "下载成功: ${WorkDir.displaySubPath(WorkDir.SUB_DIR_DOWNLOADS)}$name" +
                " (${bytes.size} 字节, http=$code$tot)"
            return DlResult(true, okMsg, code = code, got = got, total = contentLen, stage = "done")
        } catch (e: SocketException) {
            return DlResult(false, "下载被服务器中断(${e.message}) stage=body cause=" + dlCause(e),
                retryable = true, stage = "body")
        } catch (e: Exception) {
            return DlResult(false, (e.message ?: "未知错误") + " cause=" + dlCause(e))
        } finally {
            resp.close()
        }
    }
    return DlResult(false, "重定向次数过多")
}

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

/** 粗略HTML转文本: 去script/style/标签, 解码实体, 保留标题 */
internal fun extractText(html: String): String {
    val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.trim().orEmpty()
    var s = html
    s = s.replace(Regex("(?is)<(script|style|noscript)[^>]*>.*?</\\1>"), " ")
    s = s.replace(Regex("(?is)<br\\s*/?>"), "\n")
    s = s.replace(Regex("(?is)</(p|div|h[1-6]|li|tr)>"), "\n")
    s = s.replace(Regex("(?s)<[^>]+>"), " ")
    s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&apos;", "'")
    return if (title.isNotEmpty()) "标题: $title\n$s" else s
}
