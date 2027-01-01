package io.github.aixtin.nyral.settings

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.NyralApp
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.lucideBadgeCheck
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.R

// ===================== Step0：欢迎（名片头 + 三条亮点 + 猫娘一句话 + 协议勾选） =====================
// 2026-12-22 改版：模式双卡删除（两模式只剩皮肤差异，默认全宽，进 App 在外观里换）；
// 权限屏整屏删除，权限改到干活时再要，欢迎页只留猫娘一句把规矩说在明处。
internal fun GuideActivity.buildStep0(c: LinearLayout, bottom: LinearLayout) {
    val compact = isCompactGuide()

    // 名片头：Logo 靠左，右侧上下排软件名 + 一句话介绍，整组居中不贴左边缘
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(if (compact) 16 else 32), 0, 0) }
        val logoSize = if (compact) 64 else 80
        addView(ImageView(this@buildStep0).apply {
            setImageResource(R.mipmap.ic_launcher)
            background = Ui.rounded(Ui.SURFACE, 24, this@buildStep0)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(logoSize), dp(logoSize))
        })
        addView(LinearLayout(this@buildStep0).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(18) }
            addView(TextView(this@buildStep0).apply {
                text = getString(R.string.guide_app_name)
                textSize = if (compact) 28f else 32f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT)
            })
            addView(TextView(this@buildStep0).apply {
                text = getString(R.string.guide_slogan)
                textSize = 15f
                letterSpacing = 0.08f
                setTextColor(Ui.SUB)
                setPadding(0, dp(6), 0, 0)
            })
        })
    })

    // 三条亮点：日记打头（这是脸），图标芯片 + 标题 + 一句说明，大留白排开
    val points = listOf(
        Triple(R.drawable.ic_guide_chat, R.string.guide_point_diary_t, R.string.guide_point_diary_d),
        Triple(R.drawable.ic_guide_tool, R.string.guide_point_work_t, R.string.guide_point_work_d),
        Triple(R.drawable.ic_guide_folder, R.string.guide_point_local_t, R.string.guide_point_local_d)
    )
    points.forEachIndexed { i, (icon, title, desc) ->
        c.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(when {
                    i == 0 && compact -> 30
                    i == 0 -> 56
                    compact -> 18
                    else -> 32
                })
            }
            addView(ImageView(this@buildStep0).apply {
                setImageResource(icon)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setColorFilter(GuidePalette.primary())
                background = Ui.rounded(GuidePalette.primarySoft(), 14, this@buildStep0)
                setPadding(dp(9), dp(9), dp(9), dp(9))
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            })
            addView(LinearLayout(this@buildStep0).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(16)
                }
                addView(TextView(this@buildStep0).apply {
                    text = getString(title)
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT)
                })
                addView(TextView(this@buildStep0).apply {
                    text = getString(desc)
                    textSize = 14f
                    setTextColor(Ui.SUB)
                    setLineSpacing(dp(3).toFloat(), 1f)
                    setPadding(0, dp(3), 0, 0)
                })
            })
        })
    }

    // 猫娘抠图小头像 + 权限规矩一句话（透明底，只进细节不抢功能）
    c.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(if (compact) 30 else 52) }
        val catH = if (compact) 56 else 68
        addView(ImageView(this@buildStep0).apply {
            loadGuideCatAsync(this@buildStep0, this)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(catH * 145 / 256), dp(catH))
        })
        addView(TextView(this@buildStep0).apply {
            text = getString(R.string.guide_perm_note)
            textSize = 13.5f
            setTextColor(Ui.SUB)
            setLineSpacing(dp(3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12)
            }
        })
    })

    // ===== 协议勾选：一个复选框 + 合订本一个书名（隐私与免责合订，一次读完一次同意） =====
    // 勾选行进底部固定区，跟「开始」绑在一起，矮屏上不会一个在屏内一个在屏外。
    val boxChecked = booleanArrayOf(prefs().getBoolean("privacy_accepted", false))
    var cb: ImageView? = null
    fun refreshBox() {
        val v = cb ?: return
        if (boxChecked[0]) {
            v.setImageDrawable(Ui.lucideBadgeCheck(this@buildStep0, Color.WHITE, 12))
            v.background = Ui.rounded(GuidePalette.primary(), 7, this@buildStep0)
        } else {
            v.setImageDrawable(null)
            v.background = Ui.roundedBorder(Ui.STROKE, 7, 1, this@buildStep0)
        }
    }
    cb = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(3), dp(3), dp(3), dp(3))
        isClickable = true
        contentDescription = getString(R.string.guide_agree_pre) + getString(R.string.guide_agreement_book)
        setOnClickListener {
            boxChecked[0] = !boxChecked[0]
            refreshBox()
        }
    }
    refreshBox()
    val agreeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, dp(12)) }
    }
    agreeRow.addView(cb, LinearLayout.LayoutParams(dp(22), dp(22)))
    agreeRow.addView(TextView(this).apply {
        text = getString(R.string.guide_agree_pre)
        textSize = 13.5f
        setTextColor(Ui.SUB)
        setPadding(dp(8), 0, 0, 0)
    })
    agreeRow.addView(TextView(this).apply {
        text = getString(R.string.guide_agreement_book)
        textSize = 13.5f
        setTextColor(GuidePalette.primary())
        setPadding(dp(2), 0, 0, 0)
        isClickable = true
        setOnClickListener {
            showAgreementDialog(
                getString(R.string.guide_agreement_title),
                Agreements.upgradeText(this@buildStep0),
                onAgree = {
                    boxChecked[0] = true
                    prefs().edit()
                        .putBoolean("disclaimer_read", true)
                        .putBoolean("privacy_read", true)
                        .apply()
                    refreshBox()
                }
            )
        }
    })
    bottom.addView(agreeRow)

    // 主按钮：开始（草稿薰衣草紫，颜色收在 GuidePalette 一处，待拍板换回蓝只改那里）
    val startBtn = TextView(this).apply {
        text = getString(R.string.guide_start)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        isClickable = true
        setTextColor(GuidePalette.onPrimary())
        gravity = Gravity.CENTER
        background = Ui.rounded(GuidePalette.primary(), 18, this@buildStep0)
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
    startBtn.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))
    bottom.addView(startBtn)

    // 次按钮：稍后再说（跳过配置直接进 App，之后可在设置中补齐；协议勾选不跳过）
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_later)
        textSize = 14f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(14), 0, dp(2))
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
