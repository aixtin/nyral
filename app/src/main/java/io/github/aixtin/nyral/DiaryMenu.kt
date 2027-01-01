package io.github.aixtin.nyral

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.blurBehind
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.DiaryWriter
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.clearAll
import io.github.aixtin.nyral.memory.clearDiaryTables
import io.github.aixtin.nyral.memory.deleteDiaryPage
import io.github.aixtin.nyral.memory.diaryPages
import io.github.aixtin.nyral.memory.fmtDate
import io.github.aixtin.nyral.memory.saveDiaryPageFinal

// 记忆日记: 数据加载/脚注/底部导航/目录/⋯菜单与编辑确认(自 DiaryActivity 纯重排拆出)

// ===== 数据 =====

internal fun DiaryActivity.totalPages(): Int = if (pages.isEmpty()) 1 else pages.size

internal fun DiaryActivity.reloadPages() {
    pageSnapshots.clear()
    precacheToken++
    pages.clear()
    since = ""
    try {
        val db = MemoryDb(this)
        for (p in db.diaryPages()) {
            if (since.isEmpty()) since = p.date
            if (p.prose.isNotEmpty()) pages.add(DiaryPg(p.date, "diary", p.title, p.prose, p.daylog, p.final))
            if (p.daylog.isNotEmpty()) pages.add(DiaryPg(p.date, "daylog", p.title, p.prose, p.daylog, p.final))
        }
    } catch (e: Exception) {
        LogStore.e(LogStore.MEM, "日记读取失败: ${e.message}")
    }
    val days = pages.map { it.date }.distinct().size
    val latest = pages.maxOfOrNull { it.date } ?: ""
    coverSince.text = when {
        since.isEmpty() -> "——"
        latest.isEmpty() || latest == since -> since.replace("-", ".")
        else -> since.replace("-", ".") + "  –  " + latest.replace("-", ".")
    }
    fun fmtCount(n: Int): String {
        // 计数单位跟界面语言走: 中文万/亿, 英文 K/M/B(小数点别被 locale 换成逗号)
        val zh = resources.configuration.locales[0].language.startsWith("zh")
        return if (zh) when {
            n >= 100_000_000 -> String.format("%.1f亿", n / 100_000_000.0)
            n >= 10_000 -> String.format("%.1f万", n / 10_000.0)
            else -> n.toString()
        } else when {
            n >= 1_000_000_000 -> String.format(java.util.Locale.US, "%.1fB", n / 1_000_000_000.0)
            n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
            n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1_000.0)
            else -> n.toString()
        }
    }
    coverStats.text = if (pages.isEmpty()) getString(R.string.diary_stats_none)
    else getString(R.string.diary_stats, fmtCount(days), fmtCount(pages.size))
    val quote = pages.lastOrNull { it.kind == "diary" && it.prose.isNotEmpty() }
        ?.prose?.firstOrNull { it.isNotBlank() }?.trim()
    coverQuote.text = if (quote.isNullOrEmpty()) getString(R.string.diary_cover_quote)
    else getString(R.string.diary_quote_wrap, quote.substringBefore("。").take(44))
    if (current >= 0) goToPage(current.coerceAtMost(totalPages() - 1))
    refreshBackfillHint()
}

/** 脚注那行字: 欠账超过一轮的量才出, 暂停状态一直出(继续的入口不能藏没了) */
internal fun DiaryActivity.refreshBackfillHint() {
    if (!backfillBarIsInit()) return
    val paused = BackgroundBackfill.isPaused()
    val backlog = DiaryWriter.backlogDays(this)
    if (!BackgroundBackfill.shouldShowHint(backlog, paused)) {
        backfillBar.visibility = View.GONE
        return
    }
    backfillText.text = when {
        paused && backlog > 0 -> getString(R.string.diary_backfill_paused, backlog)
        paused -> getString(R.string.diary_backfill_paused_none)
        else -> getString(
            R.string.diary_backfill_hint, backlog, BackgroundBackfill.DIARY_PER_ROUND
        )
    }
    backfillToggle.text = getString(
        if (paused) R.string.diary_backfill_resume else R.string.diary_backfill_pause
    )
    backfillBar.visibility = View.VISIBLE
}

internal fun DiaryActivity.updateNav(i: Int) {
    val total = totalPages()
    navDate.text = if (pages.isEmpty()) "" else fmtDate(pages[i].date).full
    navDots.removeAllViews()
    // 页点太多放不下: 只显示以当前页为中心的窗口
    val win = 15
    val from = (i - win / 2).coerceAtLeast(0)
    val to = (from + win).coerceAtMost(total)
    for (k in from until to) {
        navDots.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (k == i) Ui.PRIMARY else alpha(Ui.PRIMARY, 76))
            }
        }, LinearLayout.LayoutParams(dp(5), dp(5)).apply {
            setMargins(dp(3), 0, dp(3), 0)
        })
    }
    btnPrev.isEnabled = i > 0
    btnPrev.alpha = if (i > 0) 1f else 0.25f
    btnNext.isEnabled = i < total - 1
    btnNext.alpha = if (i < total - 1) 1f else 0.25f
}

// ===== 目录 =====

internal fun DiaryActivity.showToc() {
    if (pages.isEmpty()) return
    val (dlg, box) = Ui.dialog(this, getString(R.string.diary_toc), 0.65)
    val scroll = ScrollView(this)
    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    for (i in pages.indices) {
        val p = pages[i]
        val f = fmtDate(p.date)
        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(10), dp(12))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                dlg.dismiss()
                if (current < 0) openBook()
                goToPage(i)
            }
            addView(TextView(this@showToc).apply {
                text = String.format("%02d", i + 1)
                textSize = Ui.FS_SM
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.PRIMARY)
                layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(LinearLayout(this@showToc).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@showToc).apply {
                    text = p.title.ifEmpty { getString(if (p.kind == "diary") R.string.diary_kind_diary else R.string.diary_kind_summary) }
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
                    setTextColor(Ui.TEXT)
                })
                addView(TextView(this@showToc).apply {
                    text = "${f.md} · ${getString(if (p.kind == "diary") R.string.diary_kind_diary else R.string.diary_kind_summary_short)}"
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Ui.FS_CAP)
                    setTextColor(Ui.SUB)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
    }
    scroll.addView(list)
    box.addView(scroll, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    Ui.blurBehind(this, dlg)
    dlg.show()
}

// ===== ⋯ 菜单与确认(编辑本页属第三批, 本批只有撕页/清空) =====

internal fun DiaryActivity.coverMenu() {
    val (dlg, box) = Ui.dialog(this, getString(R.string.diary_cover_title, "Nyral"))
    box.addView(menuItem(getString(R.string.diary_clear), true) {
        dlg.dismiss()
        confirmClearAll()
    })
    Ui.blurBehind(this, dlg)
    dlg.show()
}

internal fun DiaryActivity.pageMenu(i: Int) {
    val p = pages.getOrNull(i) ?: return
    val f = fmtDate(p.date)
    val (dlg, box) = Ui.dialog(this, "No." + String.format("%02d", i + 1) + " " + f.md)
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(menuItem(getString(R.string.diary_delete_page), true) {
        dlg.dismiss()
        confirmDelete(i)
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(menuItem(getString(R.string.diary_edit_page), false) {
        dlg.dismiss()
        showEditor(i)
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(10)
    })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    Ui.blurBehind(this, dlg)
    dlg.show()
}

internal fun DiaryActivity.menuItem(label: String, danger: Boolean, onClick: () -> Unit): TextView =
    TextView(this).apply {
        text = label
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
        gravity = Gravity.CENTER
        setTextColor(if (danger) Ui.DANGER else Ui.TEXT)
        setPadding(dp(10), dp(14), dp(10), dp(14))
        isClickable = true
        Ui.press(this)
        setOnClickListener { onClick() }
    }

/** 弹窗底部并排按钮行: 取消 + 危险操作各占一半, 中间留 10dp 间距 */
internal fun DiaryActivity.buttonRow(box: LinearLayout, dlg: Dialog, dangerLabel: String, onDanger: () -> Unit) {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(Ui.dangerBtn(this, dangerLabel, onDanger),
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
        })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** 编辑本页: 标题 + 散文正文(空行分段), 概要时间线不动; 保存后定稿, 不再被自动重写 */
internal fun DiaryActivity.showEditor(i: Int) {
    val p = pages.getOrNull(i) ?: return
    val (dlg, box) = Ui.dialog(this, getString(R.string.diary_edit_title, String.format("%02d", i + 1)), 0.8)
    val titleInput = EditText(this).apply {
        hint = getString(R.string.diary_edit_hint_title)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
        setTextColor(Ui.TEXT)
        setText(p.title)
        background = Ui.rounded(Ui.INPUT_BG, 12, this@showEditor)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setSingleLine(true)
    }
    box.addView(titleInput)
    val proseInput = EditText(this).apply {
        hint = getString(R.string.diary_edit_hint_body)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
        setTextColor(Ui.TEXT)
        setLineSpacing(0f, 1.5f)
        setText(p.prose.joinToString("\n\n"))
        background = Ui.rounded(Ui.INPUT_BG, 12, this@showEditor)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        minLines = 6
    }
    box.addView(proseInput, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    })
    box.addView(Ui.dialogText(this, getString(R.string.diary_edit_note)))
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(Ui.primaryBtn(this, getString(R.string.menu_save)) {
        dlg.dismiss()
        val title = titleInput.text.toString().trim()
        val prose = proseInput.text.toString().split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
        val proseJson = JSONArray().apply { prose.forEach { put(it) } }.toString()
        val daylogJson = JSONArray().apply {
            p.daylog.forEach { l -> put(JSONObject().put("t", l.t).put("text", l.text)) }
        }.toString()
        try {
            MemoryDb(this).saveDiaryPageFinal(p.date, title, proseJson, daylogJson)
        } catch (e: Exception) {
            LogStore.e(LogStore.MEM, "日记编辑保存失败 ${p.date}: ${e.message}")
        }
        reloadPages()
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(10)
    })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    Ui.blurBehind(this, dlg)
    dlg.show()
}

internal fun DiaryActivity.confirmDelete(i: Int) {
    val p = pages.getOrNull(i) ?: return
    val f = fmtDate(p.date)
    val (dlg, box) = Ui.dialog(this, getString(R.string.diary_delete_page))
    box.addView(Ui.dialogText(this, getString(R.string.diary_delete_confirm, f.full.ifEmpty { p.date })))
    buttonRow(box, dlg, getString(R.string.diary_delete)) {
        dlg.dismiss()
        try {
            MemoryDb(this).deleteDiaryPage(p.date)
        } catch (e: Exception) {
            LogStore.e(LogStore.MEM, "日记删页失败 ${p.date}: ${e.message}")
        }
        reloadPages()
    }
    Ui.blurBehind(this, dlg)
    dlg.show()
}

internal fun DiaryActivity.confirmClearAll() {
    val (dlg, box) = Ui.dialog(this, getString(R.string.diary_clear))
    box.addView(Ui.dialogText(this, getString(R.string.diary_clear_confirm)))
    buttonRow(box, dlg, getString(R.string.diary_clear_all)) {
        dlg.dismiss()
        try {
            val db = MemoryDb(this)
            db.clearAll()
            db.clearDiaryTables()
        } catch (e: Exception) {
            LogStore.e(LogStore.MEM, "日记清空失败: ${e.message}")
        }
        closeBook()
        reloadPages()
    }
    Ui.blurBehind(this, dlg)
    dlg.show()
}
