package io.github.aixtin.nyral.model

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.key

/**
 * API 公共配置（动态，多 Provider 独立存储）。
 * - 每个供应商（预设 3 个 + 使用者自定义 N 个）单独保存自己的 base/key/model
 * - 当前使用的供应商单独标记 current_provider
 * - 列表持久化为 JSON（providers_json），兼容旧版单配置字段（首次读取兜底）
 * - 注意：所有读取入口都必须先调用 init(context)（每个 Activity onCreate 调用）
 */
object ApiConfig {
    internal const val PREF = "api_config"
    internal const val K_PROVIDERS = "providers_json"
    internal const val K_CURRENT = "current_provider"
    internal const val K_SELECTED = "selected_providers"

    // ============ 思考强度(档位抽象, 与厂商实际参数映射见 thinkingEffortParams) ============
    const val THINK_AUTO = "auto"      // 不传参, 交给模型默认
    const val THINK_OFF = "off"        // 关闭思考(仅支持关闭的模型生效)
    const val THINK_ON = "on"          // 开启思考(仅支持开关的模型展示)
    const val THINK_LOW = "low"
    const val THINK_MEDIUM = "medium"
    const val THINK_HIGH = "high"
    const val THINK_ULTRA = "ultra"
    /** 全量档位 key 列表, 顺序即展示顺序; 各厂商可见子集由 thinkingLevelsOf 决定 */
    val THINK_LEVEL_KEYS = listOf(THINK_AUTO, THINK_OFF, THINK_ON, THINK_LOW, THINK_MEDIUM, THINK_HIGH)

    // ============ 模型能力（输入模态 + 工具调用） ============
    const val CAP_TEXT = "text"     // 文本（所有模型必备）
    const val CAP_IMAGE = "image"   // 图片输入
    const val CAP_VIDEO = "video"   // 视频输入
    const val CAP_AUDIO = "audio"   // 音频输入
    const val CAP_TOOL = "tool"     // 工具调用
    data class Provider(
        val id: String,
        val label: String,
        val defaultBase: String,
        val defaultModel: String,
        val key: String = "",
        val isPreset: Boolean = true,
        /** api=联网 API；local=本地 GGUF 模型 */
        val type: String = "api",
        /** 本地模型文件 URI（SAF 持久化授权） */
        val uri: String = "",
        /** 该供应商可选子模型列表（空 = 仅 defaultModel 单模型） */
        val models: List<String> = emptyList(),
        /** 当前选中的子模型（空 = 用 defaultModel 兜底） */
        val selectedModel: String = "",
        /** 思考强度档位（THINK_*），按供应商级存储、按当前模型动态映射 */
        val thinkingEffort: String = THINK_AUTO,
        /** 模型能力集合（CAP_*）；预设=内置表，自定义=使用者勾选（供应商级兜底） */
        val capabilities: Set<String> = emptySet(),
        /** 模型级能力：模型名 → CAP_* 集合；手动模型每个子模型独立勾选，预设不存（动态查表） */
        val modelCaps: Map<String, Set<String>> = emptyMap(),
        /** 鉴权方式：bearer（默认）/ x-api-key / header（自定义请求头名） */
        val authType: String = "bearer",
        /** 自定义鉴权请求头名（authType=header 时生效，默认 Authorization） */
        val authHeader: String = "Authorization"
    )

    // 默认兜底(仅 base/model; 不再硬编码 API key, key 未配置时明确报错而非静默用旧 key)
    internal const val DEFAULT_BASE = "https://api.deepseek.com/v1"
    internal const val DEFAULT_MODEL = "deepseek-v4-pro"

    @Volatile internal var app: Context? = null
    @Volatile internal var cachedProviders: List<Provider>? = null

    /** 上次 providers() 是否因解密/解析失败回退预设(区分“没配”与“读不出来”, 2026-11-08) */
    @Volatile var loadFailed: Boolean = false
        internal set

    /** 由每个 Activity.onCreate 调用一次注入 context（重复调用无害） */
    fun init(context: Context) {
        app = context.applicationContext
    }

    internal fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // 预设仅提供 base/model 骨架，不预置子模型列表：子模型必须由使用者显式"拉取"或手动添加后才会出现，
    // 这样清除数据后模型列表随持久化数据一起消失，不会由兜底预设"复活"
    internal val PRESETS = listOf(
        Provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-v4-pro"),
        Provider("zhipu", "Zhipu GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-5.4"),
        Provider("mimo", "Xiaomi MiMo", "https://api.xiaomimimo.com/v1", "mimo-v2.6-pro"),
    )

    // ============ 以下为公开 API 薄壳: 实现在 ApiCaps / ApiProviders / ApiCurrent ============

    fun thinkLabel(ctx: Context, key: String): String = apiConfigThinkLabel(ctx, key)

    fun capLabel(ctx: Context, cap: String): String = apiConfigCapLabel(ctx, cap)

    fun modelCapabilities(id: String, model: String): Set<String> = apiConfigModelCapabilities(id, model)

    fun modelHasCap(id: String, model: String, cap: String): Boolean = apiConfigModelHasCap(id, model, cap)

    fun guessModelCaps(model: String): Set<String> = apiConfigGuessModelCaps(model)

    /** 全部 Provider（预设 + 自定义），带使用者已保存的 base/key/model */
    fun providers(): List<Provider> = apiConfigProviders()

    /** 新增自定义 Provider，返回新 id；models 为拉取多选的子模型集合（可为空） */
    fun addCustomProvider(label: String, base: String, key: String, model: String, models: List<String>? = null, thinkingEffort: String = THINK_AUTO, capabilities: Set<String> = emptySet(), modelCaps: Map<String, Set<String>> = emptyMap(), authType: String = "bearer", authHeader: String = "Authorization"): String =
        apiConfigAddCustomProvider(label, base, key, model, models, thinkingEffort, capabilities, modelCaps, authType, authHeader)

    fun deleteProvider(id: String) = apiConfigDeleteProvider(id)

    /** 新增本地 GGUF 模型，返回新 id；uri 为 SAF 持久化授权后的文件 URI */
    fun addLocalProvider(label: String, uri: String, setAsCurrent: Boolean = true): String =
        apiConfigAddLocalProvider(label, uri, setAsCurrent)

    /** 是否本地模型 */
    fun isLocal(id: String): Boolean = apiConfigIsLocal(id)

    /** 当前是否使用本地模型 */
    fun isCurrentLocal(): Boolean = apiConfigIsCurrentLocal()

    /** 当前本地模型的 SAF 文件 URI（非本地时返回空） */
    fun localUri(): String = apiConfigLocalUri()

    fun providerById(id: String): Provider? = apiConfigProviderById(id)

    fun providerId(): String = apiConfigProviderId()

    fun setCurrent(id: String) = apiConfigSetCurrent(id)

    fun providerLabel(id: String): String = apiConfigProviderLabel(id)

    fun baseUrl(): String = apiConfigBaseUrl()

    fun apiKey(): String = apiConfigApiKey()

    fun model(): String = apiConfigModel()

    /** 某供应商当前生效的子模型（models 非空时优先 selectedModel/models.first()） */
    fun currentModelOf(id: String): String = apiConfigCurrentModelOf(id)

    /** 设置某供应商当前选中的子模型 */
    fun setSelectedModel(id: String, model: String) = apiConfigSetSelectedModel(id, model)

    /** 拼出 /chat/completions 完整地址(仅界面/调试展示; 发请求用 snapshot, 单字段拼请求会拼出怪物配置) */
    fun chatUrl(): String = apiConfigChatUrl()

    /** 当前主配置的整套快照: 地址/钥匙/模型/鉴权/厂商永远同源, 发请求只许用它 */
    internal fun snapshot(): ModelSnapshot = apiConfigSnapshot()

    /** 保存某个 Provider 的配置，可选设为当前 */
    fun saveProvider(id: String, base: String, key: String, model: String, setAsCurrent: Boolean, models: List<String>? = null, thinkingEffort: String? = null, capabilities: Set<String>? = null, modelCaps: Map<String, Set<String>>? = null, authType: String? = null, authHeader: String? = null) =
        apiConfigSaveProvider(id, base, key, model, setAsCurrent, models, thinkingEffort, capabilities, modelCaps, authType, authHeader)

    /** 某供应商的鉴权方式（bearer / x-api-key / header） */
    fun authTypeOf(id: String): String = apiConfigAuthTypeOf(id)

    /** 某供应商的自定义鉴权请求头名（authType=header 时使用） */
    fun authHeaderOf(id: String): String = apiConfigAuthHeaderOf(id)

    /** 某供应商的思考强度档位（默认 auto） */
    fun thinkingEffortOf(id: String): String = apiConfigThinkingEffortOf(id)

    /** 设置某供应商的思考强度档位 */
    fun setThinkingEffort(id: String, effort: String) = apiConfigSetThinkingEffort(id, effort)

    /** 某供应商/模型可见的思考强度档位（始终含"自动"） */
    fun thinkingLevelsOf(id: String, model: String): List<String> = apiConfigThinkingLevelsOf(id, model)

    /** 六档 -> 厂商实际请求参数 */
    fun thinkingEffortParams(id: String, model: String, effort: String): JSONObject? = apiConfigThinkingEffortParams(id, model, effort)

    /** 勾选的多模型池：同时启用的供应商 id 集合 */
    fun selectedIds(): Set<String> = apiConfigSelectedIds()

    fun setSelectedIds(ids: Set<String>) = apiConfigSetSelectedIds(ids)
}
