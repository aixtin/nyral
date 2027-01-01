package io.github.aixtin.nyral.update

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.chat.InlineCodeSpan
import io.github.aixtin.nyral.debug.versionCode
import io.github.aixtin.nyral.memory.update

/** 更新日志轻量 Markdown 渲染（UpdateActivity 扩展）。 */

/** Release 正文常以「v2.9.31」自带头行，与卡片标题重复，渲染前剥掉 */
internal fun UpdateActivity.cleanBody(r: UpdateChecker.Release): String {
    val lines = r.body.replace("\r\n", "\n").replace("\r", "\n")
        .split("\n").toMutableList()
    while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
    if (lines.isEmpty()) return r.body
    val head = lines.first().trim()
        .trimStart('#').trim()
        .removeSurrounding("**").trim()
        .lowercase()
        // fix(2026-11-16): "## v2.9.24（versionCode 137）" 这类带括注的头行剥不干净, 会让标题重复一遍
        .substringBefore('（').substringBefore('(').trim()
        .removePrefix("v")
    val keys = listOf(r.name, r.tag).map {
        it.trim().removeSurrounding("**").lowercase().removePrefix("v")
    }.filter { it.isNotEmpty() && !it.contains(" ") }
    if (head in keys) {
        lines.removeAt(0)
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
    }
    return lines.joinToString("\n")
}

/** "2026-11-10T12:00:00Z" -> "2026-11-10"（按本机时区，避免东八区凌晨把发布日期显示成前一天） */
internal fun UpdateActivity.shortDate(s: String): String {
    // fix(2026-11-16): 原来直接截前 10 字符 = UTC 日期; 解析失败时仍退回截断
    return runCatching {
        // fix(2026-11-16): LocalDate.ofInstant 是 Java 9+ API, API<33 上无 desugar 会抛
        // NoSuchMethodError(runCatching 兜住后静默退化成截断字符串)。改用 Instant.atZone
        java.time.Instant.parse(s).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
    }.getOrElse { if (s.length >= 10) s.substring(0, 10) else s }
}

// ============================ 轻量 Markdown ============================

private val inlineRe = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)\\]\\(([^)\\s]+)\\)")

internal fun UpdateActivity.markdown(src: String): CharSequence {
    val sb = SpannableStringBuilder()
    val lines = src.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    var first = true
    for (raw in lines) {
        val line = raw.trimEnd()
        if (line.isBlank()) {
            if (!first && (sb.isEmpty() || sb[sb.length - 1] != '\n')) sb.append("\n")
            continue
        }
        if (!first && (sb.isEmpty() || sb[sb.length - 1] != '\n')) sb.append("\n")

        val headingMatch = Regex("^#{1,6}\\s+").find(line)
        val bullet = line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")
        val quote = line.startsWith("> ")

        when {
            headingMatch != null -> {
                val content = line.substring(headingMatch.range.last + 1)
                val s = sb.length
                appendInline(sb, content)
                sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(1.06f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            bullet -> {
                sb.append("\u00B7 ")
                appendInline(sb, line.substring(2).trim())
            }
            quote -> {
                val s = sb.length
                appendInline(sb, line.substring(2).trim())
                sb.setSpan(ForegroundColorSpan(Ui.SUB), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            else -> appendInline(sb, line)
        }
        first = false
    }
    return sb
}

private fun UpdateActivity.appendInline(out: SpannableStringBuilder, text: String) {
    var last = 0
    for (m in inlineRe.findAll(text)) {
        if (m.range.first > last) out.append(text.substring(last, m.range.first))
        val g = m.groupValues
        if (g[1].isNotEmpty()) {
            val s = out.length
            out.append(g[1])
            out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else if (g[2].isNotEmpty()) {
            val s = out.length
            out.append(g[2])
            // 行内代码灰字等宽无底色(2026-12-23), 与聊天全线同口径
            out.setSpan(InlineCodeSpan(Ui.SUB), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val s = out.length
            out.append(g[3])
            out.setSpan(urlSpan(g[4]), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        last = m.range.last + 1
    }
    if (last < text.length) out.append(text.substring(last))
}

private fun UpdateActivity.urlSpan(url: String): ClickableSpan = object : ClickableSpan() {
    override fun onClick(widget: View) { openUrl(url) }
    override fun updateDrawState(ds: TextPaint) {
        ds.color = Ui.PRIMARY
        ds.isUnderlineText = false
    }
}
