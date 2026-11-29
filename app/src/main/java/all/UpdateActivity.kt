package io.github.aixtin.nyral

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 检查更新页。
 *
 * 版本详情的来源由 UpdateChecker 自动测速选定（GitHub / Gitee 竞速，快的胜出），
 * 两个仓库的 Release 日志内容一致，因此页面不提供"切换仓库"，只展示当前生效的来源与实测耗时。
 * 下载通道仍由用户手动选择：官方直链 / GitHub / Gitee。
 */
class UpdateActivity : Activity() {

    internal lateinit var column: LinearLayout
    private var scrollView: ScrollView? = null
    private var refreshBtn: ImageView? = null
    private var spinAnim: android.animation.ObjectAnimator? = null

    private var snapshot: UpdateChecker.Snapshot? = null
    private var cacheAt = 0L
    internal var current = "0"
    internal var loading = false
    private var failed = false

    /** 历史版本展开状态（tag 集合） */
    internal val expanded = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = UpdateChecker.currentVersion(this)

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.upd_title), right = { bar ->
            val btn = ImageView(this).apply {
                setImageResource(R.drawable.lucide_refresh_cw)
                setColorFilter(Ui.TEXT)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { refresh(force = true) }
            }
            refreshBtn = btn
            bar.addView(btn)
        }))

        val sv = ScrollView(this).apply { isFillViewport = true }
        scrollView = sv
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(32))
        }
        sv.addView(column, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(sv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // 首屏先吃本地缓存，避免每次进来都空白等网络
        UpdateChecker.readCache(this)?.let {
            snapshot = it.first
            cacheAt = it.second
        }
        render()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        // 回前台且缓存已过期：静默刷新一次
        if (!loading && cacheAt > 0 && System.currentTimeMillis() - cacheAt > UpdateChecker.CACHE_TTL_MS) {
            refresh()
        }
    }

    /**
     * 拉取最新版本详情。
     * fix(2026-11-16): 一小时缓存此前只用于"首屏先渲染旧数据", 每次进页面仍会对两个仓库各查一次
     * (GitHub 未带 token/ETag, 60 次/小时配额下很快就会 403 静默落回 Gitee)。
     * 现在缓存新鲜期内直接重画缓存, 只有过期或用户主动点刷新(force=true)才走网络。
     */
    internal fun refresh(force: Boolean = false) {
        if (loading) return
        if (!force && cacheAt > 0 && System.currentTimeMillis() - cacheAt < UpdateChecker.CACHE_TTL_MS) {
            render()
            return
        }
        loading = true
        failed = false
        spin()
        render()
        UpdateChecker.refresh(this) { snap ->
            loading = false
            if (snap != null) {
                snapshot = snap
                cacheAt = System.currentTimeMillis()
                failed = false
            } else if (snapshot == null) {
                failed = true
            }
            render()
            stopSpin()
        }
    }

    /** 刷新中：右上角刷新图标持续旋转，拉取结束停下 */
    private fun spin() {
        val btn = refreshBtn ?: return
        stopSpin()
        spinAnim = android.animation.ObjectAnimator.ofFloat(btn, View.ROTATION, 0f, 360f).apply {
            duration = 800
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            start()
        }
    }

    private fun stopSpin() {
        spinAnim?.cancel()
        spinAnim = null
        refreshBtn?.rotation = 0f
    }

    // ============================ 渲染 ============================

    internal fun render() {
        val keepY = scrollView?.scrollY ?: 0
        column.removeAllViews()

        val snap = snapshot
        val latestTag = snap?.let { UpdateChecker.latestVersion(it) }
        val latest = snap?.releases?.firstOrNull { it.tag == latestTag }
        val hasUpdate = latestTag != null && UpdateChecker.compareVersion(latestTag, current) > 0

        buildStatus(snap, latestTag, hasUpdate)
        if (snap != null) buildChannels(snap, latestTag, hasUpdate)
        if (latest != null) buildBody(latest)
        if (snap != null && snap.releases.size > 1) buildHistory(snap, latestTag)
        buildFooter(snap)

        scrollView?.post { scrollView?.scrollTo(0, keepY) }
    }

    // ============================ 交互 ============================

    internal fun doDownload(channel: UpdateChecker.Channel, tag: String) {
        val ok = UpdateChecker.download(this, channel, tag)
        Toast.makeText(
            this,
            if (ok) getString(R.string.upd_download_started) else getString(R.string.upd_download_failed),
            Toast.LENGTH_SHORT
        ).show()
    }

    internal fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, getString(R.string.about_17), Toast.LENGTH_SHORT).show() }
    }

}
