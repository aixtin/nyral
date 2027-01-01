package io.github.aixtin.nyral.files

import android.content.Context
import java.io.File
import io.github.aixtin.nyral.tools.ToolExecutor

/**
 * image_view 图片来源解析(2026-12-25): 她自己截的/下载的/生成的图要能喂给自己看,
 * 不能只认附件库。来源按序: att:// 附件库 -> 工作目录相对路径 -> 工作目录内绝对路径
 * -> 应用私有截图目录(absolute, app screenshot 落点)。
 * 围栏: 绝对/相对路径 canonical 后必须落在工作目录或私有截图目录内, 防 ../ 穿越
 * 把相册等目录外图片喂进模型接口(那等于绕过使用者把图发出去)。
 */
internal sealed class ImageSource {
    class Ok(val bytes: ByteArray, val display: String) : ImageSource()
    class Err(val msg: String) : ImageSource()
}

internal fun resolveImageSource(context: Context, rawInput: String): ImageSource {
    val raw = rawInput.trim().trim('"', '\'')
    if (raw.isBlank()) return ImageSource.Err("错误: 缺少 name(附件文件名或工作目录图片路径)")

    // att:// 明确指附件库, 不再往工作目录猜, 免得同名文件串台
    if (raw.startsWith("att://")) {
        val name = raw.removePrefix("att://")
        val f = AttachmentStore.fileOf(context, name)
            ?: AttachmentStore.resolveByName(context, name)
            ?: return ImageSource.Err("错误: 附件未落盘(图片统一落库后才可读取): $name")
        return readCapped(f, name)
    }

    // 纯文件名先走附件库原路(历史图片 att 引用常只给文件名), 找不到再当工作目录相对路径
    if (!raw.contains('/') && !raw.contains('\\')) {
        AttachmentStore.fileOf(context, raw)?.let { return readCapped(it, raw) }
    }

    val workRoot = File(WorkDir.displayPath).canonicalFile
    val shotRoot = File(context.filesDir, WorkDir.SUB_DIR_SHOTS).canonicalFile
    val candidate = if (File(raw).isAbsolute) File(raw) else File(workRoot, raw)
    val canon = try { candidate.canonicalFile } catch (e: Exception) {
        return ImageSource.Err("错误: 路径无法解析: $raw")
    }
    val inWork = canon.path.startsWith(workRoot.path + File.separator)
    val inShot = canon.path.startsWith(shotRoot.path + File.separator)
    if (!inWork && !inShot) {
        return ImageSource.Err(
            "错误: 路径不在工作目录内, 不读取: $raw" +
                "(只能看附件库 att://、工作目录 ${WorkDir.displayPath} 内的图;" +
                "目录外的图请使用者作为附件发进来, 或先复制进工作目录)"
        )
    }

    // File 直读优先; 作用域存储下非本 App 落盘的文件可能直读被拒, 再走 MediaStore 兜底
    if (canon.isFile) {
        readCappedOrNull(canon)?.let { return ImageSource.Ok(it, raw) }
        if (canon.length() > ToolExecutor.MAX_DOC_BYTES) {
            return ImageSource.Err("错误: 读取失败或文件过大(${ToolExecutor.fmtMb(canon.length())})，超过 ${ToolExecutor.fmtMb(ToolExecutor.MAX_DOC_BYTES)} 上限: $raw")
        }
    }
    if (inWork) {
        val rel = canon.path.removePrefix(workRoot.path + File.separator)
        val subDir = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        WorkDir.read(context, name, subDir)?.let { bytes ->
            if (bytes.size.toLong() > ToolExecutor.MAX_DOC_BYTES) {
                return ImageSource.Err("错误: 读取失败或文件过大(${ToolExecutor.fmtMb(bytes.size.toLong())})，超过 ${ToolExecutor.fmtMb(ToolExecutor.MAX_DOC_BYTES)} 上限: $raw")
            }
            return ImageSource.Ok(bytes, raw)
        }
    }
    // 纯文件名工作目录也没有时, 最后按显示名在附件库捞一次(落库名带时间戳前缀的旧图)
    if (!raw.contains('/') && !raw.contains('\\')) {
        AttachmentStore.resolveByName(context, raw)?.let { return readCapped(it, raw) }
    }
    return ImageSource.Err(
        "错误: 没找到这张图: $raw" +
            "(附件库与工作目录 ${WorkDir.displayPath} 都没有; 工作目录里的图传相对路径如 下载/xxx.jpg 或绝对路径)"
    )
}

private fun readCapped(f: File, display: String): ImageSource {
    val bytes = readCappedOrNull(f)
        ?: return ImageSource.Err("错误: 读取失败或文件过大(${ToolExecutor.fmtMb(f.length())})，超过 ${ToolExecutor.fmtMb(ToolExecutor.MAX_DOC_BYTES)} 上限: $display")
    return ImageSource.Ok(bytes, display)
}

private fun readCappedOrNull(f: File): ByteArray? =
    try { if (f.length() > ToolExecutor.MAX_DOC_BYTES) null else f.readBytes() } catch (e: Throwable) { null }

/**
 * 媒体注入标记(2026-12-25): 工具结果里 FRAME/AUDIO 后跟一整段 base64,
 * 代码层认标记把图/音频注入下一轮对话。削藩后工具都经 terminal 转手,
 * 工具名统一变 terminal, 注入与剥离都不能再认工具名, 只能认标记本身;
 * base64 只取标记后连续一段(终端结果尾巴还有 exit 行, 不能整段 trim 吞进去)。
 */
internal val FRAME_MARKER = Regex(""" FRAME:data:image/jpeg;base64,([A-Za-z0-9+/=]+)""")
internal val AUDIO_MARKER = Regex(""" AUDIO:(data:[^\s]+)""")

/** 回填上下文前剥掉媒体标记 payload, 只留文本摘要, 防 base64 顶爆上下文/被截断截坏 */
internal fun stripMediaMarkers(result: String): String =
    result.replace(FRAME_MARKER, " [图片已注入本轮]").replace(AUDIO_MARKER, " [音频已注入本轮]")
