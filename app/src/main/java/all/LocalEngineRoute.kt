package io.github.aixtin.nyral


import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
// 存量: system 组装本就单函数线性拼接，拆开会让提示词顺序难以对照，按单函数保留
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
internal fun LocalEngine.buildRouteMessages(context: Context, history: String, attachments: List<LocalEngine.Attachment> = emptyList(), memInject: String? = null, patHint: String? = null, interruptHint: String? = null): JSONArray {
    val messages = JSONArray()
    val sshList = SshConfigStore.load(context).joinToString("\n") {
        "- ${it.name}: ${it.user}@${it.host}:${it.port}" +
            (if (it.hasProxy) " (经跳板 ${it.proxyHost}:${it.proxyPort})" else "")
    }
    val sshHint = if (sshList.isBlank()) "无(可在SSH配置中添加)" else "\n$sshList"
    // 内置 OpenSSH 客户端(2026-12-15): 静态编译进 APK, 装机后位于原生库目录, sh_run 可直接执行
    val bundledSsh = java.io.File(context.applicationInfo.nativeLibraryDir, "libnyral_ssh.so")
    val sshBinHint = if (bundledSsh.exists())
        "\n内置OpenSSH客户端(静态编译): ${bundledSsh.absolutePath}\n" +
            "标准 ssh/scp/sftp 命令可直接用该绝对路径执行(如 ${bundledSsh.absolutePath} -p 端口 用户@主机 命令), " +
            "支持 -o StrictHostKeyChecking=no / -o UserKnownHostsFile=/dev/null 等标准参数; 连接信息/文档上的标准 OpenSSH 命令可原样照抄, 把开头的 ssh 换成该绝对路径即可。"
    else ""
    val thinkingOff = ApiConfig.thinkingEffortOf(ApiConfig.providerId()) == ApiConfig.THINK_OFF
    // 保留文本协议说明作为降级时模型兜底写法
    // NVIDIA 源隔离(2026-12-14): Nemotron 照抄提示词里的『』记法, 仅 NVIDIA 源用裸标记写法, 其他厂商不变
    val fmtRules = PromptText.fmtRules(thinkingOff)
    val personaName = PersonaConfig.aiName()
    val persona = PersonaConfig.aiPersona()
    UserConfig.init(context)
    // 人设块: 独立成段置于 system 最前部, 强约束措辞; 留空使用内置默认人设
    val personaBlock = PromptText.personaBlock(personaName, persona)
    // 用户档案块: 对话对象基本信息, 仅作背景参考; 两项都空则不注入
    val uname = UserConfig.userName()
    val uhobby = UserConfig.userHobby()
    val userBlock = PromptText.userBlock(uname, uhobby)
    // video_frame 工具已整体切除(2026-11-29), 视觉多帧规则改为通用视频描述规则。
    // 按需注入(2026-11-30): 仅当本轮确有直发视频(模型具 CAP_VIDEO 且未禁直发)才注入;
    // 存量视频只发索引卡、不吃视频的模型更用不上, 常驻四行只添提示词负担与思考诱因
    val hasDirectVideo = attachments.any { it.mime.startsWith("video/") && !it.stored } &&
        ApiConfig.modelHasCap(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.CAP_VIDEO) &&
        videoDirectDisabledKey != ApiConfig.providerId() + "|" + ApiConfig.model()
    val visionBlock = if (!hasDirectVideo) "" else PromptText.VISION_RULE
    messages.put(JSONObject().put("role", "system").put("content",
        personaBlock + userBlock +
        // 工具发现入口(2026-12-14): 内置工具已全量进函数清单(含完整描述), 索引行删除;
        // 本提示仅对未下发的 MCP 工具生效: 先 tool_detail(name) 激活。
        PromptText.TOOL_ACTIVATE_HINT +
        buildMcpIndex() +
        "\n可用SSH连接:$sshHint\n" +
        sshBinHint +
        PromptText.TOOL_CALLING_RULE +
        PromptText.SHELL_BAN +
        PromptText.MEMORY_RULE +
        (if (memInject.isNullOrBlank()) "" else memInject + "\n") +
        (if (patHint.isNullOrBlank()) "" else patHint + "\n") +
        (if (interruptHint.isNullOrBlank()) "" else "\n" + interruptHint + "\n") +
        fmtRules + PromptText.DEFAULT_RULES_SCOPE + PromptText.FORMAT + PromptText.ACTION + PromptText.AFTER_TOOLS + visionBlock))
    if (attachments.isEmpty()) {
        messages.put(JSONObject().put("role", "user").put("content", history))
    } else {
        // 多模态: content 为 parts 数组, 文本在前, 附件按类型映射为标准 OpenAI 兼容格式
        val parts = JSONArray()
        parts.put(JSONObject().put("type", "text").put("text", history))
        for (a in attachments) {
            when {
                a.mime.startsWith("image/") -> {
                    if (a.stored) {
                        // 图片统一落私有附件库(2026-10-18): 不发 base64, 只放索引卡, AI 按需 image_view 注入
                        val meta = try { AttachmentStore.metaOf(context, a.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
                        val sizeB = meta?.optLong("size", 0L) ?: 0L
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format(java.util.Locale.US, "%.1fKB", sizeB / 1024.0)
                            else "${sizeB}B"
                        val disp = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: a.name
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[图片附件 $disp | ${a.mime} | $sizeStr | 已落私有附件库 att://${a.name} | 图片字节未发送, 需看图片时调 image_view(name=\"att://${a.name}\") 注入查看]"))
                    } else {
                        parts.put(JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:${a.mime};base64,${a.base64}")))
                    }
                }
                a.mime.startsWith("audio/") -> {
                    if (a.stored) {
                        // 音频统一落私有附件库(2026-10-18): 不发 base64, 只放索引卡, AI 按需 audio_read(支持音频输入的模型) / file_export
                        val meta = try { AttachmentStore.metaOf(context, a.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
                        val durS = meta?.optLong("durationSec", 0L) ?: 0L
                        val sizeB = meta?.optLong("size", 0L) ?: 0L
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format(java.util.Locale.US, "%.1fKB", sizeB / 1024.0)
                            else "${sizeB}B"
                        val disp = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: a.name
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[音频附件 $disp | ${a.mime} | $sizeStr | 时长约${durS}s | 已落私有附件库 att://${a.name} | 音频字节未发送: 支持音频输入的模型可调 audio_read(name=\"att://${a.name}\") 注入听取; 否则调 file_export(name=\"att://${a.name}\") 导出到公共工作目录]"))
                    } else {
                        val audioOff = audioDirectDisabledKey == ApiConfig.providerId() + "|" + ApiConfig.model()
                        if (audioOff) {
                            // 音频直发被服务端拒过(本会话): 改走索引卡, 由 AI 按需 audio_read 注入
                            parts.put(JSONObject().put("type", "text")
                                .put("text", "[音频附件 ${a.name} | 已落私有附件库 att://${a.name} | 音频直发被服务端拒绝, 支持音频输入的模型可调 audio_read(name=\"att://${a.name}\") 注入听取]"))
                        } else {
                        // format/MIME 归一化: m4a/mp4/x-m4a→m4a, x-wav/wave→wav, mp3/mpeg→mp3, x-flac→flac, opus→ogg
                        val norm: Pair<String, String> = when {
                            a.mime.startsWith("audio/wav") || a.mime.startsWith("audio/x-wav") || a.mime.startsWith("audio/wave") -> "audio/wav" to "wav"
                            a.mime.startsWith("audio/mpeg") || a.mime.startsWith("audio/mp3") -> "audio/mpeg" to "mp3"
                            a.mime.startsWith("audio/mp4") || a.mime.startsWith("audio/x-m4a") || a.mime.startsWith("audio/m4a") -> "audio/mp4" to "m4a"
                            a.mime.startsWith("audio/flac") || a.mime.startsWith("audio/x-flac") -> "audio/flac" to "flac"
                            a.mime.startsWith("audio/ogg") || a.mime.startsWith("audio/opus") -> "audio/ogg" to "ogg"
                            else -> a.mime to a.mime.removePrefix("audio/").substringBefore("+").substringBefore(";")
                        }
                        parts.put(JSONObject().put("type", "input_audio")
                            .put("input_audio", JSONObject().put("data", "data:${norm.first};base64,${a.base64}").put("format", norm.second)))
                        }
                    }
                }
                a.mime.startsWith("video/") -> {
                    if (a.stored) {
                        // 视频统一落私有附件库(2026-10-18): 不发 base64, 只放索引卡, AI 按需 file_export 导出
                        val meta = try { AttachmentStore.metaOf(context, a.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
                        val durS = meta?.optLong("durationSec", 0L) ?: 0L
                        val sizeB = meta?.optLong("size", 0L) ?: 0L
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format(java.util.Locale.US, "%.1fKB", sizeB / 1024.0)
                            else "${sizeB}B"
                        val disp = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: a.name
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[视频附件 $disp | ${a.mime} | $sizeStr | 时长约${durS}s | 已落私有附件库 att://${a.name} | 视频字节未发送, 需处理时调 file_export(name=\"att://${a.name}\") 导出到公共工作目录]"))
                    } else {
                        // 先放文字索引, 万一服务端拒绝直发(400)降级后这行仍在, 可指引 file_export 导出
                        val canVideo = ApiConfig.modelHasCap(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.CAP_VIDEO)
                        val directOff = videoDirectDisabledKey == ApiConfig.providerId() + "|" + ApiConfig.model()
                        if (!canVideo || directOff) {
                            parts.put(JSONObject().put("type", "text")
                                .put("text", "[视频附件 ${a.name} | 已落私有附件库 att://${a.name} | 视频字节未直发, 需处理时调 file_export(name=\"att://${a.name}\") 导出]"))
                        } else {
                            // 后续工具轮次 stripVideoParts 剥离 video_url 并改写本卡为 file_export 指引(DIRECT_VIDEO_MARK 标记)
                            parts.put(JSONObject().put("type", "text")
                                .put("text", "[视频附件 ${a.name} | 已落私有附件库 att://${a.name} | $DIRECT_VIDEO_MARK, 描述视频直接基于你看到的画面即可, 禁止多余工具调用(仅当用户明确要求特定时间点特写画面时才调 file_export(name=\"att://${a.name}\") 导出]"))
                            // 官方限制: base64 后 ≤50MB(原始约 ≤37MB), 支持 MP4/MOV/AVI/WMV
                            val vurl = JSONObject().put("url", "data:${a.mime};base64,${a.base64}")
                            parts.put(JSONObject().put("type", "video_url")
                                .put("video_url", vurl)
                                .put("fps", 2)
                                .put("media_resolution", "default"))
                        }
                    }
                }
                else -> {
                    if (a.stored) {
                        // 文件落私有附件库: 不发二进制, 只放索引卡, AI 按需 attach_read 分块读取 / file_export 导出
                        val meta = try { AttachmentStore.metaOf(context, a.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
                        val sizeB = meta?.optLong("size", 0L) ?: 0L
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format(java.util.Locale.US, "%.1fKB", sizeB / 1024.0)
                            else "${sizeB}B"
                        val disp = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: a.name
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[文件附件 $disp | ${a.mime} | $sizeStr | 已落私有附件库 att://${a.name} | 需读内容调 attach_read(name=\"att://${a.name}\", offset, limit) 分块读取(限 UTF-8 文本), 或调 file_export(name=\"att://${a.name}\") 导出到公共工作目录后用 workdir 工具处理]"))
                    } else if (a.text.isNullOrBlank()) {
                        // 文档类附件(PDF/Office/txt 等): 本地已提取纯文本并随 history 注入时不再发二进制
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[附件 ${a.name} 无法解析文本内容]"))
                    }
                }
            }
        }
        if (parts.length() == 1) {
            messages.put(JSONObject().put("role", "user").put("content", history))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", parts))
        }
    }
    return messages
}

internal fun LocalEngine.normalizeToolName(name: String): String = name.trim('_')

/** MCP 工具索引块: 服务概览 + 各工具(描述已标注服务名), 无 MCP 工具时不输出 */
internal fun LocalEngine.buildMcpIndex(): String {
    if (!McpClientManager.hasTools()) return ""
    val overview = McpClientManager.serverOverview().joinToString("; ")
    val lines = McpClientManager.indexLines().joinToString("\n") { (n, d) -> "  - $n: $d" }
    return "\n◆ MCP 外部工具(来自配置的 MCP 服务, 前缀即服务名, 多服务请按名称区分):\n" +
        (if (overview.isNotEmpty()) "  服务概览: $overview\n" else "") + lines + "\n"
}




/** 调试服务/状态查询: 暴露工具清单(名称+描述+参数说明, 含 MCP 动态工具) */
internal fun LocalEngine.toolList(): List<LocalEngine.ToolSpec> =
    toolRegistry + McpClientManager.specEntries().map { (n, d, p) -> LocalEngine.ToolSpec(n, d, p) }

/** 参数归一: 转发 ToolExecutor(calc/memory_search/ssh_run 抽字段为裸字符串) */
internal fun LocalEngine.normalizeArgs(name: String, argRaw: String): String = ToolExecutor.normalizeArgs(name, argRaw)
