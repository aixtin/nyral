package io.github.aixtin.nyral

import android.content.Context
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.tools.connect

/**
 * 错误文案两层化(2026-11-08)。
 * 旧实现把引擎异常 message 直接上屏: 400/429 的 technical 报文、含 URL/JSON 的原始错误糊在错误卡上,
 * 使用者看不懂也不知道该做什么。这里只做"降维": 原始报文一律保留(折叠查看), 主文案给行动建议。
 * (2026-12-01 i18n: 文案移入 strings.xml, 中英双语)
 */
object ErrorText {

    /** 短文案阈值: 不超过该长度的纯文本错误原样展示 */
    private const val SHORT_TEXT_LIMIT = 40

    /** 详情阈值: 超过该长度才值得折叠展示原始报文 */
    private const val DETAIL_TEXT_LIMIT = 24

    /** 关键词 -> 人话。顺序即优先级, 先命中先返回 */
    private val RULES: List<Pair<List<String>, Int>> = listOf(
        listOf("api key", "unauthorized", "401") to R.string.err_bad_key,
        listOf("403", "forbidden") to R.string.err_forbidden,
        listOf("404", "not found") to R.string.err_not_found,
        listOf("429", "rate limit", "quota", "insufficient") to R.string.err_rate_limit,
        listOf("context length", "maximum context", "too many tokens", "context_length_exceeded") to R.string.err_context_len,
        listOf("超时", "timeout", "timed out") to R.string.err_timeout,
        listOf("unable to resolve host", "unknownhost", "connection refused",
            "failed to connect", "connect timed out") to R.string.err_cannot_connect,
        listOf("broken pipe", "connection reset", "unexpected end",
            "stream was closed", "网络连接中断") to R.string.err_disconnected,
        listOf("502", "503", "504", "550", "http 5") to R.string.err_5xx,
        listOf("500") to R.string.err_500,
        listOf("400") to R.string.err_400,
    )

    /** 已是面向使用者的引导文案, 原样保留 */
    private val PASS_THROUGH = listOf("未配置", "请先")

    /** 中断标记: 追加在半截正文末尾(与〔已中断〕同形, 但写明原因) */
    fun mark(ctx: Context, reason: String): String =
        if (exposeRaw(ctx, reason)) ctx.getString(R.string.err_interrupted, reason)
        else ctx.getString(R.string.err_interrupted_plain)

    /** 原始异常 -> 人话(能看懂 + 知道下一步做什么) */
    fun humanize(ctx: Context, raw: String): String {
        val m = raw.trim()
        val l = m.lowercase()
        val hit = RULES.firstOrNull { (keys, _) -> keys.any { l.contains(it) || m.contains(it) } }
        return when {
            m.isEmpty() -> ctx.getString(R.string.err_empty_hint)
            hit != null -> ctx.getString(hit.second)
            PASS_THROUGH.any { m.contains(it) } -> if (exposeRaw(ctx, m)) m else ctx.getString(R.string.err_generic_hint)
            isPlainShort(m) -> if (exposeRaw(ctx, m)) m else ctx.getString(R.string.err_generic_hint)
            else -> ctx.getString(R.string.err_generic_hint)
        }
    }

    /** 是否值得折叠展示原始报文(纯通用文案时不重复展示) */
    fun hasDetail(raw: String, human: String): Boolean {
        val m = detailText(raw, human)
        if (m.isEmpty()) return false
        return m.length > DETAIL_TEXT_LIMIT ||
            m.contains("http", ignoreCase = true) || m.contains("{") ||
            m.contains("error", ignoreCase = true)
    }

    /**
     * 详情去重+空兜底(2026-12-22): API 550 空响应体时原文只有「HTTP 550:」,
     * 旧实现主文案和详情重复展示同一句。规则: 与主文案相同的行删掉, 重复行只留一份,
     * 空响应体补一句人话, 不留空详情。
     */
    fun detailText(raw: String, human: String): String {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .filter { it != human.trim() }
        val joined = lines.joinToString("\n").trim()
        if (joined.isEmpty()) return ""
        // 只剩状态码、响应体为空: 补兜底, 不让使用者对着半截报文猜
        return if (Regex("""(?i)^http\s*\d{3}:?$""").matches(joined)) {
            joined + "（服务端没有返回内容）"
        } else joined
    }

    /** 英文界面不把中文异常原文糊上屏: 含 CJK 就退回通用文案(原始报文仍可展开) */
    private fun exposeRaw(ctx: Context, m: String): Boolean =
        isZh(ctx) || !hasCjk(m)

    private fun isZh(ctx: Context): Boolean =
        ctx.resources.configuration.locales[0].language == "zh"

    private fun hasCjk(s: String): Boolean = s.any { it.code in 0x4E00..0x9FFF }

    private fun isPlainShort(m: String): Boolean =
        m.length <= SHORT_TEXT_LIMIT && !m.contains("{") && !m.contains("http")
}
