package io.github.aixtin.nyral.web

import org.json.JSONObject
import java.net.URLEncoder
import io.github.aixtin.nyral.chat.snippet
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.memory.count
import io.github.aixtin.nyral.tools.WebTools
import io.github.aixtin.nyral.SearchConfig

/** WebTools 搜索组: 多引擎网页搜索(搜狗移动端 -> 必应RSS -> 必应网页 -> 百度), 单引擎空结果/被反爬自动切换。 */

/**
 * 参数: {"q":"搜索关键词","max_results":5}
 * 返回: 多引擎网页搜索结果(标题+链接+摘要), 最多 max_results 条。
 * 引擎优先级: 搜狗移动端 -> 必应RSS -> 必应网页 -> 百度, 单个引擎空结果/被反爬时自动切换下一个。
 */

private fun streakHint(): String {
    if (WebTools.searchStreak < 4) return ""
    return "\n【检索收敛提示】本轮已连续检索 $WebTools.searchStreak 次。若以上结果仍不含目标信息, " +
        "请立即停止继续检索, 基于已有信息作答或如实说明未找到; 不要再换关键词重复搜索。"
}

internal fun webSearch(arg: String): String {
    val json = try { JSONObject(arg) } catch (e: Exception) { null }
    val query = json?.optString("q")?.takeIf { it.isNotBlank() } ?: arg.trim()
    val maxResults = (json?.optInt("max_results", 5) ?: 5).coerceIn(1, 10)
    if (query.isBlank()) return "错误: 搜索关键词为空"
    if (query.length > 200) return "错误: 关键词过长"

    val nowMs = System.currentTimeMillis()
    WebTools.searchStreak = if (nowMs - WebTools.lastSearchAt in 1..180000L) WebTools.searchStreak + 1 else 1
    WebTools.lastSearchAt = nowMs

    val attempts = listOf(
        // DeepSeek 原生搜索(2026-12-28 atin 批准): 官方给 Agent 的路是独立 Search 接口,
        // 对话内 deepseek_web_search 不能与自家 function 工具同声明(官方文档错误表),
        // Nyral 每轮都带 terminal, 声明了会整轮 400; 走 Search 接口索引同源、终端不丢。
        // 按成功请求计费 5 元/千次, 开关在搜索设置; 无官方 key/失败自动回落后续引擎。
        "DeepSeek" to { deepseekSearch(query, maxResults) },
        "Tavily" to { tavilySearch(query, maxResults) },
        "搜狗移动端" to { sogouSearch(query) },
        "必应RSS" to { bingRssSearch(query) },
        "必应网页" to { bingHtmlSearch(query) },
        "百度" to { baiduSearch(query) },
    )
    WebTools.tavilyNote = ""
    val failures = mutableListOf<String>()
    for ((name, fn) in attempts) {
        val hits = try { fn() } catch (e: Exception) { emptyList<SearchHit>() }
        val effective = hits.take(maxResults)
        if (effective.isNotEmpty()) {
            return formatSearchResults("搜索结果来源:【$name】", effective) + tavilyNoteSuffix() + streakHint()
        }
        failures += name
    }
    return "未找到搜索结果(已依次尝试: ${failures.joinToString("→")}, 均为空或被拦截)。" +
            "\n建议换更精确的关键词重试, 或直接 web(action=fetch) 访问百度百科/豆瓣/猫眼等已知站点。" + tavilyNoteSuffix() + streakHint()
}

private data class SearchHit(val title: String, val link: String, val snippet: String)

/** Tavily 降级提示透出给 AI(额度用完/key 无效), 读后即清 */
private fun tavilyNoteSuffix(): String {
    val n = WebTools.tavilyNote
    WebTools.tavilyNote = ""
    return if (n.isEmpty()) "" else "\n$n"
}

private fun formatSearchResults(tag: String, hits: List<SearchHit>): String {
    val sb = StringBuilder(tag)
    hits.forEachIndexed { i, h ->
        sb.append("\n${i + 1}. ${h.title}\n   ${h.link}\n   ${if (h.snippet.isEmpty()) "(无摘要)" else h.snippet}")
    }
    return sb.toString().trim()
}

/** 去除 HTML 标签 + 解码实体 + 挤压空白 */
private fun cleanHtml(s: String): String {
    return s.replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&apos;", "'").replace(Regex("\\s+"), " ").trim()
}

private fun cleanUrl(u: String?): String =
    (u ?: "").trim().replace("&amp;", "&").replace(Regex("\\s+"), "")

/** 反爬/验证页特征: 命中任一视为该引擎抓取失败, 交给下一引擎 */
private fun blocked(html: String): Boolean =
    listOf("安全验证", "验证码", "captcha", "请开启JavaScript", "访问过于频繁", "发生错误")
        .any { html.contains(it, ignoreCase = true) }

/** 相对链接解析为绝对链接 */
private fun toAbs(base: String, href: String): String? {
    val h = href.trim()
    if (h.isEmpty()) return null
    if (h.startsWith("http://") || h.startsWith("https://")) return h
    if (h.startsWith("//")) return "https:$h"
    if (h.startsWith("/")) {
        val root = Regex("^(https?://[^/]+)").find(base)?.groupValues?.get(1) ?: return null
        return root + h
    }
    return null
}

/** 引擎0: Tavily API(2026-12-08): 正经搜索接口, 质量稳; 未配 key 返回空走后续引擎。
 *  端点固定可信(api.tavily.com), 不走 SSRF 锁定连接; 失败静默回落爬虫引擎。 */
private fun tavilySearch(query: String, maxResults: Int): List<SearchHit> {
    val key = SearchConfig.tavilyKey()
    if (key.isBlank()) return emptyList()
    val payload = JSONObject()
        .put("api_key", key)
        .put("query", query)
        .put("max_results", maxResults.coerceIn(1, 10))
        .toString()
    val conn = java.net.URL("https://api.tavily.com/search").openConnection() as java.net.HttpURLConnection
    return try {
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", WebTools.UA)
        conn.doOutput = true
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            WebTools.tavilyNote = when (code) {
                401, 403 -> "提示: Tavily key 无效或未授权(HTTP $code), 本次已自动改用内置引擎, 请检查设置里的 key。"
                429, 432 -> "提示: Tavily 本月免费额度已用完(HTTP $code), 本次已自动改用内置引擎, 下月自动恢复。"
                else -> ""
            }
            return emptyList()
        }
        WebTools.tavilyNote = ""
        val arr = JSONObject(text).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchHit>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val link = item.optString("url").trim().takeIf { it.isNotEmpty() } ?: continue
            out += SearchHit(item.optString("title"), link, item.optString("content"))
            if (out.size >= maxResults) break
        }
        out
    } catch (e: Exception) {
        emptyList()
    } finally {
        conn.disconnect()
    }
}

/** 引擎0: DeepSeek Search 接口(2026-12-28): 官方自研搜索引擎, 与 DeepSeek App 同源索引。
 *  端点固定可信(api.deepseek.com), key 只认官方端点配置(SearchConfig.deepseekKey 把关);
 *  未配/关开关返回空走后续引擎。summary 是长摘要(600~800 字, 给模型读的), snippet 太短不用。 */
private fun deepseekSearch(query: String, maxResults: Int): List<SearchHit> {
    val key = SearchConfig.deepseekKey()
    if (key.isBlank()) return emptyList()
    val payload = JSONObject()
        .put("query", query)
        .put("count", maxResults.coerceIn(1, 10))
        .toString()
    val conn = java.net.URL("https://api.deepseek.com/v1/tools/search").openConnection() as java.net.HttpURLConnection
    return try {
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.setRequestProperty("User-Agent", WebTools.UA)
        conn.doOutput = true
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) return emptyList()
        val arr = JSONObject(text).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchHit>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val link = item.optString("url").trim().takeIf { it.isNotEmpty() } ?: continue
            val snippet = item.optString("summary").ifBlank { item.optString("snippet") }
            val date = item.optString("date").take(10)
            out += SearchHit(item.optString("title"), link,
                if (date.isNotEmpty()) "[$date] $snippet" else snippet)
            if (out.size >= maxResults) break
        }
        out
    } catch (e: Exception) {
        emptyList()
    } finally {
        conn.disconnect()
    }
}

/** 引擎1: 必应 RSS 接口(format=rss), 标准 XML 结构, 最稳定 */
private fun bingRssSearch(query: String): List<SearchHit> {
    val url = "https://cn.bing.com/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=rss&setlang=zh-cn"
    val raw = download(url, WebTools.SEARCH_UA) ?: return emptyList()
    if (blocked(raw) || !raw.contains("<item")) return emptyList()
    val out = mutableListOf<SearchHit>()
    for (item in Regex("(?is)<item>.*?</item>").findAll(raw)) {
        val m = item.value
        val title = Regex("(?is)<title>(.*?)</title>").find(m)?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), "")?.trim() ?: continue
        // RSS 里 link 常为必应重定向, description 内嵌真实链接优先取
        val descRaw = Regex("(?is)<description>(.*?)</description>").find(m)?.groupValues?.get(1).orEmpty()
        val realLink = Regex("(?i)href=\"(https?://[^\"]+)\"").find(descRaw)?.groupValues?.get(1)
        val link = realLink ?: Regex("(?is)<link>(.*?)</link>").find(m)?.groupValues?.get(1)?.trim()
        if (link != null && title.isNotEmpty()) out += SearchHit(title, link, cleanHtml(descRaw))
    }
    return out
}

/** 引擎2: 必应网页版, 解析 b_algo 结果块, 对中文冷门词命中率高于 RSS */
private fun bingHtmlSearch(query: String): List<SearchHit> {
    val url = "https://cn.bing.com/search?q=" + URLEncoder.encode(query, "UTF-8") + "&setlang=zh-cn"
    val raw = download(url, WebTools.SEARCH_UA) ?: return emptyList()
    if (blocked(raw)) return emptyList()
    val out = mutableListOf<SearchHit>()
    for (block in Regex("(?is)<li class=\"b_algo\".*?</li>").findAll(raw)) {
        val b = block.value
        val a = Regex("(?is)<h2[^>]*>\\s*<a[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>").find(b) ?: continue
        val link = cleanUrl(toAbs(url, a.groupValues[1])).takeIf { it.isNotEmpty() } ?: continue
        val title = cleanHtml(a.groupValues[2])
        if (title.isEmpty()) continue
        val snippet = Regex("(?is)<p[^>]*>(.*?)</p>").find(b)?.groupValues?.get(1).orEmpty()
        out += SearchHit(title, link, cleanHtml(snippet))
    }
    return out
}

/** 引擎3: 百度网页版, 解析 result c-container 结果块, 中文命中率最高但反爬最严 */
private fun baiduSearch(query: String): List<SearchHit> {
    val url = "https://www.baidu.com/s?wd=" + URLEncoder.encode(query, "UTF-8") + "&rn=10"
    val raw = download(url, WebTools.SEARCH_UA) ?: return emptyList()
    if (blocked(raw)) return emptyList()
    val out = mutableListOf<SearchHit>()
    for (block in Regex("(?is)<div class=\"result c-container\".*?</div>").findAll(raw)) {
        val b = block.value
        val a = Regex("(?is)<h3[^>]*>.*?<a[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>").find(b) ?: continue
        val link = cleanUrl(toAbs(url, a.groupValues[1])).takeIf { it.isNotEmpty() } ?: continue
        val title = cleanHtml(a.groupValues[2])
        if (title.isEmpty()) continue
        val snippet = Regex("(?is)<(?:span|div)[^>]*class=\"[^\"]*(?:content-right|c-abstract)[^\"]*\"[^>]*>(.*?)</(?:span|div)>")
            .find(b)?.groupValues?.get(1).orEmpty()
        out += SearchHit(title, link, cleanHtml(snippet))
    }
    return out
}

/** 引擎1: 搜狗移动端 (m.sogou.com), 国内直连稳定、无验证码、无需cookie。
 *  实测冷门影片名稳定返回 6~10 条相关结果(标题+真实链接+摘要)。
 *  真实链接藏在 href 的 url= / pcurl= 参数里(URL 编码), 解析失败则用搜狗跳转链接兜底。 */
private fun sogouSearch(query: String): List<SearchHit> {
    val url = "https://m.sogou.com/web/searchList.jsp?keyword=" + URLEncoder.encode(query, "UTF-8")
    val raw = download(url, WebTools.SEARCH_UA) ?: return emptyList()
    if (blocked(raw)) return emptyList()
    val out = mutableListOf<SearchHit>()
    val aRe = Regex("(?is)<a class=\"resultLink[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>")
    for (am in aRe.findAll(raw)) {
        val href = am.groupValues[1]
        val title = cleanHtml(am.groupValues[2])
        if (title.isEmpty() || listOf("大家还在搜", "相关搜索").any { title.contains(it) }) continue
        // 真实链接藏在 href 的 url= / pcurl= 参数里(URL编码), 解析失败则用搜狗跳转链接
        val real = Regex("[?&](?:url|pcurl)=([^&]+)").find(href)
            ?.groupValues?.get(1)?.let {
                try { java.net.URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { null }
            }?.takeIf { it.startsWith("http") }
            ?: toAbs(url, href) ?: continue
        // 摘要: 该结果 a 标签之后最近的一个 txt-summary 块
        val after = raw.substring(am.range.last + 1, minOf(raw.length, am.range.last + 1 + 4000))
        val snippet = Regex("(?is)class=\"txt-summary[^\"]*\"[^>]*>\\s*<div class=\"[^\"]*\">(.*?)</div>")
            .find(after)?.groupValues?.get(1)?.let { cleanHtml(it) }.orEmpty()
        out += SearchHit(title, real, snippet)
    }
    return out
}
