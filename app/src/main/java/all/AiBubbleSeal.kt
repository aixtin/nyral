package io.github.aixtin.nyral

/** 冻结当前正文段(一段确定不再追加): 思考/工具插入前调用; 无正文或已冻结时忽略 */
internal fun AiBubbleHolder.sealCurrentContent() {
    val b = activeContent ?: return
    if (b.done) return
    b.done = true
    activeContent = null
    // 静默分层(阶段4): 封段不再立即排版上屏——排版暂存(渲染压力分散), UI 保持三点占位;
    // 挂空占位保持时间线顺序(其后可能有思考/工具/新正文段)
    if (b.text.isNotBlank()) {
        sealContentPlaceholder(b)
        renderSilent(b)
    }
    // 空气泡修复(09-24): 全空白且无视图的段(懒建跳过的 preamble)直接丢弃,
    // 不进收尾/时间线, 防止空段持久化后历史重建再渲染出空气泡
    if (b.view == null && b.text.isBlank()) {
        contentBlocks.remove(b)
        timelineEvents.remove(b)
    }
}

/** 末尾是否处于未完成的表格行内(2026-10-18 表格不可拆, 10-18 加强):
 *  取【最后一个非空行】判断——表格行输出后常跟 \n 或模型在行间插入空行,
 *  只看末行会因空行/缩进误判而提前封段, 把表格拦腰截断。
 *  改为跳过尾部空行, 最近的非空行以 | 开头且含 >=2 竖线即视为表格行,
 *  延迟封段到表格输出完整(出现非表格内容)后再拆 */
internal fun AiBubbleHolder.inTableTail(buf: StringBuilder): Boolean {
    val s = buf.toString()
    var end = s.length
    while (end > 0 && (s[end - 1] == '\n' || s[end - 1] == '\r' || s[end - 1] == ' ')) end--
    if (end <= 0) return false
    var start = 0
    for (j in end - 1 downTo 0) {
        if (s[j] == '\n') { start = j + 1; break }
    }
    val line = s.substring(start, end).trim()
    if (!line.startsWith("|")) return false
    var pipes = 0
    for (c in line) if (c == '|') pipes++
    return pipes >= 2
}

/** 封段并挂占位/静默排版(超长分片与表格切段共用);
 *  流式渐显(2026-10-29): 封段即显现——排版产物直接原位 reveal, 不等收尾整屏突现 */
internal fun AiBubbleHolder.sealBlock(b: AiBubbleHolder.ContentBlock) {
    b.done = true
    activeContent = null
    cancelChunkIdle(b)
    // 块级增量模式: 剩余不足一块的部分直接切出上屏(无占位/无淡变), 容器已在屏;
    // D26: 打字机活跃的段由指针追平后自行终切, 不在此整段糊出
    if (!b.isTable && !ModeConfig.chatPlainText() && b.text.isNotBlank()) {
        if (b.typeActive) return
        emitChunks(b, final = true)
        if (b.chunked) return
    }
    // 表格段: 新渲染核心收尾(与历史恢复同视觉, TableSegmentView 横滑表格)
    if (b.isTable && !ModeConfig.chatPlainText() && b.segApplier == null && b.text.isNotBlank() &&
        !ModeConfig.stripChatProtocolPrefix(b.text.toString()).contains("\uD83D\uDCE6 产物")) {
        ensureSegContainer(b)?.let {
            segFinal(b)
            removeBodyDots()
            return
        }
    }
    sealContentPlaceholder(b)   // 未挂过视图的段挂占位保持时间线顺序(活段已有视图, 幂等跳过)
    renderSilent(b)             // 静默排版暂存
    revealContent(b)            // 封段即显现: 占位/raw 淡出, 成品淡入
}

/** 新建正文段(独立气泡), 登记时间线 */
internal fun AiBubbleHolder.newContentBlock(): AiBubbleHolder.ContentBlock {
    val nb = AiBubbleHolder.ContentBlock()
    activeContent = nb
    contentBlocks.add(nb)
    timelineEvents.add(nb)
    return nb
}

/** 单行是否为表格行: trim 后以 | 开头且含 >=2 个竖线 */
internal fun AiBubbleHolder.isTableLine(line: String): Boolean {
    val t = line.trim()
    if (!t.startsWith("|")) return false
    var pipes = 0
    for (c in t) if (c == '|') pipes++
    return pipes >= 2
}

/** 从末尾往前找最后一个表格块的字符区间 [start, end):
 *  表格行序列(| 开头且含 >=2 竖线), 允许块内空行与行前缩进; 跳过块尾空行;
 *  若块尾有换行则包含进区间, 保证表格段行边界完整(缺换行会与后续文本粘连成一行);
 *  找不到返回 null */
internal fun AiBubbleHolder.findLastTableBlock(s: String): IntRange? {
    val n = s.length
    var end = n
    while (end > 0 && (s[end - 1] == '\n' || s[end - 1] == '\r' || s[end - 1] == ' ')) end--
    if (end <= 0) return null
    var lineStart = 0
    for (j in end - 1 downTo 0) { if (s[j] == '\n') { lineStart = j + 1; break } }
    if (!isTableLine(s.substring(lineStart, end))) return null
    var blockStart = lineStart
    var cursor = lineStart - 1
    while (cursor > 0) {
        var ls = 0
        for (j in cursor - 1 downTo 0) { if (s[j] == '\n') { ls = j + 1; break } }
        val prev = s.substring(ls, cursor)
        if (prev.trim().isEmpty()) { cursor = ls - 1; continue }
        if (isTableLine(prev)) { blockStart = ls; cursor = ls - 1; continue }
        break
    }
    var endEx = end
    if (endEx < n && s[endEx] == '\n') endEx++
    return IntRange(blockStart, endEx)
}

/** 从末尾往前找最后一个表格行的末尾索引(表格结束位置); 找不到返回 -1 */
internal fun AiBubbleHolder.findLastTableLineEnd(s: String): Int {
    var i = s.length
    while (i > 0) {
        var ls = 0
        for (j in i - 1 downTo 0) { if (s[j] == '\n') { ls = j + 1; break } }
        val line = s.substring(ls, i)
        if (line.trim().isEmpty()) { i = ls - 1; continue }
        if (isTableLine(line)) return i
        i = ls - 1
    }
    return -1
}

/** 整行只有一个工具调用壳标签(不含属性/内容): UI 层最终兜底用 */

/** 剔除纯工具标签行; 保留原有换行结构, 未命中时原样返回(零拷贝) */
internal fun AiBubbleHolder.stripPureToolTagLines(text: String): String {
    if (text.isEmpty() || !text.contains('<')) return text
    if (!text.contains('\n')) return if (PURE_TOOL_TAG_LINE.matches(text)) "" else text
    val lines = text.split('\n')
    if (lines.none { PURE_TOOL_TAG_LINE.matches(it) }) return text
    return lines.filterNot { PURE_TOOL_TAG_LINE.matches(it) }.joinToString("\n")
}
