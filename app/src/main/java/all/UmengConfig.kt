package io.github.aixtin.nyral

import android.content.Context
import android.content.SharedPreferences

/**
 * 友盟 SDK 总开关配置(2026-12-01)。
 * - 开启(默认): 用户同意隐私政策后初始化友盟 SDK(统计/APM/推送)
 * - 关闭: 跳过初始化, 不采集不上报; 切换在下次启动生效
 * 开关位置: 外观设置 → 快捷开关 → 友盟统计
 */
object UmengConfig {
    private const val PREFS = "umeng_config"
    private const val KEY_ENABLED = "enabled"

    /** 是否启用友盟 SDK(默认开启) */
    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    /** 设置友盟开关(下次启动生效) */
    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply()
    }
}
