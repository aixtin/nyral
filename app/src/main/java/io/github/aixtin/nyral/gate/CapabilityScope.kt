package io.github.aixtin.nyral.gate
import io.github.aixtin.nyral.tools.ToolExecutor

/**
 * 工具可见性过滤(2026-10-30 P3)
 *
 * 特权工具(security_set 能自开门禁)永不下发给 App 内模型:
 * 不进 tools 数组、不进工具清单, 模型没有提权通道
 * (执行侧另有 ToolExecutor 的硬拒兜底)。
 */
object CapabilityScope {
    const val ZONE_WRITE = 1
    const val ZONE_PRIVILEGED = 2

    /** 特权工具: 永不下发给 App 内模型(security_set 能自开门禁) */
    private val PRIVILEGED_TOOLS = setOf("security_set")

    /** 工具所属域; declared >= 0 时以 ToolSpec 显式标注优先 */
    fun zoneOf(tool: String, declared: Int = -1): Int {
        if (declared >= 0) return declared
        if (tool in PRIVILEGED_TOOLS) return ZONE_PRIVILEGED
        return ZONE_WRITE
    }

    /** 模型可见性: 特权域任何情况都不下发, 其余可见 */
    fun allows(tool: String, declared: Int = -1): Boolean =
        zoneOf(tool, declared) != ZONE_PRIVILEGED
}
