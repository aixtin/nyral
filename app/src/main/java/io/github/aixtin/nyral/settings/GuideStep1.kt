package io.github.aixtin.nyral.settings

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.R

// ===================== Step1：选择模型服务商（独立一屏 + 标题栏） =====================
internal fun GuideActivity.buildStep1(c: LinearLayout, bottom: LinearLayout) {
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_provider_title)
        textSize = 26f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        setPadding(0, dp(26), 0, dp(4))
    })
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_step_provider_sub)
        textSize = 15f
        setTextColor(Ui.SUB)
        setLineSpacing(dp(4).toFloat(), 1f)
        setPadding(0, dp(10), 0, dp(14))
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
        setPadding(dp(16), dp(14), dp(14), dp(14))
        background = Ui.rounded(Ui.SURFACE, 16, this@buildStep1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(14), 0, 0)
        }
        isClickable = true
        Ui.press(this)
        setOnClickListener { finishGuide() }
        addView(TextView(this@buildStep1).apply {
            text = getString(R.string.guide_more_provider)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
        })
        addView(Space(this@buildStep1), LinearLayout.LayoutParams(0, 1, 1f))
        addView(TextView(this@buildStep1).apply {
            text = getString(R.string.guide_more_provider_go)
            textSize = 22f
            setTextColor(Ui.SUB)
        })
    })

    val nextBtn = TextView(this).apply {
        text = getString(R.string.guide_next)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(GuidePalette.onPrimary())
        background = Ui.rounded(GuidePalette.primary(), 18, this@buildStep1)
        isClickable = true
        Ui.press(this)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))
        setOnClickListener {
            if (selectedProvider == null) {
                Toast.makeText(this@buildStep1, getString(R.string.guide_provider_pick_hint), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showStep(2)
        }
    }
    bottom.addView(nextBtn)
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_back)
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(14), 0, dp(2))
        isClickable = true
        Ui.press(this)
        setOnClickListener { showStep(0) }
    })
}

/**
 * 服务商卡（2026-12-01 二次改版）：白卡 16dp 圆角 + 右侧单选圆点。
 * 选中 = 主色描边 2dp + 圆点实心；未选 = 浅灰描边 1dp + 空圈。
 * 单选圆点视图挂在 card.tag 上，供 refreshProviderSel 刷新。
 */
internal fun GuideActivity.providerCard(p: ApiConfig.Provider): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
        background = GradientDrawable().apply {
            setColor(Ui.SURFACE)
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Ui.STROKE)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(14), 0, 0)
        }
        val row = LinearLayout(this@providerCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(this@providerCard).apply {
            orientation = LinearLayout.VERTICAL
        }
        val tvTitle = TextView(this@providerCard).apply {
            text = p.label
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
        }
        val tvSub = TextView(this@providerCard).apply {
            text = p.defaultBase
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, dp(4), 0, 0)
        }
        col.addView(tvTitle)
        col.addView(tvSub)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // 单选圆点：外圈 22dp，选中=主色底+白色内点，未选=描边空圈
        val radio = View(this@providerCard).apply {
            background = Ui.roundedBorder(Ui.STROKE, 12, 1, this@providerCard)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        }
        row.addView(radio)
        addView(row)
        tag = radio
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
        card.background = GradientDrawable().apply {
            setColor(Ui.SURFACE)
            cornerRadius = dp(20).toFloat()
            setStroke(dp(if (sel) 2 else 1), if (sel) GuidePalette.primary() else Ui.STROKE)
        }
        (card.tag as? View)?.background =
            if (sel) Ui.rounded(GuidePalette.primary(), 12, this@refreshProviderSel)
            else Ui.roundedBorder(Ui.STROKE, 12, 1, this@refreshProviderSel)
        providerTitleViews.getOrNull(i)?.setTextColor(Ui.TEXT)
        providerSubViews.getOrNull(i)?.setTextColor(Ui.SUB)
    }
}
