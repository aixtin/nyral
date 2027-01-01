package io.github.aixtin.nyral.files

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import io.github.aixtin.nyral.app.audioDurationMs
import io.github.aixtin.nyral.app.renderPdfPageJpeg
import io.github.aixtin.nyral.app.videoDurationMs
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.R

/** 附件分流落库与直发判定：视频 / 图片 / 音频 / 文件（AttachmentSender 扩展）。 */

internal fun AttachmentSender.buildVideoAttachment(uri: Uri, mime: String, name: String, failHintRes: Int): LocalEngine.Attachment? {
    // 统一落库(附件+meta 同生共死): 直发被服务端拒绝时可降级为 video_frame 抽帧, 需附件在库
    val durMs = videoDurationMs(uri)
    // 先取大小(不整文件进内存, 修复大视频 OOM 闪退): openAssetFileDescriptor 拿 length 即可
    val size = try {
        host.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Exception) { -1L }
    val meta = videoMetaJson(uri, name, size, mime, durMs)
    val key = try {
        host.contentResolver.openInputStream(uri)?.use { ins ->
            AttachmentStore.saveStream(host, name, mime, ins, meta?.toString())
        } ?: run {
            toast(io.github.aixtin.nyral.R.string.toast_video_store_fail, host.getString(failHintRes))
            return null
        }
    } catch (e: Exception) {
        toast(io.github.aixtin.nyral.R.string.toast_video_store_fail, host.getString(failHintRes), e.message)
        return null
    }
    // 直发判定(2026-12-27 改厂商标记): 只有小米 MiMo 自动直发且在阈值内; 其他模型不直发只发索引卡明说
    val canVideo = ApiConfig.snapshot().videoDirectVendor
    val sizeOk = size in 1..SMALL_VIDEO_BYTES
    val durOk = durMs <= 0L || durMs <= SMALL_VIDEO_SEC // 时长未知(retriever 失败)时以大小为准
    // 编码闸门(2026-12-27 实测放宽): avc/hevc/av01 直发; 取不到编码也先试直发, 服务端 400 有降级链路兜底;
    // 明确是 vp9 等未实测编码才走本地抽帧, 避免白白拒绝手机默认的 HEVC 视频
    val codecMime = videoCodecMime(uri)
    val codecOk = codecMime.isEmpty() || codecMime in DIRECT_VIDEO_CODECS
    if (canVideo && codecOk && sizeOk && durOk) {
        // 读落库后的附件(而不是原 uri): 保证直发字节与附件库一致, 且已被阈值保护
        val bytes = try {
            AttachmentStore.fileOf(host, key)?.let { MediaFileUtils.readAll(host.contentResolver, Uri.fromFile(it), SMALL_VIDEO_BYTES) }
        } catch (e: Exception) { null }
        if (bytes != null && bytes.size in 1..SMALL_VIDEO_BYTES) {
            // stored=false + name=附件 key: 走 LocalEngine video_url 直发; 400 时可降级回 att:// 抽帧
            return LocalEngine.Attachment(mime, Base64.encodeToString(bytes, Base64.NO_WRAP), key)
        }
    }
    Diag.i("AttachmentSender", "video direct skipped: canVideo=$canVideo codec=$codecMime size=$size durMs=$durMs -> 走抽帧链路")
    toast(io.github.aixtin.nyral.R.string.toast_video_stored_lib, host.getString(failHintRes))
    return LocalEngine.Attachment(mime, "", key, stored = true)
}

/** 图片(真实类型)统一落库: HEIC 实况图关联 motion 视频则转视频落库; GIF 动画转 MP4 落库; 其余压缩 JPEG 落库 */
internal fun AttachmentSender.imageAttachments(uri: Uri, name: String, real: String): List<LocalEngine.Attachment> {
    // 实况图(LIVE photo): HEIC 查 MediaStore 关联 motion 视频, 命中即以视频落库(保留动态);
    // 未命中回退静态压缩; 压缩失败回退静态 JPEG, 绝不阻断发送
    if (real == FormatSniffer.IMAGE_HEIC) {
        val mv = MediaFileUtils.motionVideoUriOf(host.contentResolver, uri)
        if (mv != null) {
            val vAtt = buildVideoAttachment(mv, "video/mp4",
                name.replace(Regex("\\.heic$", RegexOption.IGNORE_CASE), ".mp4"),
                io.github.aixtin.nyral.R.string.att_label_live_video)
            if (vAtt != null) return listOf(vAtt)
        }
        val bytes = MediaFileUtils.compressImage(host.contentResolver, uri, MAX_IMAGE_SIDE)
        val meta = JSONObject().put("name", name).put("mime", "image/jpeg")
            .put("size", bytes.size.toLong()).put("createdAt", System.currentTimeMillis())
        val key = AttachmentStore.save(host, name, "image/jpeg", bytes, meta.toString())
        return listOf(imageAtt(bytes, key))
    }
    // 普通图片/压缩失败回退: 统一压缩 JPEG 落库
    val bytes = MediaFileUtils.compressImage(host.contentResolver, uri, MAX_IMAGE_SIDE)
    // 压缩产物恒为 JPEG, mime 必须同步标 image/jpeg, 修复字节/mime 错配(如 .png 实为 JPEG/HEIC)
    val key = run {
        val meta = JSONObject().put("name", name).put("mime", "image/jpeg")
            .put("size", bytes.size.toLong()).put("createdAt", System.currentTimeMillis())
        AttachmentStore.save(host, name, "image/jpeg", bytes, meta.toString())
    }
    toast(io.github.aixtin.nyral.R.string.toast_video_stored_lib, host.getString(io.github.aixtin.nyral.R.string.att_label_image))
    return listOf(imageAtt(bytes, key))
}

/** 图片附件统一出口(2026-10-26): 识图模型内联 image_url 直发(图片已压缩几百KB, 省一轮 image_view 往返);
 *  非识图模型维持落库索引卡(字节不发送)。两种情况附件均已落库, att:// 引用与 image_view 均可用 */
private fun AttachmentSender.imageAtt(bytes: ByteArray, key: String): LocalEngine.Attachment {
    return if (ApiConfig.snapshot().hasCap(ApiConfig.CAP_IMAGE)) {
        LocalEngine.Attachment("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP), key)
    } else {
        LocalEngine.Attachment("image/jpeg", "", key, stored = true)
    }
}

/** 音频统一落库(魔数真实 mime 为准): 不再直发音频字节, 由 AI 按需 audio_read(支持音频输入的模型) / file_export */
internal fun AttachmentSender.audioOrStore(uri: Uri, name: String, realMime: String, claimedMime: String): List<LocalEngine.Attachment> {
    // 音频以魔数真实 mime 为准(扩展名可能说谎, 如 .aac 实为 MP3): 归一到模型认识的格式
    val effMime = if (realMime != FormatSniffer.UNKNOWN) realMime else claimedMime
    val size = try {
        host.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Exception) { -1L }
    val dur = audioDurationMs(uri)
    // 统一流式落库(不整文件进内存) + meta(时长/大小), 消息只放索引卡
    val meta = videoMetaJson(uri, name, size, effMime, dur)
    val key = try {
        host.contentResolver.openInputStream(uri)?.use { ins ->
            AttachmentStore.saveStream(host, name, effMime, ins, meta?.toString())
        } ?: run {
            toast(io.github.aixtin.nyral.R.string.toast_video_store_fail, host.getString(io.github.aixtin.nyral.R.string.att_label_audio))
            return listOf()
        }
    } catch (e: Exception) {
        toast(io.github.aixtin.nyral.R.string.toast_video_store_fail, host.getString(io.github.aixtin.nyral.R.string.att_label_audio), e.message)
        return listOf()
    }
    // 音频直发(2026-10-26): 支持音频输入的模型 + 小音频(≤10MB 且 ≤120s) 内联 input_audio, 省一轮 audio_read 往返;
    // 超限/不支持音频的模型落库索引卡。直发被服务端 400 拒绝时 LocalEngine 会记组合并降级 audio_read
    val canAudio = ApiConfig.snapshot().hasCap(ApiConfig.CAP_AUDIO)
    if (canAudio && size in 1..MAX_AUDIO_DIRECT_BYTES && (dur <= 0L || dur <= MAX_AUDIO_DIRECT_SEC)) {
        val bytes = try { AttachmentStore.fileOf(host, key)?.readBytes() } catch (e: Exception) { null }
        if (bytes != null && bytes.size in 1..MAX_AUDIO_DIRECT_BYTES) {
            return listOf(LocalEngine.Attachment(effMime, Base64.encodeToString(bytes, Base64.NO_WRAP), key))
        }
    }
    toast(io.github.aixtin.nyral.R.string.toast_video_stored_lib, host.getString(io.github.aixtin.nyral.R.string.att_label_audio))
    return listOf(LocalEngine.Attachment(effMime, "", key, stored = true))
}


/**
 * 可安全内联进内存的字节上限(2026-11-10 修 OOM)。
 * 使用者配置的"上传上限"(默认 20MB, 最高 500MB)只代表允许落库的最大文件, 不能直接当作可整读进内存的上限:
 * base64 编码后还要 ×1.33, 且请求体/序列化各留一份副本, 而设备堆上限只有 256MB。
 * 这里取堆上限的 1/12(256MB 堆约 21MB)与使用者配置的较小者; 超出部分一律走流式落库, 由 AI 按需读取。
 */
private fun AttachmentSender.inlineCap(): Int {
    val heapCap = (Runtime.getRuntime().maxMemory() / 12L).coerceAtMost(64L * 1024 * 1024).toInt()
    return minOf(host.maxFileBytes, heapCap)
}

internal fun AttachmentSender.fileOrStore(uri: Uri, name: String, claimedMime: String, real: String, isPdf: Boolean): List<LocalEngine.Attachment> {
    val size = try {
        host.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Exception) { -1L }
    // PDF: 一律流式落私有附件库 + 首轮预览前 3 页图(pdfSourceName 显示层隐藏) + 索引卡(含总页数与 pdf_page 指引)
    if (isPdf) {
        val meta = JSONObject()
            .put("name", name).put("mime", claimedMime).put("size", size)
            .put("realType", real).put("createdAt", System.currentTimeMillis())
        val key = try {
            host.contentResolver.openInputStream(uri)?.use { ins ->
                AttachmentStore.saveStream(host, name, claimedMime, ins, meta.toString())
            } ?: run {
                toast(io.github.aixtin.nyral.R.string.toast_att_read_fail, "open failed")
                return listOf()
            }
        } catch (e: Exception) {
            toast(io.github.aixtin.nyral.R.string.toast_att_read_fail, e.message)
            return listOf()
        }
        toast(io.github.aixtin.nyral.R.string.toast_video_stored_lib, host.getString(io.github.aixtin.nyral.R.string.att_label_file))
        val atts = mutableListOf<LocalEngine.Attachment>()
        if (ApiConfig.snapshot().hasCap(ApiConfig.CAP_IMAGE)) {
            val f = AttachmentStore.fileOf(host, key)
            if (f != null) {
                val (first, total) = renderPdfPageJpeg(f, 0)
                if (first != null && total > 0) {
                    atts.add(LocalEngine.Attachment("image/jpeg", Base64.encodeToString(first, Base64.NO_WRAP),
                        "${name.removeSuffix(".pdf")}_p1.jpg").copy(pdfSourceName = name))
                    for (i in 1 until minOf(total, 3)) {
                        val (bytes, _) = renderPdfPageJpeg(f, i)
                        if (bytes == null) break
                        atts.add(LocalEngine.Attachment("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP),
                            "${name.removeSuffix(".pdf")}_p${i + 1}.jpg").copy(pdfSourceName = name))
                    }
                    atts.add(LocalEngine.Attachment("application/pdf", "", key, stored = true,
                        text = "（PDF 已落私有附件库，共 $total 页；需要看任意页请调 pdf_page(name=\"att://$key\", page=页码, mode=\"image\"或\"text\")，按自身识图能力选 mode）"))
                    return atts
                }
            }
        }
        atts.add(LocalEngine.Attachment("application/pdf", "", key, stored = true,
            text = "（PDF 已落私有附件库；需要看任意页请调 pdf_page(name=\"att://$key\", page=页码, mode=\"image\"或\"text\")，按自身识图能力选 mode）"))
        return atts
    }
    // 预算内小文件(非PDF): 尝试提取文本直发(模型可直接读)
    val cap = inlineCap()
    // 2026-11-10 OOM 长尾: 声明长度未知(-1)时也要尝试有界整读, 否则第三方 Provider 送来的普通 txt
    // 会被一律当成大文件落库, AI 反而读不到文本。readAll 已按 cap 封顶且在写入前校验, 超限抛异常
    // 而不是撑爆堆; 这里必须兜住, 失败退回流式落库。
    if (size <= 0L || size <= cap.toLong()) {
        val raw = try {
            MediaFileUtils.readAll(host.contentResolver, uri, cap)
        } catch (e: Exception) {
            null
        }
        if (raw != null && raw.isNotEmpty()) {
            val txt = DocTextExtractor.extract(name, raw)
            if (!txt.isNullOrBlank()) {
                return listOf(LocalEngine.Attachment(claimedMime, Base64.encodeToString(raw, Base64.NO_WRAP), name, text = txt))
            }
        }
    }
    // 大文件或无法解析: 流式落库 + meta(真实类型/大小), 由 AI 按需读取/导出处理
    val meta = JSONObject()
        .put("name", name).put("mime", claimedMime).put("size", size)
        .put("realType", real).put("createdAt", System.currentTimeMillis())
    val key = try {
        host.contentResolver.openInputStream(uri)?.use { ins ->
            AttachmentStore.saveStream(host, name, claimedMime, ins, meta.toString())
        } ?: run {
            toast(io.github.aixtin.nyral.R.string.toast_att_read_fail, "open failed")
            return listOf()
        }
    } catch (e: Exception) {
        toast(io.github.aixtin.nyral.R.string.toast_att_read_fail, e.message)
        return listOf()
    }
    toast(io.github.aixtin.nyral.R.string.toast_video_stored_lib, host.getString(io.github.aixtin.nyral.R.string.att_label_file))
    return listOf(LocalEngine.Attachment(claimedMime, "", key, stored = true))
}


