package io.github.aixtin.nyral

import android.content.Context

// ApiConfig 拆出: 思考档位/能力标注域
/** 档位 key -> 当前 locale 显示文案 */
internal fun apiConfigThinkLabel(ctx: Context, key: String): String = when (key) {
    ApiConfig.THINK_AUTO -> ctx.getString(R.string.think_auto)
    ApiConfig.THINK_OFF -> ctx.getString(R.string.think_off)
    ApiConfig.THINK_ON -> ctx.getString(R.string.think_on)
    ApiConfig.THINK_LOW -> ctx.getString(R.string.think_low)
    ApiConfig.THINK_MEDIUM -> ctx.getString(R.string.think_medium)
    ApiConfig.THINK_HIGH -> ctx.getString(R.string.think_high)
    else -> key
}

/** 能力 key -> 当前 locale 显示文案 */
internal fun apiConfigCapLabel(ctx: Context, cap: String): String = when (cap) {
    ApiConfig.CAP_TEXT -> ctx.getString(R.string.cap_text)
    ApiConfig.CAP_IMAGE -> ctx.getString(R.string.cap_image)
    ApiConfig.CAP_VIDEO -> ctx.getString(R.string.cap_video)
    ApiConfig.CAP_AUDIO -> ctx.getString(R.string.cap_audio)
    ApiConfig.CAP_TOOL -> ctx.getString(R.string.cap_tool)
    else -> cap
}

/** 某供应商/模型支持的能力集合（文件上传选项/工具开关按此渲染）。
 *  优先级: 手动模型级勾选 modelCaps[model] → 预设内置表/启发式 → 供应商级勾选兜底 → 手动默认仅文本 */
internal fun apiConfigModelCapabilities(id: String, model: String): Set<String> {
    val p = apiConfigProviderById(id) ?: return apiConfigDefaultCaps()
    return apiConfigCapabilitiesFor(p, model)
}

/** 同上, 但只看传入的这一个 Provider 对象: 配置快照用它, 保证能力和地址/钥匙/模型同源 */
internal fun apiConfigCapabilitiesFor(p: ApiConfig.Provider, model: String): Set<String> {
    val caps = p.modelCaps[model]
    return when {
        caps != null && caps.isNotEmpty() -> caps
        !p.isPreset -> p.capabilities.ifEmpty { setOf(ApiConfig.CAP_TEXT) }
        else -> apiConfigPresetCapabilities(p, model)
    }
}

internal fun apiConfigDefaultCaps(): Set<String> = setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)

/** 预置模型能力表：按 id/model 查表，未知模型名启发式兜底 */
internal fun apiConfigPresetCapabilities(p: ApiConfig.Provider, model: String): Set<String> {
    val m = model.lowercase()
    return when {
        p.id == "mimo" || m.contains("mimo") -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        // deepseek-flash 仅 text+image(官方 models 接口 input_modalities 实测, 2026-10-26), 无视频输入
        p.id == "deepseek" && (m.contains("vision") || m.contains("flash")) -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        p.id == "deepseek" -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
        p.id == "zhipu" && (m.contains("cogview") || m.contains("glm-image")) ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        p.id == "zhipu" || m.contains("glm") -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
        m.contains("vl") || m.contains("vision") || m.contains("omni") -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        m.contains("audio") -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        else -> apiConfigDefaultCaps()
    }
}

/** 模型是否支持某能力 */
internal fun apiConfigModelHasCap(id: String, model: String, cap: String): Boolean =
    cap in apiConfigModelCapabilities(id, model)

/** 按模型名启发式猜测能力（拉取模型弹窗预填标注用；不依赖供应商 id） */
internal fun apiConfigGuessModelCaps(model: String): Set<String> {
    val m = model.lowercase()
    return when {
        m.contains("mimo") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        m.contains("omni") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        m.contains("cogview") || m.contains("glm-image") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        m.contains("vision") || m.contains("-vl") || m.contains("_vl") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        m.contains("audio") || m.contains("voice") || m.contains("speech") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        m.contains("deepseek") && m.contains("flash") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        m.contains("deepseek") || m.contains("gpt") || m.contains("qwen") || m.contains("glm") ||
            m.contains("llama") || m.contains("gemini") || m.contains("claude") || m.contains("doubao") ||
            m.contains("kimi") || m.contains("moonshot") || m.contains("spark") || m.contains("ernie") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
        else -> setOf(ApiConfig.CAP_TEXT)
    }
}
