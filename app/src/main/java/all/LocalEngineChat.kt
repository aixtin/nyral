package io.github.aixtin.nyral


import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
/**
 * C1 修复(2026-10-20): 主对话与定时任务并发共享单例状态(cancelRequested/activeConn)会互相干扰。
 * 改为全局单飞: 同一时刻只允许一个对话运行, 并发请求(定时任务)阻塞等待前一个对话结束;
 * cancelRequested 在持锁后统一重置, 避免等待线程误清正在运行对话的取消状态。
 */
internal fun LocalEngine.chat(context: Context, history: String, cb: LocalEngine.Callback, attachments: List<LocalEngine.Attachment> = emptyList(), silentMode: Boolean = false, allowTools: Set<String> = emptySet(), taskId: Long = 0L) {
    synchronized(chatLock) {
        // 新回合开始先掐掉上一段朗读。newTurn() 之前没有任何调用点, 所以发新消息后旧回复还在念
        if (!silentMode) VoiceSpeaker.newTurn()
        cancelRequested = false
        cancelReason = LocalEngine.CancelReason.NONE
        // 再往下钻 Nyral tag 的细粒度日志(此前只能靠 trace 文件反推)
        android.util.Log.i("LocalEngine", "chat 开始 taskId=" + taskId + " silent=" + silentMode +
            " tools=" + allowTools.size + " attachments=" + attachments.size + " history=" + history.length + " 字符")
        chatImpl(context, history, cb, attachments, silentMode, allowTools, taskId)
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
        "\n【历史同类任务经验】此前同类任务用工具序列 " + patHit.toolSeq.joinToString(" → ") +
            " 成功完成过。若本次任务性质相同, 可优先复用该序列减少无效探索; 若已能直接回答也可直接回答, 不必强行调用工具。\n"
    } else null
    // 本轮实际执行过的工具名序列(保序去重), 结束按成败写入 PatternStore
    val toolSeqUsed = LinkedHashSet<String>()
    while (true) {
    try {
        McpClientManager.ensureLoaded(context)
        if (ApiConfig.apiKey().isBlank() && !ApiConfig.isCurrentLocal()) {
            // 2026-11-08: 区分“真没配”与“配置读不出来”(Keystore 解密失败会静默回退预设)
            val msg = if (ApiConfig.loadFailed) {
                "模型配置读取失败(密钥库异常), 请到「设置 → 模型配置」重新填写 API Key"
            } else {
                "未配置 API Key, 请先到「设置 → 模型配置」填写"
            }
            cb.onError(msg)
            return
        }
        if (ApiConfig.isCurrentLocal()) {
            cb.onError("本地 GGUF 推理引擎待接入，请先在模型配置中切换回 API 模型")
            return
        }
        // 轮首(每轮): 辅助模型判定是否需翻记忆, YES 才本地检索并注入主请求; 不依赖主模型自觉
        val memInject = MemoryGate.recall(context, history.takeLast(1500))
        var memoryInjected = memInject != null
        // 收尾兜底(仅"答案:"行触发): 本轮从未注入记忆时, 本地快检(毫秒级, 不依赖辅助模型), 命中则拦截重发
        val answerGate: () -> String? = {
            if (!memoryInjected) {
                val q = MemoryGate.lastUserText(history)
                val hits = MemoryTools.search(context, q)
                if (hits.isNotBlank() && !hits.startsWith("记忆中暂无") && !hits.startsWith("记忆检索失败")) {
                    memoryInjected = true
                    "${MemoryGate.REF_PREFIX}(可能相关,以对话为准):\n$hits"
                } else null
            } else null
        }
        // 跨轮中断感知: 上一回合若断链/卡死收口, 取一次记录(读后即清)注入本轮 system
        val interruptHint = InterruptMemo.take(context)
        val messages = buildRouteMessages(context, history, attachments, memInject, patHint, interruptHint)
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
            val res = streamOnce(context, messages, cb, answerGate, injectedTools, hotLoaded, taskId = taskId)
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
                messages.put(JSONObject().put("role", "user").put("content",
                    "你刚才的回答因网络中断未能完整输出。请严格从断点继续完整输出剩余内容，不要重复已输出的部分。"))
                // 指数退避: 与零输出重连对齐(1s/2s/4s), 给弱网恢复窗口
                sleepCancellable(1000L shl (attempt - 1))
                continue
            }
            val toolCalls = res.toolCalls
            if (toolCalls.isNotEmpty()) {
                // 工具前导语也是最终回复的一部分；每个工具轮入口恰好累计一次。
                full.appendSanitizedStreamRound(capOut(res.accumulated))
                if (toolCount >= MAX_TOOL_CALLS) {
                    // 收尾轮(2026-10-10): 预算耗尽不再硬断报错, 注入强制总结指令 + 无工具请求, 兜底交付已有输出
                    android.util.Log.i("Nyral", "BudgetExhaustedSummary")
                    val finalMsg = "工具调用预算已耗尽(已达 $MAX_TOOL_CALLS 次上限)。请仅基于已获得的工具执行结果, 直接向用户输出最终答案总结。不要发起任何工具调用, 不要重复执行工具, 不要输出思考过程。"
                    messages.put(JSONObject().put("role", "user").put("content", finalMsg))
                    val resFinal = streamOnce(context, messages, cb, answerGate, injectedTools, hotLoaded, forceNoTools = true, taskId = taskId)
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
                val execCalls = ToolCallPairer.allowedSubset(toolCalls, toolCount, MAX_TOOL_CALLS)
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
                    val result = ToolExecutor.execute(context, name, arg, hotLoaded, silentMode, allowTools)
                    // 工具执行返回后立刻判定: 长耗时工具(sh_run/ssh_run)期间按了停止, 不再回填+继续下一个
                    if (cancelRequested) throw LocalEngine.CancelWithPartial("")
                    cb.onToolResult(name, result)
                    execResults.add(name to result)
                    toolSeqUsed.add(name)
                    // 上下文瘦身仅文本协议模式用; 原生模式的 schema 在 tools 字段, 此处仅兜底补全
                    val schemaHint = if (!toolsDegradedNow() && injectedTools.add(name)) "" else {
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
                        "(已发起工具调用: " + toolCalls.joinToString(", ") { it.first } + ")"))
                    for ((name, result) in execResults) {
                        val clean = if (name == "pdf_page" || name == "image_view") result.substringBefore(" FRAME:data:image/jpeg;base64,")
                        else if (name == "audio_read") result.substringBefore(" AUDIO:data:")
                        else result
                        messages.put(JSONObject().put("role", "user").put("content",
                            "[工具 $name 执行结果]\n" + capOut(wrapToolResult(name, clean))))
                    }
                } else {
                    messages.put(buildAssistantToolMessage(res, execCalls))
                    for ((i, er) in execResults.withIndex()) {
                        // 按 toolCalls 序号取对应 id: 并行同名工具各自独立, 防回填重复 tool_call_id
                        val toolCallId = res.idAt(i) ?: "call_${er.first}_$toolCount"
                        // video_frame 帧图剥离: tool 消息只回填文本摘要, 帧图由下方 user 消息注入(防 capOut 截断)
                        val clean = if (er.first == "pdf_page" || er.first == "image_view") er.second.substringBefore(" FRAME:data:image/jpeg;base64,")
                        else if (er.first == "audio_read") er.second.substringBefore(" AUDIO:data:")
                        else er.second
                        messages.put(JSONObject().put("role", "tool")
                            .put("tool_call_id", toolCallId)
                            .put("content", capOut(wrapToolResult(er.first, clean))))
                    }
                }
                // 无对应能力时不发字节, 改为注入能力边界提示(避免非视觉/非音频模型收到媒体占位符误判通道故障)
                val curPid = ApiConfig.providerId()
                val curModel = ApiConfig.model()
                val canSeeImage = ApiConfig.modelHasCap(curPid, curModel, ApiConfig.CAP_IMAGE)
                val canHearAudio = ApiConfig.modelHasCap(curPid, curModel, ApiConfig.CAP_AUDIO)
                for ((vName, vResult) in execResults) {
                    if ((vName == "pdf_page" || vName == "image_view") && vResult.contains(" FRAME:data:image/jpeg;base64,")) {
                        if (canSeeImage) {
                            val b64 = vResult.substringAfter(" FRAME:data:image/jpeg;base64,").trim()
                            val imgArr = JSONArray()
                                .put(JSONObject().put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                                .put(JSONObject().put("type", "text").put("text", "（以上为工具读取的画面图，请结合查看后继续）"))
                            messages.put(JSONObject().put("role", "user").put("content", imgArr))
                        } else {
                            messages.put(JSONObject().put("role", "user").put("content",
                                "（工具 $vName 读取的画面图未能注入：当前模型 $curModel 不支持图片输入。请告知用户：当前模型无法识图，如需查看图片请切换到支持图片输入的模型，或使用 file_export 导出图片查看。）"))
                        }
                    } else if (vName == "audio_read" && vResult.contains(" AUDIO:data:")) {
                        if (canHearAudio) {
                            // data uri 形如 data:{mime};base64,{b64}, format 从 mime 归一化
                            val dataUri = vResult.substringAfter(" AUDIO:data:").trim()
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
                                .put(JSONObject().put("type", "text").put("text", "（以上为工具读取的音频，请结合听取后继续）"))
                            messages.put(JSONObject().put("role", "user").put("content", audArr))
                        } else {
                            messages.put(JSONObject().put("role", "user").put("content",
                                "（工具 audio_read 读取的音频未能注入：当前模型 $curModel 不支持音频输入。请告知用户：当前模型无法听取音频，如需听取请切换到支持音频输入的模型，或使用 file_export 导出音频。）"))
                        }
                    }
                }
                // 若无有效输出且未达上限, 给模型一个继续指令
                val schemaBlock = if (schemaBlocks.isEmpty()) "" else "本工具参数说明:\n$schemaBlocks"
                // 视频直发只保留首轮: 后续工具轮次剥离 video_url(保留索引卡), 避免原视频被重复上传计费
                val stripped = stripVideoParts(messages)
                if (stripped > 0) android.util.Log.i("Nyral", "strip $stripped video_url part(s) after first round, follow-up via file_export")
                messages.put(JSONObject().put("role", "user").put("content",
                    schemaBlock +
                    "已执行上述工具调用并返回结果。请根据结果继续: 若还需调用工具请继续发起 tool_calls; 若已能回答用户直接输出最终答案。"))
                continue
            }
            if (res.restartWith != null) {
                // 答案行被拦截: 追加已输出(思考等) + 记忆参考引导, 重发让模型基于记忆重新作答
                memoryInjected = true
                val asstContent = capOut(res.accumulated.trimEnd()).ifBlank { "（已进入作答阶段）" }
                messages.put(JSONObject().put("role", "assistant").put("content", asstContent))
                messages.put(JSONObject().put("role", "user").put("content",
                    "你刚才正要作答。请核对以下可能与问题相关的记忆后再回答" +
                        "(如记忆与当前事实冲突, 以当前信息为准; 若确实无关可忽略):\n${res.restartWith}"))
                continue
            }
            if (toolCalls.isEmpty() && res.accumulated.isBlank() && !retriedEmpty) {
                // 空输出兜底(2026-12-09): 两种形态统一引导重试一次——
                // ① 调了工具却没结果; ② 推理模型只输出 reasoning_content 就正常收尾
                //    (无工具无正文, 此前直接 onDone("") 落库成"只有思考行没有正文")
                retriedEmpty = true
                val nudge = if (toolCount > 0)
                    "你刚才没有输出任何内容。请直接根据工具返回结果回答用户, 如仍需调用工具请继续发起 tool_calls。"
                else
                    "你刚才只输出了思考, 没有输出任何正文。请直接给出给用户看的回答, 不要只思考。"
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
        android.util.Log.w("Nyral", "no-tools fallback retry (attempt=${attempt})")
        continue
    } catch (e: LocalEngine.VideoDirectRejectedException) {
        // 模型会按索引卡指引调 file_export 导出后自行处理
        android.util.Log.w("Nyral", "video direct rejected, fallback to file_export (attempt=${attempt})")
        continue
    } catch (e: LocalEngine.RetryableException) {
        // 取消优先于自动重试: 取消引发的断线若被吞成重试, 会先污染 UI("[网络波动]")再空 onDone 丢整轮内容
        if (cancelRequested) {
            android.util.Log.i("Nyral", "chat cancelled during net-retry (skip retry)")
            cb.onDone(scrubXmlLeak(full.toString()))
            return
        }
        // 请求级断线: 自动重连一次, 全程无输出, 无需用户手动"继续"
        attempt++
        if (attempt >= MAX_NET_RETRY) {
            android.util.Log.e("Nyral", "chat network retry exhausted", e)
            PatternStore.record(context, patSig, toolSeqUsed.toList(), ok = false)
            InterruptMemo.record(context, "connect", full.length, "retry_exhausted")
            cb.onError(e.message ?: "网络连接中断，请检查网络后重试")
            return
        }
        android.util.Log.w("Nyral", "chat network interrupted, auto-retry #$attempt: ${e.message}")
        emitDelta(cb, "\n\n[网络波动，已自动重连一次]")
        // 指数退避: 1s/2s/4s, 给弱网恢复窗口
        sleepCancellable(1000L shl (attempt - 1))
        continue
    } catch (e: LocalEngine.StallTimeoutException) {
        // UI 据此在气泡尾部提示"上游超时未响应", 不再借用"用户停止输出"文案
        LogStore.w(LogStore.MAIN, "chat 收到超时 stage=${e.stage} partial=${e.partial.length}")
        val body = scrubXmlLeak(LocalEngine.CancelWithPartial.merge(full.toString(), e.partial))
        android.util.Log.w("Nyral", "上游超时收口 stage=${e.stage} partial=${e.partial.length} body=${body.length}")
        InterruptMemo.record(context, "stall", body.length, e.stage)
        cancelReason = LocalEngine.CancelReason.STALL_TIMEOUT
        cb.onDone(body)
        return
    } catch (e: LocalEngine.CancelWithPartial) {
        // 由 StreamUiBridge 落库并追加〔已中断〕标记(空内容时仍按"不落库"处理)
        val body = scrubXmlLeak(LocalEngine.CancelWithPartial.merge(full.toString(), e.partial))
        android.util.Log.i("Nyral", "cancel body hasLeak=" + body.contains("</tool_call>") + " partialHasLeak=" + e.partial.contains("</tool_call>"))
        android.util.Log.i("Nyral", "chat cancelled by user, keep partial len=${body.length}")
        cb.onDone(body)
        return
    } catch (e: Exception) {
        if (cancelRequested) {
            // 用户主动停止: 不视为错误; 方案B 带上已累计正文, 不再空 onDone 丢弃现场
            android.util.Log.i("Nyral", "chat cancelled by user, keep len=${full.length}")
            cb.onDone(scrubXmlLeak(full.toString()))
            return
        }
        android.util.Log.e("Nyral", "chat error", e)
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
        android.util.Log.i("Nyral", "SalvageOnCancel: $name len=${arg.length}")
        cb.onTool(name, arg)
        runCatching { ToolExecutor.execute(context, name, arg, hotLoaded, silentMode, allowTools) }
            .onSuccess {
                cb.onToolResult(name, it)
                LogStore.w(LogStore.MAIN, "已中断，补偿保存产物: $name")
            }
            .onFailure { android.util.Log.w("Nyral", "SalvageOnCancel fail: $name", it) }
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
