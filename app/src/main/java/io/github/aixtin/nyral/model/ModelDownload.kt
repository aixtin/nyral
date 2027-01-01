package io.github.aixtin.nyral.model

import io.github.aixtin.nyral.Diag as Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.tasks.WakeLockGate
import io.github.aixtin.nyral.web.download

// ModelUpdater 拆出: 断点续传下载(Range) + MD5 分片通道
// ---- 断点续传下载(Range) + MD5 ----
internal fun downloadFileWithResume(
    target: File,
    urls: List<String>,
    md5: String,
    size: Long,
    onProgress: (Long) -> Unit = {}
): Boolean {
    // 唤醒锁(2026-12-23): 模型下载开始拿, 结束放
    val wakeLock = WakeLockGate.acquire(ModelUpdater.app, "model-download",
        WakeLockGate.DOWNLOAD_SEGMENT_MS, WakeLockGate.DOWNLOAD_MAX_MS)
    try {
        return downloadFileWithResumeInner(target, urls, md5, size, onProgress)
    } finally {
        wakeLock.release("模型下载结束")
    }
}

@Suppress("ReturnCount") // 存量续传主链原样搬进 Inner 套唤醒锁, 出口没变
private fun downloadFileWithResumeInner(
    target: File,
    urls: List<String>,
    md5: String,
    size: Long,
    onProgress: (Long) -> Unit = {}
): Boolean {
    if (target.exists() && target.length() == size && md5(target) == md5) {
        onProgress(size)
        return true
    }
    // 大文件优先走分片通道(各片独立落盘, 天然断点续传); 分片缺失或失败自动回退整文件
    val remoteName = urls.firstOrNull()?.substringAfterLast('/') ?: target.name
    if (size > ModelUpdater.PART_CHUNK && downloadByParts(target, remoteName, md5, size, onProgress)) return true
    return downloadWhole(target, urls, md5, size, onProgress)
}

/** 整文件多源续传: 一律先写 .part, 校验通过后原子替换主文件 */
internal fun downloadWhole(
    target: File,
    urls: List<String>,
    expectMd5: String,
    size: Long,
    onProgress: (Long) -> Unit
): Boolean {
    // 主文件可能被 onnxruntime mmap 持有, 直接覆写/追加会内容错位, 故统一写 .part
    val part = File(target.parentFile, target.name + ".part")
    for (url in urls) {
        try {
            if (downloadResume(url, part, expectMd5, size, onProgress)) {
                replaceWithPart(target, part)
                onProgress(size)
                return true
            }
        } catch (e: Exception) {
            Log.w(ModelUpdater.TAG, "下载源失败 $url: $e")
        }
        // 保留已下分片: 备用源是同一份文件, 换源后 Range 起点照样可复用, 不必从 0 再来
        if (part.exists() && part.length() >= size) part.delete()
        onProgress(part.length())
    }
    return false
}

/** .part 校验通过后替换正式文件; 删除/重命名失败时用覆盖写兜底 */
internal fun replaceWithPart(target: File, part: File) {
    if (target.exists() && !target.delete()) {
        part.inputStream().use { input -> target.outputStream().use { out -> input.copyTo(out) } }
        part.delete()
        return
    }
    if (!part.renameTo(target)) {
        part.inputStream().use { input -> target.outputStream().use { out -> input.copyTo(out) } }
        part.delete()
    }
}

/** 按 4MB 分片下载: 每片单独校验长度并落盘, 已完成的分片在重启后直接复用 */
internal fun downloadByParts(
    target: File,
    remoteName: String,
    expectMd5: String,
    size: Long,
    onProgress: (Long) -> Unit
): Boolean {
    val ctx = ModelUpdater.app ?: return false
    val dir = File(ctx.filesDir, "model_parts").apply { mkdirs() }
    val count = ((size + ModelUpdater.PART_CHUNK - 1) / ModelUpdater.PART_CHUNK).toInt()
    val chunks = (0 until count).map { File(dir, "$remoteName.p$it") }
    var done = chunks.filter { it.exists() && it.length() <= ModelUpdater.PART_CHUNK }.sumOf { it.length() }
    if (done > 0) {
        onProgress(progressOf(done, size))
        LogStore.i(LogStore.MEM, "分片续传: 本地已有 ${done / 1048576}MB/共 ${size / 1048576}MB")
    }
    for (i in 0 until count) {
        val expected = if (i == count - 1) size - ModelUpdater.PART_CHUNK * i else ModelUpdater.PART_CHUNK
        val f = chunks[i]
        if (f.exists() && f.length() == expected) continue
        if (f.exists()) {
            done -= f.length()
            f.delete()
        }
        // -1 表示该分片不可用(旧包/未上传/重试耗尽), 直接回退整文件通道, 别把下载拖住
        val got = fetchChunkWithRetry(ModelUpdater.PART_BASE + remoteName + ".p" + i, f, expected)
        if (got < 0) return false
        done += got
        onProgress(progressOf(done, size))
    }
    return assembleParts(target, chunks, size, expectMd5, onProgress)
}

/** 单片下载, 最多 3 次; 返回 -1 表示该分片不可用(资源缺失或重试耗尽), 调用方回退整文件 */
internal fun fetchChunkWithRetry(url: String, dest: File, expected: Long): Long {
    for (attempt in 1..3) {
        try {
            return fetchChunk(url, dest, expected)
        } catch (e: PartMissingException) {
            LogStore.i(LogStore.MEM, "分片资源不可用(${e.message}), 回退整文件下载")
            break
        } catch (e: Exception) {
            Log.w(ModelUpdater.TAG, "分片下载第 $attempt 次失败: ${e.message}")
            if (attempt < 3) Thread.sleep(if (ModelUpdater.isOffline(e)) 3000L else 1000L * attempt)
        }
    }
    return -1L
}

private class PartMissingException : Exception("part not available")

/** 拉取单个分片到 .tmp, 长度不符直接判失败, 成功后再改名落盘 */
internal fun fetchChunk(url: String, dest: File, expected: Long): Long {
    val tmp = File(dest.parentFile, dest.name + ".tmp")
    try {
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(url)
            .header("User-Agent", "Nyral-Android")
            .build()
        val got = client.newCall(req).execute().use { resp ->
            val code = resp.code
            if (code == 404 || code == 403) throw PartMissingException()
            if (code != 200) throw IOException("HTTP $code")
            val input = resp.body?.byteStream() ?: throw IOException("empty body")
            input.use { s -> tmp.outputStream().use { out -> copyTo(s, out) } }
        }
        if (got != expected) throw IOException("分片长度异常 $got/$expected")
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        return got
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}

/** 64KB 块复制, 返回累计字节数 */
internal fun copyTo(input: InputStream, out: OutputStream): Long {
    val buf = ByteArray(ModelUpdater.COPY_BUF)
    var total = 0L
    var n: Int
    while (input.read(buf).also { n = it } != -1) {
        out.write(buf, 0, n)
        total += n
    }
    return total
}

/** 按序拼接全部分片到 dest */
internal fun concatParts(chunks: List<File>, dest: File) {
    dest.outputStream().use { out ->
        for (f in chunks) f.inputStream().use { copyTo(it, out) }
    }
}

/** 拼接全部分片并按 manifest 的 MD5 校验, 通过后原子替换主文件 */
internal fun assembleParts(
    target: File,
    chunks: List<File>,
    size: Long,
    expectMd5: String,
    onProgress: (Long) -> Unit
): Boolean {
    val part = File(target.parentFile, target.name + ".part")
    try {
        concatParts(chunks, part)
        if (part.length() != size) throw IOException("拼接长度异常 ${part.length()}/$size")
        if (md5(part) != expectMd5) throw IOException("拼接 MD5 异常")
        replaceWithPart(target, part)
        for (f in chunks) f.delete()
        onProgress(100L)
        return true
    } catch (e: Exception) {
        part.delete()
        Log.w(ModelUpdater.TAG, "分片拼接失败: ${e.message}")
        return false
    }
}

internal fun progressOf(done: Long, size: Long): Long =
    if (size <= 0) 0L else ((done * 100) / size).coerceIn(0L, 100L)

internal fun downloadResume(
    urlStr: String,
    target: File,
    md5: String,
    size: Long,
    onProgress: (Long) -> Unit
): Boolean {
    var lastErr = ""
    var attempts = 0
    while (attempts < ModelUpdater.MAX_ATTEMPTS) {
        var existing = if (target.exists()) target.length() else 0L
        // 长度越界(历史脏数据/源异常)一律重来, 绝不在超长文件上继续追加
        if (existing > size) {
            target.delete()
            existing = 0L
        }
        if (existing == size) break
        attempts++
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                // 弱网放宽读超时: 30s 在移动网络抖动下过短, 断一次就浪费已下载进度
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(urlStr)
                .header("Range", "bytes=$existing-")
                // 部分 CDN 无 UA 直接拒绝; 显式 identity 避免 gzip 让字节数与 manifest 对不上
                .header("User-Agent", "Nyral-Android")
                .header("Accept-Encoding", "identity")
                .build()
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                if (code != 200 && code != 206) throw RuntimeException("HTTP $code")
                if (code == 206) {
                    // 必须核对 Content-Range 起点: 部分 CDN 会忽略 Range 仍回完整内容,
                    // 直接 append 会把文件撑成两倍(线上实测 24MB 被写成 44MB)
                    val cr = resp.header("Content-Range") ?: ""
                    val start = cr.substringAfter("bytes", "").trim().substringBefore("-").trim().toLongOrNull()
                    if (start != existing) {
                        target.delete()
                        onProgress(0L)
                        throw RuntimeException("Content-Range 起点异常: [$cr] 期望 $existing")
                    }
                } else if (existing > 0) {
                    // 服务端忽略 Range 回 200: 丢弃已下载部分重写
                    target.delete()
                    existing = 0L
                    onProgress(0L)
                }
                var written = existing
                var overflow = false
                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(target, true).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var n: Int
                        var lastCb = written
                        while (input.read(buf).also { n = it } != -1) {
                            val room = size - written
                            if (room <= 0) { overflow = true; break }
                            val w = if (n.toLong() > room) room.toInt() else n
                            out.write(buf, 0, w)
                            written += w
                            if (written - lastCb >= 256 * 1024) {
                                lastCb = written
                                onProgress(written)
                            }
                        }
                        onProgress(written)
                    }
                }
                if (overflow) {
                    target.delete()
                    throw RuntimeException("响应超出 manifest 声明长度")
                }
                if (written < size) throw RuntimeException("连接提前结束: $written/$size")
            }
        } catch (e: Exception) {
            lastErr = e.message ?: "IO 异常"
            if (attempts >= ModelUpdater.MAX_ATTEMPTS) break
            // 指数退避 1s/2s/4s/8s/16s; 离线只短等, 把机会留给网络恢复
            val backoff = if (ModelUpdater.isOffline(e)) 2000L else ((1000L shl (attempts - 1)).coerceAtMost(16000L))
            Log.w(ModelUpdater.TAG, "第 $attempts 次下载中断: ${e.message}, ${backoff}ms 后重试")
            Thread.sleep(backoff)
        }
    }
    if (!target.exists() || target.length() != size) {
        ModelUpdater.lastError = lastErr.ifEmpty { "长度校验失败" }
        return false
    }
    if (md5(target) != md5) {
        target.delete()
        ModelUpdater.lastError = "MD5 校验失败"
        return false
    }
    return true
}
