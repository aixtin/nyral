package io.github.aixtin.nyral.model

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.fieldLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.lightBtn
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R


/**
 * 单个模型 Provider 编辑页 — 与主页统一视觉（灰底 + 白色圆角卡片 + 圆角输入框）
 * - 编辑已有：预填当前配置，可改 base/key/model
 * - 新增：自定义 label + base/key/model，保存即加入列表并设为当前
 * - 自定义 Provider 支持删除
 */
class ModelEditActivity : Activity() {
    internal val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    companion object {
        const val EXTRA_PROVIDER_ID = "provider_id"
        const val EXTRA_IS_NEW = "is_new"
    }

    internal lateinit var labelInput: EditText
    internal lateinit var baseInput: EditText
    internal lateinit var keyInput: EditText
    internal lateinit var modelInput: EditText

    internal var providerId: String? = null
    internal var isNew = false
    /** 当前已选子模型集合（多选结果）；保存时写入该供应商 models */
    internal val selectedModels = mutableListOf<String>()
    /** 思考强度档位（六档 THINK_*） */
    internal var selectedEffort: String = ApiConfig.THINK_AUTO
    /** 模型能力勾选（CAP_*；预设只读） */
    internal val selectedCaps = mutableSetOf<String>()
    /** 模型级能力：子模型名 → 能力集合（手动模型逐模型独立勾选；默认仅文本） */
    internal val selectedModelCaps = mutableMapOf<String, MutableSet<String>>()
    /** 鉴权方式：bearer / x-api-key / header */
    internal var selectedAuthType: String = "bearer"
    /** 自定义鉴权请求头名（authType=header 时生效） */
    internal var selectedAuthHeader: String = "Authorization"
    internal lateinit var authTypeContainer: LinearLayout
    internal lateinit var authHeaderInput: EditText
    internal lateinit var saveBtn: TextView
    internal lateinit var modelsContainer: LinearLayout
    internal lateinit var effortContainer: LinearLayout
    internal lateinit var capsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        Ui.statusBar(this)

        providerId = intent.getStringExtra(EXTRA_PROVIDER_ID)
        isNew = intent.getBooleanExtra(EXTRA_IS_NEW, false)
        val p = providerId?.let { ApiConfig.providerById(it) }
        if (p != null) selectedModels.addAll(p.models)
        selectedEffort = if (isNew) ApiConfig.THINK_AUTO else (p?.thinkingEffort ?: ApiConfig.THINK_AUTO)
        selectedAuthType = if (isNew) "bearer" else (p?.authType ?: "bearer")
        selectedAuthHeader = if (isNew) "Authorization" else (p?.authHeader ?: "Authorization")
        if (isNew) {
            // 新模型默认: 文本+工具（OpenAI 兼容接口大多支持工具）；图片/视频/音频按需勾选
            selectedCaps.addAll(setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL))
        } else if (p != null) {
            selectedCaps.addAll(if (p.capabilities.isEmpty()) ApiConfig.modelCapabilities(p.id, p.defaultModel) else p.capabilities)
        }
        // 模型级能力初始化：读取已存配置，缺失模型默认仅文本
        if (p != null) {
            p.modelCaps.forEach { (m, caps) -> selectedModelCaps[m] = caps.toMutableSet() }
            selectedModels.forEach { m ->
                // 预设模型按内置表/启发式补全能力，自定义缺失才默认仅文本
                val base = if (p.isPreset) ApiConfig.modelCapabilities(p.id, m) else setOf(ApiConfig.CAP_TEXT)
                selectedModelCaps.getOrPut(m) { base.toMutableSet() }
            }
        }

        val root = Ui.settingsPageRoot(this)

        // ---- 自绘标题栏 + 右上角"保存" ----
        root.addView(Ui.settingsTitleBar(this, if (isNew) getString(R.string.title_model_add) else (p?.label ?: getString(R.string.title_model_edit)), right = { bar ->
            bar.addView(TextView(this).apply {
                text = getString(R.string.menu_save)
                textSize = 15f
                setTextColor(Ui.PRIMARY)
                setPadding(dp(12), dp(6), dp(4), dp(6))
                setOnClickListener { showSaveMenu() }
                Ui.press(this)
            }.also { saveBtn = it })
        }))

        // ---- 内容区：白色圆角卡片包裹表单 ----
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val card = Ui.settingsCard(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }

        // 名称（新建与自定义可编辑；仅预设只读）
        card.addView(Ui.fieldLabel(this, getString(R.string.label_name)))
        labelInput = Ui.input(this, getString(R.string.hint_name_example)).apply {
            isEnabled = isNew || p?.isPreset == false
            setText(if (isNew) "" else (p?.label ?: ""))
        }
        card.addView(labelInput)
        if (p?.isPreset == true && !isNew) {
            card.addView(Ui.hint(this, getString(R.string.hint_preset_name_locked)))
        }

        // Base URL
        card.addView(Ui.fieldLabel(this, "Base URL"))
        baseInput = Ui.input(this, "https://api.example.com/v1").apply {
            setText(if (isNew) "" else (p?.defaultBase ?: ""))
        }
        card.addView(baseInput)

        // API Key
        card.addView(Ui.fieldLabel(this, "API Key"))
        keyInput = Ui.input(this, "sk-...").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(if (isNew) "" else (p?.key ?: ""))
        }
        card.addView(keyInput)

        // 鉴权方式（Bearer / x-api-key / 自定义 Header）
        card.addView(Ui.fieldLabel(this, getString(R.string.label_auth_type)))
        authTypeContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        card.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(authTypeContainer, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        renderAuthTypeSelector()
        authHeaderInput = Ui.input(this, getString(R.string.hint_auth_header_example)).apply {
            setText(selectedAuthHeader)
        }
        card.addView(authHeaderInput)

        // 模型名 + 联网拉取列表
        card.addView(Ui.fieldLabel(this, getString(R.string.label_model_name)))
        val modelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        modelInput = Ui.input(this, getString(R.string.hint_model_input)).apply {
            setText("") // 不预填默认模型, 由使用者显式选择
        }
        modelRow.addView(modelInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(Ui.lightBtn(this, getString(R.string.btn_fetch)) { fetchModels() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        modelRow.addView(Ui.lightBtn(this, "＋") {
            val name = modelInput.text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(this@ModelEditActivity, getString(R.string.toast_fill_model_name), Toast.LENGTH_SHORT).show()
                return@lightBtn
            }
            if (selectedModels.contains(name)) {
                Toast.makeText(this@ModelEditActivity, getString(R.string.toast_model_already_exists), Toast.LENGTH_SHORT).show()
                return@lightBtn
            }
            selectedModels.add(name)
            renderSelectedModels()
            modelInput.setText("")
            Toast.makeText(this@ModelEditActivity, getString(R.string.toast_model_added, name), Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        card.addView(modelRow)

        // 已选子模型列表（多选结果展示 + 可移除）
        card.addView(Ui.fieldLabel(this, getString(R.string.label_models)))
        modelsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        card.addView(modelsContainer)
        renderSelectedModels()

        // 思考强度（六档 chips）
        card.addView(Ui.fieldLabel(this, getString(R.string.label_effort)))
        effortContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        card.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(effortContainer, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        renderEffortSelector()

        // 模型能力（预设只读展示；自定义可勾选）
        card.addView(Ui.fieldLabel(this, getString(R.string.label_caps)))
        capsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        card.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(capsContainer, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        renderCapSelector()
        if (p?.isPreset == true && !isNew) card.addView(Ui.hint(this, getString(R.string.hint_caps_preset_locked)))

        // 删除（仅自定义）
        if (!isNew && p?.isPreset == false) {
            card.addView(Ui.dangerBtn(this, getString(R.string.btn_delete_model)) { delete() }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }

        content.addView(card)
        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    /** 连通性测试结果: canSave=true 表示可保存(通过或放行), message 为提示/警告 */
    internal class TestResult(val canSave: Boolean, val message: String)

    /** 右上角"保存"下拉弹窗（仿长期记忆 PopupWindow 样式，锚定按钮从右上下拉，圆角卡片） */
    internal var savePopup: PopupWindow? = null


    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

}
