package io.github.aixtin.nyral.model


import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.files.AttachmentStore
import io.github.aixtin.nyral.settings.PersonaConfig
import io.github.aixtin.nyral.settings.UserConfig
import io.github.aixtin.nyral.tools.McpClientManager
import io.github.aixtin.nyral.tools.SkillCatalog
import io.github.aixtin.nyral.tools.SshConfigStore
import io.github.aixtin.nyral.tools.ToolExecutor
// 存量: system 组装本就单函数线性拼接，拆开会让提示词顺序难以对照，按单函数保留
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod", "NestedBlockDepth")
internal fun LocalEngine.buildRouteMessages(context: Context, cfg: ModelSnapshot, history: String, attachments: List<LocalEngine.Attachment> = emptyList(), memInject: String? = null, patHint: String? = null, interruptHint: String? = null): JSONArray {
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
            "标准 ssh/scp/sftp 命令可直接用该绝对路径执行(如 ${bundledSsh.absolutePath} -p 端口 使用者@主机 命令), " +
            "支持 -o StrictHostKeyChecking=no / -o UserKnownHostsFile=/dev/null 等标准参数; 连接信息/文档上的标准 OpenSSH 命令可原样照抄, 把开头的 ssh 换成该绝对路径即可。"
    else ""
    val thinkingOff = cfg.thinkingEffort == ApiConfig.THINK_OFF
    // 保留文本协议说明作为降级时模型兜底写法
    // NVIDIA 源隔离(2026-12-14): Nemotron 照抄提示词里的『』记法, 仅 NVIDIA 源用裸标记写法, 其他厂商不变
    val fmtRules = PromptText.fmtRules(thinkingOff)
    val personaName = PersonaConfig.aiName()
    val persona = PersonaConfig.aiPersona()
    UserConfig.init(context)
    // 人设块: 独立成段置于 system 最前部, 强约束措辞; 留空使用内置默认人设
    val personaBlock = PromptText.personaBlock(personaName, persona)
    // 使用者档案块: 对话对象基本信息, 仅作背景参考; 两项都空则不注入
    val uname = UserConfig.userName()
    val uhobby = UserConfig.userHobby()
    val userBlock = PromptText.userBlock(uname, uhobby)
    messages.put(JSONObject().put("role", "system").put("content",
        // 语言块常开紧跟人设(2026-12-20): 越靠前越不容易被后面大段中文规矩带跑; 界面语言只作冷启动兜底
        personaBlock + PromptText.languageBlock(PromptText.uiLocaleTag(context)) + PromptText.WORKS_SHELF + userBlock +
        // 工具发现入口(2026-12-14): 内置工具已全量进函数清单(含完整描述), 索引行删除;
        // 本提示仅对未下发的 MCP 工具生效: 先 tool_detail(name) 激活。
        PromptText.modelStampRule(cfg.model) +
        PromptText.TOOL_ACTIVATE_HINT +
        SkillCatalog.promptBlock() +
        buildMcpIndex() +
        "\n可用SSH连接:$sshHint\n" +
        sshBinHint +
        PromptText.TOOL_CALLING_RULE +
        PromptText.SHELL_BAN +
        PromptText.MEMORY_RULE +
        (if (memInject.isNullOrBlank()) "" else memInject + "\n") +
        (if (patHint.isNullOrBlank()) "" else patHint + "\n") +
        (if (interruptHint.isNullOrBlank()) "" else "\n" + interruptHint + "\n") +
        fmtRules + PromptText.DEFAULT_RULES_SCOPE + PromptText.FORMAT + PromptText.ACTION + PromptText.AFTER_TOOLS))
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
                        val audioOff = audioDirectDisabledKey == cfg.combo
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
                    // 发送时按当前模型重新判定直发(2026-12-27): 附件选入时若不是 MiMo 只落了库,
                    // 使用者切到 MiMo 再发, 这里从附件库读回字节直发, 不再被选文件那一刻的模型卡死
                    val meta = try { AttachmentStore.metaOf(context, a.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
                    val durS = meta?.optLong("durationSec", 0L) ?: 0L
                    val sizeB = (meta?.optLong("size", 0L) ?: 0L).takeIf { it > 0 }
                        ?: (AttachmentStore.fileOf(context, a.name)?.length() ?: 0L)
                    val sizeStr = if (sizeB >= 1024 * 1024) String.format(java.util.Locale.US, "%.1fMB", sizeB / 1024.0 / 1024.0)
                        else if (sizeB >= 1024) String.format(java.util.Locale.US, "%.1fKB", sizeB / 1024.0)
                        else "${sizeB}B"
                    val disp = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: a.name
                    val canVideo = cfg.videoDirectVendor
                    val directOff = videoDirectDisabledKey == cfg.combo
                    val within = sizeB in 1..(35L * 1024 * 1024) && durS <= 300L
                    val directB64: String? = when {
                        !canVideo || directOff -> null
                        !a.stored && a.base64.isNotBlank() -> a.base64
                        a.stored && within -> try {
                            AttachmentStore.fileOf(context, a.name)?.readBytes()
                                ?.takeIf { it.size in 1..(35 * 1024 * 1024) }
                                ?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
                        } catch (e: Exception) { null }
                        else -> null
                    }
                    if (directB64 != null) {
                        // 先放文字索引, 万一服务端拒绝直发(400)降级后这行仍在, 可指引 file_export 导出;
                        // 后续工具轮次 stripVideoParts 剥离 video_url 并改写本卡(DIRECT_VIDEO_MARK 标记)
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[视频附件 $disp | ${a.mime} | $sizeStr | 时长约${durS}s | 已落私有附件库 att://${a.name} | $DIRECT_VIDEO_MARK, 描述视频直接基于你看到的画面即可, 禁止多余工具调用(仅当使用者明确要求特定时间点特写画面时才调 file_export(name=\"att://${a.name}\") 导出]"))
                        // 官方限制: base64 后 ≤50MB(原始 ≤35MB 留余量), 容器仅 MP4/MOV/AVI/WMV;
                        // 3gpp 容器按 mp4 标发(服务端按容器嗅探, 拒了走 400 降级); 长视频降 fps 控 token
                        val dmime = if (a.mime == "video/3gpp") "video/mp4" else a.mime
                        val vurl = JSONObject().put("url", "data:$dmime;base64,$directB64")
                        parts.put(JSONObject().put("type", "video_url")
                            .put("video_url", vurl)
                            .put("fps", if (durS > 60L) 1 else 2)
                            .put("media_resolution", "default"))
                    } else {
                        val why = when {
                            !canVideo -> "当前模型不是小米 MiMo, 视频未直发你看不到画面, 请如实告知使用者换 MiMo 模型才能直接看视频, 不要假装看过"
                            directOff -> "视频直发刚被服务端拒绝, 本轮未直发你看不到画面, 不要假装看过"
                            else -> "视频超过直发上限(35MB/5分钟), 未直发你看不到画面, 请如实告知使用者, 不要假装看过"
                        }
                        parts.put(JSONObject().put("type", "text")
                            .put("text", "[视频附件 $disp | ${a.mime} | $sizeStr | 时长约${durS}s | 已落私有附件库 att://${a.name} | $why; 需处理时调 file_export(name=\"att://${a.name}\") 导出到公共工作目录]"))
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
