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

// ===================== Step0：亮点 + 模式双卡 + 协议 =====================
internal fun GuideActivity.buildStep0(c: LinearLayout, bottom: LinearLayout) {
    // 顶部品牌区：图标 + 品牌名 + 标语，整体居中（顶部留白收紧，矮屏免滚动）
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(16), 0, 0)
        }
        addView(ImageView(this@buildStep0).apply {
            setImageResource(R.mipmap.ic_launcher)
            background = Ui.rounded(Ui.SURFACE, 24, this@buildStep0)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(88))
        })
        addView(TextView(this@buildStep0).apply {
            text = getString(R.string.guide_app_name)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        })
        addView(TextView(this@buildStep0).apply {
            text = getString(R.string.guide_slogan)
            textSize = 13f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
    })


    // 模式双卡横排：聊天 / Agent —— 这是引导流程里唯一的选择入口, 点卡片即选中
    val modeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(40)
        }
    }
    fun fillModeRow() {
        modeRow.removeAllViews()
        modeRow.addView(modeCard(
            R.drawable.ic_guide_chat,
            getString(R.string.guide_mode_chat_t),
            getString(R.string.guide_mode_chat_d),
            listOf(
                Triple(R.drawable.ic_guide_chat, getString(R.string.guide_f1_t), getString(R.string.guide_point_chat_d)),
                Triple(R.drawable.ic_guide_folder, getString(R.string.guide_f3_t), getString(R.string.guide_point_file_d))
            ),
            checked = ModeConfig.chatMode(),
            onPick = { ModeConfig.setChatMode(true); fillModeRow() }
        ))
        modeRow.addView(Space(this@buildStep0), LinearLayout.LayoutParams(dp(10), 1))
        modeRow.addView(modeCard(
            R.drawable.ic_guide_tool,
            getString(R.string.guide_mode_agent_t),
            getString(R.string.guide_mode_agent_d),
            listOf(
                Triple(R.drawable.ic_guide_tool, getString(R.string.guide_f2_t), getString(R.string.guide_f2_d)),
                Triple(R.drawable.ic_guide_server, getString(R.string.guide_f4_t), getString(R.string.guide_f4_d))
            ),
            checked = !ModeConfig.chatMode(),
            onPick = { ModeConfig.setChatMode(false); fillModeRow() }
        ))
    }
    fillModeRow()
    c.addView(modeRow)
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_mode_pick_tip)
        textSize = 11f
        setTextColor(Ui.SUB)
        setPadding(dp(4), dp(8), dp(4), 0)
    })

    // ===== 协议勾选栏：方形勾选框 + 同意文字 + 品牌色链接 =====
    var agreed = prefs().getBoolean("privacy_accepted", false)
    var disclaimerRead = prefs().getBoolean("disclaimer_read", false)
    var privacyRead = prefs().getBoolean("privacy_read", false)
    val boxChecked = booleanArrayOf(agreed)
    var dLink: TextView? = null
    var pLink: TextView? = null
    var cb: ImageView? = null
    fun refreshLinks() {
        dLink?.setTextColor(Ui.PRIMARY)
        pLink?.setTextColor(Ui.PRIMARY)
    }
    fun refreshBox() {
        val v = cb ?: return
        if (boxChecked[0]) {
            v.setImageDrawable(Ui.lucideBadgeCheck(this@buildStep0, Color.WHITE, 12))
            v.background = Ui.rounded(0xFF0B93F6.toInt(), 6, this@buildStep0)
        } else {
            v.setImageDrawable(null)
            v.background = Ui.roundedBorder(0xFFD9D9DE.toInt(), 6, 1, this@buildStep0)
        }
    }
    cb = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(3), dp(3), dp(3), dp(3))
        isClickable = true
        setOnClickListener {
            boxChecked[0] = !boxChecked[0]
            if (boxChecked[0]) {
                if (!disclaimerRead && !privacyRead) {
                    agreed = true
                    disclaimerRead = true
                    privacyRead = true
                    prefs().edit()
                        .putBoolean("disclaimer_read", true)
                        .putBoolean("privacy_read", true)
                        .apply()
                } else if (!(disclaimerRead && privacyRead)) {
                    val unread = if (!disclaimerRead) getString(R.string.guide_disclaimer) else getString(R.string.guide_privacy)
                    Toast.makeText(this@buildStep0, getString(R.string.guide_agree_unread, unread), Toast.LENGTH_SHORT).show()
                    boxChecked[0] = false
                    agreed = false
                } else {
                    agreed = true
                }
            } else {
                agreed = false
            }
            refreshBox()
        }
    }
    refreshBox()
    val agreeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(24), 0, 0)
        }
    }
    agreeRow.addView(cb, LinearLayout.LayoutParams(dp(22), dp(22)))
    agreeRow.addView(TextView(this).apply {
        text = getString(R.string.guide_agree_pre)
        textSize = 13f
        setTextColor(Ui.SUB)
        setPadding(dp(8), 0, 0, 0)
    })
    fun markRead(isDisclaimer: Boolean) {
        if (isDisclaimer) {
            disclaimerRead = true
            prefs().edit().putBoolean("disclaimer_read", true).apply()
        } else {
            privacyRead = true
            prefs().edit().putBoolean("privacy_read", true).apply()
        }
        refreshLinks()
        if (disclaimerRead && privacyRead) {
            boxChecked[0] = true
            agreed = true
            refreshBox()
        }
    }
    fun link(tag: String, isDisclaimer: Boolean, open: () -> Unit) = TextView(this).apply {
        text = tag
        textSize = 13f
        setTextColor(Ui.PRIMARY)
        setPadding(dp(8), 0, 0, 0)
        isClickable = true
        setOnClickListener { open() }
    }.also {
        if (isDisclaimer) dLink = it else pLink = it
        agreeRow.addView(it)
    }
    dLink = link(getString(R.string.guide_disclaimer), true) {
        showAgreementDialog(getString(R.string.guide_disclaimer), Agreements.disclaimerText(this), onAgree = { markRead(true) })
    }
    pLink = link(getString(R.string.guide_privacy), false) {
        showAgreementDialog(getString(R.string.guide_privacy), Agreements.privacyText(this), onAgree = { markRead(false) })
    }
    refreshLinks()
    c.addView(agreeRow)

    // 主按钮：开始授权（深色通栏圆角大按钮）
    val startBtn = TextView(this).apply {
        text = getString(R.string.guide_start)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        isClickable = true
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = Ui.rounded(0xFF1A1A1A.toInt(), 16, this@buildStep0)
        Ui.press(this)
        setOnClickListener {
            if (!boxChecked[0]) {
                Toast.makeText(this@buildStep0, getString(R.string.guide_agree_hint), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs().edit()
                .putBoolean("privacy_accepted", true)
                .putInt("policy_version", Agreements.POLICY_VERSION)
                .apply()
            (application as NyralApp).initUmengAfterConsent()
            showStep(1)
        }
    }
    startBtn.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
    bottom.addView(startBtn)

    // 次按钮：稍后再说（跳过配置与授权，之后可在 设置 中补齐）
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_later)
        textSize = 14f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(12), 0, 0)
        Ui.press(this)
        setOnClickListener {
            if (!boxChecked[0]) {
                Toast.makeText(this@buildStep0, getString(R.string.guide_agree_hint), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            finishGuide()
        }
    })

}
