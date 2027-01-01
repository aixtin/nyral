package io.github.aixtin.nyral

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.ModelSnapshot
import io.github.aixtin.nyral.model.apiConfigGuessModelCaps
import io.github.aixtin.nyral.model.apiConfigPresetCapabilities
import io.github.aixtin.nyral.model.apiConfigThinkingLevelsOf
import io.github.aixtin.nyral.model.apiConfigThinkingParamsFor

/**
 * GLM 能力分档与思考映射（智谱官方规格 2026-12）。
 *
 * 盯的是 atin 指出的两处没匹配上：拉取模型时 GLM 一律标文本+工具、
 * 思考强度没有 GLM 分支落到不传参。分档必须按型号卡边界，
 * glm-5.3 本体纯文本不能被 5.3-Flash 的视觉规则误伤。
 */
class GlmCapsThinkingTest {

    private val visionCaps = setOf(
        ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO, ApiConfig.CAP_TOOL
    )
    private val textCaps = setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_TOOL)
    private val zhipu = ApiConfig.Provider(
        "zhipu", "Zhipu GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-5.4"
    )

    @Before
    fun usePresets() {
        ApiConfig.cachedProviders = ApiConfig.PRESETS
    }

    @After
    fun clearPresets() {
        ApiConfig.cachedProviders = null
    }

    @Test
    fun `glm-5_4 与 5_3-Flash 系列含图片视频`() {
        for (model in listOf("glm-5.4", "glm-5.3-flash", "glm-5.3-flashx", "GLM-5.4")) {
            assertEquals(model, visionCaps, apiConfigGuessModelCaps(model))
            assertEquals(model, visionCaps, apiConfigPresetCapabilities(zhipu, model))
        }
    }

    @Test
    fun `视觉线型号含图片视频`() {
        for (model in listOf(
            "glm-4.6v", "glm-4.6v-flash", "glm-4.5v", "glm-5v-turbo", "glm-4.1v", "glm-4v-flash"
        )) {
            assertEquals(model, visionCaps, apiConfigGuessModelCaps(model))
            assertEquals(model, visionCaps, apiConfigPresetCapabilities(zhipu, model))
        }
    }

    @Test
    fun `glm-5_3 本体与旧型号纯文本不误伤`() {
        for (model in listOf(
            "glm-5.3", "glm-5.2", "glm-5.1", "glm-5", "glm-5-turbo",
            "glm-4.7", "glm-4.7-flash", "glm-4.6", "glm-4.5", "glm-5.30"
        )) {
            assertEquals(model, textCaps, apiConfigGuessModelCaps(model))
            assertEquals(model, textCaps, apiConfigPresetCapabilities(zhipu, model))
        }
    }

    @Test
    fun `cogview 与 glm-image 保持图片能力`() {
        val imageCaps = setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL)
        assertEquals(imageCaps, apiConfigGuessModelCaps("cogview-4"))
        assertEquals(imageCaps, apiConfigGuessModelCaps("glm-image"))
        assertEquals(imageCaps, apiConfigPresetCapabilities(zhipu, "cogview-4"))
        assertEquals(imageCaps, apiConfigPresetCapabilities(zhipu, "glm-image"))
    }

    @Test
    fun `预置 zhipu 默认模型是 glm-5_4`() {
        assertEquals("glm-5.4", ApiConfig.PRESETS.first { it.id == "zhipu" }.defaultModel)
    }

    private fun glmParams(model: String, effort: String) =
        apiConfigThinkingParamsFor("Zhipu GLM", "https://open.bigmodel.cn/api/paas/v4", model, effort)

    @Test
    fun `glm-5_4 思考强度映射且关闭不报错`() {
        assertEquals("low", glmParams("glm-5.4", ApiConfig.THINK_LOW)?.getString("reasoning_effort"))
        assertEquals("high", glmParams("glm-5.4", ApiConfig.THINK_MEDIUM)?.getString("reasoning_effort"))
        assertEquals("high", glmParams("glm-5.4", ApiConfig.THINK_HIGH)?.getString("reasoning_effort"))
        assertEquals("max", glmParams("glm-5.4", ApiConfig.THINK_ULTRA)?.getString("reasoning_effort"))
        assertEquals("max", glmParams("glm-5.4", ApiConfig.THINK_ON)?.getString("reasoning_effort"))
        // 强制思考: 关闭档只能降到 low, 不能发 disabled/none
        assertEquals("low", glmParams("glm-5.4", ApiConfig.THINK_OFF)?.getString("reasoning_effort"))
        assertEquals("low", glmParams("glm-5.3", ApiConfig.THINK_OFF)?.getString("reasoning_effort"))
        assertEquals("low", glmParams("glm-5.3-flash", ApiConfig.THINK_OFF)?.getString("reasoning_effort"))
        assertNull(glmParams("glm-5.4", ApiConfig.THINK_AUTO))
    }

    @Test
    fun `glm-5_2 关闭用 none`() {
        assertEquals("none", glmParams("glm-5.2", ApiConfig.THINK_OFF)?.getString("reasoning_effort"))
        assertEquals("low", glmParams("glm-5.2", ApiConfig.THINK_LOW)?.getString("reasoning_effort"))
        assertEquals("max", glmParams("glm-5.2", ApiConfig.THINK_ON)?.getString("reasoning_effort"))
    }

    @Test
    fun `glm-4_7 等旧型号用 thinking 开关`() {
        for (model in listOf("glm-4.7", "glm-4.6", "glm-4.5", "glm-5", "glm-5.1", "glm-4.6v")) {
            assertEquals(
                model, "disabled",
                glmParams(model, ApiConfig.THINK_OFF)?.getJSONObject("thinking")?.getString("type")
            )
            assertEquals(
                model, "enabled",
                glmParams(model, ApiConfig.THINK_ON)?.getJSONObject("thinking")?.getString("type")
            )
            assertEquals(
                model, "enabled",
                glmParams(model, ApiConfig.THINK_HIGH)?.getJSONObject("thinking")?.getString("type")
            )
        }
        // 4.5 以下与非对话型号不传参
        assertNull(glmParams("glm-4.1v", ApiConfig.THINK_ON))
        assertNull(glmParams("cogview-4", ApiConfig.THINK_ON))
        assertNull(glmParams("glm-image", ApiConfig.THINK_OFF))
    }

    @Test
    fun `聚合商下模型名是 GLM 也按 GLM 口径`() {
        val p = apiConfigThinkingParamsFor(
            "某聚合商", "https://api.example.com/v1", "glm-5.4", ApiConfig.THINK_OFF
        )
        assertEquals("low", p?.getString("reasoning_effort"))
        val byBase = apiConfigThinkingParamsFor(
            "某厂商", "https://open.bigmodel.cn/api/paas/v4", "glm-4.7", ApiConfig.THINK_OFF
        )
        assertEquals("disabled", byBase?.getJSONObject("thinking")?.getString("type"))
    }

    @Test
    fun `GLM 思考档位展示按型号分档`() {
        assertEquals(
            listOf(ApiConfig.THINK_AUTO, ApiConfig.THINK_LOW, ApiConfig.THINK_MEDIUM, ApiConfig.THINK_HIGH),
            apiConfigThinkingLevelsOf("zhipu", "glm-5.4")
        )
        assertEquals(
            listOf(
                ApiConfig.THINK_AUTO, ApiConfig.THINK_OFF,
                ApiConfig.THINK_LOW, ApiConfig.THINK_MEDIUM, ApiConfig.THINK_HIGH
            ),
            apiConfigThinkingLevelsOf("zhipu", "glm-5.2")
        )
        assertEquals(
            listOf(ApiConfig.THINK_AUTO, ApiConfig.THINK_OFF, ApiConfig.THINK_ON),
            apiConfigThinkingLevelsOf("zhipu", "glm-4.7")
        )
        assertEquals(listOf(ApiConfig.THINK_AUTO), apiConfigThinkingLevelsOf("zhipu", "cogview-4"))
    }

    @Test
    fun `旧模型能力与思考不回归`() {
        // DeepSeek / MiMo 能力
        assertEquals(textCaps, apiConfigGuessModelCaps("deepseek-v4-pro"))
        assertEquals(
            setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_TOOL),
            apiConfigGuessModelCaps("deepseek-flash")
        )
        assertEquals(
            setOf(
                ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE, ApiConfig.CAP_VIDEO,
                ApiConfig.CAP_AUDIO, ApiConfig.CAP_TOOL
            ),
            apiConfigGuessModelCaps("mimo-v2.6-pro")
        )
        // DeepSeek 思考仍是 thinking.type 开关
        val ds = apiConfigThinkingParamsFor(
            "DeepSeek", "https://api.deepseek.com/v1", "deepseek-v4-pro", ApiConfig.THINK_OFF
        )
        assertEquals("disabled", ds?.getJSONObject("thinking")?.getString("type"))
        assertFalse(ds?.has("reasoning_effort") ?: true)
        // MiMo 无思考映射, 自动档一律不传参
        assertNull(
            apiConfigThinkingParamsFor(
                "Xiaomi MiMo", "https://api.xiaomimimo.com/v1", "mimo-v2.6-pro", ApiConfig.THINK_HIGH
            )
        )
        assertNull(
            apiConfigThinkingParamsFor(
                "DeepSeek", "https://api.deepseek.com/v1", "deepseek-v4-pro", ApiConfig.THINK_AUTO
            )
        )
        // 视频直发仍只有 MiMo, GLM 不标记
        assertTrue(ModelSnapshot.fromProvider("mimo", ApiConfig.PRESETS.first { it.id == "mimo" }).videoDirectVendor)
        assertFalse(ModelSnapshot.fromProvider("zhipu", zhipu).videoDirectVendor)
    }
}
