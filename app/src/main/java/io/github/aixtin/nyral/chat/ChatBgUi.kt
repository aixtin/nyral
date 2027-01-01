package io.github.aixtin.nyral.chat


import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.content.res.ColorStateList
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.chip
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.files.dp

/** 聊天背景设置页 UI 交互域(扩展): 自定义弹窗/预设格子/刷新回显/自定义图应用与状态保存 —— 自 ChatBackgroundActivity.kt 拆出 */
/** 自定义入口弹窗: 从相册选择图片 / 恢复默认背景 */
internal fun ChatBackgroundActivity.showCustomDialog() {
    val (dlg, box) = Ui.dialog(this, getString(R.string.cb_custom_dialog_title))
    val vstack = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(10), 0, 0)
    }
    val pickBtn = Ui.dialogCancelBtn(this, getString(R.string.persona_pick_album), {
        dlg.dismiss()
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
        try {
            startActivityForResult(i, ChatBackgroundActivity.REQ_PICK)
        } catch (e: Exception) {
            Toast.makeText(this@showCustomDialog, getString(R.string.cb_err_fail, e.message), Toast.LENGTH_SHORT).show()
        }
    })
    pickBtn.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    vstack.addView(pickBtn)
    val restoreBtn = Ui.dangerBtn(this@showCustomDialog, getString(R.string.cb_reset_title), {
        dlg.dismiss()
        currentType = "none"
        saveState()
        File(filesDir, ChatBackgroundActivity.CUSTOM_FILE).delete()
        File(filesDir, ChatBackgroundActivity.ORIG_FILE).delete()
        Toast.makeText(this@showCustomDialog, getString(R.string.cb_toast_restored), Toast.LENGTH_SHORT).show()
        refreshAll()
    })
    restoreBtn.layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(10)
    }
    vstack.addView(restoreBtn)
    box.addView(vstack)
    dlg.show()
}

internal fun ChatBackgroundActivity.presetCell(idx: Int): TextView {
    val tv = TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = 9f
        setTextColor(Color.WHITE)
        isClickable = true
        setOnClickListener {
            currentType = "preset"
            currentPreset = idx
            saveState()
            refreshAll()
            Toast.makeText(this@presetCell, getString(R.string.cb_toast_preset), Toast.LENGTH_SHORT).show()
        }
        Ui.press(this)
    }
    val gd = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        intArrayOf(presets[idx][0], presets[idx][1]))
    gd.cornerRadius = dp(10).toFloat()
    tv.background = gd
    return tv
}

internal fun ChatBackgroundActivity.refreshBlurText(p: Int) {
    if (!blurTextReady) return
    blurValText.text = if (p <= 1) getString(R.string.cb_original) else p.toString()
}

/** 强度 1-48: 1=原图(不模糊), 48=最重; 滑块值即真实半径 */

/** 滑条颜色跟随当前主题 */
internal fun ChatBackgroundActivity.styleSeek(sb: SeekBar) {
    val primary = Ui.PRIMARY
    sb.progressTintList = ColorStateList.valueOf(primary)
    sb.thumbTintList = ColorStateList.valueOf(primary)
}

internal fun ChatBackgroundActivity.refreshAll() {
    refreshBlurText(currentBlur)
    for (i in presetCells.indices) {
        val checked = currentType == "preset" && currentPreset == i
        presetCells[i].text = ""
        // 选中项加深边框提示
        val gd = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(presets[i][0], presets[i][1]))
        gd.cornerRadius = dp(10).toFloat()
        gd.setStroke(if (checked) dp(3) else 0, Ui.PRIMARY)
        presetCells[i].background = gd
    }
    // 顶栏/输入框栏模式选中态
    if (barCellsReady) {
        val modes = arrayOf("none", "alpha", "blur")
        for (i in barCells.indices) {
            val checked = currentBarMode == modes[i]
            Ui.chip(barCells[i], checked, this)
        }
    }
    refreshBarAlphaText(100 - currentBarAlpha)
    refreshMsgAlphaText(currentMsgAlpha)
}

internal fun ChatBackgroundActivity.refreshBarAlphaText(p: Int) {
    if (!barAlphaReady) return
    // p 为透明度: 0=完全不透明, 100=全透明
    barAlphaText.text = "$p%"
}

internal fun ChatBackgroundActivity.refreshMsgAlphaText(p: Int) {
    if (!msgAlphaReady) return
    msgAlphaText.text = "$p%"
}

internal fun ChatBackgroundActivity.applyCustomImage(uri: Uri) {
    try {
        val src = decodeSampledUri(uri, 720)
        if (src == null) { Toast.makeText(this, getString(R.string.cb_err_read), Toast.LENGTH_SHORT).show(); return }
        // 保存未模糊原图, 供后续滑块重算模糊使用(修复: 返回主页后再次调整无效)
        saveCustom(src.copy(Bitmap.Config.ARGB_8888, false), ChatBackgroundActivity.ORIG_FILE)
        val blured = stackBlur(src, currentBlur)
        saveCustom(blured)
        currentType = "custom"
        saveState()
        refreshAll()
        Toast.makeText(this, getString(R.string.cb_toast_custom), Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(this, getString(R.string.cb_err_fail, e.message), Toast.LENGTH_SHORT).show()
    }
}

internal fun ChatBackgroundActivity.saveCustom(bmp: Bitmap, fileName: String = ChatBackgroundActivity.CUSTOM_FILE) {
    val f = File(filesDir, fileName)
    FileOutputStream(f).use { out ->
        bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
    }
    bmp.recycle()
}

internal fun ChatBackgroundActivity.saveState() {
    getSharedPreferences(ChatBackgroundActivity.PREFS, Context.MODE_PRIVATE).edit()
        .putString(ChatBackgroundActivity.KEY_TYPE, currentType)
        .putInt(ChatBackgroundActivity.KEY_PRESET, currentPreset)
        .putInt(ChatBackgroundActivity.KEY_BLUR, currentBlur)
        .putBoolean(ChatBackgroundActivity.KEY_BLUR_V2, true)   // 标记新格式(1-48), 下次进入不再走旧迁移
        .putString(ChatBackgroundActivity.KEY_BAR_MODE, currentBarMode)
        .putInt(ChatBackgroundActivity.KEY_BAR_ALPHA, currentBarAlpha)
        .putInt(ChatBackgroundActivity.KEY_MSG_ALPHA, currentMsgAlpha)
        .putBoolean(ChatBackgroundActivity.KEY_WASH, currentWash)
        .apply()
}
