package io.github.aixtin.nyral.model

import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.chip
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.lucideTrash
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.roundedBorder
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R

/** 渲染已选子模型列表：每个模型 = 模型名 + ✕ 移除 + 能力勾选/标注
 *  手动模型: 每行下可独立勾选能力（文本固定，图片/视频/音频/工具调用独立开关）
 *  预设模型: 每行下只读标注能力（查内置表） */
internal fun ModelEditActivity.renderSelectedModels() {
    modelsContainer.removeAllViews()
    if (selectedModels.isEmpty()) {
        modelsContainer.addView(TextView(this).apply {
            text = getString(R.string.hint_no_submodel)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(dp(2), dp(6), 0, dp(6))
        })
        return
    }
    val p = providerId?.let { ApiConfig.providerById(it) }
    val manual = isNew || p?.isPreset != true
    selectedModels.forEach { m ->
        // 描边框卡片：模型名 + 能力 chips 整体包进卡片，✕ 放卡片右侧垂直居中
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = Ui.roundedBorder(Ui.DIVIDER, 12, 1, this@renderSelectedModels)
            setPadding(dp(12), dp(8), dp(4), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        // 左侧内容容器（模型名行 + 能力 chips 行）
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        body.addView(TextView(this).apply {
            text = m
            textSize = 13f
            setTextColor(Ui.TEXT)
        })
        // 能力行：手动可勾选，预设只读标注
        val capsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(0), dp(4), dp(0), dp(0))
        }
        val modelCaps: Set<String> = if (manual) {
            selectedModelCaps.getOrPut(m) { mutableSetOf(ApiConfig.CAP_TEXT) }
        } else {
            ApiConfig.modelCapabilities(providerId ?: "", m)
        }
        val allCaps = listOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        allCaps.forEach { cap ->
            val label = ApiConfig.capLabel(this, cap)
            val selected = cap in modelCaps
            val chip = TextView(this).apply {
                text = label
                textSize = 11f
                Ui.chip(this, selected, this@renderSelectedModels, 14)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                isClickable = manual && cap != ApiConfig.CAP_TEXT
                setOnClickListener {
                    if (!manual || cap == ApiConfig.CAP_TEXT) return@setOnClickListener
                    val caps = selectedModelCaps.getOrPut(m) { mutableSetOf(ApiConfig.CAP_TEXT) }
                    if (selected) caps.remove(cap) else caps.add(cap)
                    renderSelectedModels()
                }
                Ui.press(this)
            }
            capsRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(6)
            })
        }
        body.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(capsRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(body)
        // 右侧 ✕：相对整卡垂直居中
        card.addView(android.widget.ImageView(this).apply {
            setImageDrawable(Ui.lucideTrash(this@renderSelectedModels, Ui.DANGER, 16))
            setPadding(dp(8), dp(4), dp(16), dp(4))
            setOnClickListener {
                selectedModels.remove(m)
                selectedModelCaps.remove(m)
                renderSelectedModels()
            }
            Ui.press(this)
        })
        modelsContainer.addView(card)
    }
}

/** 渲染思考强度档位 chips（手动模型=全量 7 档，不校验实际支持；预设模型=按能力动态出档） */
internal fun ModelEditActivity.renderEffortSelector() {
    effortContainer.removeAllViews()
    val id = providerId ?: ""
    val model = modelInput.text.toString().trim().ifEmpty { selectedModels.firstOrNull() ?: "" }
    val p = providerId?.let { ApiConfig.providerById(it) }
    val manual = isNew || p?.isPreset != true
    // 手动模型：自动/关闭/开启/低/中/高/超高 全给，先不管实际有没有用
    val levels = if (manual) ApiConfig.THINK_LEVEL_KEYS else ApiConfig.thinkingLevelsOf(id, model)
    // 已保存档位不在当前可用列表时（如切换模型后）回退高亮"自动"，避免无选中
    val eff = if (levels.any { it == selectedEffort }) selectedEffort else ApiConfig.THINK_AUTO
    levels.forEach { key ->
        val selected = key == eff
        val chip = TextView(this).apply {
            text = ApiConfig.thinkLabel(context, key)
            textSize = 12f
            Ui.chip(this, selected, this@renderEffortSelector, 16)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true
            setOnClickListener {
                selectedEffort = key
                renderEffortSelector()
            }
        }
        effortContainer.addView(chip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
    }
}

/** 渲染鉴权方式 chips：bearer / x-api-key / 自定义 Header */
internal fun ModelEditActivity.renderAuthTypeSelector() {
    authTypeContainer.removeAllViews()
    val types = listOf(
        "bearer" to "Bearer",
        "x-api-key" to "x-api-key",
        "header" to getString(R.string.auth_header_custom)
    )
    types.forEach { (key, name) ->
        val selected = key == selectedAuthType
        val chip = TextView(this).apply {
            text = name
            textSize = 12f
            Ui.chip(this, selected, this@renderAuthTypeSelector, 16)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true
            setOnClickListener {
                selectedAuthType = key
                renderAuthTypeSelector()
            }
            Ui.press(this)
        }
        authTypeContainer.addView(chip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
    }
}

/** 按当前认证类型构造鉴权头（供 ApiClient 统一请求使用） */
internal fun ModelEditActivity.authHeaders(key: String): Map<String, String> =
    ModelSnapshot.authHeadersFor(selectedAuthType, selectedAuthHeader, key)

/** 渲染模型能力 chips：预设=只读徽标；自定义=可勾选（文本必选固定） */
internal fun ModelEditActivity.renderCapSelector() {
    capsContainer.removeAllViews()
    val p = providerId?.let { ApiConfig.providerById(it) }
    val presetLocked = !isNew && p?.isPreset == true
    if (!presetLocked) {
        // 手动模型：能力按每个模型独立勾选，见下方「模型列表」
        capsContainer.addView(TextView(this).apply {
            text = getString(R.string.hint_caps_per_model)
            textSize = 12f
            setTextColor(Ui.SUB)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        })
        return
    }
    val caps: List<String> = ApiConfig.modelCapabilities(providerId ?: "", modelInput.text.toString().trim()).toList()
    caps.forEach { cap ->
        val label = ApiConfig.capLabel(this, cap)
        val selected = cap in selectedCaps
        val chip = TextView(this).apply {
            text = label
            textSize = 12f
            Ui.chip(this, selected, this@renderCapSelector, 16)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = !presetLocked
            setOnClickListener {
                if (presetLocked || cap == ApiConfig.CAP_TEXT) return@setOnClickListener
                if (selected) selectedCaps.remove(cap) else selectedCaps.add(cap)
                renderCapSelector()
            }
            Ui.press(this)
        }
        capsContainer.addView(chip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
    }
}

/** 点击「拉取」：子线程请求 {baseUrl}/models，成功后弹列表选择 */
