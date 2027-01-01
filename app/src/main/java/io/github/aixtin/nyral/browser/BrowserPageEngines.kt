package io.github.aixtin.nyral.browser

import android.content.Context
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.R

/** 搜索引擎: name 显示名, search 搜索模板(含 {q}), home 首页, key 预设标识(空=自定义) */
internal data class Engine(val name: String, val search: String, val home: String, val key: String = "")

/**
 * 引擎配置数据层(2026-12-27 砍抽屉): 旧汉堡面板里的引擎管理/
 * 登录数据 UI 已随抽屉删除(备份 backups_browser_drawer_20261227/),
 * 这里只留 open 搜索词转址要用的配置读取与持久化。登录 Cookie
 * 一律不清: 清理入口没了, 登录态只增不减, 要清走 browser
 * clear_cache 工具且必须使用者明确要求。
 */

/** 内置预设引擎: 百度/必应/谷歌/搜狗/神马/知乎 */
internal fun BrowserPage.presetEngines(): String =
    """[
      {"n":"百度","k":"baidu","s":"https://www.baidu.com/s?wd={q}","h":"https://www.baidu.com"},
      {"n":"必应","k":"bing","s":"https://www.bing.com/search?q={q}","h":"https://www.bing.com"},
      {"n":"谷歌","k":"google","s":"https://www.google.com/search?q={q}","h":"https://www.google.com"},
      {"n":"搜狗","k":"sogou","s":"https://www.sogou.com/web?query={q}","h":"https://www.sogou.com"},
      {"n":"神马","k":"sm","s":"https://m.sm.cn/s?q={q}","h":"https://m.sm.cn"},
      {"n":"知乎","k":"zhihu","s":"https://www.zhihu.com/search?type=content&q={q}","h":"https://www.zhihu.com"}]"""

internal fun BrowserPage.loadEngines() {
    val sp = act.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE)
    var saved = sp.getString("engines", null)
    if (saved.isNullOrBlank()) saved = presetEngines()
    try {
        engines.clear()
        val arr = org.json.JSONArray(saved)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val n = o.getString("n")
            val k = o.optString("k", "")
            engines.add(Engine(engineLabelOf(n, k), o.getString("s"), o.optString("h", o.getString("s")), if (k.isNotEmpty()) k else engineKeyOf(n)))
        }
    } catch (e: Exception) {
        engines.clear()
        engines.add(Engine(act.getString(R.string.br_engine_baidu), "https://www.baidu.com/s?wd={q}", "https://www.baidu.com", "baidu"))
    }
    engineIdx = sp.getInt("idx", 0).coerceIn(0, (engines.size - 1).coerceAtLeast(0))
}

internal fun BrowserPage.saveEngines() {
    val arr = org.json.JSONArray()
    for (e in engines) arr.put(org.json.JSONObject().put("n", e.name).put("k", e.key).put("s", e.search).put("h", e.home))
    act.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).edit()
        .putString("engines", arr.toString()).putInt("idx", engineIdx).apply()
}
