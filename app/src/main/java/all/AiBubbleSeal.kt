package io.github.aixtin.nyral

/** 冻结当前正文段(一段确定不再追加): 思考/工具插入前调用; 无正文或已冻结时忽略 */
internal fun AiBubbleHolder.sealCurrentContent() {
    val b = activeContent ?: return
    if (b.done) return
    b.done = true
    activeContent = null
    // 第四批: 段式容器在屏, 封段只置 done——打字机追平后 stepBlock 自行走 segFinal;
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

/** 封段: 段式容器在屏时打字机自行终切; 未挂容器(异常兜底)现场建容器段式收尾 */
internal fun AiBubbleHolder.sealBlock(b: AiBubbleHolder.ContentBlock) {
    b.done = true
    activeContent = null
    if (!ModeConfig.chatPlainText() && b.text.isNotBlank()) {
        if (b.typeActive) return   // 打字机活跃: 追平后由 stepBlock 段式终切
        ensureSegContainer(b)?.let {
            segFinal(b)
            removeBodyDots()
        }
        return
    }
    sealContentPlaceholder(b)   // 纯文本模式: 占位保持时间线顺序
}

/** 新建正文段(独立气泡), 登记时间线 */
internal fun AiBubbleHolder.newContentBlock(): AiBubbleHolder.ContentBlock {
    val nb = AiBubbleHolder.ContentBlock()
    activeContent = nb
    contentBlocks.add(nb)
    timelineEvents.add(nb)
    return nb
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
