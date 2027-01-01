package io.github.aixtin.nyral.files


import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Locale
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.badgeOf
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.fmtDuration
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.works.ArtifactStore
import io.github.aixtin.nyral.R

/**
 * 文件管理页(阶段D) — 只管理存量附件, 不做导入。
 * 附件入库唯一通道 = 聊天界面附件上传(保证 meta 由上传管道统一生成)。
 * 功能: 附件列表(按类型分组, 显示大小/时长) / 查看(复用 LocalFileProvider) / 导出到工作目录 / 删除。
 * 与主页统一视觉(灰底 + 白色圆角卡片)。
 */
class FileListActivity : Activity() {

    private lateinit var container: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var emptyView: LinearLayout

    /** 当前选中的类型 Tab, null = 全部 */
    private var selectedType: String? = null

    /** 总占用行 / 批量删除入口 */
    private lateinit var totalBar: TextView
    private lateinit var batchBtn: TextView
    private lateinit var batchBar: LinearLayout
    internal lateinit var batchActionBtn: TextView
    internal val selected = LinkedHashSet<String>()
    internal var batchMode = false

    /** AI 产物专属配色: 紫色系, 区别于类型角标的主题蓝 */
    companion object {
        internal val AI_COLOR = Color.parseColor("#8B5CF6")
        internal val AI_COLOR_LIGHT = Color.parseColor("#F3EEFF")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)
        val root = Ui.settingsPageRoot(this)

        val logBtn = TextView(this).apply {
            text = getString(R.string.files_log)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.SUB)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Ui.INPUT_BG)
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(14), dp(6), dp(14), dp(6))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                startActivity(Intent(this@FileListActivity, FileAuditActivity::class.java))
            }
        }
        root.addView(Ui.settingsTitleBar(this, getString(R.string.settings_files), right = { bar ->
            bar.addView(logBtn)
        }))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        // 总占用行 + 批量删除入口
        val summaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(8))
        }
        totalBar = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.SUB)
        }
        summaryRow.addView(totalBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        batchBtn = TextView(this).apply {
            text = getString(R.string.files_batch_delete)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.DANGER)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Ui.DANGER)
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(12), dp(5), dp(12), dp(5))
            isClickable = true
            Ui.press(this)
            setOnClickListener { toggleBatch() }
        }
        summaryRow.addView(batchBtn)
        content.addView(summaryRow)

        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        // Tab 行套横向滚动: 类型再多也不拥挤, 可左右滑动查看
        content.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabRow)
        })
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(container)

        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(56), 0, dp(56))
            visibility = View.GONE
            addView(ImageView(this@FileListActivity).apply {
                setImageResource(R.drawable.ic_upload_file)
                setColorFilter(Ui.DIVIDER)
            })
            addView(TextView(this@FileListActivity).apply {
                text = getString(R.string.files_empty)
                textSize = 14f
                setTextColor(Ui.SUB)
                setPadding(0, dp(10), 0, 0)
            })
        }
        content.addView(emptyView)

        // 批量删除操作条(多选模式下显示)
        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(10), 0, dp(4))
        }
        batchActionBtn = TextView(this).apply {
            text = getString(R.string.files_delete_selected, 0)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Ui.DANGER)
                cornerRadius = dp(14).toFloat()
            }
            setPadding(0, dp(10), 0, dp(10))
            Ui.press(this)
            setOnClickListener { confirmBatchDelete() }
        }
        batchBar.addView(batchActionBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        batchBar.addView(TextView(this).apply {
            text = getString(R.string.btn_cancel)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Ui.SUB)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Ui.DIVIDER)
                cornerRadius = dp(14).toFloat()
            }
            setPadding(0, dp(10), 0, dp(10))
            Ui.press(this)
            setOnClickListener { toggleBatch() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
        })
        content.addView(batchBar)

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    internal fun refresh() {
        container.removeAllViews()
        val files = AttachmentStore.list(this)
        totalBar.text = getString(R.string.files_total, files.size, humanSize(files.sumOf { it.length() }))
        batchBtn.text = if (batchMode) getString(R.string.btn_cancel) else getString(R.string.files_batch_delete)
        batchBtn.setTextColor(if (batchMode) Ui.TEXT else Ui.DANGER)
        batchBtn.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (batchMode) Ui.TEXT else Ui.DANGER)
            cornerRadius = dp(14).toFloat()
        }
        emptyView.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        // 按类型分组: AI 产物单独成组(不再混入普通类型组), 其余按 mime 分
        val aiList = files.filter { isArtifact(it) }
        val nonAI = files.filter { !isArtifact(it) }
        val groups = listOf(
            getString(R.string.tab_ai) to aiList,
            getString(R.string.tab_video) to nonAI.filter { AttachmentStore.mimeOf(it.name).startsWith("video/") },
            getString(R.string.tab_image) to nonAI.filter { AttachmentStore.mimeOf(it.name).startsWith("image/") },
            getString(R.string.tab_audio) to nonAI.filter { AttachmentStore.mimeOf(it.name).startsWith("audio/") },
            getString(R.string.tab_other) to nonAI.filter {
                val m = AttachmentStore.mimeOf(it.name)
                !m.startsWith("video/") && !m.startsWith("image/") && !m.startsWith("audio/")
            }
        ).filter { it.second.isNotEmpty() }

        // 顶部类型 Tab: 描边胶囊按钮, 选中主题蓝高亮, 计数挪到 Tab 上
        tabRow.removeAllViews()
        tabRow.addView(typeTab(getString(R.string.tab_all), files.size, selectedType == null) {
            selectedType = null
            refresh()
        })
        for ((label, list) in groups) {
            tabRow.addView(typeTab(label, list.size, selectedType == label) {
                selectedType = label
                refresh()
            })
        }

        val shown = if (selectedType == null) groups else groups.filter { it.first == selectedType }
        for ((label, list) in shown) {
            for (f in list) {
                container.addView(fileCard(f), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(8)
                })
            }
        }
        batchBar.visibility = if (batchMode) View.VISIBLE else View.GONE
        batchActionBtn.text = getString(R.string.files_delete_selected, selected.size)
    }

    /** 是否为 AI 产物: 复用 ArtifactStore 判定(meta 带 artifact_name 标记才是产物) */
    internal fun isArtifact(f: File): Boolean = ArtifactStore.metaOf(this, f.name) != null

    /** 落库 fileName = <时间戳>_<uuid8>_<原名>, 展示时去前缀还原原始名 */
    internal fun displayName(fileName: String): String {
        val n = fileName.substringAfter('_').substringAfter('_')
        return if (n.isNotBlank()) n else fileName
    }

    internal fun humanSize(size: Long): String = when {
        size >= 1024 * 1024 -> String.format(Locale.US, "%.1fMB", size / 1024.0 / 1024.0)
        size >= 1024 -> String.format(Locale.US, "%.1fKB", size / 1024.0)
        else -> "${size}B"
    }

    internal fun fmtDuration(sec: Long): String {
        val s = sec % 60
        val m = sec / 60
        return if (m > 0) getString(R.string.files_dur_min_sec, m, s) else getString(R.string.files_dur_sec, s)
    }

    internal fun badgeOf(mime: String): String = when {
        mime.startsWith("video/") -> getString(R.string.tab_video)
        mime.startsWith("image/") -> getString(R.string.tab_image)
        mime.startsWith("audio/") -> getString(R.string.tab_audio)
        else -> getString(R.string.tab_other)
    }

    /** 文件类型对应图标资源（AI 产物由调用方换色） */
    internal fun iconResOf(mime: String): Int = when {
        mime.startsWith("video/") -> R.drawable.ic_upload_video
        mime.startsWith("image/") -> R.drawable.ic_upload_image
        mime.startsWith("audio/") -> R.drawable.ic_perm_mic
        else -> R.drawable.ic_upload_file
    }

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
