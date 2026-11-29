package io.github.aixtin.nyral

import android.content.Intent
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** 知识库三级列表渲染：书 / 搜索 / 章节 / 条目（KnowledgeBaseActivity 扩展）。 */

// ===================== 书列表 =====================

internal fun KnowledgeBaseActivity.renderBooks() {
    if (query.isNotEmpty()) {
        renderSearch()
        return
    }
    val books = db.listBooks()
    if (books.isEmpty()) {
        container.addView(emptyHint(getString(R.string.kb_empty_books)))
        return
    }
    val card = Ui.card(this)
    books.forEachIndexed { i, b ->
        val chapters = db.chapterCount(b.id)
        val entries = db.entryCountOfBook(b.id)
        card.addView(rowCard(
            icon = b.title.ifEmpty { "书" }.first().toString(),
            title = b.title,
            sub = getString(R.string.kb_book_sub, chapters, entries, KnowledgeUi.rel(this, b.updatedTs)),
            onClick = {
                startActivity(Intent(this, KnowledgeBaseActivity::class.java)
                    .putExtra("mode", "chapter")
                    .putExtra("bookId", b.id))
            }
        ))
        if (i < books.size - 1) card.addView(Ui.divider(this))
    }
    container.addView(card)
}

/** 搜索结果: 跨书跨章, 直接点进条目; 二级信息用「《书》· 章」交代来源 */
internal fun KnowledgeBaseActivity.renderSearch() {
    val hits = db.searchEntries(query)
    if (hits.isEmpty()) {
        container.addView(emptyHint(getString(R.string.kb_search_empty)))
        return
    }
    container.addView(TextView(this).apply {
        text = getString(R.string.kb_search_count, hits.size)
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(dp(4), 0, 0, dp(8))
    })
    val card = Ui.card(this)
    hits.forEachIndexed { i, hit ->
        card.addView(rowCard(
            icon = hit.entry.title.ifEmpty { "条" }.first().toString(),
            title = hit.entry.title,
            sub = "《${hit.bookTitle}》· ${hit.chapterTitle}",
            meta = getString(R.string.kb_entry_meta_short, hit.entry.version, KnowledgeUi.rel(this, hit.entry.updatedTs)),
            onClick = {
                startActivity(Intent(this, KnowledgeEntryActivity::class.java)
                    .putExtra("entryId", hit.entry.id))
            }
        ))
        if (i < hits.size - 1) card.addView(Ui.divider(this))
    }
    container.addView(card)
}

// ===================== 章列表 =====================

internal fun KnowledgeBaseActivity.renderChapters() {
    val chapters = db.listChapters(bookId)
    if (chapters.isEmpty()) {
        container.addView(emptyHint(getString(R.string.kb_empty_chapters)))
        return
    }
    val card = Ui.card(this)
    chapters.forEachIndexed { i, c ->
        val entries = db.entryCount(c.id)
        val kw = keywordsText(c.keywords)
        card.addView(rowCard(
            icon = c.title.ifEmpty { "章" }.first().toString(),
            title = c.title,
            sub = if (kw.isEmpty()) getString(R.string.kb_n_entries, entries)
            else getString(R.string.kb_chapter_sub, entries, kw),
            onClick = {
                startActivity(Intent(this, KnowledgeBaseActivity::class.java)
                    .putExtra("mode", "entry")
                    .putExtra("bookId", bookId)
                    .putExtra("chapterId", c.id))
            }
        ))
        if (i < chapters.size - 1) card.addView(Ui.divider(this))
    }
    container.addView(card)
}

// ===================== 条目列表 =====================

internal fun KnowledgeBaseActivity.renderEntries() {
    val entries = db.listEntries(chapterId)
    if (entries.isEmpty()) {
        container.addView(emptyHint(getString(R.string.kb_empty_entries)))
        return
    }
    val card = Ui.card(this)
    entries.forEachIndexed { i, e ->
        card.addView(rowCard(
            icon = e.title.ifEmpty { "条" }.first().toString(),
            title = e.title,
            sub = summaryOf(e.content),
            meta = getString(R.string.kb_entry_meta_short, e.version, KnowledgeUi.rel(this, e.updatedTs)),
            onClick = {
                startActivity(Intent(this, KnowledgeEntryActivity::class.java)
                    .putExtra("entryId", e.id))
            }
        ))
        if (i < entries.size - 1) card.addView(Ui.divider(this))
    }
    container.addView(card)
}

// ===================== 通用行 =====================

internal fun KnowledgeBaseActivity.rowCard(
    icon: String,
    title: String,
    sub: String,
    meta: String? = null,
    onClick: () -> Unit
): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(12), dp(12))
        setOnClickListener { onClick() }
        Ui.press(this)
        addView(Ui.iconBadge(this@rowCard, icon, seed = title.hashCode()))
        addView(LinearLayout(this@rowCard).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(12), 0, dp(8), 0)
            addView(TextView(this@rowCard).apply {
                text = title
                textSize = 15f
                setTextColor(Ui.TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(this@rowCard).apply {
                text = sub
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(0, dp(3), 0, 0)
                maxLines = if (meta == null) 2 else 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (meta != null) {
                addView(TextView(this@rowCard).apply {
                    text = meta
                    textSize = 11f
                    setTextColor(Ui.SUB)
                    setPadding(0, dp(3), 0, 0)
                    maxLines = 1
                })
            }
        })
        addView(TextView(this@rowCard).apply {
            text = "›"
            textSize = 22f
            setTextColor(Ui.SUB)
        })
    }

internal fun KnowledgeBaseActivity.emptyHint(text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 13f
    setTextColor(Ui.SUB)
    gravity = Gravity.CENTER
    setPadding(dp(24), dp(40), dp(24), dp(40))
}

/** 关键词存的是逗号串, 展示时统一成「A · B」; 空串不留下孤零零的分隔符 */
internal fun KnowledgeBaseActivity.keywordsText(raw: String): String =
    raw.split(',', '，', ';', '；', ' ')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(" · ")

internal fun KnowledgeBaseActivity.summaryOf(md: String): String {
    val first = md.lineSequence().firstOrNull { it.trim().isNotEmpty() } ?: return ""
    val cleaned = first.trim()
        .replace(Regex("""[#>*`\-\[\]()|]"""), " ")
        .replace(Regex("\\s+"), " ")
    return cleaned.trim().take(60)
}


