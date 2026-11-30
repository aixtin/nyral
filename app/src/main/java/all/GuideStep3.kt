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

// ===================== Step3：完成与设置（权限 + 模式二选一） =====================
internal fun GuideActivity.buildStep3(c: LinearLayout, bottom: LinearLayout) {
    // 引导语
    c.addView(TextView(this).apply {
        text = getString(R.string.guide_perm_intro)
        textSize = 13f
        setTextColor(Ui.SUB)
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(dp(4), dp(4), dp(4), dp(12))
    })
    // 12 项里有 4 项是厂商私有开关, 没有可读状态, 先说清楚"手动确认"是什么意思, 免得起疑
    c.addView(TextView(this).apply {
        text = getString(R.string.perm_50)
        textSize = 11f
        setTextColor(Ui.SUB)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(4), 0, dp(4), dp(10))
    })

    // 总进度: 摘要 + 细进度条, 随授权实时刷新(2026-11-30 引导页改版)
    permSummary = TextView(this).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.SUB)
        setPadding(dp(4), dp(2), dp(4), dp(6))
    }
    c.addView(permSummary)
    permProgressBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        background = Ui.rounded(Ui.INPUT_BG, 3, this@buildStep3)
        setPadding(dp(1), dp(1), dp(1), dp(1))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(4), 0, dp(4), dp(12))
        }
    }
    c.addView(permProgressBar)

    // 权限列表卡
    val permCard = Ui.card(this)
    permCard.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }.also { box -> listBox = box })
    c.addView(permCard)

    // 模式已在 Step0 选定, 这里不再重复一套选择器, 只提示去哪改
    c.addView(TextView(this).apply {
        text = if (ModeConfig.chatMode()) getString(R.string.guide_mode_chat_t) else getString(R.string.guide_mode_agent_t)
        textSize = 11f
        setTextColor(Ui.SUB)
        setPadding(dp(4), dp(14), dp(4), dp(4))
    })

    // 底部一分为二：返回(小比率, 回 Step2 填 Key) + 进入 APP(大比率)
    bottom.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val backBtn = Ui.lightBtn(this@buildStep3, getString(R.string.guide_back)) { showStep(step3SourceStep) }
        backBtn.textSize = 15f
        backBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        addView(backBtn)
        addView(Space(this@buildStep3), LinearLayout.LayoutParams(dp(10), 1))
        val enterBtn = Ui.primaryBtn(this@buildStep3, getString(R.string.guide_perm_enter)) {
            enterApp(skip = false)
        }
        enterBtn.layoutParams = LinearLayout.LayoutParams(0, dp(52), 2f)
        addView(enterBtn)
    })

    // 跳过：暂不授权，之后在 设置→权限管理 补开
    bottom.addView(TextView(this).apply {
        text = getString(R.string.guide_perm_skip)
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        setPadding(0, dp(12), 0, 0)
        isClickable = true
        Ui.press(this)
        setOnClickListener { enterApp(skip = true) }
    })

    refreshPerms()
}

/** 后台实时探测 root 授权(不依赖进程级缓存, 用户去授权工具回来后能即时刷新);
 *  首次探测到已授权时用 root 静默补齐自身权限(尽力而为, 失败保持手动入口) */
internal fun GuideActivity.probeRoot() {
    Thread {
        // 先探测是否存在 root 环境, 再执行 su -c id: 未 root 的设备不必白等一次超时
        val rooted = RootCheck.deviceRooted()
        val g = rooted && RootCheck.isGranted()
        if (g && !rootAutoGranted) {
            rootAutoGranted = true
            RootCheck.grantSelf(this)
        }
        val act = this@probeRoot
        act.runOnUiThread {
            deviceRooted = rooted
            rootGranted = if (g) 1 else 0
            refreshPerms()
        }
    }.start()
}

internal fun GuideActivity.enterApp(skip: Boolean) {
    // 无论是否跳过都标记 first_run_perms_done, 避免进主界面后 MainActivity 旧强制引导再轰炸权限;
    // 未授权的权限(通知/麦克风/悬浮窗/文件/未知来源)改走功能按需请求。
    prefs().edit().putBoolean("first_run_perms_done", true).apply()
    goMain(finishSelf = true)
}
