package io.github.aixtin.nyral.model

// 自动生成, 勿手改: scripts/update_model_caps.py 每日从 models.dev 拉取三家预设供应商能力。
// 人工修正放 scripts/model_caps_overrides.json, 脚本合并生成, 不会被冲掉。
// 思考档位参数映射与视频直发标记仍是人工规则(ApiCurrent/ModelSnapshot), 不在此表。
internal data class GeneratedModelCaps(val caps: Set<String>, val context: Int, val reasoning: Boolean)

internal val GENERATED_MODEL_CAPS: Map<String, Map<String, GeneratedModelCaps>> = mapOf(
    "deepseek" to mapOf(
        "deepseek-flash" to GeneratedModelCaps(setOf("text", "image", "tool"), 1048576, true),
        "deepseek-v4-flash" to GeneratedModelCaps(setOf("text", "image", "tool"), 1048576, true),
        "deepseek-v4-flash-vision-exp" to GeneratedModelCaps(setOf("text", "image", "tool"), 1048576, true),
        "deepseek-v4-pro" to GeneratedModelCaps(setOf("text", "tool"), 1048576, true),
    ),
    "zhipu" to mapOf(
        "glm-4.5" to GeneratedModelCaps(setOf("text", "tool"), 131072, true),
        "glm-4.5-air" to GeneratedModelCaps(setOf("text", "tool"), 131072, true),
        "glm-4.5-flash" to GeneratedModelCaps(setOf("text", "tool"), 131072, true),
        "glm-4.5v" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 65536, true),
        "glm-4.6" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-4.6v" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 131072, true),
        "glm-4.6v-flash" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 131072, true),
        "glm-4.7" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-4.7-flash" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-4.7-flashx" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-5" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-5.1" to GeneratedModelCaps(setOf("text", "tool"), 202752, true),
        "glm-5.2" to GeneratedModelCaps(setOf("text", "tool"), 1000000, true),
        "glm-5.3" to GeneratedModelCaps(setOf("text", "tool"), 1000000, true),
        "glm-5.3-flash" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 1000000, true),
        "glm-5.3-flashx" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 1000000, true),
        "glm-5.3-flashx-legal" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 1000000, true),
        "glm-5.4" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 1000000, true),
        "glm-5v-turbo" to GeneratedModelCaps(setOf("text", "image", "video", "tool"), 202752, true),
    ),
    "mimo" to mapOf(
        "mimo-v2.6-flash" to GeneratedModelCaps(setOf("text", "image", "video", "audio", "tool"), 1048576, true),
        "mimo-v2.6-pro" to GeneratedModelCaps(setOf("text", "image", "video", "audio", "tool"), 1048576, true),
        "mimo-v2.6-pro-ultraspeed" to GeneratedModelCaps(setOf("text", "image", "video", "audio", "tool"), 1048576, true),
    ),
)
