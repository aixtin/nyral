package io.github.aixtin.nyral.memory

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.launch
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.applyCheck
import io.github.aixtin.nyral.app.check
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.model.ApiClient
import io.github.aixtin.nyral.R

/** 点击「拉取」：子线程请求 {baseUrl}/models，成功后弹列表选择 */
internal fun MemModelConfigActivity.fetchModels() {
    val base = baseInput.text.toString().trim().trimEnd('/')
    val key = keyInput.text.toString().trim()
    if (base.isEmpty() || key.isEmpty()) {
        Toast.makeText(this, getString(R.string.mmcfg_20), Toast.LENGTH_SHORT).show()
        return
    }
    val headers = formAuthHeaders(key)
    Toast.makeText(this, getString(R.string.mmcfg_21), Toast.LENGTH_SHORT).show()
    Thread {
        val models = fetchModelsFromNetwork(base, headers)
        uiScope.launch {
            when {
                models == null -> Toast.makeText(this@fetchModels, getString(R.string.mmcfg_22), Toast.LENGTH_SHORT).show()
                models.isEmpty() -> Toast.makeText(this@fetchModels, getString(R.string.mmcfg_23), Toast.LENGTH_SHORT).show()
                else -> showModelPicker(models)
            }
        }
    }.start()
}

@Suppress("ReturnCount") // 存量: 请求失败/无 data/正常 各一条出口
internal fun MemModelConfigActivity.fetchModelsFromNetwork(base: String, headers: Map<String, String>): List<String>? {
    val jb = ApiClient.getJson(
        "$base/models",
        headers = headers,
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

internal fun MemModelConfigActivity.showModelPicker(models: List<String>) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.mmcfg_24))
    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val checked = BooleanArray(models.size)
    models.forEachIndexed { i, m ->
        val cb = Ui.check(this, checked[i])
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(2), dp(10), dp(2), dp(10))
            setOnClickListener {
                checked[i] = !checked[i]
                Ui.applyCheck(cb, checked[i])
            }
            Ui.press(this)
        }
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
    }
    box.addView(ScrollView(this).apply { addView(listBox) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))

    box.addView(Ui.primaryBtn(this, getString(R.string.mmcfg_25)) {
        dlg.dismiss()
        val picked = models.filterIndexed { i, _ -> checked[i] }
        if (picked.isNotEmpty()) modelInput.setText(picked.first())
        Toast.makeText(this, getString(R.string.mmcfg_30, picked.size), Toast.LENGTH_SHORT).show()
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(12)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.mmcfg_26)) { dlg.dismiss() }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    })
    dlg.show()
}

