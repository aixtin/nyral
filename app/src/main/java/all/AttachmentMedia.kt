package io.github.aixtin.nyral

import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONObject

/** 附件媒体探测：时长 / 元信息 / 编码（AttachmentSender 扩展）。 */

internal fun AttachmentSender.videoDurationMs(uri: Uri): Long {
    var holder: MediaMetadataRetriever? = null
    return try {
        // fix(2026-11-16 第二版): 构造也放回 try 内 —— 构造本身抛 Error 时,
        // 挪到 try 外面的写法连兜底返回值都拿不到。
        val retriever = MediaMetadataRetriever()
        holder = retriever
        retriever.setDataSource(host, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (t: Throwable) {
        0L
    } finally {
        // MediaMetadataRetriever 持有 native 资源, 不解码成功的文件反复预览会累积泄漏。
        holder?.let { runCatching { it.release() } }
    }
}

/** 音频时长(ms), 失败返回 0(不阻断发送) */
internal fun AttachmentSender.audioDurationMs(uri: Uri): Long {
    var holder: MediaMetadataRetriever? = null
    return try {
        // 与视频路径对齐: 构造在 try 内, finally 释放, Throwable 兜底。
        val retriever = MediaMetadataRetriever()
        holder = retriever
        retriever.setDataSource(host, uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (t: Throwable) {
        0L
    } finally {
        holder?.let { runCatching { it.release() } }
    }
}

/** 视频元信息 JSON(时长/分辨率/大小), 失败返回 null; 供直传写工作目录/落库写附件库复用 */
internal fun AttachmentSender.videoMetaJson(uri: Uri, name: String, size: Long, mime: String, durMs: Long): JSONObject? {
    var holder: MediaMetadataRetriever? = null
    return try {
        // 构造同样放回 try 内: 构造抛 Error 时不能连"返回 null"这条兜底都丢掉
        val retriever = MediaMetadataRetriever()
        holder = retriever
        retriever.setDataSource(host, uri)
        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE).orEmpty()
        JSONObject()
            .put("name", name).put("mime", mime).put("size", size)
            .put("durationMs", durMs).put("durationSec", (durMs + 500) / 1000)
            .put("width", w).put("height", h).put("fps", fps)
            .put("createdAt", System.currentTimeMillis())
    } catch (t: Throwable) {
        // 与原实现保持一致: 收窄成 Exception 会漏掉 LinkageError/OOM 等,
        // 元信息构造失败不应阻断整条发送链路
        null
    } finally {
        // fix(2026-11-16): 同上, 失败路径必须 release(原生解码器句柄)
        holder?.let { runCatching { it.release() } }
    }
}

/** 视频元信息 → 工作目录 .meta.json(供 AI 后续按需观看/抽帧; 失败不阻断发送) */
internal fun AttachmentSender.writeVideoMeta(uri: Uri, name: String, size: Long) {
    try {
        val dur = videoDurationMs(uri)
        val meta = videoMetaJson(uri, name, size, "video/mp4", dur) ?: return
        WorkDir.write(host, name + ".meta.json", meta.toString().toByteArray())
    } catch (e: Exception) { /* meta 失败不阻断发送 */ }
}

/**
 * 视频编码 mime(如 video/avc、video/hevc), 取不到返回空串。
 * 直发链路只认 H.264: HEVC/AV1/VP9 服务端解码未实测, 强行直发会 400 或被静默丢弃。
 */
internal fun AttachmentSender.videoCodecMime(uri: Uri): String {
    var ex: android.media.MediaExtractor? = null
    return try {
        ex = android.media.MediaExtractor()
        val afd = host.contentResolver.openAssetFileDescriptor(uri, "r") ?: return ""
        afd.use { ex!!.setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength) }
        for (i in 0 until ex!!.trackCount) {
            val mime = try { ex!!.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) } catch (t: Throwable) { null }
            if (mime != null && mime.startsWith("video/")) return mime
        }
        ""
    } catch (t: Throwable) {
        ""
    } finally {
        try { ex?.release() } catch (_: Throwable) {}
    }
}


