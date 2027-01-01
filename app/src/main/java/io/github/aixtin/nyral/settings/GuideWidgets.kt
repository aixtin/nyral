// 文件名沿用 GuideWidgets（原模式双卡所在），现装配色与小工具，单顶层声明名对不上属存量命名
@file:Suppress("MatchingDeclarationName")

package io.github.aixtin.nyral.settings

import android.content.Intent
import android.graphics.Color
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 引导页配色（2026-12-22 草稿定稿）：薰衣草紫，与现 App 主色蓝不同，atin 尚未拍板
 * 引导单独用紫还是全 App 跟着换。颜色只收在这一处，换回蓝只改这里：
 * primary() 改回 Ui.PRIMARY、primarySoft() 改回 Ui.PRIMARY_LIGHT、onPrimary() 改回白色即可。
 */
internal object GuidePalette {
    private fun isDark(): Boolean {
        val bg = Ui.BG
        val lum = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255.0
        return lum < 0.5
    }

    fun primary(): Int = if (isDark()) 0xFFB3A3E0.toInt() else 0xFF7C6BB0.toInt()
    fun primarySoft(): Int = if (isDark()) 0xFF2C2540.toInt() else 0xFFEFEAFD.toInt()
    fun onPrimary(): Int = if (isDark()) 0xFF241F2E.toInt() else Color.WHITE
}

/** 小屏/矮屏判定（草稿口径：宽 ≤340dp 或高 ≤620dp 时收紧间距、缩 Logo，保底部操作区） */
internal fun GuideActivity.isCompactGuide(): Boolean {
    val dm = resources.displayMetrics
    val widthDp = dm.widthPixels / dm.density
    val heightDp = dm.heightPixels / dm.density
    return widthDp <= 340f || heightDp <= 620f
}

internal fun GuideActivity.goMain(finishSelf: Boolean) {
    startActivity(Intent(this, MainActivity::class.java))
    if (finishSelf) finish()
}

internal fun GuideActivity.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/**
 * 猫娘抠图透明图（145×256 RGBA，只抠不重绘）。
 * 资产以 base64 文本存 res/raw：188 停电期间代码经 GitHub 连接器推送，
 * 该通道只收 UTF-8 文本、二进制 PNG 推不上去。188 恢复后可换回 drawable PNG 直存。
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // 抠图资产解码失败就没图, 不该拖垮引导页
private fun decodeGuideCat(act: android.app.Activity): android.graphics.Bitmap? = try {
    val b64 = act.resources.openRawResource(R.raw.guide_cat_b64).bufferedReader().readText()
    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
} catch (e: Exception) {
    null
}

// ANR 修(2026-12-27): 读 raw + base64 + 解码全在主线程同步干, 冷启动
// 引导页首帧被拖。改进程内缓存 + 后台线程解码, 解好回主线程贴图;
// 重进引导直接命中缓存零解码。
@Volatile private var guideCatCache: android.graphics.Bitmap? = null

internal fun loadGuideCatAsync(act: android.app.Activity, iv: android.widget.ImageView) {
    guideCatCache?.let { iv.setImageBitmap(it); return }
    Thread {
        val bmp = decodeGuideCat(act) ?: return@Thread
        guideCatCache = bmp
        iv.post { if (iv.isAttachedToWindow) iv.setImageBitmap(bmp) }
    }.apply { isDaemon = true; name = "guide-cat-decode" }.start()
}
