package io.github.aixtin.nyral.model

import android.content.Context
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.R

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

/** GLM 型号解析结果: 版本号 + 是否视觉线(v 紧跟版本号) + 是否 Flash 后缀 */
internal data class GlmModel(val major: Int, val minor: Int, val visionLine: Boolean, val flash: Boolean)

/**
 * 从模型名里解析 GLM 型号, 解析不出返回 null(cogview/glm-image/embedding 等非对话型号)。
 * 边界靠正则卡死: 版本号后只认 v/flash/flashx/turbo/air/plus 后缀或名字结束/分隔符,
 * glm-5.3 不会误命中 5.3-flash 的视觉规则, glm-5.30 的 minor 是 30 也不会当成 5.3。
 */
internal fun apiConfigParseGlm(model: String): GlmModel? {
    val m = Regex("""glm[-_]?(\d+)(?:\.(\d+))?(v)?(?:[-_]?(flashx?|turbo|air|plus))?(?=$|[-_])""")
        .find(model.lowercase()) ?: return null
    return GlmModel(
        major = m.groupValues[1].toInt(),
        minor = m.groupValues[2].toIntOrNull() ?: 0,
        visionLine = m.groupValues[3] == "v",
        flash = m.groupValues[4].startsWith("flash"),
    )
}

internal fun apiConfigGlmAtLeast(g: GlmModel, major: Int, minor: Int): Boolean =
    g.major > major || (g.major == major && g.minor >= minor)

/**
 * GLM 对话模型能力分档(智谱官方规格 2026-12):
 * 5.4、5.3-Flash/FlashX、视觉线(4.5V/4.6V/5V-Turbo/4.1V/4V-Flash 等)支持图片+视频;
 * 5.3 本体及 5.2/5.1/5/4.7/4.6/4.5 等纯文本。非 GLM 对话型号返回 null 交调用方兜底。
 * 注意视频能力只表示模型能看视频, 本地文件直发仍是 MiMo 专用(智谱 video_url 只认公网 URL)。
 */
internal fun apiConfigGlmCaps(model: String): Set<String>? {
    val g = apiConfigParseGlm(model) ?: return null
    val vision = g.visionLine ||
        (g.major == 5 && g.minor == 4) ||
        (g.major == 5 && g.minor == 3 && g.flash)
    return if (vision) {
        setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_TOOL)
    } else {
        setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
    }
}

/** 预置模型能力表：按 id/model 查表，未知模型名启发式兜底 */
internal fun apiConfigPresetCapabilities(p: ApiConfig.Provider, model: String): Set<String> {
    val m = model.lowercase()
    // 自动表优先(models.dev 每日更新, 三家预设精确型号); 查不到落人工启发式兜底
    GENERATED_MODEL_CAPS[p.id]?.get(m)?.let { return it.caps }
    return when {
        p.id == "mimo" || m.contains("mimo") -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        // deepseek-flash 仅 text+image(官方 models 接口 input_modalities 实测, 2026-10-26), 无视频输入
        p.id == "deepseek" && (m.contains("vision") || m.contains("flash")) -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        p.id == "deepseek" -> setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
        p.id == "zhipu" && (m.contains("cogview") || m.contains("glm-image")) ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        // GLM 按型号分档(见 apiConfigGlmCaps); zhipu 下解析不出的非对话型号兜底文本+工具
        p.id == "zhipu" || apiConfigParseGlm(m) != null ->
            apiConfigGlmCaps(m) ?: setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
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
    // 自定义供应商兜底: 三家自动表里有同名型号就直接用
    GENERATED_MODEL_CAPS.values.firstNotNullOfOrNull { it[m] }?.let { return it.caps }
    return when {
        m.contains("mimo") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        m.contains("omni") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL)
        m.contains("cogview") || m.contains("glm-image") ->
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        // GLM 按型号分档, 必须排在 vision/vl 启发式前面, 视觉型号还要带视频
        apiConfigParseGlm(m) != null ->
            apiConfigGlmCaps(m) ?: setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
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
