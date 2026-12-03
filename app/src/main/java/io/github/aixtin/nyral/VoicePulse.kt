package io.github.aixtin.nyral

import android.os.Handler
import android.os.Looper
import android.widget.ImageView

/**
 * 播放中的波形动效：按固定节奏轮换几帧矢量图。
 * 没用 AnimatedVectorDrawable —— 这边只是四根柱子换长度，
 * 换图比写一串 path 动画好调，开销也几乎为零。
 */
object VoicePulse {
    private val FRAMES = intArrayOf(
        R.drawable.ic_voice_playing_0, R.drawable.ic_voice_playing_1,
        R.drawable.ic_voice_playing_2, R.drawable.ic_voice_playing_3,
        R.drawable.ic_voice_playing_4, R.drawable.ic_voice_playing_5
    )
    private const val TICK = 160L
    private val main = Handler(Looper.getMainLooper())
    private val running = java.util.WeakHashMap<ImageView, Runnable>()

    fun start(v: ImageView) {
        if (running.containsKey(v)) return
        var i = 0
        val r = object : Runnable {
            override fun run() {
                v.setImageResource(FRAMES[i % FRAMES.size])
                i++
                main.postDelayed(this, TICK)
            }
        }
        running[v] = r
        main.post(r)
    }

    fun stop(v: ImageView) {
        running.remove(v)?.let { main.removeCallbacks(it) }
    }
}
