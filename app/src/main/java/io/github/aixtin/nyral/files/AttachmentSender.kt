package io.github.aixtin.nyral.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.launch
import org.json.JSONObject
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.badgeOf
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.lucideX
import io.github.aixtin.nyral.app.onSend
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.tools.queryDisplayName
import io.github.aixtin.nyral.Diag
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 附件发送链路（从 MainActivity 抽离，持有 host 访问其内部成员）。
 * 分流原则: 不因类型/大小拒绝使用者(仅 0 字节空文件拒绝);
 * 模型能直接识别的媒体(图片/小视频/小音频/小文本)直发,
 * 其余(大视频/大音频/文档/压缩包/未知格式/伪装文件)流式落私有附件库(att://)并发索引卡,
 * 由 AI 按需 attach_read / video_frame / file_export 处理。
 */
internal class AttachmentSender(internal val host: MainActivity) {

    internal val MAX_IMAGE_SIDE = 2048
    // 视频直发阈值(2026-12-27 按 MiMo 实测放宽): 官方 base64 上限 50MB => 原始 ≤35MB 留余量;
    // 130s 实测可直发, 时长放宽到 300s(超 60s 路由层降 fps=1 控 token)。超限落库抽帧
    internal val SMALL_VIDEO_BYTES = 35 * 1024 * 1024
    internal val SMALL_VIDEO_SEC = 300 * 1000L
    /** 服务端可解码的直发编码(2026-12-27 实测): H.264/HEVC/AV1 均可直发; 手机拍摄默认 HEVC, 旧闸门只认 avc 是直发不了的主因 */
    internal val DIRECT_VIDEO_CODECS = setOf("video/avc", "video/hevc", "video/av01")
    internal val MAX_AUDIO_DIRECT_BYTES = 10 * 1024 * 1024 // 音频直发阈值: ≤10MB 且 ≤120s 直发(input_audio)
    internal val MAX_AUDIO_DIRECT_SEC = 120 * 1000L

    internal fun dp(v: Int) = host.dp(v)

    internal fun toast(resId: Int) {
        host.uiScope.launch { Toast.makeText(host, resId, Toast.LENGTH_SHORT).show() }
    }

    internal fun toast(resId: Int, vararg args: Any?) {
        host.uiScope.launch { Toast.makeText(host, host.getString(resId, *args.map { it ?: "" }.toTypedArray()), Toast.LENGTH_SHORT).show() }
    }

    /** 视频时长(ms), 失败返回 0(不阻断发送) */
    /** 读取附件并加入预览条(补文字后由 onSend 一并发送, 不再直接发出)。 */
    fun sendAttachmentFromUri(uri: Uri) {
        host.executor.execute {
            try {
                val cr = host.contentResolver
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val name = MediaFileUtils.queryDisplayName(host.contentResolver, uri) ?: "attachment"
                val lowName = name.lowercase()
                val isPdf = mime == "application/pdf" || lowName.endsWith(".pdf")
                // 魔数嗅探真实格式(解决"扩展名≠真实格式"): 仅读头部, 不动文件本体
                val head = MediaFileUtils.readHead(host.contentResolver, uri, 64)
                val real = FormatSniffer.sniff(head, lowName)
                val realType = real.substringBefore('/') // image/audio/video/text 或 empty/unknown
                // 仅 0 字节空文件拒绝; 其余一律按真实类型分流, 伪装/未知不再拦截(落库交 AI 判断)
                if (real == FormatSniffer.EMPTY) {
                    toast(io.github.aixtin.nyral.R.string.toast_att_empty)
                    return@execute
                }
                val atts: List<LocalEngine.Attachment> = when (realType) {
                    "image" -> imageAttachments(uri, name, real)
                    "video" -> {
                        val vAtt = buildVideoAttachment(uri, real, name, io.github.aixtin.nyral.R.string.att_label_video)
                        if (vAtt == null) return@execute
                        listOf(vAtt)
                    }
                    "audio" -> audioOrStore(uri, name, real, mime)
                    else -> fileOrStore(uri, name, mime, real, isPdf)
                }
                host.uiScope.launch {
                    // 预览条方案: 附件先进输入框上方预览, 补文字后由 onSend 一并发送, 不再直接发出
                    // 总量上限 5: 无论单次还是多次累积, 超出部分拒绝加入预览条(不占发送队列)
                    val MAX_ATT = 5
                    // PDF 扫描件页图(pdfSourceName 非空)是同一个 PDF 的内部展开, 不占使用者文件计数
                    var userAtt = host.pendingAttachments.count { it.pdfSourceName == null }
                    for (att in atts) {
                        val isPageImg = att.pdfSourceName != null
                        if (!isPageImg && userAtt >= MAX_ATT) {
                            Toast.makeText(host, host.getString(io.github.aixtin.nyral.R.string.toast_att_max_drop, MAX_ATT), Toast.LENGTH_SHORT).show()
                            break
                        }
                        host.pendingAttachments.add(att)
                        userAtt += 1
                        addAttachPreview(att)
                    }
                }
            } catch (e: Exception) {
                Diag.e("Nyral", "读取附件失败", e)
                toast(io.github.aixtin.nyral.R.string.toast_att_read_fail, e.message)
            }
        }
    }

    /** 附件显示名: 落库附件取 meta 中的原名, 否则原名 */
    /** 附件显示名: 落库附件取 meta 中的原名, 否则原名 */
    private fun displayNameOf(att: LocalEngine.Attachment): String {
        if (!att.stored) return att.name
        return try {
            AttachmentStore.metaOf(host, att.name)?.let { JSONObject(it).optString("name") }
                ?.takeIf { it.isNotBlank() } ?: att.name
        } catch (e: Exception) { att.name }
    }

    /** 附件预览条加一项: 图片显缩略图, 其他显格式角标; 右上角 × 删除该项 */
    private fun addAttachPreview(att: LocalEngine.Attachment) {
        host.attachPreviewWrap.visibility = View.VISIBLE
        val cell = FrameLayout(host)
        val thumb: View = if (att.mime.startsWith("image/")) {
            ImageView(host).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(dp(8), Ui.INPUT_BG)
                try {
                    val raw = if (att.stored) {
                        AttachmentStore.fileOf(host, att.name)?.let { BitmapFactory.decodeFile(it.absolutePath) }
                    } else {
                        val arr = Base64.decode(att.base64, Base64.NO_WRAP)
                        BitmapFactory.decodeByteArray(arr, 0, arr.size)
                    }
                    if (raw != null) {
                        val s = minOf(raw.width, raw.height)
                        val crop = Bitmap.createBitmap(raw, (raw.width - s) / 2, (raw.height - s) / 2, s, s)
                        val thumbBmp = Bitmap.createScaledBitmap(crop, dp(48), dp(48), true)
                        if (thumbBmp != crop) crop.recycle()
                        raw.recycle()
                        setImageBitmap(thumbBmp)
                    }
                } catch (e: Exception) {
                    setImageBitmap(null)
                }
                layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
            }
        } else {
            TextView(host).apply {
                text = badgeOf(att.mime, displayNameOf(att))
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = rounded(dp(8), Color.parseColor("#8A8F9C"))
                layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
            }
        }
        val del = ImageView(host).apply {
            setImageDrawable(Ui.lucideX(host, Color.WHITE, 10))
            scaleType = ImageView.ScaleType.CENTER
            background = rounded(dp(9), Ui.DANGER)
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END)
            setOnClickListener {
                host.attachPreviewRow.removeView(cell)
                host.pendingAttachments.remove(att)
                if (host.pendingAttachments.isEmpty()) host.attachPreviewWrap.visibility = View.GONE
            }
        }
        cell.addView(thumb)
        cell.addView(del)
        host.attachPreviewRow.addView(cell, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
    }

    /** PDF 渲染已迁移: 发送时落库 + 首轮预览前 3 页 + pdf_page 工具按需翻页, 不再整段渲染直发 */
}