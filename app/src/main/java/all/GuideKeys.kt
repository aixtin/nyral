package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal fun GuideActivity.toggleHelp() {
    val hc = helpCard ?: return
    hc.visibility = if (hc.visibility == View.VISIBLE) View.GONE else View.VISIBLE
}

/** 各家服务商官网的 Key 获取地址 */
internal fun GuideActivity.keyUrlOf(p: ApiConfig.Provider): String = when (p.id) {
    "deepseek" -> "https://platform.deepseek.com/api_keys"
    "zhipu" -> "https://open.bigmodel.cn/usercenter/apikeys"
    "mimo" -> "https://mimo.xiaomi.com/"
    else -> ""
}

/** 测试连接：GET {base}/models，5s 超时 */
internal fun GuideActivity.testConnection(p: ApiConfig.Provider) {
    val key = pendingKeys[p.id].orEmpty()
    if (key.isEmpty()) {
        Toast.makeText(this, getString(R.string.guide_key_empty_hint), Toast.LENGTH_SHORT).show()
        return
    }
    connTv?.setTextColor(Ui.SUB)
    connTv?.text = getString(R.string.guide_testing)
    Thread {
        var ok = false
        var msg = ""
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            val reqB = Request.Builder().url(p.defaultBase.trimEnd('/') + "/models")
            when (p.authType) {
                "x-api-key" -> reqB.header("x-api-key", key)
                "header" -> reqB.header(p.authHeader.ifBlank { "Authorization" }, key)
                else -> reqB.header("Authorization", "Bearer $key")
            }
            client.newCall(reqB.build()).execute().use { resp ->
                ok = resp.code in 200..299
                if (!ok) {
                    msg = resp.body?.string()?.take(200) ?: "HTTP ${resp.code}"
                }
            }
        } catch (e: Exception) {
            msg = e.message ?: e.toString()
        }
        runOnUiThread {
            if (ok) {
                connTv?.setTextColor(Ui.OK)
                connTv?.text = getString(R.string.guide_test_ok)
            } else {
                connTv?.setTextColor(Ui.DANGER)
                connTv?.text = getString(R.string.guide_test_fail) + " " + msg
            }
        }
    }.start()
}

/** 完成：先自动校验连接；成功=写入拉取到的模型列表并完成；失败=弹「连接异常，是否继续？」 */
internal fun GuideActivity.doneWithCheck(p: ApiConfig.Provider, key: String) {
    connTv?.setTextColor(Ui.SUB)
    connTv?.text = getString(R.string.guide_testing)
    Thread {
        val models = fetchModelsFromNetwork(p, key)
        runOnUiThread {
            if (models != null && models.isNotEmpty()) {
                connTv?.setTextColor(Ui.OK)
                connTv?.text = getString(R.string.guide_test_ok)
                saveAndFinish(p, key, models)
            } else {
                showContinueDialog(p, key)
            }
        }
    }.start()
}

/** 连接成功：只落库当前选中模型（打分最优或用户替换），不带多余模型 */
internal fun GuideActivity.saveAndFinish(p: ApiConfig.Provider, key: String, models: List<String>) {
    val model = selectedModels[p.id] ?: models.firstOrNull() ?: p.defaultModel
    ApiConfig.saveProvider(p.id, p.defaultBase, key, model, true, models = listOf(model))
    finishGuide()
}

/** 连接失败：弹窗确认是否继续；继续则按当前输入强行保存（models 兜底默认模型） */
internal fun GuideActivity.showContinueDialog(p: ApiConfig.Provider, key: String) {
    val (dlg, box) = Ui.dialog(this, getString(R.string.guide_conn_error_confirm))
    box.addView(Ui.primaryBtn(this, getString(R.string.dialog_ok)) {
        dlg.dismiss()
        val model = selectedModels[p.id] ?: p.defaultModel
        ApiConfig.saveProvider(p.id, p.defaultBase, key, model, true, models = listOf(model))
        finishGuide()
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(12)
    })
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    })
    dlg.show()
}

/** 确认 Key 后自动拉取模型列表并打分选最优，更新模型行显示 */
internal fun GuideActivity.startFetchModels(p: ApiConfig.Provider) {
    val key = pendingKeys[p.id].orEmpty()
    if (key.isEmpty()) {
        Toast.makeText(this, getString(R.string.guide_key_empty_hint), Toast.LENGTH_SHORT).show()
        return
    }
    Toast.makeText(this, getString(R.string.toast_fetching_models), Toast.LENGTH_SHORT).show()
    Thread {
        val models = fetchModelsFromNetwork(p, key)
        runOnUiThread {
            if (models == null || models.isEmpty()) {
                connTv?.setTextColor(Ui.DANGER)
                connTv?.text = getString(R.string.toast_fetch_fail)
                Toast.makeText(this, getString(R.string.toast_fetch_fail), Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            fetchedModelsMap[p.id] = models
            val best = pickBestModel(models, p.defaultModel)
            selectedModels[p.id] = best
            modelInput?.text = best
            modelInput?.setTextColor(Ui.TEXT)
            connTv?.setTextColor(Ui.OK)
            connTv?.text = getString(R.string.guide_auto_best, getString(R.string.guide_test_ok))
        }
    }.start()
}

/** 替换模型：有实时列表直接弹单选；没有先拉取 */
internal fun GuideActivity.openReplaceModel(p: ApiConfig.Provider) {
    if (pendingKeys[p.id].orEmpty().isEmpty()) {
        Toast.makeText(this, getString(R.string.guide_key_empty_hint), Toast.LENGTH_SHORT).show()
        return
    }
    val cached = fetchedModelsMap[p.id]
    if (!cached.isNullOrEmpty()) {
        showGuideModelPicker(cached)
        return
    }
    Toast.makeText(this, getString(R.string.toast_fetching_models), Toast.LENGTH_SHORT).show()
    Thread {
        val models = fetchModelsFromNetwork(p, pendingKeys[p.id].orEmpty())
        runOnUiThread {
            if (models == null || models.isEmpty()) {
                Toast.makeText(this, getString(R.string.toast_fetch_fail), Toast.LENGTH_SHORT).show()
            } else {
                fetchedModelsMap[p.id] = models
                showGuideModelPicker(models)
            }
        }
    }.start()
}

/** 打分选最优：后缀词加权，pro/max 旗舰优先、flash/lite 垫底；同分优先内置默认 */
internal fun GuideActivity.pickBestModel(models: List<String>, preferred: String): String {
    fun score(m: String): Int {
        val s = m.lowercase()
        var sc = 0
        // 供应商特例(2026-10-18): 该供应商新版 flash 已全面超越 pro 且把 pro 路由到 flash, 引导页须默认选 flash
        if (s.contains("deepseek") && s.contains("flash")) return 10
        if (listOf("pro", "max", "plus", "ultra", "premium", "reasoner", "thinking", "think", "r1", "o1").any { s.contains(it) }) sc += 3
        if (listOf("vision", "vl", "omni", "multimodal").any { s.contains(it) }) sc += 1
        if (Regex("v?[0-9]+").containsMatchIn(s)) sc += 1
        if (listOf("flash", "lite", "mini", "small", "base", "chat", "instruct", "fast").any { s.contains(it) }) sc -= 1
        return sc
    }
    var best = models.firstOrNull() ?: preferred
    var bestScore = Int.MIN_VALUE
    for (m in models) {
        val sc = score(m)
        if (sc > bestScore) {
            bestScore = sc
            best = m
        }
    }
    if (preferred in models && score(preferred) >= bestScore) best = preferred
    return best
}

/** OpenAI 兼容 GET /models，解析 data[].id；失败返回 null */
internal fun GuideActivity.fetchModelsFromNetwork(p: ApiConfig.Provider, key: String): List<String>? {
    return try {
    val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    val reqB = Request.Builder().url(p.defaultBase.trimEnd('/') + "/models")
    when (p.authType) {
        "x-api-key" -> reqB.header("x-api-key", key)
        "header" -> reqB.header(p.authHeader.ifBlank { "Authorization" }, key)
        else -> reqB.header("Authorization", "Bearer $key")
    }
    val body = client.newCall(reqB.build()).execute().use { resp ->
        if (resp.code in 200..299) resp.body?.string() else null
    }
    if (body == null) return null
    val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
    val list = mutableListOf<String>()
    for (i in 0 until arr.length()) {
        val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
        if (id.isNotEmpty()) list.add(id)
    }
        list
    } catch (e: Exception) {
        null
    }
}

/** 模型替换单选弹窗：点某行立即选中替换；取消则保持原选择 */
internal fun GuideActivity.showGuideModelPicker(models: List<String>) {
    val current = selectedModels[selectedProvider?.id] ?: ""
    val (dlg, box) = Ui.dialog(this, getString(R.string.guide_pick_one_model))
    val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    models.forEach { m ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            background = Ui.roundedBorder(if (m == current) Ui.PRIMARY else Ui.DIVIDER, 12, 1, this@showGuideModelPicker)
            setOnClickListener {
                dlg.dismiss()
                selectedModels[selectedProvider?.id.orEmpty()] = m
                modelInput?.text = m
                modelInput?.setTextColor(Ui.TEXT)
                Toast.makeText(this@showGuideModelPicker, getString(R.string.model_selected, m), Toast.LENGTH_SHORT).show()
            }
        }
        Ui.press(row)
        row.addView(TextView(this).apply {
            text = m
            textSize = 14f
            setTextColor(Ui.TEXT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        listBox.addView(row)
    }
    box.addView(ScrollView(this).apply { addView(listBox) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))
    box.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { dlg.dismiss() }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    })
    dlg.show()
}

/** 结束配置：标记已完成，进入第4步「完成与设置」（授权 + 模式选择） */
internal fun GuideActivity.finishGuide() {
    step3SourceStep = step
    prefs().edit()
        .putBoolean("privacy_accepted", true)
        .putBoolean("guide_done", true)
        .putInt("policy_version", Agreements.POLICY_VERSION)
        .apply()
    (application as NyralApp).initUmengAfterConsent()
    showStep(3)
}
