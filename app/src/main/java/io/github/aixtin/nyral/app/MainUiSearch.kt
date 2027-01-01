package io.github.aixtin.nyral.app

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.chat.snippet
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.searchChatMessages
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/** 搜索框宽度动画: 连点切换时取消上一轮, 防两轮同时写宽度 */
private var searchWidthAnim: ValueAnimator? = null
/** 收起动画中, 宽度缩到这个值以下才隐藏输入框(避免文字被挤压变形) */
private const val SEARCH_EDIT_HIDE_W_DP = 64
/** 点击放大镜 toggle: 折叠->展开, 展开->收起 */
internal fun MainActivity.toggleSearchBox() {
    if (searchExpanded) collapseSearchBox() else expandSearchBox()
}

/** 标题行右侧搜索框: 点击放大镜向左展开, 动画结束后聚焦并弹出键盘 */
internal fun MainActivity.expandSearchBox() {
    if (searchExpanded) {
        searchEdit.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
        return
    }
    searchExpanded = true
    // 展开同理(2026-12-11): 先不显示输入框, 宽度超过 64dp(padding 20 + 图标 28 + 余量)
    // 再显示, 避免首帧内容区只有 14dp 时压扁放大镜; 结束时再兜底显示一次。
    searchEdit.visibility = View.GONE
    searchWrap.background = rounded(dp(16), Ui.INPUT_BG)
    searchWrap.setPadding(dp(Ui.SP3), 0, dp(Ui.SP2), 0)
    val targetW = dp(130)
    searchWidthAnim?.cancel()
    searchWidthAnim = ValueAnimator.ofInt(searchCollapsedW, targetW).apply {
        duration = UiMotion.DURATION_SEARCH_IN
        interpolator = UiMotion.easeOut()
        addUpdateListener {
            val w = it.animatedValue as Int
            searchWrap.layoutParams = searchWrap.layoutParams.apply { width = w }
            searchWrap.requestLayout()
            if (w >= dp(SEARCH_EDIT_HIDE_W_DP) && searchEdit.visibility != View.VISIBLE) {
                searchEdit.visibility = View.VISIBLE
            }
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (!searchExpanded) return
                searchEdit.visibility = View.VISIBLE
                searchEdit.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
            }
        })
        start()
    }
}

/** 收起搜索框: 动画缩回纯放大镜, 清空输入并收起键盘 */
internal fun MainActivity.collapseSearchBox() {
    if (!searchExpanded) return
    searchExpanded = false
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(searchEdit.windowToken, 0)
    searchEdit.clearFocus()
    searchEdit.setText("")
    // 收起先行处理(2026-12-11): 先把输入框 GONE 并清掉左右 padding, 再启动宽度动画。
    // 之前 padding(SP3=12 + SP2=8, 共 20dp)要到动画结束才清, 宽度缩到 34dp 时内容区只剩
    // 14dp, 28dp 放大镜被 LinearLayout 压扁, 结束清 padding 后又弹回, 看起来像果冻挤压。
    // 先清后, 全程内容区 = 整个宽度, 放大镜 28dp 固定不被挤压, 宽度动画只收空白区。
    searchEdit.visibility = View.GONE
    searchWrap.setPadding(0, 0, 0, 0)
    searchWidthAnim?.cancel()
    searchWidthAnim = ValueAnimator.ofInt(searchWrap.width.coerceAtLeast(searchCollapsedW), searchCollapsedW).apply {
        duration = UiMotion.DURATION_SEARCH_OUT
        interpolator = UiMotion.searchOut()
        addUpdateListener {
            val w = it.animatedValue as Int
            searchWrap.layoutParams = searchWrap.layoutParams.apply { width = w }
            searchWrap.requestLayout()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) {
                if (searchExpanded) return
                searchEdit.visibility = View.GONE
                searchWrap.background = null
                searchWrap.setPadding(0, 0, 0, 0)
            }
        })
        start()
    }
}

/** 执行搜索: 收起搜索框并弹出两栏结果(左会话/右AI思考) */
internal fun MainActivity.performSearch(keyword: String) {
    val kw = keyword.trim()
    if (kw.isEmpty()) return
    collapseSearchBox()
    val hits = db.searchChatMessages(kw)
    // 零命中不再 Toast 打断(2026-10-29): 直接开结果弹窗, 两栏各自呈现"无命中"兜底
    showSearchResults(kw, hits)
}

/** 搜索结果弹窗: 左栏「会话」content 命中, 右栏「AI思考」thinking 命中, 关键词高亮 */
internal fun MainActivity.showSearchResults(kw: String, hits: List<MemoryDb.SearchHit>) {
    var sortBy = 0        // 0=相关性, 1=时间
    var asc = false       // false=倒序(默认), true=正序
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    d.setCanceledOnTouchOutside(true)
    val w = (resources.displayMetrics.widthPixels * 0.94).toInt()
    val maxH = (resources.displayMetrics.heightPixels * 0.78).toInt()
    lateinit var cols: LinearLayout

    // 排序: 相关性=score 降序为主+时间降序兜底; 时间=updatedAt; asc=true 时整体反转为正序
    fun sortHits(list: List<MemoryDb.SearchHit>): List<MemoryDb.SearchHit> {
        val sorted = if (sortBy == 1)
            list.sortedWith(compareByDescending<MemoryDb.SearchHit> { it.updatedAt })
        else
            list.sortedWith(compareByDescending<MemoryDb.SearchHit> { it.score }.thenByDescending { it.updatedAt })
        return if (asc) sorted.reversed() else sorted
    }

    fun rebuildCols() {
        val c = cols
        val contentHits = sortHits(hits.filter { it.matchedField == 0 })
        val thinkHits = sortHits(hits.filter { it.matchedField == 1 })
        c.removeAllViews()
        c.addView(buildSearchColumn(getString(R.string.mui_col_session), kw, contentHits, d),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        c.addView(View(this).apply {
            setBackgroundColor(Ui.DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                leftMargin = dp(Ui.SP3); rightMargin = dp(Ui.SP3)
            }
        })
        c.addView(buildSearchColumn(getString(R.string.mui_col_ai_think), kw, thinkHits, d),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP5), dp(Ui.SP4), dp(Ui.SP5), dp(Ui.SP4))
        background = rounded(dp(18), Ui.SURFACE)
    }
    // 标题行: 左=搜索词+命中总数, 右=排序切换(字段/方向)
    val titleRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    titleRow.addView(TextView(this).apply {
        text = getString(R.string.mui_search_hits, kw, hits.size)
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Ui.TEXT)
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    fun sortBtn(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTextColor(Ui.PRIMARY)
        setPadding(dp(Ui.SP3), dp(Ui.SP1), dp(Ui.SP3), dp(Ui.SP1))
        background = Ui.rounded(Ui.PRIMARY_LIGHT, dp(10), this@showSearchResults)
        Ui.press(this)
    }
    val fieldBtn = sortBtn(getString(R.string.mui_field_relevance))
    val dirBtn = sortBtn(getString(R.string.mui_sort_desc))
    fieldBtn.setOnClickListener {
        sortBy = if (sortBy == 1) 0 else 1
        fieldBtn.text = if (sortBy == 1) getString(R.string.mui_field_time) else getString(R.string.mui_field_relevance)
        rebuildCols()
    }
    dirBtn.setOnClickListener {
        asc = !asc
        dirBtn.text = if (asc) getString(R.string.mui_sort_asc) else getString(R.string.mui_sort_desc)
        rebuildCols()
    }
    titleRow.addView(fieldBtn, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(Ui.SP2) })
    titleRow.addView(dirBtn, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(Ui.SP2) })
    root.addView(titleRow)
    root.addView(View(this).apply {
        setBackgroundColor(Ui.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(Ui.SP3)
        }
    })
    // 两栏容器
    cols = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(Ui.SP3)
        }
    }
    rebuildCols()
    root.addView(cols)
    d.setContentView(root)
    d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    d.window?.setLayout(w, maxH)
    d.window?.setGravity(Gravity.CENTER)
    // 搜索结果弹窗: 与全局弹窗一致的淡入+微缩放入场
    Ui.fadeScaleShow(root)
    Ui.blurBehind(this, d)
    d.show()
}

/** 构建一栏搜索结果: 栏标题 + 命中列表(关键词高亮, 点击跳转定位) */
internal fun MainActivity.buildSearchColumn(
    label: String, kw: String, hits: List<MemoryDb.SearchHit>, d: Dialog
): LinearLayout {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    col.addView(TextView(this).apply {
        text = "$label (${hits.size})"
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(dp(2), 0, dp(2), dp(Ui.SP2))
    })
    if (hits.isEmpty()) {
        col.addView(TextView(this).apply {
            text = getString(R.string.mui_no_hits)
            textSize = 12f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(40), 0, 0)
        })
        return col
    }
    val sv = ScrollView(this).apply { isFillViewport = false }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    hits.forEach { hit ->
        val snippet = hit.matchedField.takeIf { it == 0 }?.let { hit.content } ?: hit.thinking
        val title = hit.title.ifBlank { getString(R.string.mui_unnamed_session) }
        val roleTag = if (hit.role == "user") getString(R.string.mui_role_user) else getString(R.string.mui_role_ai)
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
            isClickable = true
            background = rounded(dp(10), Ui.BG)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(Ui.SP2)
            }
            setOnClickListener {
                d.dismiss()
                openSession(hit.sessionId, hit.seq)
            }
        }
        item.addView(TextView(this).apply {
            text = "$roleTag · $title"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            maxLines = 1
        })
        item.addView(TextView(this).apply {
            setText(highlightKeyword(snippet, kw))
            textSize = 12f
            setTextColor(Ui.TEXT)
            maxLines = 3
            setPadding(0, dp(Ui.SP1), 0, 0)
        })
        list.addView(item)
    }
    sv.addView(list)
    col.addView(sv)
    return col
}
