package io.github.aixtin.nyral
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.countSessionMessages
import io.github.aixtin.nyral.memory.loadIndexPage
import io.github.aixtin.nyral.memory.loadSummary
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.stripDsml

// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
/** 记忆索引页(每次实时读库, 辅助AI后台可能已更新) + 短期最近 KEEP 条; 每条消息携带时间戳(如 user[23:05]: ...)让模型建立时间观念 */
internal fun MainActivity.buildHistory(): String {
    summary = db.loadSummary() ?: summary
    val sb = StringBuilder()
    // 首轮/无历史时也提供时间锚点, 让模型始终有时间观念
    sb.append("[当前时间]\n")
        .append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date()))
        .append("\n\n")
    // v14: 索引页取代 summary 全量注入 —— 只注入「#id 时间 状态 标题」, 细节靠 memory_search 按需取回。
    //      索引页尚未生成(刚升级/新装)时退回旧摘要, 避免长程记忆凭空消失。
    val idxPage = try { db.loadIndexPage(INDEX_PAGE_LIMIT) } catch (e: Exception) { emptyList() }
    if (idxPage.isNotEmpty()) {
        sb.append("[记忆索引]\n")
        for (row in idxPage) {
            sb.append("#").append(row.memId).append(" ")
                .append(MemoryDb.fmtTs(row.ts)).append(" ")
            val mark = indexStatusMark(row.status)
            if (mark.isNotEmpty()) sb.append(mark).append(" ")
            sb.append(row.title).append("\n")
        }
        sb.append("(以上为历史记忆索引, 需要具体细节时用 memory_search 检索对应主题)\n\n")
    } else {
        summary?.let { sb.append("[历史摘要]\n$it\n\n") }
    }
    val recent = recentWithinTokenBudget(messages, KEEP, keepTokens, MAX_MSG_HISTORY)
    val outsideCount = (sessionMessageTotal() - recent.size).coerceAtLeast(0)
    // seq 从 0 起连续编号, 故"窗口外"即 seq < outsideCount; 供 memory_search 灰区召回过滤
    outsideSeqLimit = outsideCount
    val boundaryNote = windowBoundaryNote(outsideCount)
    if (boundaryNote.isNotEmpty()) sb.append(boundaryNote).append("\n")
    sb.append(recent.joinToString("\n") { m ->
        // DSML 净化(2026-09-18): 剥除历史消息中的 DSML 泄漏块(含半截脏数据),
        // 防止其回流上下文引发模型模仿泄漏格式(恶性循环); 纯 DSML 消息以占位符保留角色时序
        val stripped = LocalEngine.stripDsml(m.content)
        val c = when {
            stripped.isEmpty() -> "(历史工具调用记录)"
            stripped.length > MAX_MSG_HISTORY -> stripped.take(MAX_MSG_HISTORY) + "\n…[该消息过长已截断]"
            else -> stripped
        }
        val t = MemoryDb.fmtTs(m.ts)
        // 模型盖章(2026-12-24): assistant 带作者模型名, 切换接力分清谁说的
        val who = if (m.role == "assistant" && m.model.isNotBlank()) "assistant·${m.model}" else m.role
        if (t.isEmpty()) "$who: $c" else "$who[$t]: $c"
    })
    // 注意: 不再原地截断 messages —— 否则 onStop 保存时会把被截断的列表写回数据库, 造成旧消息永久丢失。
    // 历史裁剪交给 buildHistory 的 takeLast 窗口即可, 完整历史始终保留在 messages/数据库里。
    return sb.toString()
}

/**
 * 按 token 预算从最新往回选历史消息(纯函数, 不修改传入的列表)。
 *
 * 估算口径与附件预算一致: token ≈ 字符数 / 3。单条正文先按 [maxChars] 截断再计入预算,
 * 与注入 buildHistory 的实际内容保持一致。双约束: 不超过 [keep] 条、累计不超 [tokenBudget]。
 */
internal fun recentWithinTokenBudget(
    messages: List<MemoryDb.SessionMsg>,
    keep: Int,
    tokenBudget: Int,
    maxChars: Int,
): List<MemoryDb.SessionMsg> {
    if (keep <= 0 || tokenBudget <= 0) return emptyList()
    val picked = ArrayList<MemoryDb.SessionMsg>()
    var used = 0
    var exhausted = false
    for (m in messages.asReversed()) {
        if (picked.size >= keep || exhausted) continue
        val chars = LocalEngine.stripDsml(m.content).take(maxChars).length
        val cost = maxOf(1, chars / 3)
        if (used + cost > tokenBudget) {
            exhausted = true
        } else {
            picked.add(m)
            used += cost
        }
    }
    return picked.asReversed()
}

/** 当前会话消息总数: 取库内真实计数; messages 只是内存窗口(≤MEM_WINDOW), 不能代表全量 */
private fun MainActivity.sessionMessageTotal(): Int {
    val sid = currentSessionId ?: 0L
    if (sid <= 0) return messages.size
    return try {
        db.countSessionMessages(sid)
    } catch (e: Exception) {
        messages.size
    }
}

/** 窗口边界提示: 确有消息被挤出时才输出, N 由调用方按真实数量计算 */
internal fun windowBoundaryNote(outsideCount: Int): String =
    if (outsideCount > 0) "[本会话更早的 $outsideCount 条消息已移到窗口外, 需要细节时用 memory_search 检索]" else ""

/** 索引页状态标记: 0 未分类(不标) / 1 进行中 / 2 待办 / 3 已完成 / 4 已废弃 */
internal fun MainActivity.indexStatusMark(status: Int): String = when (status) {
    1 -> "[进行中]"
    2 -> "[待办]"
    3 -> "[已完成]"
    4 -> "[已废弃]"
    else -> ""
}
