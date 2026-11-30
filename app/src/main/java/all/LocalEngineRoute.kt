package io.github.aixtin.nyral


import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
internal fun LocalEngine.buildRouteMessages(context: Context, history: String, attachments: List<LocalEngine.Attachment> = emptyList(), memInject: String? = null, patHint: String? = null): JSONArray {
    val messages = JSONArray()
    val sshList = SshConfigStore.load(context).joinToString("\n") {
        "- ${it.name}: ${it.user}@${it.host}:${it.port}" +
            (if (it.hasProxy) " (经跳板 ${it.proxyHost}:${it.proxyPort})" else "")
    }
    val sshHint = if (sshList.isBlank()) "无(可在SSH配置中添加)" else "\n$sshList"
    val thinkingOff = ApiConfig.thinkingEffortOf(ApiConfig.providerId()) == ApiConfig.THINK_OFF
    // 保留文本协议说明作为降级时模型兜底写法
    val fmtRules = if (thinkingOff) {
        "输出格式约定(重要):\n" +
        "1. 直接回答, 禁止输出『思考:』前缀或任何思考过程;\n" +
        "2. 需要调用工具时, 由系统提供的原生函数调用(function calling)发起, 无需手写『TOOL:』;\n" +
        "3. 需要正式回答时, 直接输出正文, 不要前缀。\n" +
        "收到工具结果后可继续发起函数调用或直接回答。一次(轮)可并行发起多个工具。"
    } else {
        "输出格式约定(重要):\n" +
        "1. 思考过程必须逐行以『思考:』开头输出, 严禁把思考文本直接输出到正文(未标记『思考:』的内容会原样展示给用户, 思考泄漏=严重错误); 若不想思考可省略, 直接输出正文;\n" +
        "2. 需要调用工具时, 使用系统提供的原生函数调用(function calling), 结构化的工具名与参数;\n" +
        "3. 思考结束要回答时, 直接输出正文(可用『答案:』开头), 不要写『TOOL:』。\n" +
        "收到工具结果后可继续思考或直接回答。一次(轮)可并行发起多个工具。"
    }
    val personaName = PersonaConfig.aiName()
    val persona = PersonaConfig.aiPersona()
    UserConfig.init(context)
    // 人设块: 独立成段置于 system 最前部, 强约束措辞; 留空使用内置默认人设
    val personaBlock = buildString {
        append("【人设设定·必须严格遵守, 优先于其他一切文本约定】\n")
        append("你的名字是" + personaName + "。")
        if (persona.isNotEmpty()) {
            append("\n" + persona)
        } else {
            append("\n你是一个智能 AI 助手, 名叫" + personaName + ", 回答干练、简洁、直接。")
        }
        append("\n请在每一轮回复中都切实遵守上述人设: 以该身份的口吻与行为方式回应, 不要脱离设定, 也不要复述本设定本身。\n\n")
    }
    // 用户档案块: 对话对象基本信息, 仅作背景参考; 两项都空则不注入
    val uname = UserConfig.userName()
    val uhobby = UserConfig.userHobby()
    val userBlock = if (uname.isBlank() && uhobby.isBlank()) "" else buildString {
        append("\n【用户档案】你的对话对象的基本信息(仅作背景参考, 平时无需复述):\n")
        if (uname.isNotBlank()) append("- 名字: $uname\n")
        if (uhobby.isNotBlank()) append("- 爱好: $uhobby\n")
    }
    // 聊天模式且关闭 Markdown 时: 强制纯文本正文, 禁止 Markdown(放开 MD 后长文答案自然用 MD 排版, 不再加禁令)
    val mdBan = if (ModeConfig.chatPlainText())
        "\n当前为聊天模式: 一律用纯文本自然语言回答, 禁止输出任何 Markdown 标记(如 # 标题、**加粗**、`代码`、- 列表、[链接](url)、表格等), 直接输出正文。"
    else
        "\n回答时鼓励使用 Markdown(如 # 标题、- 列表、`代码`、代码块、表格等)增强可读性; 涉及对比或数据时优先用表格呈现。"
    // video_frame 工具已整体切除(2026-11-29), 视觉多帧规则改为通用视频描述规则。
    // 按需注入(2026-11-30): 仅当本轮确有直发视频(模型具 CAP_VIDEO 且未禁直发)才注入;
    // 存量视频只发索引卡、不吃视频的模型更用不上, 常驻四行只添提示词负担与思考诱因
    val hasDirectVideo = attachments.any { it.mime.startsWith("video/") && !it.stored } &&
        ApiConfig.modelHasCap(ApiConfig.providerId(), ApiConfig.model(), ApiConfig.CAP_VIDEO) &&
        videoDirectDisabledKey != ApiConfig.providerId() + "|" + ApiConfig.model()
    val visionBlock = if (!hasDirectVideo) "" else "\n【视频描述规则(重要)】当需要描述视频内容时:\n" +
        "1. 必须按时间顺序描述: 明确指出各时间点/时间段的画面内容与光线/色彩差异;\n" +
        "2. 禁止用开头画面代表整个视频; 下“全程/整段/整体如何”结论前, 必须先确认视频实际内容;\n" +
        "3. 若视频前后差异明显(明暗、饱和度、内容变化等), 必须如实指出前后反差, 严禁说“全程一样”;\n" +
        "4. 视频整体判断必须基于完整观察, 而不是只看其中某个片段。\n"
    messages.put(JSONObject().put("role", "system").put("content",
        personaBlock + userBlock +
        "根据用户需求选择工具。工具清单(名称+用途):\n" +
        "搜索策略(重要·三级)：1) 一般搜索默认先用 web(action=search) 后台静默快查(不打断用户界面)，拿到标题+摘要直接汇报，用户没要求看页面就不要开浏览器展示页；2) 仅当用户明确要\"看页面/看结果页/进某站\"，或 web(action=search) 无有效结果、需要登录态、卡验证码/登录墙时，才升级调用 browser(action=open) 打开全屏浏览器页(用户可见)；3) 浏览器页内遇到验证码/登录墙：不要硬点，停下提示用户点底部\"接管\"按钮手动完成(输验证码/登录)，用户再点\"交还 AI\"后你可继续 browser 的 scan/click/type 等操作；用户登录成功后调用 browser(action=save_cookies) 把该站点登录 Cookie 存入 site_auth.json，此后 web(action=fetch/download) 静默抓取自动带登录态，无需再开浏览器。\n" +
        hotToolIndex(context).joinToString("\n") { (n, d) -> "- $n: $d" } +
        "注: 回调列表仅常驻常用工具; 想用索引中未列出的工具时, 先调 tool_detail(name) 获取规格并激活, 激活后即可直接调用。\n" +
        buildMcpIndex() +
        "\n可用SSH连接:$sshHint\n" +
        "调用方式: 使用系统提供的 function calling 原生工具调用(工具名与 JSON 参数已由系统给出 schema), 一次(轮)可并行发起多个工具; 不要自己发明不存在的工具名。\n" +
        shellBanPrompt() +
        "记忆使用: 若所需信息可能来自与此用户过去的对话且当前上下文未提及, 应调用 memory_search 查证后再回答; 工具调用过程中拿不准时也先查记忆再作答。\n" +
        (if (memInject.isNullOrBlank()) "" else memInject + "\n") +
        (if (patHint.isNullOrBlank()) "" else patHint + "\n") + fmtRules + mdBan + visionBlock))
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
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format("%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format("%.1fKB", sizeB / 1024.0)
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
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format("%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format("%.1fKB", sizeB / 1024.0)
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
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format("%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format("%.1fKB", sizeB / 1024.0)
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
                        val sizeStr = if (sizeB >= 1024 * 1024) String.format("%.1fMB", sizeB / 1024.0 / 1024.0)
                            else if (sizeB >= 1024) String.format("%.1fKB", sizeB / 1024.0)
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
