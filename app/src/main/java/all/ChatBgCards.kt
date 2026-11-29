package io.github.aixtin.nyral

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** 聊天背景设置页三张设置卡(扩展): 模糊强度/顶栏透明/消息气泡透明度 —— 自 ChatBackgroundActivity.kt 拆出 */
internal fun ChatBackgroundActivity.addBlurCard(content: LinearLayout) {
    // 分组3: 模糊强度
    content.addView(Ui.groupLabel(this, getString(R.string.cb_group_blur)))
    val cardBlur = Ui.card(this)
    cardBlur.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(LinearLayout(this@addBlurCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.itemTitle(this@addBlurCard, getString(R.string.cb_blur_title)))
            blurValText = TextView(this@addBlurCard).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                }
                gravity = Gravity.END
                textSize = 14f
                setTextColor(Ui.PRIMARY)
            }
            addView(blurValText)
        })
        blurSeek = SeekBar(this@addBlurCard).apply {
            max = 48
            styleSeek(this)
            progress = currentBlur
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    refreshBlurText(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    currentBlur = (seekBar?.progress ?: 1).coerceIn(1, 48)
                    if (currentType == "custom") {
                        // 关键修复: 从保留的"未模糊原图"重算模糊, 而非对已模糊的 ChatBackgroundActivity.CUSTOM_FILE 再叠加(叠加会导致调低强度无效果)
                        val origF = File(filesDir, ChatBackgroundActivity.ORIG_FILE)
                        if (origF.exists()) {
                            val orig = decodeSampled(origF.absolutePath, 720)
                            if (orig != null) {
                                val blured = stackBlur(orig, currentBlur)
                                saveCustom(blured)   // 默认写 ChatBackgroundActivity.CUSTOM_FILE
                            }
                        } else {
                            // 兼容旧数据(未保存原图): 退化为对现有图重糊一次
                            val f = File(filesDir, ChatBackgroundActivity.CUSTOM_FILE)
                            if (f.exists()) {
                                val src = decodeSampled(f.absolutePath, 720)
                                if (src != null) {
                                    val blured = stackBlur(src, currentBlur)
                                    saveCustom(blured)
                                }
                            }
                        }
                    }
                    saveState()
                    Toast.makeText(this@addBlurCard,
                        if (currentBlur <= 1) getString(R.string.cb_blur_original) else getString(R.string.cb_blur_level, currentBlur),
                        Toast.LENGTH_SHORT).show()
                }
            })
        }
        addView(blurSeek)
        addView(Ui.itemSub(this@addBlurCard, getString(R.string.cb_blur_hint)))
    })
    content.addView(cardBlur)
}

internal fun ChatBackgroundActivity.addBarCard(content: LinearLayout) {
    // 分组5: 顶栏与输入框栏透明(消息区暂不支持)
    content.addView(Ui.groupLabel(this, getString(R.string.cb_group_bar)))
    val cardBar = Ui.card(this)
    cardBar.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        // 三选一: 不透明 / 普通透明 / 毛玻璃透明
        val modeRow = LinearLayout(this@addBarCard).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val modes = arrayOf("none", "alpha", "blur")
        barCells = Array(3) { TextView(this@addBarCard) }
        for (i in 0 until 3) {
            val idx = i
            barCells[idx] = TextView(this@addBarCard).apply {
                text = getString(arrayOf(R.string.cb_bar_none, R.string.cb_bar_alpha, R.string.cb_bar_blur)[idx])
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(Ui.TEXT)
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    currentBarMode = modes[idx]
                    saveState()
                    refreshAll()
                }
                Ui.press(this)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(10)
                }
            }
            modeRow.addView(barCells[idx])
        }
        addView(modeRow)
        // 透明度滑条 0-100: 左0不透明 右100全透明
        addView(LinearLayout(this@addBarCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.itemTitle(this@addBarCard, getString(R.string.cb_bar_alpha_title)))
            barAlphaText = TextView(this@addBarCard).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                }
                gravity = Gravity.END
                textSize = 14f
                setTextColor(Ui.PRIMARY)
            }
            addView(barAlphaText)
        })
        val alphaSeek = SeekBar(this@addBarCard).apply {
            max = 100
            styleSeek(this)
            progress = 100 - currentBarAlpha
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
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
        }
        addView(alphaSeek)
        addView(Ui.itemSub(this@addBarCard, getString(R.string.cb_bar_hint)))
    })
    content.addView(cardBar)
}

internal fun ChatBackgroundActivity.addMsgAlphaCard(content: LinearLayout) {
    // 分组4.5: 消息气泡透明度(全局, 0=不透明 100=全透明, 默认60; 图片/视频/文件不跟随)
    content.addView(Ui.groupLabel(this, getString(R.string.cb_group_msg_alpha)))
    val cardMsgAlpha = Ui.card(this)
    cardMsgAlpha.addView(LinearLayout(this@addMsgAlphaCard).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(LinearLayout(this@addMsgAlphaCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.itemTitle(this@addMsgAlphaCard, getString(R.string.cb_msg_alpha_title)))
            msgAlphaText = TextView(this@addMsgAlphaCard).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(8)
                }
                gravity = Gravity.END
                textSize = 14f
                setTextColor(Ui.PRIMARY)
            }
            addView(msgAlphaText)
        })
        val msgAlphaSeek = SeekBar(this@addMsgAlphaCard).apply {
            max = 100
            styleSeek(this)
            progress = currentMsgAlpha
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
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
        }
        addView(msgAlphaSeek)
        addView(Ui.itemSub(this@addMsgAlphaCard, getString(R.string.cb_msg_alpha_hint)))
    })
    content.addView(cardMsgAlpha)
}

// D5-10: 自定义背景整体提亮开关(默认开启): 白罩一层保证扁平文字可读, 关闭显示原图
internal fun ChatBackgroundActivity.addWashCard(content: LinearLayout) {
    content.addView(Ui.groupLabel(this, getString(R.string.cb_wash_group)))
    val cardWash = Ui.card(this)
    cardWash.addView(LinearLayout(this@addWashCard).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(14), dp(12), dp(14))
        addView(LinearLayout(this@addWashCard).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.itemTitle(this@addWashCard, getString(R.string.cb_wash_title)).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(Switch(this@addWashCard).apply {
                isChecked = currentWash
                setOnCheckedChangeListener { _, checked ->
                    currentWash = checked
                    saveState()
                }
            })
        })
        addView(Ui.itemSub(this@addWashCard, getString(R.string.cb_wash_hint)))
    })
    content.addView(cardWash)
}
