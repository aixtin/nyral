package io.github.aixtin.nyral.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.memory.MemoryDb
import io.github.aixtin.nyral.memory.diaryPages
import io.github.aixtin.nyral.model.ModelUpdater
import io.github.aixtin.nyral.tools.McpConfigStore
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.SearchConfig

/** 搜索设置副标题: Tavily 是否已配置 */
internal fun SettingsActivity.searchStatus(): String =
    if (SearchConfig.configured()) getString(R.string.settings_search_sub_on)
    else getString(R.string.settings_search_sub_off)

internal fun SettingsActivity.mcpStatus(): String {
    val servers = McpConfigStore.load(this)
    return if (servers.isEmpty()) getString(R.string.settings_mcp_none)
    else getString(R.string.settings_mcp_count, servers.size, servers.joinToString(getString(R.string.comma_sep)) { it.name })
}

/** 记忆日记副标题: 已生成的日记天数 */
internal fun SettingsActivity.diaryStatus(): String {
    val n = try { MemoryDb(this).diaryPages().size } catch (e: Exception) { 0 }
    return if (n <= 0) getString(R.string.settings_diary_none) else getString(R.string.settings_diary_count, n)
}

/** 权限管理入口副标题: 汇总当前未授权项(与本机适配后按需统计) */
internal fun SettingsActivity.permStatus(): String {
    var missing = 0
    fun checked(cond: Boolean) { if (cond) missing++ }
    checked(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
    checked(checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
    checked(!Settings.canDrawOverlays(this))
    checked(!Environment.isExternalStorageManager())
    checked(!packageManager.canRequestPackageInstalls())
    return if (missing == 0) getString(R.string.settings_perm_all) else getString(R.string.settings_perm_missing, missing)
}

internal fun SettingsActivity.refreshMemModelSubtitle() {
    if (!memModelSubtitleReady()) return
    // 入口副标题 = 记忆 API 状态 + 语义模型下载状态（2026-11-05：此前 onResume 只拼前者，模型状态被抹掉）
    memModelSubtitle.text = getString(R.string.settings_mem_model_sub, MemoryApiConfig.statusText()) +
        " · " + ModelUpdater.statusText()
}

internal fun SettingsActivity.settingsItem(title: String, subtitle: String, iconRes: Int, onClick: () -> Unit, subRef: ((TextView) -> Unit)? = null): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        isClickable = true
        setOnClickListener { onClick() }
        Ui.press(this)
        addView(ImageView(this@settingsItem).apply {
            setImageResource(iconRes)
            setColorFilter(Ui.TEXT)
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })
        addView(LinearLayout(this@settingsItem).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(14), 0, dp(8), 0)
            }
            addView(Ui.itemTitle(this@settingsItem, title))
            if (subtitle.isNotEmpty()) addView(TextView(this@settingsItem).apply {
                text = subtitle
                textSize = 13f
                typeface = Ui.bodyTypeface(typeface)
                setTextColor(Ui.SUB)
                setPadding(0, dp(4), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                subRef?.invoke(this)
            })
        })
        addView(Ui.arrow(this@settingsItem))
    }
}
