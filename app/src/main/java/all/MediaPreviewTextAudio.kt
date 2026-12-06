package io.github.aixtin.nyral

import android.app.Activity
import android.app.Dialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal fun Activity.showTextPreviewDialog(fileName: String) {
    val act: Activity = this
    val f = AttachmentStore.fileOf(act, fileName) ?: return
    val d = Dialog(act)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val outer = FrameLayout(act).apply {
        setPadding(dp(10), dp(10), dp(10), dp(10))
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    val root = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(dp(20), Ui.BG)
    }
    val content = try {
        f.readText()
    } catch (e: Exception) {
        act.getString(R.string.preview_text_read_fail, e.message ?: "")
    }
    val topBarBg = GradientDrawable().apply {
        setColor(Color.WHITE)
        cornerRadii = floatArrayOf(
            dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(),
            0f, 0f, 0f, 0f)
    }
    root.addView(LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = topBarBg
        setPadding(dp(16), dp(10), dp(8), dp(10))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(TextView(act).apply {
            text = "📄 ${f.name}"
            textSize = 15f
            setTextColor(Ui.TEXT)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(ImageView(act).apply {
            setImageDrawable(Ui.lucideX(act, Ui.TEXT, 20))
            setPadding(dp(14), dp(2), dp(12), dp(2))
            setOnClickListener { d.dismiss() }
        })
    })
    val scroll = ScrollView(act).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    scroll.addView(TextView(act).apply {
        text = content
        textSize = 15f
        setTextColor(Ui.TEXT)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        // 自由复制: 长按出现选择手柄, 可拖选任意片段复制(系统自带全选/复制菜单)
        setTextIsSelectable(true)
    })
    root.addView(scroll)
    root.addView(TextView(act).apply {
        text = getString(R.string.mp_tap_close)
        textSize = 13f
        setTextColor(Ui.SUB)
        setBackgroundColor(Ui.BG)
        setPadding(dp(16), dp(10), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    })
    outer.addView(root)
    d.setContentView(outer)
    d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    d.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    root.setOnClickListener { d.dismiss() }
    d.setOnKeyListener { _, keyCode, _ ->
        if (keyCode == KeyEvent.KEYCODE_BACK) { d.dismiss(); true } else false
    }
    d.show()
}

/** 音频预览弹窗: 播放/暂停 + 进度条 */
internal fun Activity.showAudioPreviewDialog(fileName: String) {
    val act: Activity = this
    val f = AttachmentStore.fileOf(act, fileName) ?: return
    val d = Dialog(act)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val player = MediaPlayer()
    player.setAudioStreamType(AudioManager.STREAM_MUSIC)
    try {
        player.setDataSource(f.absolutePath)
        player.prepare()
    } catch (e: Exception) {
        Toast.makeText(act, getString(R.string.mp_audio_fail, e.message), Toast.LENGTH_SHORT).show()
        return
    }
    val root = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(dp(20), Ui.SURFACE)
        setPadding(dp(24), dp(28), dp(24), dp(20))
    }
    root.addView(TextView(act).apply {
        text = "🎵 ${f.name}"
        textSize = 16f
        setTextColor(Ui.TEXT)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20) }
    })
    val playBtn = Button(act).apply {
        text = getString(R.string.mp_play)
        setTextColor(Color.WHITE)
        setBackgroundColor(Ui.PRIMARY)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(16) }
    }
    val seek = SeekBar(act).apply {
        max = player.duration.coerceAtLeast(1)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }
    val timeTv = TextView(act).apply {
        text = "00:00 / ${fmtDuration(player.duration.toLong())}"
        textSize = 13f
        setTextColor(Ui.SUB)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(20) }
    }
    root.addView(playBtn); root.addView(seek); root.addView(timeTv)
    root.addView(Button(act).apply {
        text = getString(R.string.mp_close)
        setTextColor(Ui.TEXT)
        setBackgroundColor(Ui.INPUT_BG)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
        setOnClickListener { d.dismiss() }
    })
    val handler = Handler(Looper.getMainLooper())
    val ticker = object : Runnable {
        override fun run() {
            if (player.isPlaying) {
                seek.progress = player.currentPosition
                timeTv.text = "${fmtDuration(player.currentPosition.toLong())} / ${fmtDuration(player.duration.toLong())}"
            }
            handler.postDelayed(this, 500)
        }
    }
    playBtn.setOnClickListener {
        if (player.isPlaying) { player.pause(); playBtn.text = getString(R.string.mp_play) }
        else { player.start(); playBtn.text = getString(R.string.mp_pause) }
    }
    seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser) { player.seekTo(progress); timeTv.text = "${fmtDuration(progress.toLong())} / ${fmtDuration(player.duration.toLong())}" }
        }
        override fun onStartTrackingTouch(sb: SeekBar) {}
        override fun onStopTrackingTouch(sb: SeekBar) {}
    })
    player.setOnCompletionListener { mediaUi.launch { playBtn.text = getString(R.string.mp_play); seek.progress = seek.max } }
    d.setOnDismissListener { handler.removeCallbacks(ticker); try { player.release() } catch (_: Exception) {} }
    d.setContentView(root)
    d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    d.window?.setLayout((resources.displayMetrics.widthPixels * 0.85f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
    d.show()
    handler.post(ticker)
}

/** 加载原图(限制到屏幕2倍, 避免大图 OOM) */
