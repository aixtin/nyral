package io.github.aixtin.nyral.settings

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.Editable
import android.text.TextWatcher
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.files.UploadConfig
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.model.LimitsConfig
import io.github.aixtin.nyral.R

internal fun SettingsActivity.showDebugDialog() {
    val (dlg, box) = Ui.dialog(this, getString(R.string.settings_debug), maxHeightRatio = 0.8)
    val ctx = this@showDebugDialog
    val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    // 启用开关
    val swEnable = Ui.switch(ctx)
    swEnable.isChecked = DebugServer.isEnabled(ctx)
    swEnable.isEnabled = debuggable
    box.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_debug_enable)))
        })
        addView(swEnable)
    })

    // 局域网访问开关
    val swLan = Ui.switch(ctx)
    swLan.isChecked = DebugServer.lanEnabled(ctx)
    box.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(Ui.itemTitle(ctx, getString(R.string.settings_debug_lan)))
        })
        addView(swLan)
    })

    // 端口
    val portEdit = Ui.input(ctx, getString(R.string.settings_debug_port))
    portEdit.setText(DebugServer.port(ctx).toString())
    portEdit.inputType = android.text.InputType.TYPE_CLASS_NUMBER
    box.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        addView(Ui.itemTitle(ctx, getString(R.string.settings_debug_port)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(portEdit, LinearLayout.LayoutParams(dp(110), dp(42)))
    })

    // Token 展示 + 重置
    val tokenText = TextView(ctx).apply {
        text = DebugServer.token(ctx)
        textSize = 13f
        setTextColor(Ui.TEXT)
        setPadding(dp(4), dp(3), dp(4), dp(3))
        gravity = Gravity.CENTER_VERTICAL
    }
    box.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(Ui.itemTitle(ctx, getString(R.string.settings_debug_token)))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tokenText, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(0, dp(4), dp(8), 0) })
            addView(Ui.dangerBtn(ctx, getString(R.string.settings_debug_reset), {
                DebugServer.resetToken(ctx)
                tokenText.text = DebugServer.token(ctx)
                Toast.makeText(ctx, getString(R.string.settings_toast_token_reset), Toast.LENGTH_SHORT).show()
            }))
        })
    })

    // 动画慢放 + 悬浮慢放球（2026-10-02 从设置页移入调试弹窗）
    box.addView(buildAnimScaleRow())
    box.addView(buildSlowBallRow())

    fun syncState() {
        if (debuggable) {
            if (DebugServer.isEnabled(ctx) && swLan.isChecked != DebugServer.lanEnabled(ctx)) {
                // 仅显示刷新, 不在此处重启
            }
        }
    }

    swEnable.setOnCheckedChangeListener { on: Boolean ->
        DebugServer.setEnabled(ctx, on)
        if (on) {
            // 2026-10-30 修复: 开启开关原先只 stop 不 start, 服务永远起不来
            DebugServer.restart(ctx)
            // 端口/局域网变化需重启: 简单处理为关后重开才生效, 提示使用者
            if (debugSubtitleReady()) debugSubtitle.text = DebugServer.statusText(ctx)
            Toast.makeText(ctx, getString(R.string.settings_toast_debug_enabled), Toast.LENGTH_SHORT).show()
        } else {
            DebugServer.stop()
            if (debugSubtitleReady()) debugSubtitle.text = DebugServer.statusText(ctx)
        }
    }
    swLan.setOnCheckedChangeListener { on: Boolean ->
        DebugServer.setLan(ctx, on)
        if (DebugServer.isEnabled(ctx) && DebugServer.running()) {
            // 局域网开关变更需重启服务
            DebugServer.stop()
            DebugServer.restart(ctx)
        }
        if (debugSubtitleReady()) debugSubtitle.text = DebugServer.statusText(ctx)
    }
    portEdit.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) {
            val p = s.toString().trim().toIntOrNull()
            if (p != null && p in 1024..65535) DebugServer.setPort(ctx, p)
        }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })

    box.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
        val cParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        val hideBtn = Ui.dangerBtn(ctx, getString(R.string.settings_debug_hide), {
            DebugServer.hideDebug(this@showDebugDialog)
            if (debugBoxReady()) debugBox.visibility = View.GONE
            dlg.dismiss()
            android.widget.Toast.makeText(
                ctx, getString(R.string.settings_toast_debug_hidden), android.widget.Toast.LENGTH_SHORT
            ).show()
        })
        hideBtn.layoutParams = cParams
        addView(hideBtn)
        addView(LinearLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        val closeBtn = Ui.dialogCancelBtn(ctx, getString(R.string.settings_btn_close), { dlg.dismiss() })
        closeBtn.layoutParams = cParams
        addView(closeBtn)
    })

    syncState()
    dlg.show()
}

/** Token 统计弹窗: 顶部 主 AI / 辅助 AI tab 切换(同运行日志), 各自累计+今日, 支持清空(二次确认) */
internal fun SettingsActivity.showTokenStats() {
    val s = TokenStore.stats(this)
    val a = TokenStore.auxStats(this)
    val (dlg, box) = Ui.dialog(this, getString(R.string.settings_token), maxHeightRatio = 0.8)
    // 标题上移: 弹窗顶部 padding 18dp -> 10dp
    box.setPadding(box.paddingLeft, dp(10), box.paddingRight, box.paddingBottom)
    var isMain = true   // 当前 tab: true=主 AI, false=辅助 AI

    // ---- tab 行 ----
    val tabMain = TextView(this).apply {
        text = getString(R.string.settings_tab_main_ai)
        textSize = 14f
        gravity = Gravity.CENTER
        isClickable = true
        Ui.press(this)
    }
    val tabMem = TextView(this).apply {
        text = getString(R.string.settings_tab_mem_ai)
        textSize = 14f
        gravity = Gravity.CENTER
        isClickable = true
        Ui.press(this)
    }
    val tabRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = Ui.roundedBorder(Ui.DIVIDER, 12, 1, this@showTokenStats)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    tabRow.addView(tabMain, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
        setMargins(0, 0, dp(4), 0)
    })
    tabRow.addView(tabMem, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
        setMargins(dp(4), 0, 0, 0)
    })
    // 移除 Ui.dialog 标题下自动分割线; tab 行下不再补分割线, 上下均为描边卡片用间距分隔
    if (box.childCount >= 2) box.removeViewAt(1)
    box.addView(tabRow)

    // ---- 内容区: 随 tab 切换 ----
    val statsWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.roundedBorder(Ui.DIVIDER, 12, 1, this@showTokenStats)
        setPadding(dp(10), dp(6), dp(10), dp(6))
    }
    val stats = TextView(this).apply {
        textSize = 13f
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER_HORIZONTAL
    }
    statsWrap.addView(stats)
    box.addView(statsWrap, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(10) })

    fun syncTab() {
        updateTokenTab(tabMain, isMain)
        updateTokenTab(tabMem, !isMain)
    }
    fun render() {
        val tp: Long; val tc: Long; val cnt: Long; val dyp: Long; val dyc: Long
        if (isMain) {
            tp = s.totalPrompt; tc = s.totalCompletion; cnt = s.count
            dyp = s.dayPrompt; dyc = s.dayCompletion
        } else {
            tp = a.totalPrompt; tc = a.totalCompletion; cnt = a.count
            dyp = a.dayPrompt; dyc = a.dayCompletion
        }
        stats.text = buildString {
            append(getString(R.string.settings_stats_input, tp)).append("\n")
            append(getString(R.string.settings_stats_output, tc)).append("\n")
            append(getString(R.string.settings_stats_total, tp + tc)).append("\n")
            append(getString(R.string.settings_stats_count, cnt)).append("\n\n")
            append(getString(R.string.settings_stats_today_input, dyp)).append("\n")
            append(getString(R.string.settings_stats_today_output, dyc)).append("\n")
            append(getString(R.string.settings_stats_today_total, dyp + dyc))
        }
    }
    tabMain.setOnClickListener { isMain = true; syncTab(); render() }
    tabMem.setOnClickListener { isMain = false; syncTab(); render() }

    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
        addView(Ui.dangerBtn(this@showTokenStats, getString(R.string.settings_btn_clear), {
            val (dlg2, box2) = Ui.dialog(this@showTokenStats, getString(R.string.settings_dialog_clear_token))
            box2.addView(LinearLayout(this@showTokenStats).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
                val confirmBtn = Ui.dangerBtn(this@showTokenStats, getString(R.string.settings_btn_confirm_clear), {
                    TokenStore.clear(this@showTokenStats)
                    dlg2.dismiss()
                    dlg.dismiss()
                    if (tokenSubtitleReady()) tokenSubtitle.text = getString(R.string.settings_token_zero)
                })
                addView(confirmBtn)
                val cancelBtn = Ui.dialogCancelBtn(this@showTokenStats, getString(R.string.dialog_cancel), { dlg2.dismiss() })
                cancelBtn.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(10) }
                addView(cancelBtn)
            })
            dlg2.show()
        }))
        val closeBtn = Ui.dialogCancelBtn(this@showTokenStats, getString(R.string.settings_btn_close), { dlg.dismiss() })
        closeBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }
        addView(closeBtn)
    })

    syncTab()
    render()
    dlg.show()
}

/** Token 统计 tab 按钮样式: 选中蓝底白字, 未选中白底灰字(同运行日志) */
internal fun SettingsActivity.updateTokenTab(tv: TextView, selected: Boolean) {
    tv.setBackgroundResource(0)
    if (selected) {
        tv.background = Ui.rounded(Ui.PRIMARY, 10, this)
        tv.setTextColor(Color.WHITE)
    } else {
        tv.background = null
        tv.setTextColor(Ui.SUB)
    }
}

internal fun SettingsActivity.showUploadSizeEdit() {
    val (dlg, box) = Ui.dialog(this, getString(R.string.settings_dialog_upload_title))
    val input = Ui.input(this, getString(R.string.settings_hint_upload_example)).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        setText(UploadConfig.maxMb().toString())
        setSelection(text.length)
    }
    box.addView(input)
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
        addView(Ui.dialogCancelBtn(this@showUploadSizeEdit, getString(R.string.settings_btn_save), {
            val mb = input.text.toString().trim().toIntOrNull()
            if (mb == null || mb <= 0) {
                Toast.makeText(this@showUploadSizeEdit, getString(R.string.settings_toast_upload_invalid), Toast.LENGTH_SHORT).show()
                return@dialogCancelBtn
            }
            UploadConfig.setMaxMb(mb)
            if (uploadSizeSubReady()) uploadSizeSub.text = getString(R.string.settings_upload_size_sub, UploadConfig.maxMb())
            dlg.dismiss()
        }))
        val cancelBtn = Ui.dialogCancelBtn(this@showUploadSizeEdit, getString(R.string.dialog_cancel), { dlg.dismiss() })
        cancelBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }
        addView(cancelBtn)
    })
    dlg.show()
}

/** 上下文/工具轮次上限填数字(2026-12-29): 不设下限, 只拦空的和不是数字的 */
internal fun SettingsActivity.showContextLimitEdit() {
    showLimitEdit(R.string.settings_dialog_context_title, LimitsConfig.contextTokens()) { v ->
        LimitsConfig.setContextTokens(v)
        if (contextLimitSubReady()) contextLimitSub.text = getString(R.string.settings_context_limit_sub, LimitsConfig.contextTokens())
    }
}

internal fun SettingsActivity.showToolRoundsEdit() {
    showLimitEdit(R.string.settings_dialog_tool_rounds_title, LimitsConfig.toolRounds()) { v ->
        LimitsConfig.setToolRounds(v)
        if (toolRoundsSubReady()) toolRoundsSub.text = getString(R.string.settings_tool_rounds_sub, LimitsConfig.toolRounds())
    }
}

private fun SettingsActivity.showLimitEdit(titleRes: Int, current: Int, save: (Int) -> Unit) {
    val (dlg, box) = Ui.dialog(this, getString(titleRes))
    val input = Ui.input(this, current.toString()).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER
        setText(current.toString())
        setSelection(text.length)
    }
    box.addView(input)
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
        addView(Ui.dialogCancelBtn(this@showLimitEdit, getString(R.string.settings_btn_save), {
            val v = input.text.toString().trim().toIntOrNull()
            if (v == null) {
                Toast.makeText(this@showLimitEdit, getString(R.string.settings_toast_number_invalid), Toast.LENGTH_SHORT).show()
                return@dialogCancelBtn
            }
            save(v)
            dlg.dismiss()
        }))
        val cancelBtn = Ui.dialogCancelBtn(this@showLimitEdit, getString(R.string.dialog_cancel), { dlg.dismiss() })
        cancelBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }
        addView(cancelBtn)
    })
    dlg.show()
}
