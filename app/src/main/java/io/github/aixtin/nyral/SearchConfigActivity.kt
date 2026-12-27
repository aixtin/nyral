package io.github.aixtin.nyral

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Toast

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
