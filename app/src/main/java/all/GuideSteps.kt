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

internal fun GuideActivity.showStep(n: Int) {
    step = n
    updateTabs(n)
    val c = rootContent ?: return
    val bb = bottomBar ?: return
    c.removeAllViews()
    bb.removeAllViews()
    when (n) {
        0 -> buildStep0(c, bb)
        1 -> buildStep1(c, bb)
        2 -> buildStep2(c, bb)
        3 -> buildStep3(c, bb)
    }
}

// ===================== 顶部 Tab 栏：三步进度指示 =====================
internal fun GuideActivity.buildTabBar(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER
    setBackgroundColor(Ui.SURFACE)
    val titles = arrayOf(
        getString(R.string.guide_tab_intro),
        getString(R.string.guide_tab_provider),
        getString(R.string.guide_tab_key),
        getString(R.string.guide_tab_done)
    )
    titles.forEachIndexed { i, t ->
        addView(LinearLayout(this@buildTabBar).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@buildTabBar).apply {
                text = t
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(if (i == 0) Ui.PRIMARY else Ui.SUB)
                typeface = if (i == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(0, dp(12), 0, dp(8))
            }.also { tabViews.add(it) })
            addView(View(this@buildTabBar).apply {
                setBackgroundColor(if (i == 0) Ui.PRIMARY else Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
            }.also { tabBars.add(it) })
        })
    }
}

internal fun GuideActivity.updateTabs(n: Int) {
    tabViews.forEachIndexed { i, tv ->
        tv.setTextColor(if (i == n) Ui.PRIMARY else Ui.SUB)
        tv.typeface = if (i == n) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    tabBars.forEachIndexed { i, v ->
        v.setBackgroundColor(if (i == n) Ui.PRIMARY else Color.TRANSPARENT)
    }
}
