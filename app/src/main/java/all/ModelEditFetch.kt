package io.github.aixtin.nyral

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import io.github.aixtin.nyral.R
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** 点击「拉取」：子线程请求 {baseUrl}/models，成功后弹列表选择 */
internal fun ModelEditActivity.fetchModels() {
    val base = baseInput.text.toString().trim().trimEnd('/')
    val key = keyInput.text.toString().trim()
    if (base.isEmpty() || key.isEmpty()) {
        Toast.makeText(this, getString(R.string.toast_fill_base_and_key), Toast.LENGTH_SHORT).show()
        return
    }
    Toast.makeText(this, getString(R.string.toast_fetching_models), Toast.LENGTH_SHORT).show()
    Thread {
        val models = fetchModelsFromNetwork(base, key)
        uiScope.launch {
            when {
                models == null -> Toast.makeText(this@fetchModels, getString(R.string.toast_fetch_fail), Toast.LENGTH_SHORT).show()
                models.isEmpty() -> Toast.makeText(this@fetchModels, getString(R.string.toast_empty_models), Toast.LENGTH_SHORT).show()
                else -> showModelPicker(models)
            }
        }
    }.start()
}

/** OpenAI 兼容 GET /models，解析 data[].id；失败返回 null */
internal fun ModelEditActivity.fetchModelsFromNetwork(base: String, key: String): List<String>? {
    val jb = ApiClient.getJson(
        "$base/models",
        headers = authHeaders(key),
        connectMs = 10_000, readMs = 15_000,
    ).getOrNull() ?: return null
    val arr = jb.optJSONArray("data") ?: return emptyList()
    val list = mutableListOf<String>()
    for (i in 0 until arr.length()) {
        val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
        if (id.isNotEmpty()) list.add(id)
    }
    return list
}

/** 拉取模型多选弹窗: 每个模型 = 勾选 + 模型名 + 能力勾选（文本固定，其余独立开关）
 *  默认能力: 已有配置或按名称启发式猜测，用户可逐模型调整 */
internal fun ModelEditActivity.showModelPicker(models: List<String>) {
    val existing = selectedModels.toSet()
    val checked = BooleanArray(models.size) { i -> models[i] in existing }
    // 弹窗内能力勾选：模型名 → 能力集合
    val pickCaps = mutableMapOf<String, MutableSet<String>>()
    models.forEach { m ->
        pickCaps[m] = (selectedModelCaps[m] ?: ApiConfig.guessModelCaps(m)).toMutableSet()
    }
    val (dlg, box) = Ui.dialog(this, getString(R.string.dialog_pick_models))

    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    models.forEachIndexed { i, m ->
        val cb = Ui.check(this, checked[i]).apply { textSize = 11f }
        lateinit var row: LinearLayout
        fun styleRow() {
            row.background = Ui.roundedBorder(if (checked[i]) Ui.PRIMARY else Ui.DIVIDER, 12, 1, this@showModelPicker)
        }
        fun updateCb() {
            Ui.applyCheck(cb, checked[i], this@showModelPicker)
            styleRow()
        }
        // 模型名行（独立圆角描边框卡片，整卡可点切换选中）
        row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                checked[i] = !checked[i]
                updateCb()
            }
        }
        styleRow()
        Ui.press(row)
        row.addView(TextView(this).apply {
            text = m
            textSize = 14f
            setTextColor(Ui.TEXT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(cb)
        listBox.addView(row)

        // 能力 chips 行（独立开关，局部刷新不重建弹窗）
        val capsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        fun renderPickCapsRow() {
            capsRow.removeAllViews()
            val allCaps = listOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
            val caps = pickCaps.getOrPut(m) { mutableSetOf(ApiConfig.CAP_TEXT) }
            allCaps.forEach { cap ->
                val label = ApiConfig.capLabel(this, cap)
                val selected = cap in caps
                val chip = TextView(this@showModelPicker).apply {
                    text = label
                    textSize = 11f
                    Ui.chip(this, selected, this@showModelPicker, 14)
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    isClickable = cap != ApiConfig.CAP_TEXT
                    setOnClickListener {
                        if (cap == ApiConfig.CAP_TEXT) return@setOnClickListener
                        if (selected) caps.remove(cap) else caps.add(cap)
                        renderPickCapsRow()
                    }
                    Ui.press(this)
                }
                capsRow.addView(chip, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(6)
                })
            }
        }
        renderPickCapsRow()
        listBox.addView(capsRow)
    }
    box.addView(ScrollView(this).apply { addView(listBox) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))

    box.addView(Ui.primaryBtn(this, getString(R.string.dialog_ok)) {
        dlg.dismiss()
        selectedModels.clear()
        selectedModels.addAll(models.filterIndexed { i, _ -> checked[i] })
        // 同步能力：勾选的模型写入 selectedModelCaps，未勾选的移除
        selectedModelCaps.clear()
        selectedModels.forEach { m ->
            selectedModelCaps[m] = (pickCaps[m] ?: mutableSetOf(ApiConfig.CAP_TEXT)).toMutableSet()
        }
        if (modelInput.text.isNullOrBlank() && selectedModels.isNotEmpty()) modelInput.setText(selectedModels[0])
        renderSelectedModels()
        Toast.makeText(this, getString(R.string.toast_models_selected, selectedModels.size), Toast.LENGTH_SHORT).show()
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(12)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    })
    dlg.show()
}
