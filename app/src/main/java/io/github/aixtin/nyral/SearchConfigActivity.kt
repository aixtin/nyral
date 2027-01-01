package io.github.aixtin.nyral

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.debug.key

/**
 * 搜索设置页(2026-12-08): Tavily API Key 录入。
 * 填了 key 搜索优先走 Tavily; 留空使用内置多引擎网页检索。
 */
class SearchConfigActivity : Activity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SearchConfig.init(this)
        Ui.statusBar(this)
        val root = Ui.settingsPageRoot(this)
        root.addView(Ui.settingsTitleBar(this, getString(R.string.search_cfg_title)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        content.addView(Ui.hint(this, getString(R.string.search_cfg_desc)))

        // DeepSeek 原生搜索开关(2026-12-28): 默认开, 按成功请求计费故可关; 即点即存不走保存按钮
        // 2026-12-29 atin 反馈开关卡字太多: 行内只留标题+一行计费副标题, 说明在页顶已写清
        val dsCard = Ui.settingsCard(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val dsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val dsTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        dsTexts.addView(TextView(this).apply {
            text = getString(R.string.search_cfg_ds_label)
            textSize = Ui.FS_BASE
            setTextColor(Ui.TEXT)
        })
        dsTexts.addView(TextView(this).apply {
            text = getString(R.string.search_cfg_ds_desc)
            textSize = Ui.FS_SM
            setTextColor(Ui.SUB)
        })
        dsRow.addView(dsTexts)
        val dsSw = Ui.switch(this).apply {
            isChecked = SearchConfig.deepseekSearchOn()
            setOnCheckedChangeListener { on -> SearchConfig.setDeepseekSearchOn(on) }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(26)).apply { marginStart = dp(12) }
        }
        dsRow.addView(dsSw)
        dsRow.setOnClickListener { dsSw.performClick() }
        dsCard.addView(dsRow)
        content.addView(dsCard)

        content.addView(Ui.groupLabel(this, getString(R.string.search_cfg_key_label)))
        val card = Ui.settingsCard(this)
        val et = Ui.input(this, getString(R.string.search_cfg_hint)).apply {
            // 密钥掩码显示(2026-12-08): 存储已加密, 界面也不回显明文
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(SearchConfig.tavilyKey())
            setSelection(text.length)
            textSize = Ui.FS_BASE
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Ui.rounded(Ui.INPUT_BG, Ui.R_MD, this@SearchConfigActivity)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(10), dp(12), dp(12)) }
        }
        card.addView(et)
        content.addView(card)

        content.addView(Ui.primaryBtn(this, getString(R.string.search_cfg_save)) {
            SearchConfig.setTavilyKey(et.text.toString())
            Toast.makeText(this, getString(R.string.search_cfg_saved), Toast.LENGTH_SHORT).show()
            finish()
        })

        root.addView(content)
        setContentView(root)
    }
}
