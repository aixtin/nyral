package io.github.aixtin.nyral


import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch


/**
 * 记忆辅助模型配置页 — 与模型配置同视觉，仅配置 MemoryKeeper 生成索引用的辅助 API。
 * - 未启用 / 未填全时自动跟随主对话 API（保底机制），本页仅为可选独立配置。
 */
class MemModelConfigActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var labelInput: EditText
    private lateinit var baseInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var enableBox: TextView
    private lateinit var authTypeContainer: LinearLayout
    private lateinit var authHeaderInput: EditText
    private var selectedAuthType = "bearer"
    private lateinit var modelFileStatus: TextView
    private var enabled = false

    // 状态卡轮询: 下载进度是异步推进的, 页面停留期间需定时刷新
    private val uiHandler = Handler(Looper.getMainLooper())
    private val statusTicker = object : Runnable {
        override fun run() {
            renderModelFile()
            uiHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        MemoryApiConfig.init(this)
        ModelUpdater.init(this)
        Ui.statusBar(this)

        val cfg = MemoryApiConfig.load()
        enabled = cfg.enabled
        selectedAuthType = ModelSnapshot.normalizeAuthType(cfg.authType)

        val root = Ui.pageRoot(this)

        // ---- 自绘标题栏 + 右上角getString(R.string.mmcfg_02) ----
        root.addView(Ui.titleBar(this, getString(R.string.mmcfg_01), right = { bar ->
            bar.addView(TextView(this).apply {
                text = getString(R.string.mmcfg_02)
                textSize = 15f
                setTextColor(Ui.PRIMARY)
                setPadding(dp(12), dp(6), dp(4), dp(6))
                setOnClickListener { save() }
            })
        }))

        // ---- 内容区：白色圆角卡片包裹表单 ----
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        val card = Ui.card(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }

        // 启用开关行
        card.addView(Ui.fieldLabel(this, getString(R.string.mmcfg_03)))
        val enableRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
            isClickable = true
            setOnClickListener {
                enabled = !enabled
                renderEnable()
            }
            Ui.press(this)
        }
        enableRow.addView(TextView(this).apply {
            text = getString(R.string.mmcfg_04)
            textSize = 15f
            setTextColor(Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        enableBox = Ui.check(this, enabled)
        enableRow.addView(enableBox)
        card.addView(enableRow)

        // 名称（可选，仅展示用）
        card.addView(Ui.fieldLabel(this, getString(R.string.mmcfg_06)))
        labelInput = Ui.input(this, getString(R.string.mmcfg_07)).apply {
            setText(cfg.label)
        }
        card.addView(labelInput)

        // Base URL
        card.addView(Ui.fieldLabel(this, "Base URL"))
        baseInput = Ui.input(this, "https://api.example.com/v1").apply {
            setText(cfg.base)
        }
        card.addView(baseInput)

        // API Key
        card.addView(Ui.fieldLabel(this, "API Key"))
        keyInput = Ui.input(this, "sk-...").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(cfg.key)
        }
        card.addView(keyInput)

        // 鉴权方式: 跟主模型页同一套。以前辅助配置没有这一项, 后台一律写死 Bearer,
        // 配了 x-api-key 的厂商就只能一直 401
        card.addView(Ui.fieldLabel(this, getString(R.string.label_auth_type)))
        authTypeContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
            setText(cfg.authHeader)
        }
        card.addView(authHeaderInput)

        // 模型名 + 拉取
        card.addView(Ui.fieldLabel(this, getString(R.string.mmcfg_08)))
        val modelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modelInput = Ui.input(this, getString(R.string.mmcfg_09)).apply {
            setText(cfg.model)
        }
        modelRow.addView(modelInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(Ui.lightBtn(this, getString(R.string.mmcfg_10)) { fetchModels() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })
        card.addView(modelRow)

        content.addView(card)

        // ---- 语义模型文件(热更)状态卡 ----
        val cardModelFile = Ui.card(this).apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
        cardModelFile.addView(Ui.fieldLabel(this, getString(R.string.mem_model_file)))
        modelFileStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Ui.SUB)
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        cardModelFile.addView(modelFileStatus)
        cardModelFile.addView(Ui.primaryBtn(this, getString(R.string.mem_download_retry)) {
            ModelUpdater.ensureDownloaded(force = true)
            Toast.makeText(this@MemModelConfigActivity, getString(R.string.mem_downloading), Toast.LENGTH_SHORT).show()
            renderModelFile()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        content.addView(cardModelFile)
        renderModelFile()

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    /** 鉴权方式 chips, 跟主模型页一样: bearer / x-api-key / 自定义 Header */
    private fun renderAuthTypeSelector() {
        authTypeContainer.removeAllViews()
        val types = listOf(
            "bearer" to "Bearer",
            "x-api-key" to "x-api-key",
            "header" to getString(R.string.auth_header_custom)
        )
        types.forEach { (key, name) ->
            val chip = TextView(this).apply {
                text = name
                textSize = 12f
                Ui.chip(this, key == selectedAuthType, this@MemModelConfigActivity, 16)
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

    /** 表单当前这套值对应的鉴权头; 进线程之前一次取齐, 中途改表单也拼不乱 */
    private fun formAuthHeaders(key: String): Map<String, String> =
        ModelSnapshot.authHeadersFor(
            selectedAuthType, authHeaderInput.text.toString().trim(), key
        )

    private fun renderModelFile() {
        modelFileStatus.text = ModelUpdater.statusText()
    }

    private fun renderEnable() {
        Ui.applyCheck(enableBox, enabled)
    }

    /** 连通性测试结果: canSave=true 表示可保存(通过或放行), message 为提示/警告 */
    private class TestResult(val canSave: Boolean, val message: String)

    @Suppress("CyclomaticComplexMethod") // 存量: 同主模型页的分型判定, 这轮只换了鉴权头来源
    private fun testConnectivity(base: String, model: String, headers: Map<String, String>): TestResult {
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
            result.isSuccess -> TestResult(true, "")
            else -> {
                val e = result.exceptionOrNull()
                val h = e as? ApiClient.HttpError
                val lower = (h?.body ?: "").lowercase()
                val insufficient = h != null && (h.code == 402 || lower.contains("insufficient") ||
                    lower.contains("balance") || lower.contains(getString(R.string.mmcfg_13)) || lower.contains(getString(R.string.mmcfg_14)))
                when {
                    insufficient -> TestResult(true, getString(R.string.mmcfg_15))
                    h != null -> TestResult(false, "HTTP ${h.code}: ${h.body.take(150)}")
                    else -> TestResult(true, getString(R.string.mmcfg_31, e?.message ?: getString(R.string.mmcfg_32)))
                }
            }
        }
    }

    private fun save() {
        val base = baseInput.text.toString().trim().trimEnd('/')
        val key = keyInput.text.toString().trim()
        val model = modelInput.text.toString().trim()
        val label = labelInput.text.toString().trim()
        val authType = selectedAuthType
        val authHeader = authHeaderInput.text.toString().trim().ifBlank { "Authorization" }

        if (enabled && (base.isEmpty() || key.isEmpty() || model.isEmpty())) {
            Toast.makeText(this, getString(R.string.mmcfg_16), Toast.LENGTH_SHORT).show()
            return
        }

        if (!enabled) {
            // 未启用：直接保存（字段可留空，不生效）
            MemoryApiConfig.save(MemoryApiConfig.Config(false, label, base, key, model, authType, authHeader))
            Toast.makeText(this, getString(R.string.mmcfg_17), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val headers = formAuthHeaders(key)
        Toast.makeText(this, getString(R.string.mmcfg_18), Toast.LENGTH_SHORT).show()
        Thread {
            val res = testConnectivity(base, model, headers)
            uiScope.launch {
                if (!res.canSave) {
                    Toast.makeText(this@MemModelConfigActivity, getString(R.string.mmcfg_27, res.message), Toast.LENGTH_LONG).show()
                    return@launch
                }
                MemoryApiConfig.save(MemoryApiConfig.Config(true, label, base, key, model, authType, authHeader))
                val tip = if (res.message.isNotEmpty()) getString(R.string.mmcfg_28, res.message) else getString(R.string.mmcfg_19)
                Toast.makeText(this@MemModelConfigActivity, tip, Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    /** 点击「拉取」：子线程请求 {baseUrl}/models，成功后弹列表选择 */
    private fun fetchModels() {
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
                    models == null -> Toast.makeText(this@MemModelConfigActivity, getString(R.string.mmcfg_22), Toast.LENGTH_SHORT).show()
                    models.isEmpty() -> Toast.makeText(this@MemModelConfigActivity, getString(R.string.mmcfg_23), Toast.LENGTH_SHORT).show()
                    else -> showModelPicker(models)
                }
            }
        }.start()
    }

    @Suppress("ReturnCount") // 存量: 请求失败/无 data/正常 各一条出口
    private fun fetchModelsFromNetwork(base: String, headers: Map<String, String>): List<String>? {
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

    private fun showModelPicker(models: List<String>) {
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        uiHandler.removeCallbacks(statusTicker)
        uiHandler.post(statusTicker)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(statusTicker)
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

}
