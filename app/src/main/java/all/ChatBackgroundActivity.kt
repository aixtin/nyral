package io.github.aixtin.nyral

import io.github.aixtin.nyral.R

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.content.res.ColorStateList
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * 聊天背景设置页: 内置浅色预设 + 自定义图片(预模糊, 三档强度)
 * 存储: SharedPreferences("chat_bg") + filesDir/chat_bg_custom.png
 */
class ChatBackgroundActivity : Activity() {

    companion object {
        const val PREFS = "chat_bg"
        const val KEY_TYPE = "bg_type"       // none / preset / custom
        const val KEY_PRESET = "bg_preset"   // 0..N
        const val KEY_BLUR = "bg_blur"       // 1-48: 1原图 48最重(旧数据曾存 0-48 / 旧三档 0/1/2)
        const val KEY_BLUR_V2 = "bg_blur_v2" // true=新格式(1-48直存), 用于区分旧数据, 防止新值被旧兼容逻辑误转
        const val KEY_WASH = "bg_wash"       // D5-10: 自定义背景整体提亮开关, 默认开启
        const val CUSTOM_FILE = "chat_bg_custom.png"
        const val ORIG_FILE = "chat_bg_custom_orig.png"  // 上传原图(未模糊), 调整强度时从它重算, 避免对已模糊图叠加失效
        const val REQ_PICK = 1001

        // 顶栏/输入框栏透明设置
        const val KEY_BAR_MODE = "bar_mode"     // none / alpha / blur
        const val KEY_BAR_ALPHA = "bar_alpha"   // 0-100: 不透明度百分比(100=完全不透明)

        /** 主界面读取: 返回当前背景类型, 供 MainActivity 应用 */
        fun loadType(c: Context): String =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TYPE, "preset") ?: "preset"
        fun loadPreset(c: Context): Int =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PRESET, 0)

        /** D5-10: 主界面读取提亮开关(仅 custom 背景生效) */
        fun loadWash(c: Context): Boolean =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WASH, true)

        /** 顶栏/输入框栏透明模式: none 不透明 / alpha 普通透明 / blur 静态毛玻璃 */
        fun loadBarMode(c: Context): String =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BAR_MODE, "none") ?: "none"

        /** 顶栏/输入框栏不透明度 0-100 */
        fun loadBarAlpha(c: Context): Int =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_BAR_ALPHA, 100).coerceIn(0, 100)

        // 消息气泡透明度(全局): 0=完全不透明, 100=全透明, 默认 60
        const val KEY_MSG_ALPHA = "msg_alpha"

        /** 主界面读取: 返回消息气泡透明度 0-100 */
        fun loadMsgAlpha(c: Context): Int =
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MSG_ALPHA, 45).coerceIn(0, 100)
    }

    // 内置浅色预设: 柔和渐变, 不干扰文字可读性
    // [0] 暖灰渐变(D5-15 默认): 仿用户自定义背景提亮后的观感, 白->暖灰->暖白
    internal val presets = arrayOf(
        intArrayOf(0xFFF8F8F8.toInt(), 0xFFE5E1DC.toInt()),
        intArrayOf(0xFFF5F7FA.toInt(), 0xFFE4E9F2.toInt()),
        intArrayOf(0xFFFDF6EC.toInt(), 0xFFF5E6D3.toInt()),
        intArrayOf(0xFFF0F7F0.toInt(), 0xFFDCEBDC.toInt()),
        intArrayOf(0xFFF0F4FB.toInt(), 0xFFDCE6F5.toInt()),
        intArrayOf(0xFFFBF0F6.toInt(), 0xFFF0DCE8.toInt()),
        intArrayOf(0xFFF4F0FA.toInt(), 0xFFE4DCF0.toInt())
    )

    internal lateinit var blurSeek: SeekBar
    internal lateinit var blurValText: TextView
    internal lateinit var presetCells: Array<TextView>
    internal lateinit var barCells: Array<TextView>
    internal lateinit var barAlphaText: TextView
    internal lateinit var msgAlphaText: TextView
    internal var currentType = "none"
    internal var currentPreset = 0
    internal var currentBlur = 16
    internal var currentBarMode = "none"
    internal var currentBarAlpha = 100
    internal var currentMsgAlpha = 45
    internal var currentWash = true

    // UI 就绪探测(供拆出的扩展文件使用: isInitialized 只能在类体内访问 backing field)
    internal val blurTextReady get() = ::blurValText.isInitialized
    internal val barCellsReady get() = ::barCells.isInitialized
    internal val barAlphaReady get() = ::barAlphaText.isInitialized
    internal val msgAlphaReady get() = ::msgAlphaText.isInitialized

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.statusBar(this)

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        currentType = prefs.getString(KEY_TYPE, "preset") ?: "preset"
        currentPreset = prefs.getInt(KEY_PRESET, 0)
        currentBlur = prefs.getInt(KEY_BLUR, 16)
        currentBarMode = prefs.getString(KEY_BAR_MODE, "none") ?: "none"
        currentBarAlpha = prefs.getInt(KEY_BAR_ALPHA, 100).coerceIn(0, 100)
        currentMsgAlpha = prefs.getInt(KEY_MSG_ALPHA, 45).coerceIn(0, 100)
        currentWash = prefs.getBoolean(KEY_WASH, true)
        if (!prefs.getBoolean(KEY_BLUR_V2, false)) {
            // 旧数据迁移到 1-48: 旧三档 0/1/2 -> 0/16/32; 0(原图) -> 1; 其余直取
            if (currentBlur <= 2) currentBlur = currentBlur * 16
            if (currentBlur < 1) currentBlur = 1
        } else {
            if (currentBlur < 1) currentBlur = 1
            if (currentBlur > 48) currentBlur = 48
        }

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.cb_title)))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // 分组1: 内置预设 + 自定义入口
        content.addView(Ui.groupLabel(this, getString(R.string.cb_group_preset)))
        val presetWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            background = Ui.rounded(Ui.SURFACE, 16, this@ChatBackgroundActivity)
        }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        presetCells = Array(presets.size) { TextView(this) }
        val rows = intArrayOf(3, 4)
        for (row in 0 until 2) {
            val rowLay = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (row > 0) topMargin = dp(10)
                }
            }
            for (col in 0 until rows[row]) {
                val idx = if (row == 0) col else 3 + col
                presetCells[idx] = presetCell(idx)
                rowLay.addView(presetCells[idx], LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                    if (col > 0) marginStart = dp(10)
                })
            }
            grid.addView(rowLay)
        }
        presetWrap.addView(grid)
        // 右侧自定义入口: 点击弹窗(从相册选择/恢复默认)
        presetWrap.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { showCustomDialog() }
            Ui.press(this)
            background = Ui.roundedBorder(0x26000000, 12, 1, this@ChatBackgroundActivity)
            layoutParams = LinearLayout.LayoutParams(dp(60), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(10)
            }
            addView(TextView(this@ChatBackgroundActivity).apply {
                text = "＋"
                textSize = 20f
                setTextColor(Ui.PRIMARY)
                gravity = Gravity.CENTER
            })
            addView(TextView(this@ChatBackgroundActivity).apply {
                text = getString(R.string.cb_custom_entry)
                textSize = 11f
                setTextColor(Ui.TEXT)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            })
        })
        content.addView(presetWrap)

        addBlurCard(content)

        addBarCard(content)

        addMsgAlphaCard(content)

        addWashCard(content)

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        refreshAll()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data?.data != null) {
            applyCustomImage(data.data!!)
        }
    }

    // ---------- 图片解码 + StackBlur ----------

    private fun decodeSampledUri(uri: Uri, target: Int): Bitmap? =
        BitmapLoader.decodeSampledUri(this@ChatBackgroundActivity, uri, target)

    private fun decodeSampled(path: String, target: Int): Bitmap? =
        BitmapLoader.decodeSampledFile(java.io.File(path), target)

    /** 预模糊: 缩到中尺寸 -> 3次滑动窗口 BoxBlur(近似高斯, 平滑磨砂) -> 放大回原尺寸
     *  不依赖已废弃 RenderScript, 兼容所有版本 */
    private fun stackBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (radius <= 1) return src.copy(Bitmap.Config.ARGB_8888, false)
        // 1) 缩小到中尺寸(约360宽), 减少计算量且让模糊更平滑
        val scale = 360f / Math.max(w, h)
        val sw = Math.max(1, (w * scale).toInt())
        val sh = Math.max(1, (h * scale).toInt())
        var cur = Bitmap.createScaledBitmap(src, sw, sh, true)
        // 2) BoxBlur 3 次 (半径按中尺寸折算)
        val r = Math.max(2, radius / 3)
        for (i in 0 until 3) cur = boxBlurPass(cur, r)
        // 3) 放大回原尺寸
        val out = Bitmap.createScaledBitmap(cur, w, h, true)
        if (cur !== src && cur !== out) cur.recycle()
        return out
    }

    /** 一次 BoxBlur(水平+垂直滑动窗口, O(n)) */
    private fun boxBlurPass(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1
        val out = IntArray(w * h)

        // 水平
        for (y in 0 until h) {
            val off = y * w
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (dx in -radius..radius) {
                val p = pix[off + dx.coerceIn(0, w - 1)]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                out[off + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val pOut = pix[off + (x - radius).coerceIn(0, w - 1)]
                val pIn = pix[off + (x + radius + 1).coerceIn(0, w - 1)]
                aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        // 垂直
        for (x in 0 until w) {
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (dy in -radius..radius) {
                val p = out[dy.coerceIn(0, h - 1) * w + x]
                aSum += (p ushr 24) and 0xFF
                rSum += (p ushr 16) and 0xFF
                gSum += (p ushr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                pix[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val pOut = out[(y - radius).coerceIn(0, h - 1) * w + x]
                val pIn = out[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }

}
