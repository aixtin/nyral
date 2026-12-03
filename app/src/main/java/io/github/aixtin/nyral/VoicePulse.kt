package io.github.aixtin.nyral

import android.widget.ImageView

/** 播放中的波形动效：每个正在播放的图标挂一个连续绘制的 WaveformDrawable */
object VoicePulse {
    private val running = java.util.WeakHashMap<ImageView, WaveformDrawable>()

    fun start(v: ImageView, color: Int) {
        val d = running[v] ?: WaveformDrawable().also { running[v] = it }
        d.color = color
        // ImageView 会把上一次的 setColorFilter 留着作用到新 drawable 上，
        // 不清掉的话波形会被染成正文黑，主色白设
        v.colorFilter = null
        v.setImageDrawable(d)
        d.start()
    }

    fun stop(v: ImageView) {
        running[v]?.stop()
    }
}
