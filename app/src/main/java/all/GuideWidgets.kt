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

internal fun GuideActivity.backTextRow(label: String, onBack: () -> Unit): TextView =
    TextView(this).apply {
        text = "‹ " + label
        textSize = 13f
        setTextColor(Ui.SUB)
        setPadding(0, dp(2), 0, dp(2))
        isClickable = true
        Ui.press(this)
        setOnClickListener { onBack() }
    }

/**
 * 模式双卡（2026-12-01 二次改版）：
 * 白卡大圆角 + 右上角圆形选中徽标（替代"✓"文字前缀）+ 特性点图标浅色芯片。
 * 选中 = 主色描边 2dp；未选 = 浅灰描边 1dp。
 */
internal fun GuideActivity.modeCard(
    iconRes: Int,
    title: String,
    desc: String,
    points: List<Triple<Int, String, String>>,
    checked: Boolean = false,
    onPick: (() -> Unit)? = null
): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = GradientDrawable().apply {
            setColor(Ui.SURFACE)
            cornerRadius = dp(20).toFloat()
            if (checked) setStroke(dp(2), Ui.PRIMARY) else setStroke(dp(1), Ui.STROKE)
        }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(14), dp(20), dp(14), dp(18))
        if (onPick != null) {
            isClickable = true
            contentDescription = if (checked) getString(R.string.guide_selected, title) else getString(R.string.guide_select, title)
            Ui.press(this)
            setOnClickListener { onPick() }
        }
        // 右上角选中徽标：圆形，选中=主色底+白勾，未选=描边空圈
        addView(LinearLayout(this@modeCard).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(Space(this@modeCard), LinearLayout.LayoutParams(0, 1, 1f))
            addView(ImageView(this@modeCard).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(5), dp(5), dp(5), dp(5))
                if (checked) {
                    setImageDrawable(Ui.lucideBadgeCheck(this@modeCard, Color.WHITE, 14))
                    background = Ui.rounded(Ui.PRIMARY, 13, this@modeCard)
                } else {
                    setImageDrawable(null)
                    background = Ui.roundedBorder(Ui.STROKE, 13, 1, this@modeCard)
                }
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            })
        })
        addView(ImageView(this@modeCard).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(if (checked) Ui.PRIMARY else Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                setMargins(0, dp(6), 0, 0)
            }
        })
        addView(TextView(this@modeCard).apply {
            text = title
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (checked) Ui.PRIMARY else Ui.TEXT)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(10), 0, 0)
        })
        addView(TextView(this@modeCard).apply {
            text = desc
            textSize = 12f
            maxLines = 1
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(4), 0, 0)
        })
        addView(LinearLayout(this@modeCard).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, dp(16), 0, 0)
            }
            points.forEach { (pIcon, ptTitle, ptDesc) ->
                addView(LinearLayout(this@modeCard).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        setMargins(0, dp(8), 0, 0)
                    }
                    // 特性点图标：浅主色圆角芯片 + 主色小图标
                    addView(ImageView(this@modeCard).apply {
                        setImageResource(pIcon)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        setColorFilter(Ui.PRIMARY)
                        background = Ui.rounded(Ui.PRIMARY_LIGHT, 8, this@modeCard)
                        setPadding(dp(6), dp(6), dp(6), dp(6))
                        layoutParams = LinearLayout.LayoutParams(dp(27), dp(27))
                    })
                    addView(LinearLayout(this@modeCard).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(8), 0, 0, 0)
                        }
                        addView(TextView(this@modeCard).apply {
                            text = ptTitle
                            textSize = 13f
                            maxLines = 1
                            setTextColor(Ui.TEXT)
                        })
                        addView(TextView(this@modeCard).apply {
                            text = ptDesc
                            textSize = 11f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(Ui.SUB)
                        })
                    })
                })
            }
        })
    }


internal fun GuideActivity.goMain(finishSelf: Boolean) {
    startActivity(Intent(this, MainActivity::class.java))
    if (finishSelf) finish()
}

internal fun GuideActivity.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
