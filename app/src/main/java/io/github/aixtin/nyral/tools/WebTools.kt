package io.github.aixtin.nyral.tools

import android.content.Context
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.web.webFetch
import io.github.aixtin.nyral.web.webSave
import io.github.aixtin.nyral.web.webSearch
import io.github.aixtin.nyral.web.webSiteAuth

/**
 * WebTools: 网页抓取工具。
 * 直接使用手机本地网络抓取网页, 提取正文文本, 限长返回。
 * 不依赖 SSH/远端, 手机有网即可用。
 *
 * 站点凭据: app 私有目录 site_auth.json 按域名存 Cookie, 抓取/下载时自动注入,
 * 无需每次由 AI 传参; 过期后用 auth 工具或直接改该文件即可。
 * 注: 2026-09-15 安全审计修复 — 由公共工作目录迁移至私有目录(filesDir),
 * 旧数据首次读取时一次性迁移, 并清理公共区明文残留。
 *
 * 实现按主题拆分: WebSearch(搜索) / WebFetch(抓取+凭据) / WebNet(SSRF+连接) / WebDownload(下载)。
 */
object WebTools {

    internal const val DEFAULT_MAX_CHARS = 3000
    internal const val MAX_BYTES = 2 * 1024 * 1024 // 最多下载 2MB, 防拉爆流量
    internal const val CONNECT_TIMEOUT = 15000
    internal const val READ_TIMEOUT = 30000
    internal const val SITE_AUTH_FILE = "site_auth.json"
    /** site_auth.json 内元信息键(带 __ 前缀, 所有站点遍历均跳过): 最近一次保存时间戳(epoch ms) */
    internal const val SITE_AUTH_META = "__updated_at"
    internal val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
    // Bing 搜索用桌面 UA: 移动 UA 下 cn.bing.com 返回非标准结构, 无法解析
    internal val SEARCH_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /** 登录态失效特征文本(命中任一即疑似登录页, 仅对 site_auth 已配置域名检测, 避免公开页误报) */
    internal val LOGIN_EXPIRED_HINTS = listOf(
        "请登录", "请先登录", "请重新登录", "登录后查看", "登录后继续", "登录后可", "登录后即可",
        "登录过期", "登录已过期", "会话已过期", "登录状态已失效", "登录失效",
        "please log in", "please sign in", "please login", "login required",
        "log in to continue", "sign in to continue", "login to continue"
    )

    // 2026-11-09 全工具压测: 查不到答案时模型会在单轮内连续检索 10 次(单轮 50-68s)空转。
    // 这里按 180s 滑动窗累计连续检索次数, 达阈值时在返回体末尾追加显式收敛指令。
    @Volatile internal var lastSearchAt = 0L
    @Volatile internal var searchStreak = 0
    /** Tavily 降级原因(额度用完/key 无效), 随下一次搜索结果透出给 AI, 读后即清 */
    @Volatile internal var tavilyNote = ""

    fun search(arg: String): String = webSearch(arg)
    fun fetch(context: Context, arg: String): String = webFetch(context, arg)
    fun siteAuth(context: Context, arg: String): String = webSiteAuth(context, arg)
    fun save(context: Context, arg: String): String = webSave(context, arg)
}
