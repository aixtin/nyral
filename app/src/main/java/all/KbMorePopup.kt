package io.github.aixtin.nyral

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/** 右上角 ⋯ 下拉弹窗（KnowledgeBaseActivity 扩展）。 */

// ===================== 右上角 ⋯ 弹窗 =====================

internal fun KnowledgeBaseActivity.toggleMorePopup() {
    if (popup?.isShowing == true) {
        dismissMorePopup()
        return
    }
    val btn = moreBtn ?: return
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
    item(getString(R.string.kb_trash)) {
        startActivity(Intent(this, KnowledgeTrashActivity::class.java))
    }
    item(getString(R.string.kb_audit)) {
        startActivity(Intent(this, KnowledgeAuditActivity::class.java))
    }

    col.measure(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    popup = PopupWindow(col, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        elevation = dp(10).toFloat()
        isTouchable = true
        isOutsideTouchable = true
        setBackgroundDrawable(android.graphics.drawable.GradientDrawable())
        setTouchInterceptor { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) {
                val p = IntArray(2)
                btn.getLocationOnScreen(p)
                val inBtn = e.rawX >= p[0] && e.rawX <= p[0] + btn.width &&
                        e.rawY >= p[1] && e.rawY <= p[1] + btn.height
                if (inBtn) {
                    dismissMorePopup()
                    return@setTouchInterceptor true
                }
                dismissMorePopup()
            }
            false
        }
    }
    // 与主页 token 面板/长期记忆页同款修复：显式在按钮正下方 6dp 展开，
    // 不再因按钮上方空间不足被系统翻转而盖住触发按钮本身
    popup!!.showAsDropDown(btn, 0, dp(6))
    col.scaleX = 1f
    col.scaleY = 1f
    col.alpha = 1f
}

internal fun KnowledgeBaseActivity.dismissMorePopup() {
    val p = popup ?: return
    popup = null
    p.dismiss()
}


