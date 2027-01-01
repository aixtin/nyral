package io.github.aixtin.nyral.files


import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.badgeOf
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.fmtDuration
import io.github.aixtin.nyral.app.lucideDownload
import io.github.aixtin.nyral.app.lucideEye
import io.github.aixtin.nyral.app.lucideTrash
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.R

/** 文件管理页卡片域(扩展): 类型 Tab/附件卡片/操作按钮 —— 自 FileListActivity.kt 拆出 */
/** 类型 Tab: 描边胶囊按钮, 未选中灰描边灰字, 选中主题蓝描边 + 浅蓝底; AI 产物 Tab 用紫色系 */
internal fun FileListActivity.typeTab(label: String, count: Int, selected: Boolean, onClick: () -> Unit): TextView {
    val isAI = label == getString(R.string.tab_ai)
    val c = if (isAI) FileListActivity.AI_COLOR else Ui.PRIMARY
    val cl = if (isAI) FileListActivity.AI_COLOR_LIGHT else Ui.PRIMARY_LIGHT
    return TextView(this).apply {
        text = "$label $count"
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(if (selected) c else Ui.SUB)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (selected) cl else Color.TRANSPARENT)
            setStroke(dp(1), if (selected) c else Ui.DIVIDER)
            cornerRadius = dp(16).toFloat()
        }
        setPadding(dp(14), dp(7), dp(14), dp(7))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        }
        isClickable = true
        Ui.press(this)
        setOnClickListener { onClick() }
    }
}

/** 附件卡片: 类型角标(+AI角标) + 显示名 + 大小/时长 + 操作行(查看/导出/删除) */
internal fun FileListActivity.fileCard(f: File): LinearLayout {
    val mime = AttachmentStore.mimeOf(f.name)
    val meta = try { AttachmentStore.metaOf(this, f.name)?.let { JSONObject(it) } } catch (e: Exception) { null }
    val durSec = meta?.optLong("durationSec", 0L) ?: 0L
    val disp = displayName(f.name)
    val isAI = isArtifact(f)
    val checked = selected.contains(f.name)
    // 白色圆角卡片 + 浅灰描边（批量选中时描边主题蓝）
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Ui.SURFACE)
            setStroke(dp(1), if (checked) Ui.PRIMARY else Ui.STROKE)
            cornerRadius = dp(16).toFloat()
        }
        isClickable = true
        Ui.press(this)
        setOnClickListener {
            if (batchMode) {
                if (selected.contains(f.name)) selected.remove(f.name) else selected.add(f.name)
                batchActionBtn.text = getString(R.string.files_delete_selected, selected.size)
                refresh()
            } else {
                openAttachment(f.name)
            }
        }
    // 卡片头: [勾选点] + 类型图标徽章 + 标题列 + 右侧角标, 正规横排行, 去掉 FrameLayout 悬浮 hack
    addView(LinearLayout(this@fileCard).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(10))
        if (batchMode) {
            addView(TextView(this@fileCard).apply {
                text = if (checked) "✓" else ""
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (checked) Ui.PRIMARY else Ui.DIVIDER)
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                }
            }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) })
        }
        addView(ImageView(this@fileCard).apply {
            setImageResource(iconResOf(mime))
            setColorFilter(if (isAI) FileListActivity.AI_COLOR else Ui.PRIMARY)
        }, LinearLayout.LayoutParams(dp(26), dp(26)))
        addView(LinearLayout(this@fileCard).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@fileCard).apply {
                text = disp
                textSize = 15f
                setTextColor(Ui.TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@fileCard).apply {
                text = buildString {
                    append(humanSize(f.length()))
                    if (durSec > 0) append("  ·  ${fmtDuration(durSec)}")
                    if (meta?.optInt("width", 0)?.takeIf { it > 0 } != null) {
                        append("  ·  ${meta.optInt("width")}x${meta.optInt("height")}")
                    }
                }
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(0, dp(2), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
            marginEnd = dp(8)
        })
        addView(LinearLayout(this@fileCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@fileCard).apply {
                text = badgeOf(mime)
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(Ui.PRIMARY)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Ui.PRIMARY_LIGHT)
                    setStroke(dp(1), Ui.PRIMARY)
                    cornerRadius = dp(10).toFloat()
                }
                setPadding(dp(8), dp(3), dp(8), dp(3))
            })
            if (isAI) {
                addView(TextView(this@fileCard).apply {
                    text = "AI"
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(FileListActivity.AI_COLOR)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(FileListActivity.AI_COLOR_LIGHT)
                        setStroke(dp(1), FileListActivity.AI_COLOR)
                        cornerRadius = dp(10).toFloat()
                    }
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4)
                })
            }
        })
    })
        addView(LinearLayout(this@fileCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(iconActionBtn(Ui.lucideEye(this@fileCard, Ui.PRIMARY, 16), getString(R.string.files_view), Ui.PRIMARY) {
                openAttachment(f.name)
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
            addView(iconActionBtn(Ui.lucideDownload(this@fileCard, Ui.PRIMARY, 16), getString(R.string.files_export), Ui.PRIMARY) {
                exportAttachment(f.name)
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
            addView(iconActionBtn(Ui.lucideTrash(this@fileCard, Ui.DANGER, 16), getString(R.string.files_delete), Ui.DANGER) {
                confirmDelete(f.name)
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        })
    }
}

/** 操作按钮: Lucide 图标 + 文字, 无边框幽灵按钮 */
internal fun FileListActivity.iconActionBtn(icon: android.graphics.drawable.BitmapDrawable, label: String, color: Int, onClick: () -> Unit): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        isClickable = true
        Ui.press(this)
        setOnClickListener { onClick() }
        addView(ImageView(this@iconActionBtn).apply {
            setImageDrawable(icon)
        })
        addView(TextView(this@iconActionBtn).apply {
            text = label
            textSize = 12f
            setTextColor(color)
            setPadding(dp(4), 0, 0, 0)
        })
    }
}
