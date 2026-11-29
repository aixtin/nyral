package io.github.aixtin.nyral

import android.app.Dialog
import android.graphics.Typeface
import android.media.MediaPlayer
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.view.Window
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import androidx.media3.exoplayer.ExoPlayer
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
/** 长按进入"原文本模式": 弹窗展示该条消息的原始文本, 在该模式下自由选择/复制全文或片段;
 *  AI 输出(打字机活跃)期间长按不弹窗(09-25): 打字中长按多为"想按住暂停/滑动阅读",
 *  复制窗抢占触摸会打断滚动让位; 静态(输出完成)后再放行长按复制 */
internal fun MainActivity.makeCopyable(tv: TextView, textProvider: () -> String = { tv.text.toString() }) {
    // 拦截长按, 进入原文本模式(不启用系统文本选择, 避免两套交互冲突)
    tv.setOnLongClickListener {
        if (activeAiHolder?.hasActiveTypewriter() == true) return@setOnLongClickListener false
        openRawText(textProvider())
        true
    }
}

/** "原文本模式"对话框: 只读展示原始文本, 支持长按/手柄自由选择复制片段 */
internal fun MainActivity.openRawText(text: String, source: String? = activeRecallSource) { // RECALLSRC_V1
    val tv = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(Ui.TEXT)
        setTextIsSelectable(true)
        setHighlightColor(0x6633B5E5)
        setPadding(dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4))
        typeface = Typeface.MONOSPACE
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val bg = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(Ui.INPUT_BG)
    }
    val scroll = ScrollView(this).apply {
        addView(tv) // 背景上移到 panel, 避免圆角叠加 RECALLSRC_V1
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg
    }
    val src = source?.trim().orEmpty()
    if (src.isNotEmpty()) {
        val title = TextView(this).apply {
            this.text = src
            textSize = 12f
            setTextColor((Ui.TEXT and 0x00FFFFFF) or 0x99000000.toInt())
            setPadding(dp(14), dp(10), dp(14), 0)
            maxLines = 2
        }
        panel.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    panel.addView(scroll, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    d.setContentView(panel)
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(0))
        setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.7f).toInt())
    }
    Ui.blurBehind(this, d)
    d.show()
}
