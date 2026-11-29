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
            cornerRadius = dp(16).toFloat()
            if (checked) setStroke(dp(2), Ui.PRIMARY) else setStroke(dp(1), Ui.STROKE)
        }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(14), dp(20), dp(14), dp(20))
        if (onPick != null) {
            isClickable = true
            contentDescription = if (checked) "已选择 $title" else "选择 $title"
            Ui.press(this)
            setOnClickListener { onPick() }
        }
        addView(ImageView(this@modeCard).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(if (checked) Ui.PRIMARY else Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        })
        addView(TextView(this@modeCard).apply {
            text = if (checked) "✓ $title" else title
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (checked) Ui.PRIMARY else Ui.TEXT)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(12), 0, 0)
        })
        addView(TextView(this@modeCard).apply {
            text = desc
            textSize = 11f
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
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
                    setPadding(0, 0, 0, 0)
                    addView(ImageView(this@modeCard).apply {
                        setImageResource(pIcon)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        setColorFilter(Ui.SUB)
                        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                    })
                    addView(LinearLayout(this@modeCard).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(7), 0, 0, 0)
                        }
                        addView(TextView(this@modeCard).apply {
                            text = ptTitle
                            textSize = 12f
                            maxLines = 1
                            setTextColor(Ui.SUB)
                        })
                        addView(TextView(this@modeCard).apply {
                            text = ptDesc
                            textSize = 10f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setTextColor(0xFFB0B0B6.toInt())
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
