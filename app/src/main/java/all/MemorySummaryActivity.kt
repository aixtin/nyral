package io.github.aixtin.nyral


import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 整理记忆索引页 — 展示辅助模型归档时逐条精修生成的 mem_index 主题索引
 * (2026-12-09: v14 索引层改造后旧 summary 表不再写入, 数据源换成 loadIndexPage)
 * 与设置页统一视觉（灰底 + 白色圆角卡片 + 自绘标题栏）
 * 每条索引一张卡片: 状态徽标 + 时间 + 标题(可长按选择复制); 底部复制全部按钮
 */
class MemorySummaryActivity : Activity() {

    private var copyBtn: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.msum_02)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        // v14: 数据源换成 mem_index 索引层(旧 summary 表已废弃, 永远为空)
        val rows = try { MemoryDb(this).loadIndexPage(200) } catch (e: Exception) { emptyList<MemoryDb.IndexRow>() }

        if (rows.isEmpty()) {
            // ---- 空态 ----
            content.addView(TextView(this).apply {
                text = getString(R.string.msum_03)
                setTextColor(Ui.SUB)
                textSize = 14f
                gravity = Gravity.CENTER_HORIZONTAL
                setLineSpacing(0f, 1.6f)
                setPadding(dp(20), dp(70), dp(20), dp(20))
            })
        } else {
            // ---- 索引卡片列表: 状态徽标 + 时间 + 标题 ----
            for (r in rows) {
                val statusText = indexStatusLabel(r.status)
                val ts = MemoryDb.fmtTs(r.ts)
                content.addView(Ui.card(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    // 头行: 状态徽标 + 时间
                    addView(TextView(this@MemorySummaryActivity).apply {
                        text = listOf(statusText, ts).filter { it.isNotEmpty() }.joinToString("  ·  ")
                        textSize = 12f
                        setTextColor(Ui.SUB)
                    })
                    // 标题行: 可长按选择复制
                    addView(TextView(this@MemorySummaryActivity).apply {
                        text = r.title
                        textSize = 14f
                        setTextColor(Ui.TEXT)
                        setTypeface(typeface, Typeface.BOLD)
                        setLineSpacing(dp(3).toFloat(), 1.0f)
                        setTextIsSelectable(true)
                        setPadding(0, dp(4), 0, 0)
                    })
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                })
            }

            // ---- 复制全部: 固定底栏, 不随列表滚动(在 ScrollView 之后 addView 才沉底) ----
            val all = rows.joinToString("\n") { r ->
                val head = listOf(indexStatusLabel(r.status), MemoryDb.fmtTs(r.ts)).filter { it.isNotEmpty() }.joinToString(" ")
                if (head.isEmpty()) r.title else "$head ${r.title}"
            }
            copyBtn = TextView(this).apply {
                text = getString(R.string.msum_01)
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.WHITE)
                background = Ui.rounded(Ui.PRIMARY, 12, this@MemorySummaryActivity)
                setPadding(0, dp(11), 0, dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(16), dp(8), dp(16), dp(12)) }
                isClickable = true
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("summary", all))
                    Toast.makeText(this@MemorySummaryActivity, getString(R.string.msum_04), Toast.LENGTH_SHORT).show()
                }
                Ui.press(this)
            }
        }

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        copyBtn?.let { root.addView(it) }

        setContentView(root)
    }

    /** 索引状态文案: 0 未分类(不标) / 1 进行中 / 2 待办 / 3 已完成 / 4 已废弃 */
    private fun indexStatusLabel(status: Int): String = when (status) {
        1 -> "进行中"
        2 -> "待办"
        3 -> "已完成"
        4 -> "已废弃"
        else -> ""
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
