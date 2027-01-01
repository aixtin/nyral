package io.github.aixtin.nyral.settings


import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.R

/**
 * 文档页(2026-10-11 占位, 2026-10-20 填入模型幻觉警示):
 * - 抽屉"文档"入口, 与"设置"对称补齐右下角
 * - 首发内容: 提醒使用者勿过度依赖模型, 重要判断以自己核实为准
 */
class DocPlaceholderActivity : Activity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        MemoryApiConfig.init(this)
        TitleConfig.init(this)
        PersonaConfig.init(this)
        AvatarConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.doc_title)))

        val sv = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // ---- 模型幻觉警示 ----
        content.addView(Ui.groupLabel(this, getString(R.string.doc_important)))
        val warnCard = Ui.card(this)
        warnCard.addView(TextView(this).apply {
            text = getString(R.string.doc_hallucination_title)
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        })
        warnCard.addView(TextView(this).apply {
            text = getString(R.string.doc_hallucination_body)
            textSize = 14f
            setTextColor(Ui.TEXT)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(8), dp(0), dp(8), dp(2))
        })
        warnCard.addView(Ui.hint(this, getString(R.string.doc_verify_hint)))
        content.addView(warnCard)

        // ---- 使用说明（占位，后续补充）----
        content.addView(Ui.groupLabel(this, getString(R.string.doc_usage)))
        val card = Ui.card(this)
        card.addView(TextView(this).apply {
            text = getString(R.string.doc_placeholder)
            textSize = 15f
            setTextColor(Ui.TEXT)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        })
        content.addView(card)

        sv.addView(content)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }
}
