package io.github.aixtin.nyral

import io.github.aixtin.nyral.R

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
// 保留 import（主页/其他逻辑可能复用），本页弹窗已无果冻动画
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.app.Dialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch


/**
 * 长期记忆页 — 与主页统一视觉（灰底 + 白色圆角卡片）
 * 展示 MemoryDb 中存储的长期记忆（按时间倒序）
 * 点击条目：自绘圆角弹窗查看完整内容，支持编辑 / 删除
 * 右上角"⋯"：仿主页下拉弹窗（多选 / 删除所有）
 */
class MemoryListActivity : Activity() {
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    internal lateinit var db: MemoryDb
    private lateinit var container: LinearLayout
    internal lateinit var moreBtn: TextView
    internal lateinit var bottomBar: LinearLayout
    internal lateinit var delSelBtn: TextView
    internal var popup: PopupWindow? = null
    internal var popupClosing = false

    /** 多选删除模式 */
    internal var multiMode = false
    internal val selectedIds = mutableSetOf<Long>()

    internal val embedder: MemoryEmbedder by lazy { MemoryEmbedder(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = MemoryDb(this)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)

        // ---- 自绘标题栏：左返回 + 标题 + 右上角 ⋯ ----
        root.addView(Ui.titleBar(this, getString(R.string.settings_memory), right = { bar ->
            moreBtn = TextView(this@MemoryListActivity).apply {
                text = "⋯"
                textSize = 26f
                setTextColor(Ui.TEXT)
                setPadding(dp(12), dp(0), dp(6), dp(0))
                setOnClickListener { toggleMorePopup() }
                Ui.press(this)
            }
            bar.addView(moreBtn)
        }))

        // ---- 内容区 ----
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(container)

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- 底部操作条（多选模式显示）----
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
            setBackgroundColor(Ui.SURFACE)
            visibility = View.GONE
        }
        delSelBtn = Ui.dangerBtn(this, getString(R.string.memory_del_selected, 0)) { confirmDeleteSelected() }
        bottomBar.addView(delSelBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            height = dp(44)
        })
        root.addView(bottomBar)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // ===================== 列表渲染 =====================

    internal fun refresh() {
        container.removeAllViews()
        val mems = db.all()
        if (mems.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.memory_none)
                textSize = 14f
                setTextColor(Ui.SUB)
                setPadding(0, dp(40), 0, dp(40))
                gravity = Gravity.CENTER
            })
            return
        }
        container.addView(TextView(this).apply {
            text = getString(R.string.memory_count, mems.size)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(dp(4), 0, dp(4), dp(8))
        })
        // 卡片分组：最多 5 条一组
        val card = Ui.card(this)
        mems.forEachIndexed { i, mem ->
            card.addView(memItem(mem))
            if (i < mems.size - 1) card.addView(Ui.divider(this))
        }
        container.addView(card)
    }

    private fun memItem(mem: MemoryDb.Mem): LinearLayout {
        // 多选模式：左侧勾选框；点击切换选中；选中行高亮浅蓝底
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
        }
        Ui.press(row)
        var checkView: TextView? = null
        fun applySelected() {
            val sel = mem.id in selectedIds
            row.background = if (sel) Ui.rounded(Ui.PRIMARY_LIGHT, 10, this@MemoryListActivity)
                            else Ui.rounded(Ui.SURFACE, 10, this@MemoryListActivity)
            checkView?.let {
                Ui.applyCheck(it, sel, this@MemoryListActivity)
            }
        }
        fun toggleSelect() {
            if (!selectedIds.add(mem.id)) selectedIds.remove(mem.id)
            applySelected()
            updateDelSelBtn()
        }
        row.setOnClickListener {
            if (multiMode) toggleSelect() else showDetail(mem)
        }
        // 勾选框（仅多选模式显示）
        if (multiMode) {
            checkView = Ui.check(this@MemoryListActivity, mem.id in selectedIds).apply {
                setOnClickListener { toggleSelect() }
            }
            row.addView(checkView!!, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            })
        }
        // 右侧信息区
        row.addView(LinearLayout(this@MemoryListActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            // 上边标题: 会话名称（旧数据无会话名则显示"未命名会话"）
            addView(TextView(this@MemoryListActivity).apply {
                text = mem.sessionTitle?.takeIf { it.isNotBlank() } ?: getString(R.string.memory_unnamed_session)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Ui.PRIMARY)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            // 下边内容: 少量摘要
            addView(TextView(this@MemoryListActivity).apply {
                text = mem.content
                textSize = 14f
                setTextColor(Ui.TEXT)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
            addView(TextView(this@MemoryListActivity).apply {
                text = formatTs(mem.ts) + "    "
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(0, dp(6), 0, 0)
            })
        })
        applySelected()
        return row
    }

    internal fun formatTs(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ts))

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

}
