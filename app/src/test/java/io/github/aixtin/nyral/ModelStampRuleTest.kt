package io.github.aixtin.nyral

import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.aixtin.nyral.model.PromptText

/**
 * 模型盖章身份说明(2026-12-29 atin 真机实证):
 * 历史里有 assistant·模型名 盖章, 但系统提示没告诉当前模型自己叫什么,
 * 切回 DeepSeek 后她认领了 GLM 的回复。规则里必须带当前模型名。
 */
class ModelStampRuleTest {

    @Test
    fun stampRuleNamesCurrentModel() {
        val rule = PromptText.modelStampRule("deepseek-flash")
        assertTrue(rule.contains("你当前运行的模型是 deepseek-flash"))
        assertTrue(rule.contains("assistant·deepseek-flash 是你自己说的"))
        assertTrue(rule.contains("不要认领"))
    }
}
