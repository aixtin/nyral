package io.github.aixtin.nyral

import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast

/** 右上角下拉弹窗与多选删除（MemoryListActivity 扩展）。 */

// ===================== 右上角 ⋯ 下拉弹窗（仿主页 PopupWindow 样式） =====================

internal fun MemoryListActivity.toggleMorePopup() {
    if (popup?.isShowing == true) {
        dismissMorePopup()
        return
    }
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = Ui.rounded(Ui.SURFACE, 14, this@toggleMorePopup)
        elevation = dp(10).toFloat()
    }
    fun item(label: String, onClick: () -> Unit) {
        col.addView(TextView(this@toggleMorePopup).apply {
            text = label
            textSize = 14f
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setTextColor(Ui.TEXT)
            setOnClickListener {
                dismissMorePopup()
                onClick()
            }
        })
    }
    item(getString(R.string.memory_multi)) { enterMultiMode() }
    item(getString(R.string.memory_delete_all)) { confirmDeleteAll() }

    col.measure(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    popup = PopupWindow(col, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        elevation = dp(10).toFloat()
        isTouchable = true
        isOutsideTouchable = true
        setBackgroundDrawable(GradientDrawable())
        setTouchInterceptor { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) {
                val p = IntArray(2)
                moreBtn.getLocationOnScreen(p)
                val inBtn = e.rawX >= p[0] && e.rawX <= p[0] + moreBtn.width &&
                        e.rawY >= p[1] && e.rawY <= p[1] + moreBtn.height
                if (inBtn) {
                    dismissMorePopup()
                    return@setTouchInterceptor true
                }
                dismissMorePopup()
            }
            false
        }
    }
    // 与主页 token 面板同款修复：显式在按钮正下方展开（6dp 间距），
    // 不再因按钮上方空间不足被系统翻转而盖住触发按钮本身
    popup!!.showAsDropDown(moreBtn, 0, dp(6))
    // 无动画即开即显（非主页弹窗，不播果冻动画）
    col.scaleX = 1f
    col.scaleY = 1f
    col.alpha = 1f
}

internal fun MemoryListActivity.dismissMorePopup() {
    val p = popup ?: return
    if (popupClosing) return
    popupClosing = true
    val v = p.contentView
    v.animate().cancel()
    // 非主页弹窗：无收起动画，直接关闭
    p.dismiss()
    popup = null
    popupClosing = false
}

// ===================== 多选模式 =====================

internal fun MemoryListActivity.enterMultiMode() {
    multiMode = true
    selectedIds.clear()
    moreBtn.textSize = 17f
    moreBtn.typeface = android.graphics.Typeface.DEFAULT_BOLD
    moreBtn.setPadding(dp(12), dp(0), dp(6), dp(0))
    moreBtn.text = getString(R.string.dialog_cancel)
    moreBtn.setOnClickListener { exitMultiMode() }
    bottomBar.visibility = View.VISIBLE
    updateDelSelBtn()
    refresh()
}

internal fun MemoryListActivity.exitMultiMode() {
    multiMode = false
    selectedIds.clear()
    moreBtn.textSize = 26f
    moreBtn.typeface = android.graphics.Typeface.DEFAULT
    moreBtn.setPadding(dp(12), dp(0), dp(6), dp(0))
    moreBtn.text = "⋯"
    moreBtn.setOnClickListener { toggleMorePopup() }
    bottomBar.visibility = View.GONE
    refresh()
}

internal fun MemoryListActivity.updateDelSelBtn() {
    delSelBtn.text = getString(R.string.memory_del_selected, selectedIds.size)
}

internal fun MemoryListActivity.confirmDeleteSelected() {
    if (selectedIds.isEmpty()) {
        Toast.makeText(this, getString(R.string.memory_toast_select_first), Toast.LENGTH_SHORT).show()
        return
    }
    val (dlg, box) = Ui.dialog(this, getString(R.string.memory_dialog_del_selected))
    box.addView(Ui.dialogText(this, getString(R.string.memory_confirm_del_selected, selectedIds.size)))
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
    row.addView(Ui.dangerBtn(this, getString(R.string.memory_btn_delete), {
        db.deleteMany(selectedIds.toList())
        MemoryKeeper.rebuildSummary()
        dlg.dismiss()
        Toast.makeText(this, getString(R.string.memory_toast_deleted_selected, selectedIds.size), Toast.LENGTH_SHORT).show()
        exitMultiMode()
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    })
    dlg.show()
}

// ===================== 删除所有 =====================

internal fun MemoryListActivity.confirmDeleteAll() {
    val count = db.count()
    if (count == 0) {
        Toast.makeText(this, getString(R.string.memory_none), Toast.LENGTH_SHORT).show()
        return
    }
    val (dlg, box) = Ui.dialog(this, getString(R.string.memory_delete_all))
    box.addView(Ui.dialogText(this, getString(R.string.memory_confirm_delete_all, count)))
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    row.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
    row.addView(Ui.dangerBtn(this, getString(R.string.memory_btn_delete), {
        db.clearAll()
        dlg.dismiss()
        Toast.makeText(this, getString(R.string.memory_toast_deleted_all), Toast.LENGTH_SHORT).show()
        if (multiMode) exitMultiMode() else refresh()
    }), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    box.addView(row, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    })
    dlg.show()
}


