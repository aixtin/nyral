package io.github.aixtin.nyral.model

import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch
import kotlin.math.ceil
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.R

/** 保存前连通性测试: 向 {base}/chat/completions 发最小请求.
 *  配置错误(401/403/404/400) -> canSave=false 阻止保存;
 *  余额不足(402/insufficient/balance) -> canSave=true 放行但提示;
 *  网络异常/超时 -> canSave=true 放行但提示无法验证. */
// 测的是表单里还没保存的值, 所以不用已保存配置的快照; 但整套在主线程一次取齐再进线程, 中途改表单也拼不乱
@Suppress("CyclomaticComplexMethod") // 存量: 余额/配置错/网络错的分型判定, 这轮只换了鉴权头来源
internal fun ModelEditActivity.testConnectivity(base: String, model: String, headers: Map<String, String>): ModelEditActivity.TestResult {
    val body = JSONObject().apply {
        put("model", model)
        put("messages", JSONArray().put(JSONObject().apply {
            put("role", "user")
            put("content", "hi")
        }))
        put("max_tokens", 1)
        put("stream", false)
    }
    val result = ApiClient.postJson(
        "$base/chat/completions", body.toString(),
        headers = headers,
        connectMs = 10_000, readMs = 20_000,
    )
    return when {
        result.isSuccess -> ModelEditActivity.TestResult(true, "")
        else -> {
            val e = result.exceptionOrNull()
            val h = e as? ApiClient.HttpError
            val lower = (h?.body ?: "").lowercase()
            val insufficient = h != null && (h.code == 402 || lower.contains("insufficient") ||
                lower.contains("balance") || lower.contains("余额") || lower.contains("欠费"))
            when {
                insufficient -> ModelEditActivity.TestResult(true, getString(R.string.toast_balance_insufficient))
                h != null -> ModelEditActivity.TestResult(false, "HTTP ${h.code}: ${h.body.take(150)}")
                else -> ModelEditActivity.TestResult(true, getString(R.string.toast_net_unverified, e?.message ?: getString(R.string.net_error)))
            }
        }
    }
}

/** 保存前先测试连通性, 通过才落库 */
internal fun ModelEditActivity.saveWithTest(setAsCurrent: Boolean, successMsg: String) {
    val base = baseInput.text.toString().trim().trimEnd('/')
    val key = keyInput.text.toString().trim()
    // 模型名未填但已选子模型时, 用第一个已选子模型(使用者显式配置, 非默认值)
    val model = modelInput.text.toString().trim().ifEmpty { selectedModels.firstOrNull() ?: "" }
    if (base.isEmpty() || model.isEmpty()) {
        Toast.makeText(this, getString(R.string.toast_fill_base_and_model), Toast.LENGTH_SHORT).show()
        return
    }
    val headers = authHeaders(key)
    Toast.makeText(this, getString(R.string.toast_testing), Toast.LENGTH_SHORT).show()
    Thread {
        val res = testConnectivity(base, model, headers)
        uiScope.launch {
            if (!res.canSave) {
                Toast.makeText(this@saveWithTest, getString(R.string.toast_test_fail, res.message), Toast.LENGTH_LONG).show()
                return@launch
            }
            val id = doSave(setAsCurrent) ?: return@launch
            val tip = if (res.message.isNotEmpty()) "$successMsg。${res.message}" else successMsg
            Toast.makeText(this@saveWithTest, tip, Toast.LENGTH_LONG).show()
            finish()
        }
    }.start()
}

internal fun ModelEditActivity.saveAndApply() {
    saveWithTest(true, getString(R.string.toast_saved_and_current))
}

/** 仅保存(不切换当前): 同样测试连通性, 避免存下不可用的配置 */
internal fun ModelEditActivity.saveOnly() {
    saveWithTest(false, getString(R.string.toast_saved))
}


/** 右上角"保存"下拉弹窗：PopupWindow 锚定保存按钮下方右对齐下拉（替代系统 PopupMenu 直角样式） */
internal fun ModelEditActivity.showSaveMenu() {
    if (savePopup?.isShowing == true) {
        dismissSaveMenu()
        return
    }
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = Ui.rounded(Ui.SURFACE, 14, this@showSaveMenu)
        elevation = dp(10).toFloat()
    }
    fun item(text: String, onClick: () -> Unit) {
        col.addView(TextView(this@showSaveMenu).apply {
            this.text = text
            textSize = 15f
            setTextColor(Ui.TEXT)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            isClickable = true
            setOnClickListener { dismissSaveMenu(); onClick() }
            Ui.press(this)
        })
    }
    val labelApply = getString(R.string.menu_save_apply)
    val labelOnly = if (isNew) getString(R.string.menu_add_only) else getString(R.string.menu_save_only)
    item(labelApply) { saveAndApply() }
    item(labelOnly) { saveOnly() }

    // 弹窗宽度：按文本实测宽度 + 左右 padding 贴合内容。
    // 不用 WRAP_CONTENT：本设备 PopupWindow 的 wrap 测量会把内容拉成全屏宽。
    val probe = TextView(this).apply { textSize = 15f }
    val textW = ceil(maxOf(probe.paint.measureText(labelApply), probe.paint.measureText(labelOnly))).toInt()
    val popW = textW + dp(52)
    val popH = dp(120)
    savePopup = PopupWindow(col, popW, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        elevation = dp(10).toFloat()
        isTouchable = true
        isOutsideTouchable = true
        setBackgroundDrawable(GradientDrawable())
        setTouchInterceptor { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) {
                val p = IntArray(2)
                saveBtn.getLocationOnScreen(p)
                val inBtn = e.rawX >= p[0] && e.rawX <= p[0] + saveBtn.width &&
                        e.rawY >= p[1] && e.rawY <= p[1] + saveBtn.height
                if (!inBtn) dismissSaveMenu()
            }
            false
        }
    }
    // 右对齐（xoff 使弹窗右缘对齐按钮右缘）；向下下拉，底部空间不足则自动上翻
    val xoff = saveBtn.width - popW
    val loc = IntArray(2)
    saveBtn.getLocationOnScreen(loc)
    val below = resources.displayMetrics.heightPixels - (loc[1] + saveBtn.height)
    val yoff = if (below < popH + dp(8)) -(popH + saveBtn.height + dp(6)) else dp(6)
    savePopup!!.showAsDropDown(saveBtn, xoff, yoff)
}

internal fun ModelEditActivity.dismissSaveMenu() {
    val p = savePopup ?: return
    p.dismiss()
    savePopup = null
}


/** 返回 provider id；失败返回 null */
internal fun ModelEditActivity.doSave(setAsCurrent: Boolean): String? {
    val base = baseInput.text.toString().trim()
    val key = keyInput.text.toString().trim()
    val model = modelInput.text.toString().trim().ifEmpty { selectedModels.firstOrNull() ?: "" }
    if (base.isEmpty() || model.isEmpty()) {
        Toast.makeText(this, getString(R.string.toast_fill_base_and_model), Toast.LENGTH_SHORT).show()
        return null
    }
    if (isNew) {
        val modelCapsMap = buildMap<String, Set<String>> {
            selectedModelCaps.forEach { (m, caps) -> if (m in selectedModels) put(m, caps.toSet()) }
            if (model.trim().isNotEmpty() && !containsKey(model.trim())) put(model.trim(), ApiConfig.guessModelCaps(model.trim()).toSet())
        }
        val id = ApiConfig.addCustomProvider(labelInput.text.toString().trim(), base, key, model, selectedModels, selectedEffort, selectedCaps, modelCapsMap, selectedAuthType, selectedAuthHeader.ifBlank { "Authorization" })
        if (setAsCurrent) ApiConfig.setCurrent(id)
        return id
    }
    val id = providerId ?: return null
    val caps = if (ApiConfig.providerById(id)?.isPreset == true) null else selectedCaps
    val modelCapsMap = if (ApiConfig.providerById(id)?.isPreset == true) null else buildMap<String, Set<String>> {
        selectedModelCaps.forEach { (m, caps) -> if (m in selectedModels) put(m, caps.toSet()) }
        if (model.trim().isNotEmpty() && !containsKey(model.trim())) put(model.trim(), ApiConfig.guessModelCaps(model.trim()).toSet())
    }
    ApiConfig.saveProvider(id, base, key, model, setAsCurrent, selectedModels, selectedEffort, caps, modelCapsMap, selectedAuthType, selectedAuthHeader.ifBlank { "Authorization" })
    return id
}

internal fun ModelEditActivity.delete() {
    val id = providerId ?: return
    ApiConfig.deleteProvider(id)
    Toast.makeText(this, getString(R.string.toast_deleted), Toast.LENGTH_SHORT).show()
    finish()
}
