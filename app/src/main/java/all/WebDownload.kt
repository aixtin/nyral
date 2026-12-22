@file:Suppress("InvalidPackageDeclaration", "TooManyFunctions") // all/ 目录沿用包名; 下载域本就聚在单文件(续传/落盘/转文本同一条链)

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
    // 使用者明确说过慢也接着下(2026-12-21): 看门狗闭嘴, 不许工具反复打断人家拍板的事
    val patient = json?.optBoolean("continue_slow", false) == true
    var lastErr: String? = null
    // 下载中断(SocketException)自动重试 1 次: ddos-guard 等防护墙常先重置连接再允许访问
    for (attempt in 1..2) {
        val r = saveOnce(context, url, givenName, headers, patient)
        if (r.success) return r.msg
        // 慢到停下来报告/使用者按停止: 这是中间态不是错误, 原样返回, 更不许自己默默重试
        if (r.stage == "slow" || r.stage == "cancelled") return r.msg
        lastErr = r.msg
        if (r.retryable && attempt == 1) {
            Diag.w("Nyral", "web_download interrupted, retry #1")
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
private const val PART_MIN_BYTES = 65536L
private const val PART_DIR_NAME = "dl_part"
// 单文件下载上限(2026-12-13): 旧值 100MB 是"内存下载"时代的保守阈值, 现在全程流式写 dl_part 断点文件,
// 真实约束是磁盘而不是内存, 因此上限放宽到 2GB, 并在下面按剩余空间二次把关。
private const val MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024 * 1024
private const val HTTP_CODE_OK = 200
private const val HTTP_CODE_PARTIAL = 206
private const val HTTP_CODE_RANGE_416 = 416

private data class DlResult(
    val success: Boolean, val msg: String, val retryable: Boolean = false,
    val code: Int = 0, val got: Long = 0, val total: Long = -1, val stage: String = "")

/**
 * 下载断点续传(2026-12-04): 半截文件落在 app 私有 dl_part/ 下, 不污染使用者可见的下载目录。
 * 断点有效性靠三样: URL 一致 + part 实际字节数等于记录的 got + 服务端 ETag/Last-Modified 未变。
 * 只有拿到 206 且 Content-Range 起点对得上才真正追加写; 服务端回 200(忽略 Range)就丢掉断点从头来。
 */
private class PartMeta {
    var url = ""
    var got = 0L
    var total = -1L
    var etag = ""
    var lastMod = ""
}

private fun partKey(url: String): String =
    java.security.MessageDigest.getInstance("MD5").digest(url.toByteArray())
        .joinToString("") { String.format(java.util.Locale.US, "%02x", it) }

private fun partFileOf(context: Context, url: String) =
    java.io.File(java.io.File(context.filesDir, PART_DIR_NAME), partKey(url) + ".part")

private fun metaFileOf(context: Context, url: String) =
    java.io.File(java.io.File(context.filesDir, PART_DIR_NAME), partKey(url) + ".json")

private fun readPartMeta(f: java.io.File): PartMeta? = try {
    if (!f.isFile) null else {
        val j = JSONObject(f.readText())
        PartMeta().apply {
            url = j.optString("url")
            got = j.optLong("got", 0L)
            total = j.optLong("total", -1L)
            etag = j.optString("etag")
            lastMod = j.optString("lastMod")
        }
    }
} catch (e: Exception) {
    null
}

@Suppress("LongParameterList") // 就是一条断点元信息的六个字段, 包成对象只为过检反而多一层
private fun writePartMeta(f: java.io.File, url: String, got: Long, total: Long, etag: String, lastMod: String) {
    runCatching {
        f.parentFile?.mkdirs()
        f.writeText(JSONObject().put("url", url).put("got", got).put("total", total)
            .put("etag", etag).put("lastMod", lastMod).toString())
    }
}

private fun dropPart(context: Context, url: String) {
    runCatching { partFileOf(context, url).delete() }
    runCatching { metaFileOf(context, url).delete() }
}

/**
 * 慢到停下来时给模型的话(2026-12-21)。数字全是实测的: 下了多少、最近一段什么
 * 速度、照这个速度还要多久。重点是把决定权还给使用者——慢也接着下、换地址、算了,
 * 三条路都说清怎么走, 不许模型自己默默重试同一个地址, 也不许它把中间态说成失败。
 */
internal fun slowDownloadMessage(name: String, got: Long, total: Long, speedBps: Double?): String {
    val size = if (total > 0) "${DownloadWatch.fmtBytes(got)}/${DownloadWatch.fmtBytes(total)}"
        else DownloadWatch.fmtBytes(got) + "(服务器没说总大小)"
    val eta = if (total > 0 && speedBps != null && speedBps > 0)
        ", 照这个速度还要 ${DownloadWatch.fmtEta((total - got) / speedBps)}" else ""
    return "[下载先停下来了: 太慢] $name 下了 $size, 最近一段的速度约 ${TermuxMirror.fmtSpeed(speedBps)}$eta。" +
        "我没在聊天里死等下去, 这也不是下载失败: 已下的部分保留成断点(在 Nyral 私有目录里, 没放进下载文件夹冒充完整文件)。" +
        "把这几个数字告诉使用者, 问他怎么办: 1) 慢也接着下——他点头了你用同一个地址再调一次 download 并加 \"continue_slow\":true, " +
        "服务器支持续传就会从断点接着下, 而且这次不会再因为慢打断(不支持续传的服务器只能从头来, 结果里会说清); " +
        "2) 你手里有别的正规地址或镜像就换一个; 3) 算了, 断点留着不占下载文件夹, 以后想下还能接着。" +
        "别自己默默重试同一个地址, 速度大概率还是这样, 只会再吊住几分钟。"
}

internal fun cancelledDownloadMessage(name: String, got: Long, total: Long): String {
    val size = if (total > 0) "${DownloadWatch.fmtBytes(got)}/${DownloadWatch.fmtBytes(total)}"
        else DownloadWatch.fmtBytes(got)
    return "[下载已停止] 使用者按了停止, $name 下到 $size 就停了。已下的部分保留成断点, " +
        "以后用同一个地址再下, 服务器支持续传的话会接着下, 不用从头来。"
}

// 重定向/SSRF/Cookie/文件名/续传是一条线性流程，拆散后错误收口更难对齐
@Suppress("LongMethod", "ReturnCount", "CyclomaticComplexMethod", "NestedBlockDepth", "ComplexCondition", "MagicNumber")
private fun saveOnce(context: Context, url: String, givenName: String, headers: Map<String, String>, patient: Boolean = false): DlResult {
    var current = url
    var hs = headers
    var redirects = 0
    while (redirects <= 5) {
        val client = pinnedClient(current, WebTools.READ_TIMEOUT * 2)
            ?: return DlResult(false, ssrfBlocked(current)?.let { "目标被 SSRF 拦截: $it" } ?: "打开连接失败(URL非法或解析失败)")
        // 断点按当前 URL 归档: 重定向链每跳都重新判定, 避免把 A 的断点续到 B 上
        val pFile = partFileOf(context, current)
        val mFile = metaFileOf(context, current)
        val meta = readPartMeta(mFile)
        var resume = 0L
        if (meta != null && meta.url == current && meta.got >= PART_MIN_BYTES &&
            (meta.total <= 0 || meta.got < meta.total) && pFile.isFile && pFile.length() == meta.got
        ) {
            resume = meta.got
        }
        val resp = try {
            val b = Request.Builder().url(current)
                .header("User-Agent", WebTools.UA)
                .header("Accept", "*/*")
                // 不让 OkHttp 透明 gzip: 文本类文件一压缩, Content-Length 就被摘掉,
                // 总长未知 -> 进度百分比算不出来, 岛上进度条纹丝不动(2026-12-22 真机)。
                // 与 ModelDownload/TermuxSetup 同一处理, 下载文件本来就该拿原始字节数。
                .header("Accept-Encoding", "identity")
            for ((k, v) in hs) b.header(k, v)
            if (resume > 0) {
                b.header("Range", "bytes=$resume-")
                // If-Range: 服务端资源变了就回 200 全量, 不会把新文件拼到旧断点上
                val validator = meta?.let { m -> m.etag.ifBlank { m.lastMod } }.orEmpty()
                if (validator.isNotBlank()) b.header("If-Range", validator)
            }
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
                if (ssrfBlocked(current) != null) return DlResult(false, "重定向目标被 SSRF 拦截: $current")
                hs = mergeHeaders(context, current, dropCookieIfCrossDomain(prev, current, hs))
                redirects++
                continue
            }
            if (code == HTTP_CODE_RANGE_416) {
                // 断点已超出服务端资源长度(文件被替换/变小): 清掉断点, 让上层重试一次从头下
                dropPart(context, current)
                return DlResult(false, "服务端拒绝续传范围(http=416), 断点已清除, 重试会从头下载",
                    code = code, stage = "range", retryable = true)
            }
            if (code !in 200..299) {
                val httpCause = if (code >= HTTP_SERVER_ERROR_MIN) "http_5xx" else "http_4xx"
                return DlResult(false, "HTTP $code (stage=status cause=$httpCause)", code = code, stage = "status")
            }
            val disposition = resp.header("Content-Disposition")
            var name = givenName
            if (name.isEmpty()) {
                name = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").find(disposition.orEmpty())
                    ?.groupValues?.get(1)?.trim()
                    ?: current.substringAfterLast('/').substringBefore('?').ifEmpty { "download" }
            }
            name = WorkDir.sanitize(name).ifEmpty { "download" }
            val contentLenRaw = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            // 206: Content-Length 只是剩余段, 总长要加上已下载部分
            val total = if (code == HTTP_CODE_PARTIAL && contentLenRaw > 0) resume + contentLenRaw else contentLenRaw
            if (total > MAX_DOWNLOAD_BYTES) {
                dropPart(context, current)
                return DlResult(false, "文件 ${total / 1024 / 1024}MB 超过单次 ${MAX_DOWNLOAD_BYTES / 1024 / 1024}MB 上限 " +
                    "($total 字节, stage=precheck cause=size)", code = code, total = total, stage = "precheck")
            }
            // 磁盘兜底: 断点文件写在私有目录, 空间不够就别开下, 否则会下到一半写失败留半截
            if (total > 0 && context.filesDir.usableSpace < total + total / 10) {
                dropPart(context, current)
                return DlResult(false, "存储空间不足: 需要 " + (total / 1024 / 1024) + "MB, 剩余 " +
                    (context.filesDir.usableSpace / 1024 / 1024) + "MB (stage=precheck cause=disk)",
                    code = code, total = total, stage = "precheck")
            }
            var got = if (code == HTTP_CODE_PARTIAL) resume else 0L
            var restarted = false
            if (code == HTTP_CODE_PARTIAL) {
                // 起点必须等于我们的断点, 否则说明服务端给了别的区间(可能多段/文件已变): 丢掉重来
                val start = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)")
                    .find(resp.header("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                if (start != resume) {
                    dropPart(context, current)
                    return DlResult(false, "服务端返回的续传区间与断点不符(start=$start resume=$resume), 断点已清除",
                        code = code, stage = "range", retryable = true)
                }
            } else if (resume > 0) {
                // 服务端忽略 Range 回了 200: 只能从头写, 旧断点作废
                Diag.i("Nyral", "server ignored Range (http=$HTTP_CODE_OK), restart download from 0")
                runCatching { mFile.delete() }
                restarted = true
                resume = 0L
                got = 0L
            }
            val etag = resp.header("ETag").orEmpty()
            val lastMod = resp.header("Last-Modified").orEmpty()
            val ins = resp.body?.byteStream()
                ?: return DlResult(false, "响应无内容(got=0, stage=body)", code = code, total = total, stage = "body")
            pFile.parentFile?.mkdirs()
            // 速度看门狗 + 进度上报(2026-12-21, 与 Termux 现装共用 DownloadWatch):
            // 界面工具行上能看见下了多少、什么速度; 慢到离谱就停下来把数字报给模型,
            // 而不是一调死等到超时。这里只有一个地址, 没有候选源可自动换——换不换
            // 地址是使用者和模型商量的事, 工具不许自己去别处找文件。完全断流时 read
            // 阻塞, 这段代码跑不到, 那头靠 60 秒读取超时抛异常走下面的断点保留。
            var stopStage = ""
            var stopSpeed: Double? = null
            try {
                java.io.FileOutputStream(pFile, got > 0).use { fos ->
                    ins.use { st ->
                        val buf = ByteArray(64 * 1024)
                        val startedAt = System.currentTimeMillis()
                        val tracker = DownloadWatch.Tracker(got, startedAt)
                        val reporter = DownloadWatch.Reporter(context, R.string.tool_dl_progress, total, startedAt)
                        var lastJudge = 0L
                        while (true) {
                            if (LocalEngine.cancelRequested) { stopStage = "cancelled"; break }
                            val n = st.read(buf)
                            if (n <= 0) break
                            got += n
                            if (got > MAX_DOWNLOAD_BYTES) {
                                dropPart(context, current)
                                return DlResult(false, "文件超过 ${MAX_DOWNLOAD_BYTES / 1024 / 1024}MB 上限(got=$got stage=body cause=size)",
                                    code = code, got = got, total = total, stage = "body")
                            }
                            fos.write(buf, 0, n)
                            val now = System.currentTimeMillis()
                            tracker.onBytes(now, got)
                            reporter.maybeReport(now, got, tracker.speedBps())
                            if (now - lastJudge >= 2_000) {
                                lastJudge = now
                                val remaining = if (total > 0) (total - got).coerceAtLeast(0) else -1L
                                if (DownloadWatch.judge(tracker.elapsedMs(now), tracker.speedBps(),
                                        remaining, null, hasAlternative = false, patient = patient)
                                        == DownloadWatch.Verdict.REPORT) {
                                    stopStage = "slow"; stopSpeed = tracker.speedBps(); break
                                }
                            }
                        }
                    }
                }
            } catch (e: SocketException) {
                // 服务端断流: 已写字节就是断点, 记下来下次带 Range 续
                val keep = runCatching { pFile.length() }.getOrDefault(0L)
                writePartMeta(mFile, current, keep, total, etag, lastMod)
                val totStr = if (total > 0) total.toString() else "?"
                return DlResult(false, "下载被服务器中断(${e.message}) got=$keep/$totStr stage=body cause=" + dlCause(e) +
                    "，断点已保留, 再试会从 $keep 字节续传",
                    retryable = true, code = code, got = keep, total = total, stage = "body")
            } catch (e: java.io.IOException) {
                val keep = runCatching { pFile.length() }.getOrDefault(0L)
                writePartMeta(mFile, current, keep, total, etag, lastMod)
                val totStr = if (total > 0) total.toString() else "?"
                return DlResult(false, "下载读流失败(${e.message}) got=$keep/$totStr stage=body cause=" + dlCause(e) +
                    "，断点已保留, 再试会从 $keep 字节续传",
                    retryable = true, code = code, got = keep, total = total, stage = "body")
            }
            val partLen = runCatching { pFile.length() }.getOrDefault(0L)
            if (stopStage.isNotEmpty()) {
                // 停下来的先把断点记稳: 下次同地址再调, 上面的续传逻辑会自己接上
                if (partLen > 0) writePartMeta(mFile, current, partLen, total, etag, lastMod)
                return DlResult(false,
                    if (stopStage == "slow") slowDownloadMessage(name, partLen, total, stopSpeed)
                    else cancelledDownloadMessage(name, partLen, total),
                    code = code, got = partLen, total = total, stage = stopStage)
            }
            if (partLen <= 0L) {
                dropPart(context, current)
                return DlResult(false, "响应无内容(got=0, stage=body cause=empty)",
                    code = code, total = total, stage = "body")
            }
            // 长度已知但对不上: 半截文件不写进工作目录, 留断点等下一轮
            if (total > 0 && partLen < total) {
                writePartMeta(mFile, current, partLen, total, etag, lastMod)
                return DlResult(false, "下载未完成(got=$partLen/$total stage=body cause=eof)，断点已保留, 再试会续传",
                    retryable = true, code = code, got = partLen, total = total, stage = "body")
            }
            if (!workDirWriteFromFile(context, name, pFile, WorkDir.SUB_DIR_DOWNLOADS)) {
                writePartMeta(mFile, current, partLen, total, etag, lastMod)
                return DlResult(false, "写入工作目录失败: $name (got=$partLen stage=write cause=disk)",
                    code = code, got = partLen, total = total, stage = "write")
            }
            dropPart(context, current)
            val tot = if (total > 0) ", total=$total" else ""
            val resumeNote = if (resume > 0) ", 续传自 $resume 字节" else if (restarted) ", 服务器不支持续传, 这次是从头下的" else ""
            return DlResult(true, "下载成功: ${WorkDir.displaySubPath(WorkDir.SUB_DIR_DOWNLOADS)}$name" +
                " ($partLen 字节, http=$code$tot$resumeNote)", code = code, got = partLen, total = total, stage = "done")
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
