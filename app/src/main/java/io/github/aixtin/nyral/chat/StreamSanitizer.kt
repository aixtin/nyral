@file:Suppress("InvalidPackageDeclaration") // all/ 目录沿用 io.github.aixtin.nyral 包名，与同目录既有文件一致

package io.github.aixtin.nyral.chat
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.all
import io.github.aixtin.nyral.model.LocalEngine
import io.github.aixtin.nyral.model.isXmlLeakRow


/**
 * 流式正文唯一出口(2026-11-19, 根治批次 A)。
 *
 * 设计动机见 docs/Nyral_工具标签泄漏根治_改造清单.md：
 * 旧链路里泄漏拦截散落在 streamOnce 的十余处 `cb.onDelta`、四个 tail 收口分支、
 * 三套互不感知的缓冲(xmlBuf/xmlLeakBuf/dsmlBuf)与三套判据不一致的净化规则里，
 * 每遇到一种新的泄漏形态就得再补一处补丁 —— 规则有限、变体无限, 必然漏。
 *
 * 本类把"正文该不该上屏"收敛为一件事: **字符级状态机 + 滞后窗口**。
 *  - 所有 Content/Thinking/ToolCall/LeakDropped 只经 emit 出口, 别无第二条路
 *  - `<tool_` 这类半截前缀必须扣住 LAG_WINDOW 字符等后续 chunk 确认, 再决定放行还是吞掉
 *  - 代码围栏内同形文本原样保留(不误伤示例代码)
 *  - 断链/EOF 残余走 flushAbort/flushEof 统一裁决, 不再有"直接上屏"的后门
 *
 * 纯 Kotlin, 不依赖 android.*, 可被 JVM 单测与 fuzz 直接驱动(参照 StreamPipeline.kt 的做法)。
 */
sealed interface Delta {
    /** 可上屏正文 */
    data class Content(val text: String) : Delta

    /** 思考区增量(仅转发, 不做标签判定) */
    data class Thinking(val text: String) : Delta

    /** 从泄漏块里解析出的工具调用(只走结构化通道, 永不进正文) */
    data class ToolCall(val name: String, val args: String) : Delta

    /**
     * 泄漏块被吞掉(未上屏)。
     * @param retryable 整块看完了但解析不出调用 —— 上层若本轮无任何正文, 应重试而非给空气泡
     */
    data class LeakDropped(val reason: String, val raw: String, val retryable: Boolean) : Delta

    /** 流被截断导致块不完整, 无法判定: 建议整轮重试 */
    data class NeedRetry(val reason: String) : Delta
}

/**
 * 正交净化器。
 *
 * 用法:
 * ```
 * val s = StreamSanitizer { d -> when (d) { ... } }
 * s.feed(chunk)      // 反复喂
 * s.flushEof()       // 正常收尾
 * s.flushAbort()     // 断链收口
 * ```
 * 三个方法都幂等, 收尾后可继续 feed(续跑场景)。
 */
class StreamSanitizer(
    internal val emit: (Delta) -> Unit
) {
    /**
     * 批次 C(2026-11-19): 本轮实际下发的工具名集合(构造后设置)。
     * 旧实现靠 LocalEngine.isXmlLeakRow 的「白名单制」(不在正文标签里就吞) 兜未知壳,
     * 收敛到净化器后必须补上等价能力: 命中本轮工具名的标签(<web_search>{..}</web_search>)同样按壳吞。
     * 这里只认工具名, 不认"任意未知标签", 避免把正文里的自定义 HTML 吞掉。
     */
    var extraShell: Set<String> = emptySet()
        set(value) {
            field = value
            extraShellSet = value.mapTo(HashSet()) { it.lowercase() }
        }

    internal var extraShellSet: Set<String> = emptySet()


    companion object {
        /** 滞后窗口: 未判定的 '<' 前缀最多扣这么久, 超过即当正文放行 */
        const val LAG_WINDOW = 64

        /** 单个泄漏块上限, 超过强制结算(防模型吐垃圾把内存撑爆) */
        const val MAX_BLOCK = 8192

        /** 已知工具壳标签(出现即必须是"块", 不允许上屏) */
        internal val SHELL_TAGS = setOf(
            "tool_call", "tool_calls", "tool_name", "tool_use", "tool_result", "tool_detail",
            "function_call", "function_calls", "function", "invoke", "antml", "memory_search",
            "arg_key", "arg_value", "parameter", "parameters", "dsml", "tool"
        )

        /** 通用壳标签: 只是容器, 名字里没有工具信息 */
        internal val GENERIC_SHELL = setOf(
            "tool_call", "tool_calls", "tool_name", "tool_use", "tool_result", "tool_detail",
            "function_call", "function_calls", "function", "invoke", "antml",
            "arg_key", "arg_value", "parameter", "parameters", "dsml", "tool"
        )

        /** 正文里合法的 HTML 标签(与 LocalEngine.xmlBodyTags 同口径) */
        internal val BODY_TAGS = setOf(
            "br", "b", "i", "u", "s", "em", "strong", "code", "pre", "a", "img",
            "p", "ul", "ol", "li", "hr", "blockquote", "span", "div", "del", "sup", "sub",
            "small", "font", "details", "summary", "table", "thead", "tbody", "tr", "td", "th",
            "h1", "h2", "h3", "h4", "h5", "h6"
        )

        /**
         * 闭合壳标签: 命中即认为一个泄漏块自然结束。
         * 只收**容器型**标签 —— tool_name/arg_key/arg_value 是块内子标签, 拿它们当结束信号
         * 会把 `<tool_call><tool_name>x</tool_name>` 提前截断, 参数那半截被当成新块丢掉。
         */
        internal val CLOSE_SHELL_RE = Regex(
            "</\\s*(?:tool_call|tool_calls|tool_use|tool_result|tool_detail|function_call|function_calls|invoke|memory_search|tool)\\s*>",
            RegexOption.IGNORE_CASE
        )

        /** 块内所有开标签是否都有闭标签(用于判定"块完整") */
        internal val OPEN_TAG_RE = Regex("<([a-zA-Z][a-zA-Z0-9_:\\-]*)(?:\\s[^>]*)?>")
        internal val SELF_CLOSE_TAG_RE = Regex("<([a-zA-Z][a-zA-Z0-9_:\\-]*)(?:\\s[^>]*)?/>")

        /** <tool_name>x</tool_name> */
        internal val TOOL_NAME_TAG_RE = Regex(
            "<\\s*tool_name\\s*>(.*?)<\\s*/\\s*tool_name\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        /** <invoke name="x"> / <antml:invoke name="x"> */
        internal val INVOKE_NAME_RE = Regex(
            "<\\s*(?:antml:)?invoke\\b[^>]*\\bname\\s*=\\s*\"([^\"]+)\"",
            RegexOption.IGNORE_CASE
        )

        /** 方括号壳的闭合形态 */
        internal val BRACKET_CLOSE = listOf(
            "[/tool_call]", "[/tool_calls]", "[/invoke]", "[/tool_use]", "[/function_call]", "[/antml]"
        )

        /** 判定硬上限: 超过它就按正文放行, 防止孤立开括号卡住整条流 */
        internal const val LAG_HARD = 96

        internal val ARG_KEY_RE = Regex("<\\s*arg_key\\s*>(.*?)<\\s*/\\s*arg_key\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        internal val ARG_VALUE_RE = Regex("<\\s*arg_value\\s*>(.*?)<\\s*/\\s*arg_value\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        /**
         * Qwen/MiMo 系 XML 壳(2026-11-23): <function=tool_detail> / <function name="x"> / <function>x</function>
         * 真机实测 MiMo v2.6 在原生 tools 下仍按自家模板吐 `=` 直连属性语法; 旧解析器只认
         * <tool_name> 与 <invoke name="x">, 整块被判 unparsable 丢弃 -> 工具未执行, 使用者只看到空气泡。
         */
        internal val FUNC_EQ_NAME_RE = Regex("<\\s*(?:antml:)?function\\s*=\\s*\"?([A-Za-z_][\\w.\\-]*)\"?", RegexOption.IGNORE_CASE)
        internal val FUNC_ATTR_NAME_RE = Regex("<\\s*(?:antml:)?function\\b[^>]*\\bname\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        internal val FUNC_TAG_NAME_RE = Regex("<\\s*(?:antml:)?function\\s*>\\s*([A-Za-z_][\\w.\\-]*)\\s*<\\s*/\\s*(?:antml:)?function\\s*>", RegexOption.IGNORE_CASE)

        /** <parameter=name>v</parameter> / <parameter name="x">v</parameter> 两种直连写法 */
        internal val EQ_PARAM_RE = Regex("<\\s*parameter\\s*=\\s*([A-Za-z_][\\w\\-]*)\\s*>(.*?)<\\s*/\\s*parameter\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        internal val ATTR_PARAM_RE = Regex("<\\s*parameter\\b[^>]*\\bname\\s*=\\s*\"([^\"]+)\"[^>]*>(.*?)<\\s*/\\s*parameter\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        /** DSML <｜｜DSML｜｜ parameter name="x" ...>v</...> */
        internal val DSML_PARAM_RE = Regex(
            "<[^<>]*?parameter\\b[^>]*?\\bname\\s*=\\s*\"([^\"]+)\"[^>]*>(.*?)<\\s*/[^<>]*?parameter\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )

        /** 文本协议前缀(思考/答案/工具), 供上层在 feed 前剥离; 这里只提供判定 */
        fun isProtocolPrefix(line: String): Boolean {
            val t = line.trimStart()
            return t.startsWith("思考:") || t.startsWith("思考：") ||
                t.startsWith("答案:") || t.startsWith("答案：") ||
                t.startsWith("TOOL:") || t.startsWith("TOOL：")
        }

        /** 规则同源的纯文本净化: UI 兜底 / 落库 / 差值补写共用同一份实现 */
        fun scrubText(s: String): String {
            if (s.isEmpty() || !s.contains('<')) return s
            val out = ArrayList<Delta>(8)
            val sc = StreamSanitizer { out.add(it) }
            sc.feed(s)
            sc.flushEof()
            val sb = StringBuilder(s.length)
            for (d in out) {
                if (d is Delta.Content) sb.append(d.text)
            }
            // 不回退到原文: 整段都是泄漏块时正确结果就是空串, 回退等于把脏数据原样放回屏幕
            return sb.toString()
        }
    }

    // ================= 状态 =================
    /** 待处理输入 */
    internal val buf = StringBuilder()
    /** 本轮已确定可上屏的累积(减少 emit 次数) */
    internal val out = StringBuilder()
    /** 当前泄漏块内容 */
    internal val blockBuf = StringBuilder()
    /** 是否处于 ``` 围栏内 */
    internal var inFence = false
    /** 是否正在吞一个泄漏块 */
    internal var blockActive = false
    /** 吞块后紧跟的一个换行要一并吃掉(避免留下空行) */
    internal var suppressOneNewline = false
    /** 收尾是否已执行过(防止重复收口) */
    internal var closed = false

    // ================= 公开入口 =================

    fun feed(chunk: CharSequence) {
        if (chunk.isEmpty()) return
        closed = false
        buf.append(chunk)
        pump(final = false)
        // 流式增量放行(2026-11-30): pump 只把「已判定干净」的正文划入 out, 未判定前缀留在 buf。
        // 旧实现攒到 flushEof 才一次性 emit, 上游再细的分块也被并成单个大 delta —— UI 侧整段
        // 积压, 打字机收尾 600 字/秒糊出(真机"一眨眼就出来"根因)。每次 feed 后即放行干净段。
        flushOut()
    }

    /** 正常收尾: 滞后窗口剩余内容统一裁决; 半截块 → NeedRetry */
    fun flushEof() {
        if (closed) return
        pump(final = true)
        if (blockActive) finishBlock(forced = true)
        flushOut()
        closed = true
    }

    /**
     * 断链收口: 残余只判不吐。
     * 与 flushEof 的差别: 断链是网络问题不是模型格式问题, 半截块给 LeakDropped 而非 NeedRetry
     * (重试由上层续跑逻辑决定, 不在这里再叠一层)。
     */
    fun flushAbort() {
        if (closed) return
        pump(final = true)
        if (blockActive) finishBlock(forced = true, abort = true)
        flushOut()
        closed = true
    }

    /** 使用者取消：未换行尾部也只经净化器进入 Content，随后幂等收口。 */
    internal fun flushAbortTail(lineBuf: StringBuilder) {
        if (lineBuf.isNotEmpty()) {
            feed(lineBuf)
            lineBuf.setLength(0)
        }
        flushAbort()
    }

    // ================= 主循环 =================
















}