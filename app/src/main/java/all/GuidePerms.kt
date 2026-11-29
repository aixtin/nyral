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

internal fun GuideActivity.items(): List<PermSpec> = PermCatalog.build(this, rootGranted, deviceRooted)

internal fun GuideActivity.refreshPerms() {
    val box = listBox ?: return
    box.removeAllViews()
    val all = items()
    var firstGroup = true
    listOf(PermSpec.GROUP_BASE, PermSpec.GROUP_TIMER, PermSpec.GROUP_ADV).forEach { g ->
        val group = all.filter { it.group == g }
        if (group.isEmpty()) return@forEach
        if (!firstGroup) box.addView(Ui.divider(this))
        firstGroup = false
        // 小计只统计"有 API 可读状态"的必需项, manual 项永远不计入分母
        val groupTotal = group.count { it.required() && !it.manual }
        val groupDone = group.count {
            it.required() && !it.manual && it.granted()
        }
        val collapsed = g in collapsedGroups
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                if (!collapsedGroups.add(g)) collapsedGroups.remove(g)
                refreshPerms()
            }
            addView(TextView(this@refreshPerms).apply {
                text = PermCatalog.groupTitle(this@refreshPerms, g) +
                    if (groupTotal > 0) " · $groupDone/$groupTotal" else ""
                textSize = 12f
                setTextColor(Ui.SUB)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@refreshPerms).apply {
                text = if (collapsed) "▸" else "▾"
                textSize = 13f
                setTextColor(Ui.SUB)
                setPadding(dp(8), 0, dp(2), 0)
            })
        })
        if (collapsed) return@forEach
        group.forEachIndexed { i, item ->
            if (i > 0) box.addView(Ui.divider(this, 12))
            box.addView(buildPermRow(item))
        }
    }
}

internal fun GuideActivity.buildPermRow(item: PermSpec): LinearLayout {
    val required = item.required()
    val granted = item.granted()
    val detecting = item.isRoot && rootGranted == -1
    // manual 项(自启动/后台运行/锁屏显示/后台弹窗)没有可读状态, 它本身就是跳转入口, 恒可点
    val clickable = item.manual || (required && !detecting && !granted)
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        if (clickable) {
            isClickable = true
            setOnClickListener { item.request(this@buildPermRow) }
            Ui.press(this)
        }
        addView(ImageView(this@buildPermRow).apply {
            setImageResource(item.iconRes)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(if (granted) Ui.OK else Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })
        addView(LinearLayout(this@buildPermRow).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(10), 0, 0, 0)
            addView(TextView(this@buildPermRow).apply {
                text = item.name
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT)
            })
            addView(TextView(this@buildPermRow).apply {
                text = item.desc
                textSize = 11f
                setTextColor(Ui.SUB)
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        })
        // 右侧状态/按钮：手动项=中性描边胶囊；不需要=灰字；已授权=绿色"已完成"；未授权=主色"去授权"
        addView(TextView(this@buildPermRow).apply {
            textSize = 13f
            when {
                item.manual -> {
                    text = getString(R.string.perm_40)
                    setTextColor(Ui.SUB)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), Ui.SUB)
                    }
                }
                !required -> {
                    text = getString(R.string.perm_17)
                    setTextColor(Ui.SUB)
                }
                detecting -> {
                    text = getString(R.string.perm_26)
                    setTextColor(Ui.SUB)
                }
                granted -> {
                    text = getString(R.string.guide_perm_done)
                    setTextColor(Ui.OK)
                }
                else -> {
                    text = getString(R.string.guide_perm_go)
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Ui.PRIMARY)
                    }
                }
            }
        })
    }
}

/** Root 未授权提示: 不内置各家授权框架包名, 不跳转, 引导用户去系统授权工具手动授权 */
