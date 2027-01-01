package io.github.aixtin.nyral.model

import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.add

// ApiConfig 拆出: 当前供应商读取/保存/思考档位存取/多选池
/** 是否本地模型 */
internal fun apiConfigIsLocal(id: String): Boolean =
    apiConfigProviders().find { it.id == id }?.type == "local"

/** 当前是否使用本地模型 */
internal fun apiConfigIsCurrentLocal(): Boolean = apiConfigIsLocal(apiConfigProviderId())

/** 当前本地模型的 SAF 文件 URI（非本地时返回空） */
internal fun apiConfigLocalUri(): String {
    val p = apiConfigProviderById(apiConfigProviderId()) ?: return ""
    return if (p.type == "local") p.uri else ""
}

internal fun apiConfigProviderById(id: String): ApiConfig.Provider? = apiConfigProviders().find { it.id == id }

// ============ 当前 ApiConfig.Provider ============

internal fun apiConfigProviderId(): String = ApiConfig.prefs()?.getString(ApiConfig.K_CURRENT, "deepseek") ?: "deepseek"

internal fun apiConfigSetCurrent(id: String) {
    ApiConfig.prefs()?.edit()?.putString(ApiConfig.K_CURRENT, id)?.apply()
}

internal fun apiConfigProviderLabel(id: String): String =
    apiConfigProviders().find { it.id == id }?.label ?: id

// ============ 当前配置读取 ============

internal fun apiConfigBaseUrl(): String {
    val p = apiConfigProviderById(apiConfigProviderId()) ?: return ApiConfig.DEFAULT_BASE
    return p.defaultBase.ifBlank { ApiConfig.DEFAULT_BASE }
}

internal fun apiConfigApiKey(): String {
    val p = apiConfigProviderById(apiConfigProviderId())
    return p?.key ?: ""
}

internal fun apiConfigModel(): String {
    val p = apiConfigProviderById(apiConfigProviderId()) ?: return ApiConfig.DEFAULT_MODEL
    if (p.models.isNotEmpty()) {
        val sm = p.selectedModel
        if (sm.isNotBlank() && p.models.contains(sm)) return sm
        return p.defaultModel.ifBlank { p.models.first() }
    }
    return p.defaultModel.ifBlank { ApiConfig.DEFAULT_MODEL }
}

/** 某供应商当前生效的子模型（models 非空时优先 selectedModel/models.first()） */
internal fun apiConfigCurrentModelOf(id: String): String {
    val p = apiConfigProviderById(id) ?: return ""
    if (p.models.isNotEmpty()) {
        val sm = p.selectedModel
        if (sm.isNotBlank() && p.models.contains(sm)) return sm
        return p.models.first()
    }
    return p.defaultModel
}

/** 设置某供应商当前选中的子模型 */
internal fun apiConfigSetSelectedModel(id: String, model: String) {
    val list = apiConfigProviders().map {
        if (it.id == id) it.copy(selectedModel = model) else it
    }
    apiConfigSaveProviders(list)
}

/** 拼出 /chat/completions 完整地址 */
internal fun apiConfigChatUrl(): String = apiConfigBaseUrl().trimEnd('/') + "/chat/completions"

/**
 * 当前主配置的整套快照, 发请求的地方只许用它。
 * 先读当前 id、再取一次 providers 列表, 找到的那个 Provider 对象本身是原子的:
 * 读取途中使用者切了模型, 拿到的也还是某一份完整配置, 不会地址是新厂商、钥匙是旧厂商。
 * 上面 baseUrl()/apiKey()/model() 那几个单字段入口只剩界面展示在用, 别拿它们拼请求。
 */
internal fun apiConfigSnapshot(): ModelSnapshot {
    val id = apiConfigProviderId()
    return ModelSnapshot.fromProvider(id, apiConfigProviders().find { it.id == id })
}

/** 保存某个 ApiConfig.Provider 的配置，可选设为当前。
 *  models 非 null 时表示使用者从"拉取模型"多选得到的子模型集合，直接写入；为 null 时沿用编辑前逻辑
 *  thinkingEffort 非 null 时覆盖思考强度档位；为 null 时保留原值
 *  capabilities 非 null 时覆盖供应商级能力；modelCaps 非 null 时覆盖模型级能力（手动模型逐模型勾选） */
internal fun apiConfigSaveProvider(id: String, base: String, key: String, model: String, setAsCurrent: Boolean, models: List<String>? = null, thinkingEffort: String? = null, capabilities: Set<String>? = null, modelCaps: Map<String, Set<String>>? = null, authType: String? = null, authHeader: String? = null) {
    val list = apiConfigProviders().map {
        if (it.id == id) {
            val picked = models?.map { m -> m.trim() }?.filter { m -> m.isNotEmpty() }?.distinct()
            val newModels = if (picked != null) {
                // 拉取多选结果：主模型输入框的值也并入，确保二级列表可见
                if (picked.isEmpty()) picked else (picked + model.trim()).distinct()
            } else {
                // 编辑页改了模型名时同步子模型列表：已存在则选中该项，否则收敛为单模型
                if (it.models.isNotEmpty()) {
                    if (it.models.contains(model.trim())) it.models else listOf(model.trim())
                } else it.models
            }
            it.copy(
                defaultBase = base.trim(),
                defaultModel = model.trim(),
                key = key.trim(),
                models = newModels,
                selectedModel = if (newModels.isNotEmpty()) model.trim() else it.selectedModel,
                thinkingEffort = thinkingEffort ?: it.thinkingEffort,
                capabilities = capabilities ?: it.capabilities,
                modelCaps = modelCaps ?: it.modelCaps,
                authType = authType ?: it.authType,
                authHeader = authHeader ?: it.authHeader
            )
        } else it
    }
    apiConfigSaveProviders(list)
    if (setAsCurrent) apiConfigSetCurrent(id)
    // 使用者存了配置就当"再试一次", 别让后台还被旧的 401 黑名单挡着
    BackgroundBackfill.onConfigSaved()
}

// ============ 鉴权方式读取 ============

/** 某供应商的鉴权方式（bearer / x-api-key / header） */
internal fun apiConfigAuthTypeOf(id: String): String = apiConfigProviderById(id)?.authType ?: "bearer"

/** 某供应商的自定义鉴权请求头名（authType=header 时使用） */
internal fun apiConfigAuthHeaderOf(id: String): String = apiConfigProviderById(id)?.authHeader ?: "Authorization"

// ============ 思考强度读取/设置/映射 ============

/** 某供应商的思考强度档位（默认 auto） */
internal fun apiConfigThinkingEffortOf(id: String): String = apiConfigProviderById(id)?.thinkingEffort ?: ApiConfig.THINK_AUTO

/** 设置某供应商的思考强度档位 */
internal fun apiConfigSetThinkingEffort(id: String, effort: String) {
    val list = apiConfigProviders().map {
        if (it.id == id) it.copy(thinkingEffort = effort) else it
    }
    apiConfigSaveProviders(list)
}

/** 某供应商/模型可见的思考强度档位（始终含"自动"；不支持的档位不展示）。
 *  规则：GLM 5.3/5.4 强制思考 -> 自动/低/中/高，5.2 多一个关闭，4.5-5.1 -> 自动/关闭/开启；
 *  默认厂商/Qwen 支持开关 -> 自动/关闭/开启；OpenAI o 系支持强度 -> 自动/低/中/高；
 *  其它未知厂商 -> 仅自动（不传参）。 */
internal fun apiConfigThinkingLevelsOf(id: String, model: String): List<String> {
    val p = apiConfigProviderById(id)
    val label = (p?.label ?: "").lowercase()
    val m = model.lowercase()
    val levels = mutableListOf(ApiConfig.THINK_AUTO)
    val glm = apiConfigParseGlm(m)
    when {
        // GLM: 5.3/5.4 强制思考不给关闭档(存量关闭档映射时降到 low, 见下方参数映射);
        // 5.2 可关可调强度; 4.5-5.1 只有开关; 4.5 以下与 cogview 等非对话型号仅自动
        glm != null || label.contains("zhipu") || label.contains("glm") ||
            (p?.defaultBase ?: "").lowercase().contains("bigmodel.cn") || m.startsWith("glm") -> {
            when {
                glm == null -> Unit
                apiConfigGlmAtLeast(glm, 5, 3) -> {
                    levels.add(ApiConfig.THINK_LOW); levels.add(ApiConfig.THINK_MEDIUM); levels.add(ApiConfig.THINK_HIGH)
                }
                apiConfigGlmAtLeast(glm, 5, 2) -> {
                    levels.add(ApiConfig.THINK_OFF); levels.add(ApiConfig.THINK_LOW)
                    levels.add(ApiConfig.THINK_MEDIUM); levels.add(ApiConfig.THINK_HIGH)
                }
                apiConfigGlmAtLeast(glm, 4, 5) -> {
                    levels.add(ApiConfig.THINK_OFF); levels.add(ApiConfig.THINK_ON)
                }
            }
        }
        label.contains("deepseek") -> {
            levels.add(ApiConfig.THINK_OFF); levels.add(ApiConfig.THINK_ON)
        }
        label.contains("openai") || m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") -> {
            levels.add(ApiConfig.THINK_LOW); levels.add(ApiConfig.THINK_MEDIUM); levels.add(ApiConfig.THINK_HIGH)
        }
        m.contains("qwen3") || label.contains("qwen") -> {
            levels.add(ApiConfig.THINK_OFF); levels.add(ApiConfig.THINK_ON)
        }
    }
    return levels
}

/** 六档 -> 厂商实际请求参数。
 *  返回 null 表示该模型不支持思考开关/档位，调用方不传任何 thinking 参数（交模型默认）。
 *  支持关系按"供应商 label + 当前模型名"动态判断，不支持的厂商档位一律忽略兜底。 */
internal fun apiConfigThinkingEffortParams(id: String, model: String, effort: String): JSONObject? {
    val p = apiConfigProviderById(id)
    return apiConfigThinkingParamsFor(p?.label ?: "", p?.defaultBase ?: "", model, effort)
}

/** 同上, 但判定只用传入的厂商名/地址/模型: 配置快照用它, 一轮任务中途切模型也换不了参数口径 */
@Suppress("CyclomaticComplexMethod", "ReturnCount") // 存量厂商映射表原样搬过来, 只是判定输入改成快照字段
internal fun apiConfigThinkingParamsFor(rawLabel: String, base: String, model: String, effort: String): JSONObject? {
    if (effort == ApiConfig.THINK_AUTO) return null
    val label = rawLabel.lowercase()
    val m = model.lowercase()
    return when {
        // GLM（智谱）：模型名是 GLM 就按 GLM 口径，不被聚合商 label 带偏。
        // 5.2+ 用 reasoning_effort（5.3/5.4 强制思考，关闭档只能降到 low，发 disabled/none 会报错；
        // 5.2 关闭用 none）；4.5-5.1 用 thinking.type 开关；4.5 以下与 cogview 等非对话型号不传参。
        apiConfigParseGlm(m) != null || label.contains("zhipu") || label.contains("glm") ||
            base.lowercase().contains("bigmodel.cn") || m.startsWith("glm") -> {
            val g = apiConfigParseGlm(m) ?: return null
            when {
                apiConfigGlmAtLeast(g, 5, 2) -> JSONObject().put("reasoning_effort", when (effort) {
                    ApiConfig.THINK_OFF -> if (apiConfigGlmAtLeast(g, 5, 3)) "low" else "none"
                    ApiConfig.THINK_LOW -> "low"
                    ApiConfig.THINK_MEDIUM, ApiConfig.THINK_HIGH -> "high"
                    ApiConfig.THINK_ON, ApiConfig.THINK_ULTRA -> "max"
                    else -> return null
                })
                apiConfigGlmAtLeast(g, 4, 5) ->
                    JSONObject().put("thinking", JSONObject().put("type", if (effort == ApiConfig.THINK_OFF) "disabled" else "enabled"))
                else -> null
            }
        }
        // OpenAI o 系：reasoning_effort low/medium/high；off/超高 不支持则忽略
        label.contains("openai") || m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") -> {
            if (effort == ApiConfig.THINK_OFF || effort == ApiConfig.THINK_ON) return null
            val v = when (effort) {
                ApiConfig.THINK_LOW -> "low"; ApiConfig.THINK_MEDIUM -> "medium"; ApiConfig.THINK_HIGH -> "high"; ApiConfig.THINK_ULTRA -> "high"
                else -> null
            } ?: return null
            JSONObject().put("reasoning_effort", v)
        }
        // 默认厂商：thinking 为对象格式 {"type":"enabled"|"disabled"}（V3.1 起支持；低/中/高/超高统一视为开启）
        label.contains("deepseek") ->
            JSONObject().put("thinking", JSONObject().put("type", if (effort == ApiConfig.THINK_OFF) "disabled" else "enabled"))
        // Qwen（Qwen3 等）：enable_thinking 布尔
        m.contains("qwen3") || label.contains("qwen") ->
            JSONObject().put("enable_thinking", effort != ApiConfig.THINK_OFF)
        // NVIDIA NIM（Nemotron 3.5 等）：reasoning_effort none/low/high（2026-12-15，官方文档实查）
        label.contains("nvidia") || m.contains("nemotron") || base.lowercase().contains("nvidia") -> when (effort) {
            ApiConfig.THINK_OFF -> JSONObject().put("reasoning_effort", "none")
            ApiConfig.THINK_LOW -> JSONObject().put("reasoning_effort", "low")
            ApiConfig.THINK_ON, ApiConfig.THINK_MEDIUM, ApiConfig.THINK_HIGH, ApiConfig.THINK_ULTRA ->
                JSONObject().put("reasoning_effort", "high")
            else -> null
        }
        // 其它厂商：暂无思考参数映射，忽略
        else -> null
    }
}

// ============ 多选池（启用的供应商集合） ============

/** 勾选的多模型池：同时启用的供应商 id 集合（与当前单值 providerId 互不影响） */
internal fun apiConfigSelectedIds(): Set<String> {
    val raw = ApiConfig.prefs()?.getString(ApiConfig.K_SELECTED, null)
    if (!raw.isNullOrEmpty()) {
        try {
            val arr = JSONArray(raw)
            val out = mutableSetOf<String>()
            for (i in 0 until arr.length()) out.add(arr.getString(i))
            return out
        } catch (_: Exception) {}
    }
    return setOf(apiConfigProviderId())
}

internal fun apiConfigSetSelectedIds(ids: Set<String>) {
    val arr = JSONArray()
    ids.forEach { arr.put(it) }
    ApiConfig.prefs()?.edit()?.putString(ApiConfig.K_SELECTED, arr.toString())?.apply()
}
