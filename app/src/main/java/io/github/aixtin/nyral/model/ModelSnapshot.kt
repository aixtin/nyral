package io.github.aixtin.nyral.model

import org.json.JSONObject
import java.security.MessageDigest
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.memory.update

/**
 * 一次请求要用的整套模型配置: 地址、钥匙、模型、鉴权方式、厂商标识永远来自同一份配置。
 *
 * 旧读法是每个字段各读一次、各回退一次: 辅助配置缺个钥匙就会拿主配置的钥匙去敲辅助的地址,
 * 使用者在两次读取之间切了模型, 拼出来的更是谁都没配过的怪物配置, 日志里满屏 401 就是这么来的。
 * 现在入口只有一个: [ApiConfig.snapshot] 拿主配置, [MemoryApiConfig.snapshot] 拿后台配置
 * (独立辅助配置齐全才用, 缺任何一样整套回退主配置)。拿到之后请求全程只看这份快照, 不再回头读配置。
 */
@Suppress("LongParameterList") // 快照就是一整套配置, 字段拆成几个小对象反而容易拆散同源保证
internal data class ModelSnapshot(
    /** 配置来源: "main" 主对话配置 / "aux" 独立辅助配置 */
    val source: String,
    /** 厂商标识: 主配置是 provider id, 辅助配置固定 "memory-aux" */
    val providerId: String,
    /** 厂商显示名, 只进日志 */
    val label: String,
    /** 接口根地址(已去尾部斜杠); 本地模型和没填地址的配置是空串, 不再兜底成别家的地址 */
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    /** bearer / x-api-key / header */
    val authType: String,
    /** authType=header 时的自定义请求头名 */
    val authHeader: String,
    val isLocal: Boolean = false,
    val localUri: String = "",
    val thinkingEffort: String = ApiConfig.THINK_AUTO,
    val capabilities: Set<String> = emptySet(),
) {
    /** /chat/completions 完整地址; 没地址时是空串, 调用方必须先查 [backgroundSkip] 或自行报错 */
    val chatUrl: String get() = if (baseUrl.isBlank()) "" else baseUrl + "/chat/completions"

    /** tools/视频/音频降级状态按这个组合记, 跟旧的 providerId|model 口径一致 */
    val combo: String get() = providerId + "|" + model

    fun hasCap(cap: String): Boolean = cap in capabilities

    /** 视频直发厂商标记(2026-12-27 atin 拍板): 只有小米 MiMo 能吃 video_url 直发, 其他模型一律不直发走落库索引卡, 不再给使用者开关 */
    val videoDirectVendor: Boolean get() = providerId == "mimo" || model.contains("mimo", ignoreCase = true)

    /** 按快照里的鉴权方式造请求头, 不再有调用点自己写死 Bearer */
    fun authHeaders(): Map<String, String> = authHeadersFor(authType, authHeader, apiKey)

    /** 思考档位换厂商参数; 判定只看快照里的厂商/地址/模型, 中途切模型也换不了脑子 */
    fun thinkingParams(): JSONObject? =
        apiConfigThinkingParamsFor(label, baseUrl, model, thinkingEffort)

    /**
     * 配置指纹: 整套配置的 SHA-256。配置类错误(401/403)按它记黑名单,
     * 钥匙本身不进日志也不进明文状态, 改了任何一样指纹就变, 自然放行重探。
     */
    fun fingerprint(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // 逐段带长度喂进去, 字段边界挪动也不会撞出同一个指纹
        for (part in listOf(source, providerId, baseUrl, model, authType, authHeader, apiKey)) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 日志用的一行描述: 厂商+模型+来源, 钥匙只记有没有 */
    fun logDesc(): String =
        "厂商=" + label.ifBlank { providerId } + " 模型=" + model.ifBlank { "(空)" } +
            " 来源=" + source + " 钥匙=" + if (apiKey.isBlank()) "无" else "有"

    /** 后台能不能拿这份配置发请求; 不能就回原因, 调用方记一行日志整轮跳过 */
    fun backgroundSkip(): BackgroundSkip? = when {
        isLocal -> BackgroundSkip.LOCAL
        baseUrl.isBlank() -> BackgroundSkip.NO_BASE
        apiKey.isBlank() -> BackgroundSkip.NO_KEY
        model.isBlank() -> BackgroundSkip.NO_MODEL
        else -> null
    }

    companion object {
        const val SOURCE_MAIN = "main"
        const val SOURCE_AUX = "aux"
        const val AUX_PROVIDER_ID = "memory-aux"

        /** 鉴权头的唯一造法: 快照、保存前连通性测试、拉模型列表都走这里, 口径不会再各写一份 */
        fun authHeadersFor(authType: String, authHeader: String, key: String): Map<String, String> =
            when (authType) {
                "x-api-key" -> mapOf("x-api-key" to key)
                "header" -> mapOf(authHeader.ifBlank { "Authorization" } to key)
                else -> mapOf("Authorization" to "Bearer $key")
            }

        fun normalizeAuthType(v: String): String =
            if (v == "x-api-key" || v == "header") v else "bearer"

        /**
         * 从一个 Provider 对象整套取。调用方先读当前 id、再取一次 providers 列表,
         * 找到的对象本身是原子的: 读取途中使用者切模型或改配置, 拿到的也永远是某一份完整配置,
         * 不会拼出半套新的半套旧的。
         */
        fun fromProvider(currentId: String, p: ApiConfig.Provider?): ModelSnapshot {
            if (p == null) {
                // 当前 id 在列表里找不到了(被删/配置损坏): 地址模型给旧兜底, 钥匙是空的,
                // 主对话会报未配置、后台会跳过, 不会真发出请求
                return ModelSnapshot(
                    SOURCE_MAIN, currentId, currentId, ApiConfig.DEFAULT_BASE, "",
                    ApiConfig.DEFAULT_MODEL, "bearer", "Authorization",
                    capabilities = apiConfigDefaultCaps(),
                )
            }
            val local = p.type == "local"
            val model = modelOf(p)
            return ModelSnapshot(
                source = SOURCE_MAIN,
                providerId = p.id,
                label = p.label,
                // 本地模型和没填地址的自定义配置不再兜底成 DeepSeek 的地址:
                // 拿别家的钥匙敲 DeepSeek 的门就是 401 满屏的另一半根因
                baseUrl = p.defaultBase.trim().trimEnd('/'),
                apiKey = p.key.trim(),
                model = model,
                authType = normalizeAuthType(p.authType),
                authHeader = p.authHeader.ifBlank { "Authorization" },
                isLocal = local,
                localUri = if (local) p.uri else "",
                thinkingEffort = p.thinkingEffort,
                capabilities = apiConfigCapabilitiesFor(p, model),
            )
        }

        /** 某供应商当前生效的子模型; 没填模型就留空, 不再借 DeepSeek 的默认模型名 */
        private fun modelOf(p: ApiConfig.Provider): String {
            val sm = p.selectedModel
            return when {
                p.models.isEmpty() -> p.defaultModel.trim()
                sm.isNotBlank() && p.models.contains(sm) -> sm
                else -> p.defaultModel.ifBlank { p.models.first() }.trim()
            }
        }

        /**
         * 后台配置怎么定: 独立辅助配置启用且地址/钥匙/模型齐全才整套用它,
         * 缺任何一样整套回退主配置。没有"地址用辅助的、钥匙借主配置"这种中间态。
         */
        fun resolveBackground(aux: MemoryApiConfig.Config, main: ModelSnapshot): ModelSnapshot {
            val complete = aux.enabled && aux.base.isNotBlank() &&
                aux.key.isNotBlank() && aux.model.isNotBlank()
            if (!complete) return main
            return ModelSnapshot(
                source = SOURCE_AUX,
                providerId = AUX_PROVIDER_ID,
                label = aux.label.trim().ifBlank { "辅助模型" },
                baseUrl = aux.base.trim().trimEnd('/'),
                apiKey = aux.key.trim(),
                model = aux.model.trim(),
                authType = normalizeAuthType(aux.authType),
                authHeader = aux.authHeader.ifBlank { "Authorization" },
                capabilities = setOf(ApiConfig.CAP_TEXT),
            )
        }
    }
}

/** 后台跳过的原因; 日志措辞在 [BackgroundBackfill] 里统一 */
internal enum class BackgroundSkip { LOCAL, NO_BASE, NO_KEY, NO_MODEL }
