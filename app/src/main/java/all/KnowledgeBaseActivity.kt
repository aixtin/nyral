package io.github.aixtin.nyral

import io.github.aixtin.nyral.R

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.PopupWindow
import android.widget.TextView

/**
 * 知识库浏览页(阶段3, 2026-10-19):
 * 书列表 → 章节目录 → 条目列表 三级跳转, 单一 Activity 按 mode 复用。
 * 书列表页右上角 ⋯: 回收区 / 变更审计 入口。
 */
class KnowledgeBaseActivity : Activity() {

    internal lateinit var db: KnowledgeBaseDb
    internal lateinit var container: LinearLayout
    internal var moreBtn: TextView? = null
    internal var popup: PopupWindow? = null

    internal var mode = "book"
    internal var bookId = 0L
    internal var chapterId = 0L

    /** 书列表页的跨书搜索关键词(空=普通浏览) */
    internal var query = ""
    internal var searchEt: EditText? = null

    internal fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = KnowledgeBaseDb(this)
        mode = intent.getStringExtra("mode") ?: "book"
        bookId = intent.getLongExtra("bookId", 0L)
        chapterId = intent.getLongExtra("chapterId", 0L)
        Ui.statusBar(this)

        val title = when (mode) {
            "chapter" -> db.getBook(bookId)?.title ?: getString(R.string.kb_chapters)
            "entry" -> db.getChapter(chapterId)?.title ?: getString(R.string.kb_entries)
            else -> getString(R.string.kb_title)
        }
        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, title, right = if (mode == "book") ({ bar ->
            moreBtn = TextView(this@KnowledgeBaseActivity).apply {
                text = "⋯"
                textSize = 26f
                setTextColor(Ui.TEXT)
                setPadding(dp(12), dp(0), dp(6), dp(0))
                setOnClickListener { toggleMorePopup() }
                Ui.press(this)
            }
            bar.addView(moreBtn)
        }) else null))

        // 书列表页常驻搜索: 知识沉淀多了以后, 三级翻目录找不动, 直接跨书搜标题/正文/关键词
        if (mode == "book") {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(2))
            }
            val et = Ui.input(this, getString(R.string.kb_search_hint)).apply {
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val clear = TextView(this).apply {
                text = "×"
                textSize = 20f
                setTextColor(Ui.SUB)
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(2), dp(4))
                visibility = View.GONE
                setOnClickListener {
                    et.setText("")
                    hideKeyboard()
                }
                Ui.press(this)
            }
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim().orEmpty()
                    clear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                    refresh()
                }
            })
            et.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard()
                    true
                } else false
            }
            bar.addView(et)
            bar.addView(clear)
            root.addView(bar)
            searchEt = et
        }

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val kbScroll = ScrollView(this).apply { isFillViewport = true }
        kbScroll.addView(container, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(kbScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // 旋转/重建后恢复搜索词(此时 container 已就绪, 监听器触发刷新是安全的)
        val kept = savedInstanceState?.getString("kb_query").orEmpty()
        if (kept.isNotEmpty()) searchEt?.setText(kept)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (query.isNotEmpty()) outState.putString("kb_query", query)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!this::container.isInitialized) return
        container.removeAllViews()
        when (mode) {
            "chapter" -> renderChapters()
            "entry" -> renderEntries()
            else -> renderBooks()
        }
    }

    internal fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val token = (searchEt ?: window.decorView).windowToken
        imm.hideSoftInputFromWindow(token, 0)
        searchEt?.clearFocus()
    }

    override fun onDestroy() {
        super.onDestroy()
        dismissMorePopup()
    }
}
