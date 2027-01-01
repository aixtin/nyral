package io.github.aixtin.nyral.app

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.gate.SecurityUi
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
/** 门禁弹窗(PopupWindow, 对齐模型弹窗): 严格/自动/放行三档, 当前档位打勾, 选中即生效 */
internal fun MainActivity.showGateMenu(anchor: View) {
    if (gatePopup?.isShowing == true) {
        dismissGatePopup()
        return
    }
    val cur = SecurityConfig.dangerMode(this)
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(Ui.SP2), dp(Ui.SP1), dp(Ui.SP2), dp(Ui.SP1))
        background = rounded(dp(14), Ui.SURFACE)
        elevation = dp(10).toFloat()
    }
    col.addView(TextView(this).apply {
        text = getString(R.string.gate_title)
        textSize = 11f
        setTextColor(Ui.SUB)
        setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP1))
    })
    fun choose(mode: String) {
        dismissGatePopup()
        if (mode == SecurityConfig.dangerMode(this)) return
        if (mode == "off") {
            SecurityUi.confirmDisableGate(this, onConfirm = {
                SecurityConfig.setDangerMode(this, "off")
                SecurityConfig.audit(this, "security_mode", "off", "ui_user", "input_bar")
                refreshGateButtons()
            })
        } else {
            SecurityConfig.setDangerMode(this, mode)
            SecurityConfig.audit(this, "security_mode", mode, "ui_user", "input_bar")
            refreshGateButtons()
        }
    }
    val modes = listOf(
        "strict" to getString(R.string.gate_mode_strict) to getString(R.string.gate_mode_strict_desc),
        "auto" to getString(R.string.gate_mode_auto) to getString(R.string.gate_mode_auto_desc),
        "off" to getString(R.string.gate_mode_off) to getString(R.string.gate_mode_off_desc)
    )
    modes.forEach { (pair, desc) ->
        val (key, label) = pair
        val sel = key == cur
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3), dp(Ui.SP2))
            if (sel) background = rounded(dp(10), Ui.PRIMARY_LIGHT)
            Ui.press(this)
            setOnClickListener { choose(key) }
            addView(TextView(this@showGateMenu).apply {
                text = label
                textSize = 14f
                isAllCaps = false
                setTextColor(if (sel) Ui.PRIMARY else Ui.TEXT)
                if (sel) setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@showGateMenu).apply {
                text = if (sel) "✓" else ""
                textSize = 13f
                setTextColor(Ui.PRIMARY)
                setPadding(dp(Ui.SP2), 0, 0, 0)
            })
        })
        col.addView(TextView(this).apply {
            text = desc
            textSize = 11f
            setTextColor(Ui.SUB)
            setPadding(dp(Ui.SP3), 0, dp(Ui.SP3), dp(Ui.SP1))
        })
    }
    col.measure(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    val popW = col.measuredWidth
    val popH = col.measuredHeight
    // focusable=false: 不抢输入框焦点, 键盘保持弹出; 弹窗浮在键盘上方
    gatePopup = PopupWindow(col, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        elevation = dp(10).toFloat()
        isTouchable = true
        isOutsideTouchable = true
        setBackgroundDrawable(GradientDrawable()) // 透明背景+非null: 才能收到 ACTION_OUTSIDE
        setTouchInterceptor { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) {
                val p = IntArray(2)
                anchor.getLocationOnScreen(p)
                val inBtn = e.rawX >= p[0] && e.rawX <= p[0] + anchor.width &&
                        e.rawY >= p[1] && e.rawY <= p[1] + anchor.height
                if (inBtn) {
                    dismissGatePopup()
                    return@setTouchInterceptor true
                }
                dismissGatePopup()
            }
            false
        }
    }
    // 按钮贴右缘: 弹窗左缘对齐按钮右缘向左展开, 避免越过屏幕右边界
    gatePopup?.showAsDropDown(anchor, -(popW - anchor.width).coerceAtLeast(0), -(popH + anchor.height + dp(6)))
    // 果冻展开: 锚点=弹窗右下角, 向左上弹性弹出
    col.pivotX = 1f
    col.pivotY = col.height.toFloat()
    col.scaleX = 0.7f
    col.scaleY = 0.7f
    col.alpha = 0f
    col.post {
        col.pivotX = 1f
        col.pivotY = col.height.toFloat()
        col.animate()
            .scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(UiMotion.DURATION_JELLY_IN)
            .setInterpolator(UiMotion.jelly())
            .start()
    }
}

/** 门禁弹窗收起: 果冻缩小动画结束后再 dismiss, 与展开对称 */
internal fun MainActivity.dismissGatePopup() {
    val p = gatePopup ?: return
    if (gateClosing) return
    gateClosing = true
    val v = p.contentView
    v.animate().cancel()
    v.animate()
        .scaleX(UiMotion.JELLY_HIDE_SCALE).scaleY(UiMotion.JELLY_HIDE_SCALE).alpha(0f)
        .setDuration(UiMotion.DURATION_JELLY_OUT)
        .setInterpolator(UiMotion.easeOut())
        .withEndAction {
            gateClosing = false
            if (gatePopup === p) {
                p.dismiss()
                gatePopup = null
            }
        }
        .start()
}
