package io.github.aixtin.nyral.model

import org.json.JSONArray
import org.json.JSONObject
import io.github.aixtin.nyral.app.Secrets
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add

// ApiConfig 拆出: Provider 列表持久化与 CRUD
// ============ ApiConfig.Provider 列表持久化 ============

/** 全部 ApiConfig.Provider（预设 + 自定义），带使用者已保存的 base/key/model */
internal fun apiConfigProviders(): List<ApiConfig.Provider> {
    ApiConfig.cachedProviders?.let { return it }
    val raw = ApiConfig.prefs()?.getString(ApiConfig.K_PROVIDERS, null)
    if (!raw.isNullOrEmpty()) {
        try {
            // 安全加固: Key 落盘加密; 兼容旧明文自动迁移
            var plain: String? = null
            var migrated = false
            val appCtx = ApiConfig.app
            if (appCtx != null) {
                plain = Secrets.decrypt(raw)
                if (plain == null) {
                    JSONArray(raw) // 旧明文仅校验格式
                    plain = raw
                    migrated = true
                }
            } else plain = raw
            val arr = JSONArray(plain)
            val out = mutableListOf<ApiConfig.Provider>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val models = if (o.has("models")) {
                    val ja = o.getJSONArray("models")
                    (0 until ja.length()).map { ja.getString(it) }
                } else emptyList()
                out.add(ApiConfig.Provider(
                    o.getString("id"),
                    o.getString("label"),
                    o.optString("base", ""),
                    o.optString("model", ""),
                    o.optString("key", ""),
                    o.optBoolean("isPreset", true),
                    o.optString("type", "api"),
                    o.optString("uri", ""),
                    models,
                    o.optString("selectedModel", ""),
                    o.optString("thinkingEffort", ApiConfig.THINK_AUTO),
                    apiConfigCapabilitiesOf(o),
                    apiConfigModelCapsOf(o),
                    o.optString("authType", "bearer"),
                    o.optString("authHeader", "Authorization")
                ))
            }
            if (out.isNotEmpty()) {
                if (migrated) apiConfigSaveProviders(out) // 旧明文迁移为加密存储
                ApiConfig.cachedProviders = out
                return out
            }
        } catch (e: Exception) {
            // 2026-11-08: 原实现静默吞掉解密/解析失败(Keystore 失效、备份恢复、配置损坏),
            // 随后兜底回预设(全空 Key) -> 使用者明明配过 Key 却被报“未配置 API Key”并伴随 401。
            ApiConfig.loadFailed = true
            LogStore.e("SEC", "providers 读取失败, 回退预设: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
    }
    // 兼容旧版单配置字段：旧版保存过 deepseek 配置则合并进预设
    val old = ApiConfig.prefs()
    val oldId = old?.getString("provider", null)
    val result = if (old != null && oldId != null) {
        val o = old
        ApiConfig.PRESETS.map {
            if (it.id == oldId) it.copy(
                defaultBase = o.getString("base", it.defaultBase) ?: it.defaultBase,
                defaultModel = o.getString("model", it.defaultModel) ?: it.defaultModel,
                key = o.getString("key", it.key) ?: it.key
            ) else it
        }
    } else ApiConfig.PRESETS
    ApiConfig.cachedProviders = result
    return result
}

internal fun apiConfigSaveProviders(list: List<ApiConfig.Provider>) {
    val arr = JSONArray()
    list.forEach { p ->
        arr.put(JSONObject().apply {
            put("id", p.id)
            put("label", p.label)
            put("base", p.defaultBase)
            put("model", p.defaultModel)
            put("key", p.key)
            put("isPreset", p.isPreset)
            put("type", p.type)
            put("uri", p.uri)
            put("models", JSONArray(p.models))
            put("selectedModel", p.selectedModel)
            put("thinkingEffort", p.thinkingEffort)
            put("capabilities", JSONArray(p.capabilities.toList()))
            put("modelCaps", JSONObject().apply {
                p.modelCaps.forEach { (m, caps) ->
                    put(m, JSONArray(caps.toList()))
                }
            })
            put("authType", p.authType)
            put("authHeader", p.authHeader)
        })
    }
    try {
        val encrypted = ApiConfig.app?.let { Secrets.encrypt(arr.toString()) } ?: arr.toString()
        ApiConfig.prefs()?.edit()?.putString(ApiConfig.K_PROVIDERS, encrypted)?.apply()
    } catch (e: Exception) {
        LogStore.e("SEC", "saveProviders encrypt failed, skip disk write: " + (e.message ?: e.javaClass.simpleName))
    }
    ApiConfig.cachedProviders = list.toList()
}

/** 解析 ApiConfig.Provider 配置中的 capabilities JSONArray */
internal fun apiConfigCapabilitiesOf(o: JSONObject): Set<String> {
    val ja = o.optJSONArray("capabilities") ?: return emptySet()
    val out = mutableSetOf<String>()
    for (i in 0 until ja.length()) {
        val c = ja.optString(i, "")
        if (c.isNotEmpty()) out.add(c)
    }
    return out
}

/** 解析 ApiConfig.Provider 配置中的 modelCaps JSONObject：模型名 → CAP_* 集合 */
internal fun apiConfigModelCapsOf(o: JSONObject): Map<String, Set<String>> {
    val jo = o.optJSONObject("modelCaps") ?: return emptyMap()
    val out = mutableMapOf<String, Set<String>>()
    jo.keys().forEach { m ->
        val ja = jo.optJSONArray(m) ?: return@forEach
        val caps = mutableSetOf<String>()
        for (i in 0 until ja.length()) {
            val c = ja.optString(i, "")
            if (c.isNotEmpty()) caps.add(c)
        }
        if (caps.isNotEmpty()) out[m] = caps
    }
    return out
}

/** 新增自定义 ApiConfig.Provider，返回新 id；models 为拉取多选的子模型集合（可为空） */
internal fun apiConfigAddCustomProvider(label: String, base: String, key: String, model: String, models: List<String>? = null, thinkingEffort: String = ApiConfig.THINK_AUTO, capabilities: Set<String> = emptySet(), modelCaps: Map<String, Set<String>> = emptyMap(), authType: String = "bearer", authHeader: String = "Authorization"): String {
    val list = apiConfigProviders().toMutableList()
    var n = 1
    while (list.any { it.id == "custom_$n" }) n++
    val id = "custom_$n"
    val picked = models?.map { m -> m.trim() }?.filter { m -> m.isNotEmpty() }?.distinct()
    val newModels = if (picked != null) {
        if (picked.isEmpty()) picked else (picked + model.trim()).distinct()
    } else emptyList()
    list.add(ApiConfig.Provider(id, label.ifBlank { "自定义 $n" }, base, model, key, isPreset = false,
        models = newModels, selectedModel = if (newModels.isNotEmpty()) model.trim() else "",
        thinkingEffort = thinkingEffort, capabilities = capabilities, modelCaps = modelCaps,
        authType = authType, authHeader = authHeader))
    apiConfigSaveProviders(list)
    return id
}

internal fun apiConfigDeleteProvider(id: String) {
    val list = apiConfigProviders().filterNot { it.id == id }
    apiConfigSaveProviders(list)
    if (apiConfigProviderId() == id) apiConfigSetCurrent(list.firstOrNull()?.id ?: "deepseek")
}

/** 新增本地 GGUF 模型，返回新 id；uri 为 SAF 持久化授权后的文件 URI */
internal fun apiConfigAddLocalProvider(label: String, uri: String, setAsCurrent: Boolean = true): String {
    val list = apiConfigProviders().toMutableList()
    var n = 1
    while (list.any { it.id == "local_$n" }) n++
    val id = "local_$n"
    list.add(ApiConfig.Provider(id, label.ifBlank { "本地模型 $n" }, "", label, "", isPreset = false, type = "local", uri = uri))
    apiConfigSaveProviders(list)
    if (setAsCurrent) apiConfigSetCurrent(id)
    return id
}
