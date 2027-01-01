package io.github.aixtin.nyral.model


import org.json.JSONArray
internal fun LocalEngine.probeVerdict(
    elapsedTotalMs: Long,
    idleMs: Long,
    gotProgress: Boolean,
    firstContentMs: Long = FIRST_CONTENT_TIMEOUT_MS,
    stallMs: Long = STALL_TIMEOUT_MS,
    maxStreamMs: Long = MAX_STREAM_DURATION_MS
): LocalEngine.ProbeVerdict {
    if (elapsedTotalMs >= maxStreamMs) return LocalEngine.ProbeVerdict.TOTAL_DURATION_EXCEEDED
    val limit = if (gotProgress) stallMs else firstContentMs
    if (idleMs >= limit) {
        return if (gotProgress) LocalEngine.ProbeVerdict.NO_PROGRESS_TIMEOUT else LocalEngine.ProbeVerdict.FIRST_CONTENT_TIMEOUT
    }
    return LocalEngine.ProbeVerdict.OK
}

/** 恢复超时阈值为默认常量(调试口调过之后复位用) */
internal fun LocalEngine.resetTuning() {
    tuneFirstContentMs = FIRST_CONTENT_TIMEOUT_MS
    tuneStallMs = STALL_TIMEOUT_MS
    tuneMaxStreamMs = MAX_STREAM_DURATION_MS
    tuneWaitNoticeMs = WAIT_NOTICE_STEP_MS
}

/** 输出截断: 超过上限截断并追加提示, 防单条超长注入顶爆上下文窗口 */
internal fun LocalEngine.capOut(s: String): String =
    if (s.length > MAX_OUTPUT_CHARS) s.take(MAX_OUTPUT_CHARS) + "\n…[输出过长已截断]" else s

/** 工具结果失败判定(2026-10-10): 命中明确失败/拒绝前缀即视为未成功, 回填时显式告知模型 */
internal fun LocalEngine.looksLikeToolFailure(s: String): Boolean =
    s.startsWith("错误") || s.startsWith("失败") || s.startsWith("【安全确认】") ||
    s.startsWith("未知工具") || s.startsWith("参数格式错误") || s.startsWith("未找到") ||
    s.startsWith("请指定") || s.startsWith("已拦截") || s.startsWith("浏览器桥接未初始化") ||
    s.startsWith("未获取到有效站点信息")

/** 工具结果包装(2026-10-10): 失败结果追加显式失败声明, 防模型把失败当成功继续瞎编 */
internal fun LocalEngine.wrapToolResult(name: String, result: String): String =
    if (looksLikeToolFailure(result)) {
        "$result\n\n【注意】工具 $name 未成功执行, 结果不可用。不要假设它成功了, 请根据情况自行补救或向使用者如实说明。"
    } else result

/** 请求 messages 中是否含 video_url 内容块(视频直发降级判定用) */
internal fun LocalEngine.hasVideoPart(messages: JSONArray): Boolean {
    for (i in 0 until messages.length()) {
        val parts = messages.optJSONObject(i)?.optJSONArray("content") ?: continue
        for (j in 0 until parts.length()) {
            if (parts.optJSONObject(j)?.optString("type") == "video_url") return true
        }
    }
    return false
}

/** 请求 messages 中是否含 input_audio 内容块(音频直发降级判定用) */
internal fun LocalEngine.hasAudioPart(messages: JSONArray): Boolean {
    for (i in 0 until messages.length()) {
        val parts = messages.optJSONObject(i)?.optJSONArray("content") ?: continue
        for (j in 0 until parts.length()) {
            if (parts.optJSONObject(j)?.optString("type") == "input_audio") return true
        }
    }
    return false
}

/** 剥离 messages 中的 video_url 内容块(同条的文字索引卡保留): 防止工具循环多轮重复上传原视频 */
internal fun LocalEngine.stripVideoParts(messages: JSONArray): Int {
    var total = 0
    for (i in 0 until messages.length()) {
        val msg = messages.optJSONObject(i) ?: continue
        val parts = msg.optJSONArray("content") ?: continue
        val kept = JSONArray()
        var hit = 0
        for (j in 0 until parts.length()) {
            val p = parts.optJSONObject(j)
            if (p?.optString("type") == "video_url") { hit++; continue }
            if (p != null) {
                // video_frame 工具已整体切除(2026-11-29), 视频帧由 file_export 导出后自行处理
                if (p.optString("type") == "text") {
                    val t = p.optString("text")
                    if (t.contains(DIRECT_VIDEO_MARK)) {
                        val name = Regex("att://[^\\s|\"]+").find(t)?.value ?: ""
                        p.put("text", "[视频附件 $name | 已落私有附件库 $name | 原视频字节本轮已移除, 需看画面调 file_export(name=\"$name\", dstDir=\"./exports\") 导出后自行处理]")
                    }
                }
                kept.put(p)
            }
        }
        if (hit > 0) { msg.put("content", kept); total += hit }
    }
    return total
}
