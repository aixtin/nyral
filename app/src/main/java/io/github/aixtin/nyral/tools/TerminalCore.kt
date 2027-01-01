package io.github.aixtin.nyral.tools
import io.github.aixtin.nyral.memory.add

/**
 * 终端中枢核心(2026-12-24 方案落地第一步):
 * 26 个工具收敛成统一终端, 命令格式与真终端无异。
 * 本文件只管纯逻辑: 命令解析、说明书分层、报错三段式、双层日志、双终端锁。
 * 工具执行仍走 ToolExecutor, 本层把一行命令翻译成旧工具调用, 旧实现不动。
 */

/** 工具登记: 名字/一句话/说明书简版/全版/前置条件/危险等级 */
internal data class TermTool(
    val name: String,
    val summary: String,
    val helpShort: String,
    val helpFull: String,
)

/** 解析后的一条命令 */
internal data class TermCmd(
    val tool: String,
    val args: List<String>,
    val background: Boolean = false,
    val raw: String,
)

/** 三段式报错: 卡在哪 / 缺什么 / 下一步敲什么 */
internal fun termError(where: String, missing: String, next: String): String =
    "失败: $where\n缺: $missing\n下一步: $next"

/**
 * 一行命令解析: 工具名 参数 后台标记。
 * 分词按 shell 语义走 readTermToken(2026-12-26): 反斜杠转义认账, \" 不再把引号
 * 状态打乱、\$ 还原成字面 $; 空引号参数也保留。旧实现不认转义, 带 \" 的参数必被切碎。
 * script/content 这类正文不走这里, 走 TerminalRaw 原样通道。
 */
internal fun parseTermCmd(line: String): TermCmd? {
    val raw = line.trim()
    if (raw.isEmpty()) return null
    val parts = mutableListOf<String>()
    var pos = 0
    while (true) {
        val (tok, end) = readTermToken(raw, pos) ?: break
        parts.add(tok)
        pos = end
    }
    if (parts.isEmpty()) return null
    val bg = parts.last() == "&"
    val toks = if (bg) parts.dropLast(1) else parts
    if (toks.isEmpty()) return null
    return TermCmd(toks[0], toks.drop(1), bg, raw)
}

/** help 列表: 一行一个工具 */
internal fun termHelpList(tools: List<TermTool>): String =
    tools.joinToString("\n") { "${it.name}  ${it.summary}" } +
        "\n敲 工具名 --help 看说明书简版, --help full 看全版"

/** 说明书分层: 简版一屏, 全版按需 */
internal fun termHelp(tools: List<TermTool>, name: String, full: Boolean): String {
    val t = tools.firstOrNull { it.name == name }
        ?: return termError("没有这个工具: $name", "工具名写错了", "敲 help 列可用工具")
    return if (full) t.helpFull else t.helpShort + "\n(全版: $name --help full)"
}

/** 双层日志: 操作日志常驻, 底层日志环形缓冲只留最新 */
internal class TermLog(private val cap: Int = 200) {
    private val ops = ArrayDeque<String>()
    private val raw = ArrayDeque<String>()
    @Synchronized fun op(line: String) { ops.addLast(line); while (ops.size > cap) ops.removeFirst() }
    @Synchronized fun raw(line: String) { raw.addLast(line); while (raw.size > cap) raw.removeFirst() }
    @Synchronized fun opsTail(n: Int = 20): List<String> = ops.takeLast(n)
    @Synchronized fun rawTail(n: Int = 50): List<String> = raw.takeLast(n)
}

/** 双终端锁: 同一时间一双手, 另一方只读+停止键 */
internal class TermLock {
    enum class Holder { NONE, AI, USER }
    @Volatile var holder: Holder = Holder.NONE; private set
    @Synchronized fun acquire(who: Holder): Boolean {
        if (holder != Holder.NONE && holder != who) return false
        holder = who; return true
    }
    @Synchronized fun release(who: Holder) { if (holder == who) holder = Holder.NONE }
}
