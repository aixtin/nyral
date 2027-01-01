package io.github.aixtin.nyral.browser
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.R


internal fun BrowserPage.engineKeyOf(n: String): String = when (n) {
    "百度", "baidu" -> "baidu"
    "必应", "bing" -> "bing"
    "谷歌", "google" -> "google"
    "搜狗", "sogou" -> "sogou"
    "神马", "sm" -> "sm"
    "知乎", "zhihu" -> "zhihu"
    else -> ""
}

/** 预设 key -> 当前 locale 显示名（自定义引擎原样返回） */
internal fun BrowserPage.engineLabelOf(n: String, k: String): String {
    val key = if (k.isNotEmpty()) k else engineKeyOf(n)
    val r = when (key) {
        "baidu" -> R.string.br_engine_baidu
        "bing" -> R.string.br_engine_bing
        "google" -> R.string.br_engine_google
        "sogou" -> R.string.br_engine_sogou
        "sm" -> R.string.br_engine_sm
        "zhihu" -> R.string.br_engine_zhihu
        else -> 0
    }
    return if (r != 0) act.getString(r) else n
}

internal fun BrowserPage.engineLabel(e: Engine): String = engineLabelOf(e.name, e.key)
