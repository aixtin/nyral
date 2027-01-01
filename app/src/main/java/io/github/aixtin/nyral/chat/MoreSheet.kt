package io.github.aixtin.nyral.chat

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.UiMotion
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.refreshGateButtons
import io.github.aixtin.nyral.app.refreshStatusStrip
import io.github.aixtin.nyral.app.refreshVoiceButton
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.gate.SecurityConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.hasUsableCamera
import io.github.aixtin.nyral.launchCamera
import io.github.aixtin.nyral.pickFile
import io.github.aixtin.nyral.pickMedia

/**
 * 加号抽屉(2026-12-14, 对齐设计稿 input-drawer.html):
 * 底栏 + 白圆钮唤起的底部白卡抽屉, 分组按日常频率排序:
 *   附件(拍照/相册/文件) → 门禁(三段等宽) → 思考强度(声明式 chips 横滑) → 切换模型(层级列表)。
 * 无"完成/取消"按钮: 点选即时生效; 门禁/思考强度就地刷新选中态不关闭,
 * 附件与模型切换属于"离开当前页"的动作, 选中后关抽屉。
 * 模型层级区(厂商行展开子模型+能力 chips)由 MainUiModelPopup 迁入, 交互保持一致。
 */
internal fun MainActivity.showMoreSheet() {
    val dlg = Dialog(this)
    var expandedId: String? = null
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun rebuild() {
        box.removeAllViews()
        val caps = ApiConfig.snapshot().capabilities
        val cameraOk = hasUsableCamera()
        val albumOk = ApiConfig.CAP_IMAGE in caps || ApiConfig.CAP_VIDEO in caps

        // ---- 快捷附件: 三格均分, 只留 52dp 圆角图标 ----
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(Ui.SP3), 0, dp(Ui.SP2))
        }
        fun tile(icon: Int, label: String, enabled: Boolean, hint: String, action: () -> Unit) {
            val t = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                contentDescription = label
                alpha = if (enabled) 1f else 0.4f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                Ui.press(this)
                setOnClickListener {
                    if (enabled) {
                        dlg.dismiss()
                        action()
                    } else {
                        Toast.makeText(this@showMoreSheet, hint, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            t.addView(ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(Ui.TEXT)
                setPadding(dp(15), dp(15), dp(15), dp(15))
                background = rounded(dp(18), Ui.INPUT_BG)
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            })
            quick.addView(t)
        }
        tile(R.drawable.ic_upload_camera, getString(R.string.attach_menu_camera),
            cameraOk && ApiConfig.CAP_IMAGE in caps,
            if (cameraOk) getString(R.string.mui_toast_cap_unsupported) else getString(R.string.toast_no_camera)
        ) { launchCamera() }
        tile(R.drawable.ic_upload_image, getString(R.string.attach_menu_album),
            albumOk, getString(R.string.mui_toast_cap_unsupported)) { pickMedia() }
        tile(R.drawable.ic_upload_file, getString(R.string.attach_menu_file), true, "") { pickFile() }
        box.addView(quick)

        fun sectionLabel(s: String) {
            box.addView(TextView(this).apply {
                text = s
                textSize = 12f
                setTextColor(Ui.SUB)
                setPadding(dp(2), dp(Ui.SP3), 0, dp(Ui.SP2))
            })
        }

        // ---- 门禁: 三段等宽, 点选即时生效不关闭 ----
        sectionLabel(getString(R.string.gate_title))
        val gateRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val curGate = SecurityConfig.dangerMode(this)
        listOf("strict", "auto", "off").forEach { mode ->
            val sel = mode == curGate
            gateRow.addView(TextView(this).apply {
                text = getString(when (mode) {
                    "strict" -> R.string.gate_mode_strict
                    "auto" -> R.string.gate_mode_auto
                    else -> R.string.gate_mode_off
                })
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(if (sel) Color.WHITE else Ui.PRIMARY)
                background = rounded(dp(14), if (sel) Ui.PRIMARY else Ui.PRIMARY_LIGHT)
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                    marginEnd = if (mode == "off") 0 else dp(Ui.SP2)
                }
                setOnClickListener {
                    SecurityConfig.setDangerMode(this@showMoreSheet, mode)
                    refreshGateButtons()
                    rebuild()
                }
                Ui.press(this)
            })
        }
        box.addView(gateRow)

        // ---- 思考强度: 声明式 chips(不支持的档位不显示), 单行横滑可超屏 ----
        val curId = ApiConfig.providerId()
        val curP = ApiConfig.providerById(curId)
        val manual = curP?.isPreset != true
        val levels = if (manual) ApiConfig.THINK_LEVEL_KEYS
            else ApiConfig.thinkingLevelsOf(curId, ApiConfig.currentModelOf(curId))
        val curEffort = ApiConfig.thinkingEffortOf(curId)
        val eff = if (levels.any { it == curEffort }) curEffort else ApiConfig.THINK_AUTO
        sectionLabel(getString(R.string.mui_think_intensity))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        levels.forEach { key ->
            val sel = key == eff
            chips.addView(TextView(this).apply {
                text = ApiConfig.thinkLabel(context, key)
                textSize = 13f
                setPadding(dp(Ui.SP4), dp(Ui.SP2), dp(Ui.SP4), dp(Ui.SP2))
                setTextColor(if (sel) Color.WHITE else Ui.PRIMARY)
                background = rounded(dp(13), if (sel) Ui.PRIMARY else Ui.PRIMARY_LIGHT)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(Ui.SP2)
                }
                setOnClickListener {
                    ApiConfig.setThinkingEffort(curId, key)
                    rebuild()
                }
                Ui.press(this)
            })
        }
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })

        // ---- 切换模型: 厂商行展开子模型, 子模型下挂能力 chips ----
        sectionLabel(getString(R.string.more_switch_model))
        val providers = ApiConfig.providers().filter { p -> p.type == "local" || p.key.isNotBlank() }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        providers.forEach { p ->
            val isCur = p.id == curId
            val curModel = ApiConfig.currentModelOf(p.id)
            val hasSub = p.models.isNotEmpty()
            val expanded = p.id == expandedId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                background = if (isCur) rounded(dp(10), Ui.INPUT_BG) else null
                setOnClickListener {
                    if (!hasSub) {
                        ApiConfig.setCurrent(p.id)
                        dlg.dismiss()
                        refreshVoiceButton()
                        refreshStatusStrip()
                    } else {
                        expandedId = if (expanded) null else p.id
                        rebuild()
                    }
                }
                Ui.press(this)
            }
            row.addView(TextView(this).apply {
                text = p.label
                textSize = 14f
                setPadding(dp(Ui.SP4), dp(Ui.SP3), dp(Ui.SP2), dp(Ui.SP3))
                setTextColor(if (isCur) Ui.PRIMARY else Ui.TEXT)
                // 单行省略: 第三方字体/系统字体放大下也不会把行撑高
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = if (hasSub) curModel else ""
                textSize = 12f
                setTextColor(Ui.SUB)
                // 字体/显示大小无关: 交给系统按实际宽度中间省略, 不再数字符
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
            })
            row.addView(TextView(this).apply {
                text = if (hasSub) (if (expanded) "⌄" else "›") else ""
                textSize = 16f
                setPadding(dp(Ui.SP2), 0, dp(Ui.SP4), 0)
                setTextColor(Ui.SUB)
            })
            list.addView(row)
            if (expanded && hasSub) {
                p.models.forEach { m ->
                    val isCurModel = isCur && m == curModel
                    val mcaps = ApiConfig.modelCapabilities(p.id, m)
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        isClickable = true
                        background = if (isCurModel) rounded(dp(10), Ui.INPUT_BG) else null
                        setOnClickListener {
                            ApiConfig.setSelectedModel(p.id, m)
                            ApiConfig.setCurrent(p.id)
                            dlg.dismiss()
                            refreshVoiceButton()
                            refreshStatusStrip()
                        }
                        Ui.press(this)
                    }
                    item.addView(TextView(this).apply {
                        text = m
                        textSize = 13f
                        setPadding(dp(28), dp(Ui.SP2), dp(Ui.SP4), dp(2))
                        setTextColor(if (isCurModel) Ui.PRIMARY else Ui.TEXT)
                    })
                    val capsRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(28), dp(2), dp(Ui.SP4), dp(Ui.SP2))
                    }
                    listOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO,
                        ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL).forEach { cap ->
                        if (cap in mcaps) {
                            capsRow.addView(TextView(this).apply {
                                text = ApiConfig.capLabel(context, cap)
                                textSize = 11.5f
                                setTextColor(Ui.TEXT)
                                background = rounded(dp(10), Ui.SURFACE)
                                setPadding(dp(Ui.SP2), dp(4), dp(Ui.SP2), dp(4))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(Ui.SP1) }
                            })
                        }
                    }
                    item.addView(HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled = false
                        addView(capsRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    list.addView(item)
                }
            }
        }
        box.addView(list)
    }

    // 抓手 + 标题 + 可滚动内容; 白卡顶部 28dp 圆角, 对齐设计稿
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(Ui.SP2), dp(18), dp(Ui.SP4))
        background = GradientDrawable().apply {
            setColor(Ui.BG)
            val r = dp(28).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }
    sheet.addView(View(this).apply {
        background = rounded(dp(3), 0xFFD9DBE2.toInt())
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(Ui.SP2)
        }
    })
    sheet.addView(TextView(this).apply {
        text = getString(R.string.more_actions)
        textSize = 17f
        setTextColor(Ui.TEXT)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, 0, 0, dp(Ui.SP1))
    })
    val scroll = ScrollView(this).apply {
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(box)
    }
    sheet.addView(scroll)
    rebuild()
    dlg.setContentView(sheet)
    dlg.window?.apply {
        setGravity(Gravity.BOTTOM)
        setBackgroundDrawableResource(android.R.color.transparent)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        attributes = attributes.apply { dimAmount = 0.28f }
    }
    dlg.setCanceledOnTouchOutside(true)
    dlg.show()
    // 高度上限=屏高 86%, 超出在卡片内部滚动, 不把抽屉撑出屏幕
    dlg.window?.apply {
        val maxH = (resources.displayMetrics.heightPixels * 0.86f).toInt()
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, minOf(sheet.measuredHeight, maxH))
        // 上浮淡入, 不做复杂滑轨动画
        sheet.translationY = dp(24).toFloat()
        sheet.alpha = 0f
        sheet.animate().translationY(0f).alpha(1f).setDuration(UiMotion.DURATION_JELLY_IN)
            .setInterpolator(UiMotion.easeOut()).start()
    }
}
