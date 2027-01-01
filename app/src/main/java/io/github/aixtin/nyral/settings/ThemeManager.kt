package io.github.aixtin.nyral.settings

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

/**
 * 主题管理器：读取/切换当前主题，持久化到 app_prefs（与工程现有偏好一致）。
 * 当前主题全局唯一，切换后各页面从 ThemeManager.current() 取色。
 *
 * 跟随系统(2026-12-27 atin 报 bug: 系统切深色 Nyral 不跟着变):
 * 此前只有手动选主题, 没有跟随系统这回事。现在默认跟随:
 * 系统深色 -> 暗色主题(记住使用者选过的暗色, 没选过默认 OLED 纯黑),
 * 系统浅色 -> 浅色主题(记住使用者选过的浅色, 没选过默认浅色)。
 * 深/浅各记一套: 选过 OLED 后再选浅色锁定, 回到跟随系统夜里仍是 OLED。
 * 手动在主题列表里选任意一套 = 锁定, 不再跟系统; 选「跟随系统」恢复。
 */
object ThemeManager {
    const val PREFS = "app_prefs"
    const val KEY_THEME_ID = "theme_id"
    const val KEY_FOLLOW_SYSTEM = "theme_follow_system"
    const val KEY_THEME_ID_DARK = "theme_id_dark"
    const val KEY_THEME_ID_LIGHT = "theme_id_light"

    /** 全部可用主题（有序，顺序即设置页展示顺序；首位为默认主题） */
    val themes: List<AppTheme> = listOf(
        DiscordTheme,
        DefaultTheme,
        WhiteTheme,
        IconTheme,
        FlatTheme,
        KawaiiTheme,
        KiwiDarkTheme,
        OledTheme
    )

    private fun isDarkTheme(t: AppTheme): Boolean {
        val c = t.bg
        val lum = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0
        return lum < 0.5
    }

    fun followSystem(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_FOLLOW_SYSTEM, true)

    fun setFollowSystem(ctx: Context, follow: Boolean) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FOLLOW_SYSTEM, follow)
        if (follow) {
            // 恢复跟随前把当前手动那套记进对应深/浅槽, 免得夜里忘了使用者选的暗色
            val picked = manual(ctx)
            e.putInt(if (isDarkTheme(picked)) KEY_THEME_ID_DARK else KEY_THEME_ID_LIGHT, picked.id)
        }
        e.apply()
    }

    fun systemNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** 手动选定的主题(不看系统) */
    private fun manual(ctx: Context): AppTheme {
        val id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_THEME_ID, DiscordTheme.id)
        return themes.firstOrNull { it.id == id } ?: DiscordTheme
    }

    /** 记住的深/浅主题(没记过或记的那套深浅对不上返回 null) */
    private fun remembered(ctx: Context, dark: Boolean): AppTheme? {
        val id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(if (dark) KEY_THEME_ID_DARK else KEY_THEME_ID_LIGHT, -1)
        return themes.firstOrNull { it.id == id && isDarkTheme(it) == dark }
    }

    /** 当前主题：跟随系统时按系统深浅解析, 手动锁定时用选定那套 */
    fun current(ctx: Context): AppTheme {
        val picked = manual(ctx)
        if (!followSystem(ctx)) return picked
        return if (systemNight(ctx)) {
            // OLED 屏默认纯黑省电; 选过 Kiwi 等暗色的按记住的来
            remembered(ctx, true) ?: if (isDarkTheme(picked)) picked else OledTheme
        } else {
            remembered(ctx, false) ?: if (!isDarkTheme(picked)) picked else DiscordTheme
        }
    }

    /** 手动切换并锁定(不再跟随系统); 同时记进深/浅槽, 回到跟随时还认它 */
    fun setTheme(ctx: Context, id: Int) {
        val t = themes.firstOrNull { it.id == id }
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME_ID, id)
            .putBoolean(KEY_FOLLOW_SYSTEM, false)
        if (t != null) {
            e.putInt(if (isDarkTheme(t)) KEY_THEME_ID_DARK else KEY_THEME_ID_LIGHT, id)
        }
        e.apply()
    }
}
