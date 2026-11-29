package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

// ===================== Step1：选择模型服务商（独立一屏 + 标题栏） =====================
internal fun GuideActivity.buildStep1(c: LinearLayout, bottom: LinearLayout) {
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_provider_title)
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        setPadding(0, dp(8), 0, dp(4))
    })
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_provider_sub)
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(0, dp(6), 0, dp(6))
    })

    providerList.clear()
    providerCardViews.clear()
    providerTitleViews.clear()
    providerSubViews.clear()
    providerList.addAll(ApiConfig.providers().filter { it.isPreset })
    providerList.forEach { p ->
        c.addView(providerCard(p))
    }

    // 更多服务商入口：弹说明后跳过配置，直达完成与设置
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = Ui.rounded(Ui.SURFACE, 12, this@buildStep1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(8), 0, 0)
        }
        isClickable = true
        Ui.press(this)
        setOnClickListener {
            val (dlg, box) = Ui.dialog(this@buildStep1, getString(R.string.guide_more_provider_desc))
            box.addView(Ui.primaryBtn(this@buildStep1, getString(R.string.dialog_ok)) {
                dlg.dismiss()
                finishGuide()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
            box.addView(Ui.dialogCancelBtn(this@buildStep1, getString(R.string.dialog_cancel)) { dlg.dismiss() }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
            dlg.show()
        }
        addView(TextView(this@buildStep1).apply {
            text = getString(R.string.guide_more_provider)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.PRIMARY)
        })
        addView(Space(this@buildStep1), LinearLayout.LayoutParams(0, 1, 1f))
        addView(TextView(this@buildStep1).apply {
            text = "›"
            textSize = 18f
            setTextColor(Ui.SUB)
        })
    })

    bottom.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val prevBtn = Ui.lightBtn(this@buildStep1, getString(R.string.guide_back)) { showStep(0) }
        prevBtn.textSize = 15f
        prevBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        addView(prevBtn)
        addView(Space(this@buildStep1), LinearLayout.LayoutParams(dp(10), 1))
        val nextBtn = Ui.primaryBtn(this@buildStep1, getString(R.string.guide_next)) {
            if (selectedProvider == null) {
                Toast.makeText(this@buildStep1, getString(R.string.guide_provider_pick_hint), Toast.LENGTH_SHORT).show()
                return@primaryBtn
            }
            showStep(2)
        }
        nextBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        addView(nextBtn)
    })
}

internal fun GuideActivity.providerCard(p: ApiConfig.Provider): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = Ui.rounded(Ui.SURFACE, 12, this@providerCard)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(8), 0, 0)
        }
        val tvTitle = TextView(this@providerCard).apply {
            text = p.label
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
        }
        val tvSub = TextView(this@providerCard).apply {
            text = p.defaultBase
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, dp(4), 0, 0)
        }
        addView(tvTitle)
        addView(tvSub)
        isClickable = true
        Ui.press(this)
        setOnClickListener {
            selectedProvider = p
            refreshProviderSel()
        }
        providerCardViews.add(this)
        providerTitleViews.add(tvTitle)
        providerSubViews.add(tvSub)
    }

internal fun GuideActivity.refreshProviderSel() {
    providerCardViews.forEachIndexed { i, card ->
        val sel = providerList.getOrNull(i)?.id == selectedProvider?.id
        card.background = Ui.rounded(if (sel) Ui.PRIMARY else Ui.SURFACE, 12, this@refreshProviderSel)
        providerTitleViews.getOrNull(i)?.setTextColor(if (sel) 0xFFFFFFFF.toInt() else Ui.TEXT)
        providerSubViews.getOrNull(i)?.setTextColor(if (sel) 0xCCFFFFFF.toInt() else Ui.SUB)
    }
}
