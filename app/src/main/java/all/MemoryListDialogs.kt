package io.github.aixtin.nyral

import android.app.Dialog
import android.graphics.Color
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.launch

/** 记忆详情 / 编辑 / 删除弹窗（MemoryListActivity 扩展）。 */

// ---- 详情弹窗（自绘卡片风格）：全文 + 编辑 / 删除 ----

internal fun MemoryListActivity.showDetail(mem: MemoryDb.Mem) {
    // 三明治结构：标题固定、内容滚动、按钮固定底部，长内容与键盘都不影响按钮
    val (dlg, content, bottom) = Ui.dialogFixed(this, getString(R.string.memory_detail_title), 0.65)

    content.addView(TextView(this@showDetail).apply {
        text = mem.sessionTitle?.takeIf { it.isNotBlank() } ?: getString(R.string.memory_unnamed_session)
        textSize = 13f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(Ui.PRIMARY)
        setPadding(0, dp(12), 0, dp(2))
    })

    content.addView(TextView(this@showDetail).apply {
        text = mem.content
        textSize = 14f
        setTextColor(Ui.TEXT)
        setPadding(0, 0, 0, dp(10))
    })

    content.addView(TextView(this).apply {
        text = getString(R.string.memory_created, formatTs(mem.ts))
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(0, 0, 0, dp(12))
    })

    // 按钮行：编辑 | 删除 | 取消（固定底部）
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    row.addView(Ui.lightBtn(this, getString(R.string.memory_edit), {
        dlg.dismiss()
        showEdit(mem)
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(8)
        height = dp(42)
    })
    row.addView(Ui.dangerBtn(this, getString(R.string.memory_btn_delete), {
        dlg.dismiss()
        confirmDelete(mem)
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(8)
        height = dp(42)
    })
    bottom.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    bottom.addView(Ui.dialogCancelBtn(this, getString(R.string.settings_btn_close)) { dlg.dismiss() },
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    dlg.show()
}

// ---- 编辑弹窗 ----

internal fun MemoryListActivity.showEdit(mem: MemoryDb.Mem) {
    // 三明治结构：标题/保存按钮固定，输入区滚动；键盘弹出只压缩中间内容区
    val (dlg, content, bottom) = Ui.dialogFixed(this, getString(R.string.memory_edit_title), 0.65)
    content.addView(Ui.fieldLabel(this, getString(R.string.memory_field_content)))
    val input = Ui.input(this, getString(R.string.memory_hint_input))
    input.setText(mem.content)
    input.setTextColor(Ui.TEXT)
    content.addView(input)
    content.addView(Ui.hint(this, getString(R.string.memory_hint_revector)))

    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
    row.addView(Ui.primaryBtn(this, getString(R.string.settings_btn_save), {
        val text = input.text.toString().trim()
        if (text.isEmpty() || text == mem.content) {
            dlg.dismiss()
            return@primaryBtn
        }
        dlg.dismiss()
        saveEdit(mem.id, text)
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    bottom.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    })
    dlg.show()
}

internal fun MemoryListActivity.saveEdit(id: Long, newContent: String) {
    val pending = Dialog(this)
    pending.setCancelable(false)
    pending.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    pending.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
    val info = TextView(this).apply {
        text = getString(R.string.memory_computing)
        textSize = 14f
        setTextColor(Ui.TEXT)
        background = Ui.rounded(Ui.SURFACE, 14, this@saveEdit)
        setPadding(dp(20), dp(16), dp(20), dp(16))
    }
    pending.setContentView(info)
    Ui.blurBehind(this, pending)
    pending.show()

    Thread {
        try {
            val vec = embedder.embed(newContent)
            db.update(id, newContent, vec)
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            uiScope.launch {
                pending.dismiss()
                refresh()
            }
        }
    }.start()
}

// ---- 删除确认 ----

internal fun MemoryListActivity.confirmDelete(mem: MemoryDb.Mem) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.memory_delete_title))
    box.addView(Ui.dialogText(this, getString(R.string.memory_confirm_delete_one)))
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
    row.addView(Ui.dangerBtn(this, getString(R.string.memory_btn_delete), {
        db.delete(mem.id)
        MemoryKeeper.rebuildSummary()
        dlg.dismiss()
        refresh()
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    })
    dlg.show()
}


