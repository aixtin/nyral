package io.github.aixtin.nyral.settings

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.blurBehind
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.R

/**
 * 免责声明 / 隐私政策 全文常量 + 通用阅读弹窗。
 * 与仓库根目录 DISCLAIMER.md / PRIVACY.md 同口径。
 * 引导页用带"滑到底才可同意"的强制弹窗；设置-关于页用只读展示弹窗。
 */
object Agreements {

    /**
     * 协议版本, 隐私政策和免责声明共用这一个字段。免责声明从来没有自己的版本号,
     * 老使用者升级时也只弹过隐私政策; 这一版两份一起改, 升级弹窗就把两份拼成一份
     * 请他一次读完、一次同意, 不弹两次。以后哪份单独改, 同样升这个数。
     * v4: Termux 下载源与探速、RUN_COMMAND、root 全局视野、后台进程与一次性提醒,
     * 对账事件改为只报粗粒度结论(2026-12-21)。v3 补全作者服务器实收数据与联网去向
     * (2026-12-02); v2 新增友盟+SDK 披露(2026-12-01)。升版后老使用者需重新同意。
     */
    const val POLICY_VERSION = 4

    /** 升级重新同意用的合订本: 隐私政策在前、免责声明在后, 一次滚动、一次同意。 */
    fun upgradeText(ctx: Context): String =
        ctx.getString(R.string.guide_privacy) + "\n\n" + privacyText(ctx) +
            "\n\n———\n\n" + ctx.getString(R.string.guide_disclaimer) + "\n\n" + disclaimerText(ctx)

    /** 免责声明（与仓库 DISCLAIMER.md 同口径的 App 内简版，文案见 strings.xml） */
    fun disclaimerText(ctx: Context): String = ctx.getString(R.string.agr_disclaimer)

    /** 隐私政策（与仓库 PRIVACY.md 同口径的 App 内简版，文案见 strings.xml） */
    fun privacyText(ctx: Context): String = ctx.getString(R.string.agr_privacy)

    /**
     * 只读协议展示弹窗（设置-关于页入口使用）：不强制滑动，底部"知道了"关闭。
     */
    fun showReadonly(activity: Activity, title: String, body: String) {
        val dlg = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(false)
        val d = activity.resources.displayMetrics.density
        fun dpf(v: Int) = (v * d).toInt()
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, 16, activity)
        }
        panel.addView(TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(dpf(20), dpf(20), dpf(20), dpf(12))
        })
        val sv = ScrollView(activity).apply { isFillViewport = true }
        sv.addView(TextView(activity).apply {
            textSize = 14f
            setTextColor(Ui.TEXT)
            setLineSpacing(dpf(3).toFloat(), 1f)
            text = body
            setPadding(dpf(20), dpf(2), dpf(20), dpf(14))
        })
        panel.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val okBtn = TextView(activity).apply {
            text = activity.getString(R.string.agr_got_it)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = Ui.rounded(Ui.PRIMARY, 18, activity)
            setPadding(dpf(6), dpf(13), dpf(6), dpf(13))
            setOnClickListener { dlg.dismiss() }
        }
        val bottomRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dpf(16), dpf(6), dpf(16), dpf(18))
        }
        bottomRow.addView(okBtn, LinearLayout.LayoutParams(dpf(156), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(bottomRow)
        dlg.setContentView(panel)
        dlg.window?.let { w ->
            val lp = w.attributes
            lp.width = (activity.resources.displayMetrics.widthPixels * 0.9).toInt()
            lp.height = (activity.resources.displayMetrics.heightPixels * 0.8).toInt()
            lp.gravity = Gravity.CENTER
            w.attributes = lp
            w.setBackgroundDrawable(ColorDrawable())
        }
        Ui.blurBehind(activity, dlg)
        dlg.show()
    }
}
