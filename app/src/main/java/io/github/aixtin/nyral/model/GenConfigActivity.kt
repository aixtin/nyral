package io.github.aixtin.nyral.model

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dialogText
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.iconBadgeRes
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.itemSub
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.lightBtn
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.settings.testConnection
import io.github.aixtin.nyral.tools.refreshList
import io.github.aixtin.nyral.R

/**
 * AI 生成设置(2026-11-04 v2 契约版): 多厂商配置列表。
 * - 每个厂商一条契约配置(端点/鉴权/模式/取图路径), Key 独立加密存本机
 * - "添加厂商"进入编辑页: 粘贴官方示例自动解析 + 测试连接
 * - 2026-11-04 UI 优化: 图标徽章行 + 主题化开关 + 圆角操作按钮 + 额度进度条, 对齐设置页风格
 */
class GenConfigActivity : Activity() {

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private lateinit var listContainer: LinearLayout
    private lateinit var etQuota: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)
        val root = Ui.settingsPageRoot(this)
        root.addView(Ui.settingsTitleBar(this, getString(R.string.gen_settings_title)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }


        // 厂商列表容器
        content.addView(Ui.groupLabel(this, getString(R.string.gen_vendor_list)))
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listContainer)
        content.addView(addVendorBtn())

        // 月度限额: 输入框 + 行内保存按钮
        content.addView(Ui.groupLabel(this, getString(R.string.gen_quota_title)))
        val cardQuota = Ui.settingsCard(this)
        val quotaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        etQuota = Ui.input(this, getString(R.string.gen_quota_hint)).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 14f
            setBackgroundColor(Color.TRANSPARENT)
        }
        etQuota.setText(GenConfig.quotaMax(this).toString())
        quotaRow.addView(etQuota, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { setMargins(dp(12), dp(6), dp(8), dp(6)) })
        quotaRow.addView(Ui.lightBtn(this, getString(R.string.menu_save)) { saveQuota() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { rightMargin = dp(10) })
        cardQuota.addView(quotaRow)
        content.addView(cardQuota)

        // 使用统计
        content.addView(Ui.groupLabel(this, getString(R.string.gen_used_title)))
        val used = GenConfig.monthUsed(this)
        val max = GenConfig.quotaMax(this).coerceAtLeast(1)
        val pct = (used.toFloat() / max).coerceIn(0f, 1f)
        val cardStat = Ui.settingsCard(this)
        cardStat.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(Ui.itemTitle(this@GenConfigActivity, getString(R.string.gen_generated, used)))
            addView(usageBar(pct))
            addView(Ui.hint(this@GenConfigActivity, getString(R.string.gen_remaining, max - used)))
        })
        content.addView(cardStat)

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    /** 添加厂商: 与卡片同宽的浅色圆角按钮, 替代裸文本 */
    private fun addVendorBtn(): View = TextView(this).apply {
        text = getString(R.string.gen_add_vendor)
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Ui.PRIMARY)
        background = Ui.rounded(Ui.PRIMARY_LIGHT, 14, this@GenConfigActivity)
        setPadding(0, dp(12), 0, dp(12))
        Ui.press(this)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
        setOnClickListener {
            startActivity(Intent(this@GenConfigActivity, GenConfigEditActivity::class.java)
                .putExtra("entry_id", ""))
        }
    }

    /** 使用进度条: 圆角轨道 + 主色填充 */
    private fun usageBar(pct: Float): View = object : View(this@GenConfigActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            p.color = Ui.INPUT_BG
            canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, p)
            if (pct > 0f) {
                p.color = Ui.PRIMARY
                val fw = (w * pct).coerceAtLeast(h)
                canvas.drawRoundRect(0f, 0f, fw, h, h / 2f, h / 2f, p)
            }
        }
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(10) }
    }

    /** 行内保存月度限额 */
    private fun saveQuota() {
        val q = etQuota.text.toString().trim().toIntOrNull() ?: 100
        GenConfig.setQuotaMax(this, q)
        Toast.makeText(this, getString(R.string.timer_saved), Toast.LENGTH_SHORT).show()
    }

    private fun refreshList() {
        listContainer.removeAllViews()
        val list = GenConfig.configs(this)
        if (list.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = getString(R.string.gen_empty)
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(dp(2), dp(6), dp(2), dp(6))
            })
            return
        }
        list.forEach { e -> listContainer.addView(buildEntryCard(e)) }
    }

    private fun buildEntryCard(e: GenConfig.Entry): View {
        val card = Ui.settingsCard(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        // 行1: 图标徽章 + 名称/默认标记 + 元信息 + 启用开关
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row1.addView(Ui.iconBadgeRes(this, R.drawable.ic_settings_model))
        val nameCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(TextView(this).apply {
            text = e.displayName.ifBlank { getString(R.string.gen_unnamed) }
            textSize = 15f
            setTextColor(Color.BLACK)
            // 名字占满弹性宽度并单行省略, 避免长名把同排的默认标挤成竖排
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(6)
        })
        if (e.isDefault) {
            nameRow.addView(TextView(this).apply {
                text = getString(R.string.gen_default)
                textSize = 11f
                setTextColor(Ui.PRIMARY)
                background = Ui.rounded(Ui.PRIMARY_LIGHT, 8, this@GenConfigActivity)
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(6)
            })
        }
        nameCol.addView(nameRow)
        val keyState = if (GenConfig.keyOf(e).isBlank()) getString(R.string.gen_key_unset) else getString(R.string.gen_key_set)
        val metaText = getString(R.string.gen_meta,
            e.contract.modelId.ifBlank { getString(R.string.gen_no_model) },
            e.contract.provider.ifBlank { getString(R.string.gen_unknown_platform) },
            keyState)
        nameCol.addView(Ui.itemSub(this, metaText))
        row1.addView(nameCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(10)
            rightMargin = dp(8)
        })
        val sw = Ui.switch(this).apply { isChecked = e.enabled }
        sw.setOnCheckedChangeListener { on ->
            GenConfig.addOrUpdate(this@GenConfigActivity, e.copy(enabled = on))
        }
        row1.addView(sw)
        col.addView(row1)
        // 行2: 操作按钮
        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        row3.addView(smallBtn(getString(R.string.gen_edit_btn), false) {
            startActivity(Intent(this@GenConfigActivity, GenConfigEditActivity::class.java)
                .putExtra("entry_id", e.id))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row3.addView(smallBtn(getString(R.string.gen_test), false) {
            val k = GenConfig.keyOf(e)
            if (k.isBlank()) {
                Toast.makeText(this@GenConfigActivity, getString(R.string.gen_test_need_key), Toast.LENGTH_SHORT).show()
                return@smallBtn
            }
            Toast.makeText(this@GenConfigActivity, getString(R.string.gen_testing), Toast.LENGTH_SHORT).show()
            Thread {
                val r = GenTools.testConnection(e, k)
                runOnUiThread {
                    Toast.makeText(this@GenConfigActivity, r.take(160), Toast.LENGTH_LONG).show()
                }
            }.start()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row3.addView(smallBtn(getString(R.string.btn_delete), true) { confirmDelete(e) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row3)
        card.addView(col)
        return card
    }

    /** 删除确认: 防误触 */
    private fun confirmDelete(e: GenConfig.Entry) {
        val (dlg, box) = Ui.dialog(this, getString(R.string.gen_delete_title))
        box.addView(Ui.dialogText(this,
            getString(R.string.gen_delete_confirm, e.displayName.ifBlank { getString(R.string.gen_unnamed) })))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        row.addView(Ui.dialogCancelBtn(this, getString(R.string.btn_cancel), { dlg.dismiss() }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        row.addView(TextView(this).apply {
            text = getString(R.string.btn_delete)
            textSize = 15f
            isClickable = true
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.rounded(Ui.DANGER, 14, this@GenConfigActivity)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            Ui.press(this)
            setOnClickListener {
                dlg.dismiss()
                GenConfig.delete(this@GenConfigActivity, e.id)
                refreshList()
                Toast.makeText(this@GenConfigActivity, getString(R.string.gen_deleted), Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) })
        box.addView(row)
        dlg.show()
    }

    /** 圆角行内操作按钮: 编辑/测试 浅蓝底, 删除 浅红底 */
    private fun smallBtn(text: String, danger: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(if (danger) Ui.DANGER else Ui.PRIMARY)
        background = Ui.rounded(if (danger) Ui.DANGER_LIGHT else Ui.PRIMARY_LIGHT, 12, this@GenConfigActivity)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        Ui.press(this)
        setOnClickListener { onClick() }
    }
}
