package io.github.aixtin.nyral.model


import android.content.Context
import io.github.aixtin.nyral.Diag as Log
import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.chat.CancelSalvagePolicy
import io.github.aixtin.nyral.chat.appendSanitizedStreamRound
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.files.AUDIO_MARKER
import io.github.aixtin.nyral.files.FRAME_MARKER
import io.github.aixtin.nyral.files.ToolProgress
import io.github.aixtin.nyral.files.stripMediaMarkers
import io.github.aixtin.nyral.memory.InterruptMemo
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.tools.McpClientManager
import io.github.aixtin.nyral.tools.ToolCallPairer
import io.github.aixtin.nyral.tools.ToolExecutor
import io.github.aixtin.nyral.tools.connect
import io.github.aixtin.nyral.voice.VoiceSpeaker
import io.github.aixtin.nyral.StreamUiBridge
/**
 * C1 修复(2026-10-20): 主对话与定时任务并发共享单例状态(cancelRequested/activeConn)会互相干扰。
 * 改为全局单飞: 同一时刻只允许一个对话运行, 并发请求(定时任务)阻塞等待前一个对话结束;
 * cancelRequested 在持锁后统一重置, 避免等待线程误清正在运行对话的取消状态。
 */
internal fun LocalEngine.chat(context: Context, history: String, cb: LocalEngine.Callback, attachments: List<LocalEngine.Attachment> = emptyList(), silentMode: Boolean = false, allowTools: Set<String> = emptySet(), taskId: Long = 0L) {
    synchronized(chatLock) {
        chatRunning = true
        try {
        // 新回合开始先掐掉上一段朗读。newTurn() 之前没有任何调用点, 所以发新消息后旧回复还在念
        if (!silentMode) VoiceSpeaker.newTurn()
        cancelRequested = false
        cancelReason = LocalEngine.CancelReason.NONE
        // 再往下钻 Nyral tag 的细粒度日志(此前只能靠 trace 文件反推)
        Log.i("LocalEngine", "chat 开始 taskId=" + taskId + " silent=" + silentMode +
            " tools=" + allowTools.size + " attachments=" + attachments.size + " history=" + history.length + " 字符")
        chatImpl(context, history, cb, attachments, silentMode, allowTools, taskId)
        } finally { chatRunning = false }
    }
}

internal fun LocalEngine.chatImpl(context: Context, history: String, cb: LocalEngine.Callback, attachments: List<LocalEngine.Attachment> = emptyList(), silentMode: Boolean = false, allowTools: Set<String> = emptySet(), taskId: Long = 0L) {
    var attempt = 0
    // 跨轮累计正文: 声明在 try 外, 取消/重试 catch 分支也能带回已输出内容
    val full = StringBuilder()
    // 阶段3(2026-10-11): 任务指纹 + 路径沉淀命中, 轮首注入 system 复用成功工具序列
    val patSig = PatternStore.signatureOf(PatternStore.lastUserText(history))
    val patHit = PatternStore.match(context, patSig)
    val patHint = if (patHit != null && patHit.okCount >= 2 && patHit.okCount > patHit.failCount) {
        PatternStore.bumpHit(context, patSig)
        PromptText.patternHint(patHit.toolSeq.joinToString(" → "))
    } else null
    // 本轮实际执行过的工具名序列(保序去重), 结束按成败写入 PatternStore
    val toolSeqUsed = LinkedHashSet<String>()
    // 一轮任务一份配置快照: 地址/钥匙/模型/鉴权/思考档位/能力整套同源, 工具循环、
    // 断线重连、降级重跑全用它。使用者中途切模型不会让任务跑到一半换脑子(更不会拼出
    // 新厂商地址+旧厂商钥匙), 下一条消息自然拿新配置。
    val cfg = ApiConfig.snapshot()
    Log.i("LocalEngine", "本轮配置 " + cfg.logDesc())
    if (cfg.apiKey.isBlank() && !cfg.isLocal) {
        // 2026-11-08: 区分“真没配”与“配置读不出来”(Keystore 解密失败会静默回退预设)
        val msg = if (ApiConfig.loadFailed) {
            "模型配置读取失败(密钥库异常), 请到「设置 → 模型配置」重新填写 API Key"
        } else {
            "未配置 API Key, 请先到「设置 → 模型配置」填写"
        }
        cb.onError(msg)
        return
    }
    if (cfg.isLocal) {
        cb.onError("本地 GGUF 推理引擎待接入，请先在模型配置中切换回 API 模型")
        return
    }
    if (cfg.baseUrl.isBlank() || cfg.model.isBlank()) {
        // 以前没填地址/模型会兜底成 DeepSeek 的, 拿使用者别家的钥匙去敲门; 现在直接说清缺什么
        cb.onError("模型配置不完整(接口地址或模型名没填), 请到「设置 → 模型配置」补齐")
        return
    }
    while (true) {
    try {
        McpClientManager.ensureLoaded(context)
        // 记忆按需拉取(2026-12-14): 不再每轮预判+预注入。旧记忆抢在当前语境前面污染回答
        // ("记忆错乱/结尾清点待办"的主要来源); system 里已写明规则, 由模型自己调 memory_search 查证。
        val interruptHint = InterruptMemo.take(context)
        val messages = buildRouteMessages(
            context, cfg, history, attachments, patHint = patHint, interruptHint = interruptHint
        )
        LimitsConfig.init(context)
        val maxToolCalls = LimitsConfig.toolRounds()
        var toolCount = 0
        var retriedEmpty = false
        // 文本协议降级模式下已注入完整 schema 的工具集
        val injectedTools = mutableSetOf<String>()
        // Top N 动态装载(2026-09-16): 经 tool_detail 激活的冷门工具, 本轮内额外注入回调列表
        val hotLoaded = mutableSetOf<String>()

        while (true) {
            if (cancelRequested) {
                // 方案B: 轮间停止也带回已累计正文(旧实现 onDone("") 丢弃)
                cb.onDone(scrubXmlLeak(full.toString()))
                return
            }
            val res = streamOnce(context, cfg, messages, cb, hotLoaded, taskId = taskId)
            // 弱网续跑: 流中断但已有部分输出 -> 携带已输出内容让模型从断点续写, 不重来不静默
            if (res.interrupted && res.accumulated.isNotBlank()) {
                attempt++
                if (attempt >= MAX_NET_RETRY) {
                    InterruptMemo.record(context, "network", full.length + res.accumulated.length, "retry_exhausted")
                    cb.onError("网络连接中断，已自动重试多次仍失败，请检查网络后重试")
                    return
                }
                full.append(capOut(res.accumulated))
                emitDelta(cb, "\n\n[网络中断，正在续跑…]")
                messages.put(JSONObject().put("role", "assistant").put("content", capOut(res.accumulated.trimEnd())))
                messages.put(JSONObject().put("role", "user").put("content", PromptText.RESUME_INTERRUPTED))
                // 指数退避: 与零输出重连对齐(1s/2s/4s), 给弱网恢复窗口
                sleepCancellable(1000L shl (attempt - 1))
                continue
            }
            val toolCalls = res.toolCalls
            if (toolCalls.isNotEmpty()) {
                // 工具前导语也是最终回复的一部分；每个工具轮入口恰好累计一次。
                full.appendSanitizedStreamRound(capOut(res.accumulated))
                if (toolCount >= maxToolCalls) {
                    // 收尾轮(2026-10-10): 预算耗尽不再硬断报错, 注入强制总结指令 + 无工具请求, 兜底交付已有输出
                    Log.i("Nyral", "BudgetExhaustedSummary")
                    val finalMsg = PromptText.budgetExhausted(maxToolCalls)
                    messages.put(JSONObject().put("role", "user").put("content", finalMsg))
                    val resFinal = streamOnce(
                        context, cfg, messages, cb, hotLoaded, forceNoTools = true, taskId = taskId
                    )
                    val finalText = resFinal.accumulated.trim()
                    if (finalText.isNotBlank()) {
                        full.append(capOut(finalText))
                    } else {
                        emitDelta(cb, "\n\n[工具预算已耗尽, 未能生成最终总结; 以上为已完成的执行结果]")
                    }
                    PatternStore.record(context, patSig, toolSeqUsed.toList(), ok = true)
                    cb.onDone(scrubXmlLeak(full.toString()))
                    return
                }
                // 正则化执行本轮全部工具(可能并行多 call), 结果逐条回填 role=tool
                val execResults = ArrayList<Pair<String, String>>() // (自定义显示行, 工具结果文本)
                // 截断配对: 只执行额度内子集, 回填用同一子集保证 assistant tool_calls 与 tool 结果数量对齐
                val execCalls = ToolCallPairer.allowedSubset(toolCalls, toolCount, maxToolCalls)
                toolCount += execCalls.size
                val schemaBlocks = StringBuilder()
                for ((callIdx, call) in execCalls.withIndex()) {
                    val name = call.first
                    val arg = call.second
                    // 方案B: 本轮正文已在工具轮入口并入 full，取消不再经 partial 重拼。
                    if (cancelRequested) {
                        // 避免模型花几十秒生成的长文产物因一次停止/断线全部作废(实测故障场景)。
                        salvageOnCancel(context, execCalls.drop(callIdx), cb, hotLoaded, silentMode, allowTools)
                        throw LocalEngine.CancelWithPartial("")
                    }
                    cb.onTool(name, arg)
                    // 进度通道(2026-12-21): 下载这类几分钟的工具能在工具行上刷速度, 工具代码
                    // 不用知道界面长什么样; 静默/调试场合没挂 sink, report 自动是空操作
                    val result = ToolProgress.withSink({ cb.onToolProgress(it) }) {
                        ToolExecutor.execute(context, name, arg, hotLoaded, silentMode, allowTools)
                    }
                    // 工具执行返回后立刻判定: 长耗时工具(sh_run/ssh_run)期间按了停止, 不再回填+继续下一个
                    if (cancelRequested) throw LocalEngine.CancelWithPartial("")
                    cb.onToolResult(name, result)
                    execResults.add(name to result)
                    toolSeqUsed.add(name)
                    // 上下文瘦身仅文本协议模式用; 原生模式的 schema 在 tools 字段, 此处仅兜底补全
                    val schemaHint = if (!toolsDegradedNow(cfg) && injectedTools.add(name)) "" else {
                        toolRegistry.find { it.name == name }?.let { spec ->
                            "[参数说明:$name] ${spec.desc}\n参数格式: ${spec.params}"
                        } ?: McpClientManager.spec(name)?.let { (n, d, p) ->
                            "[参数说明:$n] $d\n参数格式(JSON Schema): $p"
                        } ?: ""
                    }
                    if (schemaHint.isNotBlank()) schemaBlocks.append(schemaHint).append("\n")
                }
                // 回填 assistant tool_calls 消息(含原始 toolCalls) + 逐条 tool 结果消息
                if (res.dsmlRaw != null) {
                    // 改纯文本链——assistant 简述(不回填 DSML 原文, 防模型模仿泄漏格式) + 工具结果以 user 消息回填
                    messages.put(JSONObject().put("role", "assistant").put("content",
                        PromptText.toolCallSummary(toolCalls.joinToString(", ") { it.first })))
                    for ((name, result) in execResults) {
                        // 媒体标记剥离认标记不认工具名(2026-12-25): 削藩后经 terminal 敲 image_view,
                        // 工具名是 terminal, 按名剥会把整段 base64 回填进上下文还被 capOut 截坏
                        val clean = stripMediaMarkers(result)
                        messages.put(JSONObject().put("role", "user").put("content",
                            PromptText.toolResultHeader(name) + capOut(wrapToolResult(name, clean))))
                    }
                } else {
                    messages.put(buildAssistantToolMessage(res, execCalls))
                    for ((i, er) in execResults.withIndex()) {
                        // 按 toolCalls 序号取对应 id: 并行同名工具各自独立, 防回填重复 tool_call_id
                        val toolCallId = res.idAt(i) ?: "call_${er.first}_$toolCount"
                        // 媒体标记剥离: tool 消息只回填文本摘要, 图/音频由下方 user 消息注入(防 capOut 截断);
                        // 认标记不认工具名, terminal 转手的结果同样剥(2026-12-25)
                        val clean = stripMediaMarkers(er.second)
                        messages.put(JSONObject().put("role", "tool")
                            .put("tool_call_id", toolCallId)
                            .put("content", capOut(wrapToolResult(er.first, clean))))
                    }
                }
                // 无对应能力时不发字节, 改为注入能力边界提示(避免非视觉/非音频模型收到媒体占位符误判通道故障)
                val curModel = cfg.model
                val canSeeImage = cfg.hasCap(ApiConfig.CAP_IMAGE)
                val canHearAudio = cfg.hasCap(ApiConfig.CAP_AUDIO)
                for ((vName, vResult) in execResults) {
                    // 注入认标记不认工具名(2026-12-25): terminal 结果尾巴带 exit 行,
                    // base64 只取标记后连续一段, 串联多条命令可带多张图, 上限 4 防一轮灌爆
                    val frameB64s = FRAME_MARKER.findAll(vResult).map { it.groupValues[1] }.take(4).toList()
                    if (frameB64s.isNotEmpty()) {
                        if (canSeeImage) {
                            for (b64 in frameB64s) {
                                val imgArr = JSONArray()
                                    .put(JSONObject().put("type", "image_url")
                                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                                    .put(JSONObject().put("type", "text").put("text", PromptText.IMAGE_FRAME_RECEIVED))
                                messages.put(JSONObject().put("role", "user").put("content", imgArr))
                            }
                        } else {
                            messages.put(JSONObject().put("role", "user").put("content",
                                PromptText.imageUnsupported(if (vName == "terminal") "image_view" else vName, curModel)))
                        }
                    }
                    val audioUris = AUDIO_MARKER.findAll(vResult).map { it.groupValues[1] }.take(2).toList()
                    for (dataUri in audioUris) {
                        if (canHearAudio) {
                            // data uri 形如 data:{mime};base64,{b64}, format 从 mime 归一化
                            val mime = dataUri.substringBefore(";base64,").removePrefix("data:")
                            val b64 = dataUri.substringAfter(";base64,")
                            val norm: Pair<String, String> = when {
                                mime.startsWith("audio/wav") || mime.startsWith("audio/x-wav") || mime.startsWith("audio/wave") -> "audio/wav" to "wav"
                                mime.startsWith("audio/mpeg") || mime.startsWith("audio/mp3") -> "audio/mpeg" to "mp3"
                                mime.startsWith("audio/mp4") || mime.startsWith("audio/x-m4a") || mime.startsWith("audio/m4a") -> "audio/mp4" to "m4a"
                                mime.startsWith("audio/flac") || mime.startsWith("audio/x-flac") -> "audio/flac" to "flac"
                                mime.startsWith("audio/ogg") || mime.startsWith("audio/opus") -> "audio/ogg" to "ogg"
                                else -> mime to mime.removePrefix("audio/").substringBefore("+").substringBefore(";")
                            }
                            val audArr = JSONArray()
                                .put(JSONObject().put("type", "input_audio")
                                    .put("input_audio", JSONObject().put("data", "data:${norm.first};base64,$b64").put("format", norm.second)))
                                .put(JSONObject().put("type", "text").put("text", PromptText.AUDIO_RECEIVED))
                            messages.put(JSONObject().put("role", "user").put("content", audArr))
                        } else {
                            messages.put(JSONObject().put("role", "user").put("content",
                                PromptText.audioUnsupported(curModel)))
                            break
                        }
                    }
                }
                // 若无有效输出且未达上限, 给模型一个继续指令
                val schemaBlock = if (schemaBlocks.isEmpty()) "" else PromptText.SCHEMA_BLOCK_HEADER + schemaBlocks
                // 视频直发只保留首轮: 后续工具轮次剥离 video_url(保留索引卡), 避免原视频被重复上传计费
                val stripped = stripVideoParts(messages)
                if (stripped > 0) Log.i("Nyral", "strip $stripped video_url part(s) after first round, follow-up via file_export")
                messages.put(JSONObject().put("role", "user").put("content",
                    schemaBlock + PromptText.TOOL_RESULT_CONTINUE))
                continue
            }
            if (toolCalls.isEmpty() && res.accumulated.isBlank() && !retriedEmpty) {
                // 空输出兜底(2026-12-09): 两种形态统一引导重试一次——
                // ① 调了工具却没结果; ② 推理模型只输出 reasoning_content 就正常收尾
                //    (无工具无正文, 此前直接 onDone("") 落库成"只有思考行没有正文")
                retriedEmpty = true
                val nudge = PromptText.emptyOutputNudge(toolCount > 0)
                messages.put(JSONObject().put("role", "user").put("content", nudge))
                continue
            }
            full.append(capOut(res.accumulated))
            PatternStore.record(context, patSig, toolSeqUsed.toList(), ok = true)
            cb.onDone(scrubXmlLeak(full.toString()))
            return
        }
    } catch (e: LocalEngine.NoToolsException) {
        // 当前 provider 不支持 tools: 已置降级标志, 立即重跑请求(不计入网络重试额度), 文本协议兜底接管
        Log.w("Nyral", "no-tools fallback retry (attempt=${attempt})")
        continue
    } catch (e: LocalEngine.VideoDirectRejectedException) {
        // 模型会按索引卡指引调 file_export 导出后自行处理
        Log.w("Nyral", "video direct rejected, fallback to file_export (attempt=${attempt})")
        continue
    } catch (e: LocalEngine.RetryableException) {
        // 取消优先于自动重试: 取消引发的断线若被吞成重试, 会先污染 UI("[网络波动]")再空 onDone 丢整轮内容
        if (cancelRequested) {
            Log.i("Nyral", "chat cancelled during net-retry (skip retry)")
            cb.onDone(scrubXmlLeak(full.toString()))
            return
        }
        // 请求级断线: 自动重连一次, 全程无输出, 无需使用者手动"继续"
        attempt++
        if (attempt >= MAX_NET_RETRY) {
            Log.e("Nyral", "chat network retry exhausted", e)
            PatternStore.record(context, patSig, toolSeqUsed.toList(), ok = false)
            InterruptMemo.record(context, "connect", full.length, "retry_exhausted")
            cb.onError(e.message ?: "网络连接中断，请检查网络后重试")
            return
        }
        Log.w("Nyral", "chat network interrupted, auto-retry #$attempt: ${e.message}")
        emitDelta(cb, "\n\n[网络波动，已自动重连一次]")
        // 指数退避: 1s/2s/4s, 给弱网恢复窗口
        sleepCancellable(1000L shl (attempt - 1))
        continue
    } catch (e: LocalEngine.StallTimeoutException) {
        // UI 据此在气泡尾部提示"上游超时未响应", 不再借用"使用者停止输出"文案
        LogStore.w(LogStore.MAIN, "chat 收到超时 stage=${e.stage} partial=${e.partial.length}")
        val body = scrubXmlLeak(LocalEngine.CancelWithPartial.merge(full.toString(), e.partial))
        Log.w("Nyral", "上游超时收口 stage=${e.stage} partial=${e.partial.length} body=${body.length}")
        InterruptMemo.record(context, "stall", body.length, e.stage)
        cancelReason = LocalEngine.CancelReason.STALL_TIMEOUT
        // 明说断了且可重发(2026-12-28): 只靠气泡尾标使用者看不懂为什么停;
        // 不自动重试——断流前工具可能已执行、额度可能已扣, 重发决定权留给使用者
        val notice = "〔连接断了：60 秒没收到新内容，已停止等待。可以直接重发。〕"
        cb.onDone(if (body.isBlank()) notice else body + "\n\n" + notice)
        return
    } catch (e: LocalEngine.CancelWithPartial) {
        // 由 StreamUiBridge 落库并追加〔已中断〕标记(空内容时仍按"不落库"处理)
        val body = scrubXmlLeak(LocalEngine.CancelWithPartial.merge(full.toString(), e.partial))
        Log.i("Nyral", "cancel body hasLeak=" + body.contains("</tool_call>") + " partialHasLeak=" + e.partial.contains("</tool_call>"))
        Log.i("Nyral", "chat cancelled by user, keep partial len=${body.length}")
        cb.onDone(body)
        return
    } catch (e: Exception) {
        if (cancelRequested) {
            // 使用者主动停止: 不视为错误; 方案B 带上已累计正文, 不再空 onDone 丢弃现场
            Log.i("Nyral", "chat cancelled by user, keep len=${full.length}")
            cb.onDone(scrubXmlLeak(full.toString()))
            return
        }
        Log.e("Nyral", "chat error", e)
        PatternStore.record(context, patSig, toolSeqUsed.toList(), ok = false)
        if (InterruptMemo.looksLikeNet(e)) InterruptMemo.record(context, "network", full.length, "exception")
        cb.onError(e.message ?: "未知错误")
        return
    }
    }
}

@Suppress("LongParameterList") // 补偿执行需同时持有回调/上下文/热加载集合，拆对象反而更绕
internal fun LocalEngine.salvageOnCancel(context: Context, remaining: List<Pair<String, String>>, cb: LocalEngine.Callback,
                            hotLoaded: MutableSet<String>, silentMode: Boolean, allowTools: Set<String>) {
    if (silentMode || remaining.isEmpty()) return
    for ((name, arg) in remaining) {
        if (!CancelSalvagePolicy.isEligible(name, arg)) continue
        Log.i("Nyral", "SalvageOnCancel: $name len=${arg.length}")
        cb.onTool(name, arg)
        runCatching { ToolExecutor.execute(context, name, arg, hotLoaded, silentMode, allowTools) }
            .onSuccess {
                cb.onToolResult(name, it)
                LogStore.w(LogStore.MAIN, "已中断，补偿保存产物: $name")
            }
            .onFailure { Log.w("Nyral", "SalvageOnCancel fail: $name", it) }
    }
}

/** 组装 assistant 的 tool_calls 消息(标准 OpenAPI 多轮回填必需) */
internal fun LocalEngine.buildAssistantToolMessage(res: LocalEngine.StreamResult, toolCalls: List<Pair<String, String>>): JSONObject {
    val tcArr = JSONArray()
    val accumulated = res.accumulated
    var idx = 0
    for ((name, arg) in toolCalls) {
        tcArr.put(JSONObject()
            .put("id", res.idAt(idx) ?: "call_${name}_$idx")
            .put("type", "function")
            .put("function", JSONObject()
                .put("name", name)
                .put("arguments", arg)))
        idx++
    }
    // assistant 消息: content 可为空字符串(Native tool_calls 时通常为空); 若有残余正文也带上
    val content = if (accumulated.isBlank()) "" else capOut(accumulated.trimEnd())
    return JSONObject().put("role", "assistant")
        .put("content", content)
        .put("tool_calls", tcArr)
}

@Suppress(
    "MaxLineLength", // EOF/断流日志刻意单行，便于 grep 现场
    "LongMethod", // 369 行解析状态机，拆分待 P2-4（真机回归兜底充分后再动）
    "CyclomaticComplexMethod", // 同上：分片/泄漏/断流三态交织，天然分支多
    "NestedBlockDepth", // 同上
    "ThrowsCount", // 断流/泄漏重试需抛可重试异常，属既定控制流语义
)
/**
 * 正文唯一上屏出口(批次 C)。原先散落的 14 处 cb.onDelta 与四个 tail 收口分支全部收敛到这里。
 * 批次 B 的新旧并行对比已在分歧归零后拆除。
 */
internal fun LocalEngine.emitDelta(cb: LocalEngine.Callback, text: String) {
    if (text.isEmpty()) return
    cb.onDelta(text)
}
