package io.github.aixtin.nyral.settings

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.blurBehind
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.R

/** 协议全文阅读弹窗：可滚动，滑到底部后"我已阅读并同意"才可点击 */
internal fun GuideActivity.showAgreementDialog(title: String, body: String, onAgree: () -> Unit, onRefuse: (() -> Unit)? = null) {
    val dlg = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)
    dlg.setCancelable(true)
    dlg.setCanceledOnTouchOutside(false)
    var agreed = false
    onRefuse?.let { dlg.setOnDismissListener { if (!agreed) it() } }
    val d = resources.displayMetrics.density
    fun dpf(v: Int) = (v * d).toInt()
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.rounded(Ui.SURFACE, 16, this@showAgreementDialog)
    }
    panel.addView(TextView(this).apply {
        text = title
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER
        setPadding(dpf(20), dpf(20), dpf(20), dpf(4))
    })
    panel.addView(TextView(this).apply {
        text = getString(R.string.guide_agreement_sub)
        textSize = 13f
        setTextColor(Ui.SUB)
        gravity = Gravity.CENTER
        setPadding(dpf(20), 0, dpf(20), dpf(12))
    })
    val sv = ScrollView(this).apply { isFillViewport = true }
    sv.addView(TextView(this).apply {
        textSize = 14f
        setTextColor(Ui.TEXT)
        setLineSpacing(dpf(3).toFloat(), 1f)
        text = body
        setPadding(dpf(20), dpf(2), dpf(20), dpf(14))
    })
    panel.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    var scrolledEnd = false
    val bottomRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dpf(16), dpf(6), dpf(16), dpf(18))
    }
    val cancelBtn = TextView(this).apply {
        text = getString(R.string.guide_dlg_cancel)
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        background = Ui.rounded(Ui.INPUT_BG, 18, this@showAgreementDialog)
        setPadding(dpf(6), dpf(13), dpf(6), dpf(13))
        setOnClickListener { dlg.dismiss() }
    }
    val agreeBtn = TextView(this).apply {
        text = getString(R.string.guide_dlg_read_go)
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(GuidePalette.onPrimary())
        background = Ui.rounded(GuidePalette.primary(), 18, this@showAgreementDialog)
        setPadding(dpf(6), dpf(13), dpf(6), dpf(13))
        isEnabled = false
        alpha = 0.5f
    }
    fun checkReady() {
        agreeBtn.isEnabled = scrolledEnd
        agreeBtn.alpha = if (scrolledEnd) 1f else 0.5f
    }
    sv.viewTreeObserver.addOnScrollChangedListener {
        val child = sv.getChildAt(0) ?: return@addOnScrollChangedListener
        if (!scrolledEnd && sv.scrollY + sv.height >= child.height - dpf(6)) {
            scrolledEnd = true
            agreeBtn.text = getString(R.string.guide_dlg_read)
            checkReady()
        }
    }
    agreeBtn.setOnClickListener {
        if (scrolledEnd) {
            agreed = true
            dlg.dismiss()
            onAgree()
        }
    }
    bottomRow.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
    bottomRow.addView(cancelBtn, LinearLayout.LayoutParams(dpf(104), ViewGroup.LayoutParams.WRAP_CONTENT))
    bottomRow.addView(Space(this), LinearLayout.LayoutParams(dpf(16), 1))
    bottomRow.addView(agreeBtn, LinearLayout.LayoutParams(dpf(156), ViewGroup.LayoutParams.WRAP_CONTENT))
    bottomRow.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f))
    panel.addView(bottomRow)
    dlg.setContentView(panel)
    dlg.window?.let { w ->
        val lp = w.attributes
        lp.width = (resources.displayMetrics.widthPixels * 0.9).toInt()
        lp.height = (resources.displayMetrics.heightPixels * 0.8).toInt()
        lp.gravity = Gravity.CENTER
        w.attributes = lp
        w.setBackgroundDrawable(ColorDrawable())
    }
    Ui.blurBehind(this, dlg)
    dlg.show()
}
