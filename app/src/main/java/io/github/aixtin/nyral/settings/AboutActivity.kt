package io.github.aixtin.nyral.settings


import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.versionName
import io.github.aixtin.nyral.update.UpdateChecker
import io.github.aixtin.nyral.Feedback
import io.github.aixtin.nyral.R

/**
 * 关于页 — 与设置系页面统一视觉（灰底 + 白色圆角卡片 + 自绘标题栏）
 * 展示项目定位 / 版本 / 数据边界（自托管、不接第三方、开源、不 Root）
 */
class AboutActivity : Activity() {

    private var versionTap = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)

        val root = Ui.settingsPageRoot(this)
        root.addView(Ui.settingsTitleBar(this, getString(R.string.about_01)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // ---- 品牌区（居中大标题，无首字徽标）----
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(32), 0, dp(26))
        }
        brand.addView(ImageView(this).apply {
            setImageResource(R.drawable.brand_mark)
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                bottomMargin = dp(14)
            }
        })
        brand.addView(TextView(this).apply {
            text = "Nyral"
            textSize = 26f
            setTextColor(Ui.TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        brand.addView(TextView(this).apply {
            text = getString(R.string.about_02)
            textSize = 14f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, 0)
        })
        content.addView(brand)

        // ---- 项目信息卡片 ----
        val card = Ui.settingsCard(this)
        card.addView(infoRow(getString(R.string.about_04), getString(R.string.about_05)))
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "1.0"
        card.addView(infoRow(getString(R.string.about_06), "v$versionName").apply {
            isClickable = true
            setOnClickListener { onVersionTap() }
            Ui.press(this)
        })
        card.addView(infoRow(getString(R.string.about_07), getString(R.string.about_08)))
        card.addView(infoRow(getString(R.string.about_09), getString(R.string.about_10)))
        card.addView(infoRow(getString(R.string.about_11), getString(R.string.about_12)).apply {
            isClickable = true
            setOnClickListener { UpdateChecker.openPage(this@AboutActivity) }
            Ui.press(this)
        })
        content.addView(card)

        // ---- 官方链接（博客 / 代码仓库）----
        content.addView(Ui.groupLabel(this, getString(R.string.about_group_links)))
        val linkCard = Ui.settingsCard(this)
        linkCard.addView(infoRow(getString(R.string.about_13), "atin.asia").apply {
            isClickable = true
            setOnClickListener { openUrl("https://atin.asia") }
            Ui.press(this)
        })
        linkCard.addView(infoRow("GitHub", "aixtin/nyral").apply {
            isClickable = true
            setOnClickListener { openUrl("https://github.com/aixtin/nyral") }
            Ui.press(this)
        })
        linkCard.addView(infoRow("Gitee", "aixtin/Nyral").apply {
            isClickable = true
            setOnClickListener { openUrl("https://gitee.com/aixtin/Nyral") }
            Ui.press(this)
        })
        content.addView(linkCard)

        // ---- 社区与反馈（腾讯频道 / QQ群 / 意见反馈）----
        content.addView(Ui.groupLabel(this, getString(R.string.about_group_community)))
        val communityCard = Ui.settingsCard(this)
        communityCard.addView(infoRow(getString(R.string.about_qq_channel), getString(R.string.about_qq_channel_sub)).apply {
            isClickable = true
            setOnClickListener { openUrl("https://pd.qq.com/s/qlu7z4xm?b=9") }
            Ui.press(this)
        })
        communityCard.addView(infoRow(getString(R.string.about_25), getString(R.string.about_26)).apply {
            isClickable = true
            setOnClickListener { openUrl(getString(R.string.about_27)) }
            Ui.press(this)
        })
        communityCard.addView(infoRow(getString(R.string.about_28), getString(R.string.about_29)).apply {
            isClickable = true
            setOnClickListener { Feedback.showSuggest(this@AboutActivity) }
            Ui.press(this)
        })
        content.addView(communityCard)

        // ---- 协议（免责声明 / 隐私政策）----
        content.addView(Ui.groupLabel(this, getString(R.string.about_group_legal)))
        val legalCard = Ui.settingsCard(this)
        legalCard.addView(infoRow(getString(R.string.about_22), getString(R.string.about_23)).apply {
            isClickable = true
            setOnClickListener { Agreements.showReadonly(this@AboutActivity, getString(R.string.about_22), Agreements.disclaimerText(this@AboutActivity)) }
            Ui.press(this)
        })
        legalCard.addView(infoRow(getString(R.string.about_24), getString(R.string.about_23)).apply {
            isClickable = true
            setOnClickListener { Agreements.showReadonly(this@AboutActivity, getString(R.string.about_24), Agreements.privacyText(this@AboutActivity)) }
            Ui.press(this)
        })
        content.addView(legalCard)

        // ---- 底部说明 ----
        content.addView(TextView(this).apply {
            text = getString(R.string.about_14)
            textSize = 11f
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        })

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    private fun infoRow(label: String, value: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(TextView(this@AboutActivity).apply {
                text = label
                textSize = 14f
                setTextColor(Ui.SUB)
                layoutParams = LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(TextView(this@AboutActivity).apply {
                text = value
                textSize = 14f
                setTextColor(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
    }

    /** 连续点击版本号 7 次解锁调试服务入口（借鉴安卓开发者模式） */
    private fun onVersionTap() {
        if (DebugServer.unlocked(this)) {
            android.widget.Toast.makeText(this, getString(R.string.about_15), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        versionTap++
        if (versionTap >= 7) {
            versionTap = 0
            DebugServer.setUnlocked(this, true)
            android.widget.Toast.makeText(this, getString(R.string.about_16), android.widget.Toast.LENGTH_SHORT).show()
        } else {
            android.widget.Toast.makeText(this, getString(R.string.about_21, 7 - versionTap), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, getString(R.string.about_17), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
