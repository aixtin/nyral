package io.github.aixtin.nyral.chat

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.switch
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.files.dp

/** 聊天背景设置页效果卡(扩展): 模糊强度/顶栏透明/气泡透明度/整体提亮 合一卡行式排布, 解释小字全删 */
internal fun ChatBackgroundActivity.addEffectsCard(content: LinearLayout) {
    content.addView(Ui.groupLabel(this, getString(R.string.cb_group_effect)))
    val card = Ui.settingsCard(this)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
    }

    // ---- 模糊强度: 标题+值 / 滑条 ----
    box.addView(titleValueRow(getString(R.string.cb_blur_title)) { tv ->
        blurValText = tv
        refreshBlurText(currentBlur)
    })
    box.addView(SeekBar(this).apply {
        max = 48
        styleSeek(this)
        progress = currentBlur
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshBlurText(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                currentBlur = (seekBar?.progress ?: 1).coerceIn(1, 48)
                if (currentType == "custom") {
                    // 关键修复: 从保留的"未模糊原图"重算模糊, 而非对已模糊图再叠加(叠加会导致调低强度无效果)
                    val origF = File(filesDir, ChatBackgroundActivity.ORIG_FILE)
                    if (origF.exists()) {
                        val orig = decodeSampled(origF.absolutePath, 720)
                        if (orig != null) saveCustom(stackBlur(orig, currentBlur))
                    } else {
                        // 兼容旧数据(未保存原图): 退化为对现有图重糊一次
                        val f = File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
                        if (f.exists()) {
                            val src = decodeSampled(f.absolutePath, 720)
                            if (src != null) saveCustom(stackBlur(src, currentBlur))
                        }
                    }
                }
                saveState()
                Toast.makeText(this@addEffectsCard,
                    if (currentBlur <= 1) getString(R.string.cb_blur_original) else getString(R.string.cb_blur_level, currentBlur),
                    Toast.LENGTH_SHORT).show()
            }
        })
    })

    // ---- 顶栏与输入框栏透明: 三胶囊 / 透明度滑条 ----
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) }
        val modes = arrayOf("none", "alpha", "blur")
        barCells = Array(3) { TextView(this@addEffectsCard) }
        for (i in 0 until 3) {
            barCells[i] = TextView(this@addEffectsCard).apply {
                text = getString(arrayOf(R.string.cb_bar_none, R.string.cb_bar_alpha, R.string.cb_bar_blur)[i])
                gravity = Gravity.CENTER
                textSize = 13f
                setPadding(dp(6), dp(9), dp(6), dp(9))
                setOnClickListener {
                    currentBarMode = modes[i]
                    saveState()
                    refreshAll()
                }
                Ui.press(this)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = dp(10)
                }
            }
            addView(barCells[i])
        }
    })
    box.addView(titleValueRow(getString(R.string.cb_bar_alpha_title)) { tv ->
        barAlphaText = tv
        refreshBarAlphaText(100 - currentBarAlpha)
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
    })
    box.addView(SeekBar(this).apply {
        max = 100
        styleSeek(this)
        progress = 100 - currentBarAlpha
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshBarAlphaText(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                currentBarAlpha = 100 - (seekBar?.progress ?: 0).coerceIn(0, 100)
                saveState()
            }
        })
    })

    // ---- 消息气泡透明度: 标题+% / 滑条 ----
    box.addView(titleValueRow(getString(R.string.cb_group_msg_alpha)) { tv ->
        msgAlphaText = tv
        refreshMsgAlphaText(currentMsgAlpha)
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) }
    })
    box.addView(SeekBar(this).apply {
        max = 100
        styleSeek(this)
        progress = currentMsgAlpha
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshMsgAlphaText(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                currentMsgAlpha = (seekBar?.progress ?: 45).coerceIn(0, 100)
                saveState()
            }
        })
    })

    // ---- 整体提亮: 标题 + 自绘开关 ----
    box.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) }
        addView(Ui.itemTitle(this@addEffectsCard, getString(R.string.cb_wash_title)).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(Ui.switch(this@addEffectsCard).apply {
            isChecked = currentWash
            setOnCheckedChangeListener { checked ->
                currentWash = checked
                saveState()
            }
        })
    })

    card.addView(box)
    content.addView(card)
}

/** 卡内小节标题行: 左标题(加粗) + 右侧主色值(绑定刷新) */
private fun ChatBackgroundActivity.titleValueRow(title: String, bind: (TextView) -> Unit): LinearLayout {
    val r = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    r.addView(Ui.itemTitle(this, title).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    r.addView(TextView(this).apply {
        gravity = Gravity.END
        textSize = 14f
        setTextColor(Ui.PRIMARY)
        bind(this)
    })
    return r
}
