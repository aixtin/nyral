package io.github.aixtin.nyral.update

import android.graphics.Color
import android.graphics.Typeface
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.lightBtn
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.memory.update

/** 更新页渲染：状态卡 / 内容卡 / 渠道卡 / 历史版本 / 页脚（UpdateActivity 扩展）。 */

/** 顶部状态卡：当前版本 / 最新版本 / 生效来源与实测耗时 */
internal fun UpdateActivity.buildStatus(
    snap: UpdateChecker.Snapshot?,
    latestTag: String?,
    hasUpdate: Boolean
) {
    val card = cardView()

    val head = TextView(this).apply {
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
    }
    when {
        loading && snap == null -> {
            head.text = getString(R.string.upd_checking)
            head.setTextColor(Ui.SUB)
        }
        snap == null -> {
            head.text = getString(R.string.upd_failed)
            head.setTextColor(Ui.DANGER)
        }
        hasUpdate -> {
            head.text = getString(R.string.upd_new_version, latestTag ?: "")
            head.setTextColor(Ui.PRIMARY)
        }
        else -> {
            head.text = getString(R.string.upd_up_to_date)
            head.setTextColor(Ui.TEXT)
        }
    }
    card.addView(head)

    card.addView(TextView(this).apply {
        text = getString(R.string.upd_current_fmt, current)
        textSize = 13f
        setTextColor(Ui.SUB)
        setPadding(0, dp(6), 0, 0)
    })

    if (snap != null) {
        card.addView(TextView(this).apply {
            text = getString(R.string.upd_source_fmt, snap.source.label, snap.latencyMs)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, dp(2), 0, 0)
        })
    }

    if (loading) {
        card.addView(TextView(this).apply {
            text = getString(R.string.upd_checking)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(0, dp(8), 0, 0)
        })
        if (snap != null) {
            // 已有缓存时刷新不阻断阅读，仅灰字提示
            card.removeViewAt(card.childCount - 1)
        }
    }

    if (snap == null) {
        val btn = Ui.lightBtn(this, getString(R.string.upd_retry)) { refresh(force = true) }
        card.addView(btn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
    }

    column.addView(card)
}

/** 更新内容卡：最新版 Release body（Markdown 轻量渲染） */
internal fun UpdateActivity.buildBody(r: UpdateChecker.Release) {
    column.addView(Ui.groupLabel(this, getString(R.string.upd_whats_new)))
    val card = cardView()

    val titleRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    titleRow.addView(TextView(this).apply {
        text = r.name.ifBlank { r.tag }
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Ui.TEXT)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    titleRow.addView(TextView(this).apply {
        text = shortDate(r.publishedAt)
        textSize = 12f
        setTextColor(Ui.SUB)
    })
    card.addView(titleRow)

    card.addView(bodyView(cleanBody(r)))
    column.addView(card)
}

/** 下载渠道卡：紧挨状态卡，三渠道横排一行，共用一句说明 */
internal fun UpdateActivity.buildChannels(
    latestTag: String?,
    hasUpdate: Boolean
) {
    val tag = latestTag ?: return
    if (!hasUpdate) return
    column.addView(Ui.groupLabel(this, getString(R.string.upd_download)))
    val card = cardView()

    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
        channelBtn(getString(R.string.upd_channel_official), true) {
            doDownload(UpdateChecker.Channel.OFFICIAL, tag)
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
    listOf(
        getString(R.string.upd_channel_github) to UpdateChecker.Channel.GITHUB,
        getString(R.string.upd_channel_gitee) to UpdateChecker.Channel.GITEE
    ).forEach { (label, ch) ->
        row.addView(
            channelBtn(label, false) { doDownload(ch, tag) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
        )
    }
    card.addView(row)

    card.addView(TextView(this).apply {
        text = getString(R.string.upd_download_hint)
        textSize = 12f
        setTextColor(Ui.SUB)
        setPadding(0, dp(10), 0, 0)
    })

    column.addView(card)
}

/** 渠道按钮：等宽等高，官方主色实心、其余浅蓝 */
internal fun UpdateActivity.channelBtn(text: String, solid: Boolean, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 14f
        isClickable = true
        gravity = Gravity.CENTER
        setTextColor(if (solid) Color.WHITE else Ui.PRIMARY)
        background = Ui.rounded(
            if (solid) Ui.PRIMARY else Ui.PRIMARY_LIGHT, 12, this@channelBtn
        )
        setPadding(dp(4), dp(11), dp(4), dp(11))
        Ui.press(this)
        setOnClickListener { onClick() }
    }

/** 历史版本：默认全部折叠，点开看该版日志（无下载入口，避免误装旧版） */
internal fun UpdateActivity.buildHistory(snap: UpdateChecker.Snapshot, latestTag: String?) {
    val history = snap.releases.filter { it.tag != latestTag }.take(15)
    if (history.isEmpty()) return
    column.addView(Ui.groupLabel(this, getString(R.string.upd_history)))
    val card = cardView()
    history.forEachIndexed { idx, r ->
        card.addView(historyRow(r))
    }
    column.addView(card)
}

internal fun UpdateActivity.historyRow(r: UpdateChecker.Release): LinearLayout {
    val wrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(10), 0, dp(10))
        isClickable = true
    }
    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    head.addView(TextView(this).apply {
        text = r.tag
        textSize = 15f
        setTextColor(Ui.TEXT)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    head.addView(TextView(this).apply {
        text = shortDate(r.publishedAt)
        textSize = 12f
        setTextColor(Ui.SUB)
    })
    val arrow = TextView(this).apply {
        text = if (expanded.contains(r.tag)) "\u2304" else "\u203A"
        textSize = 16f
        setTextColor(Ui.SUB)
        setPadding(dp(10), 0, 0, 0)
    }
    head.addView(arrow)
    wrap.addView(head)

    if (expanded.contains(r.tag)) {
        wrap.addView(bodyView(cleanBody(r), 12.5f))
    }

    wrap.setOnClickListener {
        if (expanded.contains(r.tag)) expanded.remove(r.tag) else expanded.add(r.tag)
        render()
    }
    return wrap
}

internal fun UpdateActivity.buildFooter(snap: UpdateChecker.Snapshot?) {
    val page = snap?.source?.page ?: UpdateChecker.Source.GITHUB.page
    val btn = Ui.lightBtn(this, getString(R.string.upd_all_releases)) { openUrl(page) }
    column.addView(btn, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(18)
    })
}

// ============================ 小组件 ============================

internal fun UpdateActivity.cardView(): LinearLayout = Ui.card(this).apply {
    setPadding(dp(16), dp(14), dp(16), dp(14))
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

internal fun UpdateActivity.bodyView(text: String, sizeSp: Float = 13.5f): TextView = TextView(this).apply {
    val blank = text.isBlank()
    setText(if (blank) getString(R.string.upd_empty_body) else markdown(text))
    textSize = sizeSp
    setTextColor(if (blank) Ui.SUB else Ui.TEXT)
    setLineSpacing(dp(3).toFloat(), 1f)
    movementMethod = LinkMovementMethod.getInstance()
    highlightColor = Color.TRANSPARENT
    setPadding(0, dp(8), 0, 0)
}


/** 尺寸换算。 */
internal fun UpdateActivity.dp(v: Int): Int = Ui.dp(this, v)
