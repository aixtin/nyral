package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.BackgroundSkip
import io.github.aixtin.nyral.model.ModelSnapshot
import io.github.aixtin.nyral.model.authHeaders

/**
 * 配置快照的同源保证。
 *
 * 这批用例盯的是满屏 401 的根因: 旧读法每个字段各读一次、各回退一次,
 * 辅助配置缺个钥匙就拿主配置的钥匙敲辅助的地址, 本地模型还把地址兜底成 DeepSeek。
 * 现在整套二选一, 缺任何一样就整套回退, 没地址就是没地址。
 */
class ModelSnapshotTest {

    @Suppress("LongParameterList") // 测试夹具: 每个用例只改它关心的那个字段
    private fun provider(
        id: String = "custom_1",
        label: String = "某厂商",
        base: String = "https://api.example.com/v1/",
        model: String = "model-a",
        key: String = "key-a",
        type: String = "api",
        authType: String = "x-api-key",
        authHeader: String = "X-Custom",
        models: List<String> = emptyList(),
        selected: String = "",
    ) = ApiConfig.Provider(
        id = id, label = label, defaultBase = base, defaultModel = model, key = key,
        isPreset = false, type = type, uri = if (type == "local") "content://m.gguf" else "",
        models = models, selectedModel = selected,
        thinkingEffort = ApiConfig.THINK_OFF,
        capabilities = setOf(ApiConfig.CAP_TEXT, ApiConfig.CAP_IMAGE),
        authType = authType, authHeader = authHeader,
    )

    private val main = ModelSnapshot.fromProvider("custom_1", provider())

    @Test
    fun `主配置整套来自同一个 Provider`() {
        assertEquals("custom_1", main.providerId)
        assertEquals("某厂商", main.label)
        assertEquals("https://api.example.com/v1", main.baseUrl)
        assertEquals("https://api.example.com/v1/chat/completions", main.chatUrl)
        assertEquals("key-a", main.apiKey)
        assertEquals("model-a", main.model)
        assertEquals("x-api-key", main.authType)
        assertEquals(ApiConfig.THINK_OFF, main.thinkingEffort)
        assertTrue(main.hasCap(ApiConfig.CAP_IMAGE))
        assertFalse(main.hasCap(ApiConfig.CAP_VIDEO))
        assertNull(main.backgroundSkip())
    }

    @Test
    fun `视频直发只有小米MiMo厂商标记`() {
        assertTrue(ModelSnapshot.fromProvider("mimo", provider(id = "mimo")).videoDirectVendor)
        assertTrue(ModelSnapshot.fromProvider("custom_1", provider(model = "MiMo-VL")).videoDirectVendor)
        assertFalse(main.videoDirectVendor)
    }

    @Test
    fun `选中的子模型优先于默认模型`() {
        val cfg = ModelSnapshot.fromProvider(
            "custom_1",
            provider(models = listOf("model-a", "model-b"), selected = "model-b")
        )
        assertEquals("model-b", cfg.model)
        assertEquals("custom_1|model-b", cfg.combo)
    }

    @Test
    fun `辅助配置齐全时整套用辅助的`() {
        val aux = MemoryApiConfig.Config(
            true, "辅助厂商", "https://aux.example.com/v1/", "key-aux", "model-aux",
            authType = "header", authHeader = "X-Aux-Key"
        )
        val cfg = ModelSnapshot.resolveBackground(aux, main)
        assertEquals(ModelSnapshot.SOURCE_AUX, cfg.source)
        assertEquals("https://aux.example.com/v1", cfg.baseUrl)
        assertEquals("key-aux", cfg.apiKey)
        assertEquals("model-aux", cfg.model)
        assertEquals(mapOf("X-Aux-Key" to "key-aux"), cfg.authHeaders())
    }

    @Test
    fun `辅助配置缺任何一样都整套回退主配置`() {
        val complete = MemoryApiConfig.Config(
            true, "辅助厂商", "https://aux.example.com/v1", "key-aux", "model-aux"
        )
        val broken = listOf(
            complete.copy(enabled = false),
            complete.copy(base = ""),
            complete.copy(base = "   "),
            complete.copy(key = ""),
            complete.copy(model = ""),
        )
        for (aux in broken) {
            val cfg = ModelSnapshot.resolveBackground(aux, main)
            // 关键是整套: 不能地址是辅助的、钥匙是主配置的
            assertEquals(main, cfg)
            assertEquals("https://api.example.com/v1", cfg.baseUrl)
            assertEquals("key-a", cfg.apiKey)
        }
    }

    @Test
    fun `本地模型不借 DeepSeek 的地址, 后台直接跳过`() {
        val cfg = ModelSnapshot.fromProvider(
            "local_1", provider(id = "local_1", label = "本地", base = "", key = "", type = "local")
        )
        assertTrue(cfg.isLocal)
        assertEquals("", cfg.baseUrl)
        assertEquals("", cfg.chatUrl)
        assertEquals(BackgroundSkip.LOCAL, cfg.backgroundSkip())
    }

    @Test
    fun `空钥匙和没填地址模型都在后台跳过`() {
        assertEquals(
            BackgroundSkip.NO_KEY,
            ModelSnapshot.fromProvider("custom_1", provider(key = "")).backgroundSkip()
        )
        assertEquals(
            BackgroundSkip.NO_BASE,
            ModelSnapshot.fromProvider("custom_1", provider(base = "")).backgroundSkip()
        )
        val noModel = ModelSnapshot.fromProvider("custom_1", provider(model = ""))
        assertEquals("", noModel.model) // 不再借 deepseek-v4-pro 这个名字
        assertEquals(BackgroundSkip.NO_MODEL, noModel.backgroundSkip())
    }

    @Test
    fun `三种鉴权方式各发各的头`() {
        assertEquals(
            mapOf("Authorization" to "Bearer k"),
            ModelSnapshot.authHeadersFor("bearer", "Authorization", "k")
        )
        assertEquals(
            mapOf("x-api-key" to "k"),
            ModelSnapshot.authHeadersFor("x-api-key", "Authorization", "k")
        )
        assertEquals(
            mapOf("X-Custom" to "k"),
            ModelSnapshot.authHeadersFor("header", "X-Custom", "k")
        )
        // 认不出的鉴权方式按 Bearer, 自定义头没填名就用 Authorization
        assertEquals(
            mapOf("Authorization" to "Bearer k"),
            ModelSnapshot.authHeadersFor("custom", "", "k")
        )
        assertEquals(
            mapOf("Authorization" to "k"),
            ModelSnapshot.authHeadersFor("header", "", "k")
        )
    }

    @Test
    fun `指纹随任何一样配置变化, 且不含钥匙本身`() {
        val fp = main.fingerprint()
        assertEquals(64, fp.length)
        assertFalse(fp.contains("key-a"))
        assertFalse(main.logDesc().contains("key-a"))
        assertTrue(main.logDesc().contains("钥匙=有"))
        assertNotEquals(fp, main.copy(apiKey = "key-b").fingerprint())
        assertNotEquals(fp, main.copy(baseUrl = "https://other.example.com/v1").fingerprint())
        assertNotEquals(fp, main.copy(model = "model-b").fingerprint())
        assertNotEquals(fp, main.copy(authType = "bearer").fingerprint())
        assertNotEquals(fp, main.copy(authHeader = "X-Other").fingerprint())
        // 字段边界挪动也不能撞指纹
        assertNotEquals(
            main.copy(model = "ab", apiKey = "c").fingerprint(),
            main.copy(model = "a", apiKey = "bc").fingerprint()
        )
    }

    @Test
    fun `思考参数只看快照里的厂商和模型`() {
        val ds = ModelSnapshot.fromProvider(
            "deepseek",
            provider(id = "deepseek", label = "DeepSeek", base = "https://api.deepseek.com/v1")
        )
        assertEquals(
            "disabled",
            ds.thinkingParams()?.getJSONObject("thinking")?.getString("type")
        )
        // 同一轮里快照没变, 参数就没变; 自动档不传参
        assertNull(ds.copy(thinkingEffort = ApiConfig.THINK_AUTO).thinkingParams())
    }

    @Test
    fun `当前供应商找不到了也不会发出请求`() {
        val cfg = ModelSnapshot.fromProvider("custom_9", null)
        assertEquals("custom_9", cfg.providerId)
        assertEquals("", cfg.apiKey)
        assertEquals(BackgroundSkip.NO_KEY, cfg.backgroundSkip())
    }
}
