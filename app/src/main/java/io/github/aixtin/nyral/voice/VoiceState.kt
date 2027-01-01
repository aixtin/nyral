package io.github.aixtin.nyral.voice

import java.util.concurrent.CopyOnWriteArraySet
import io.github.aixtin.nyral.memory.add

/**
 * 全局朗读状态：谁在念（行号）+ 是否正在出声。
 * 这套状态原先藏在 DeepSeekTts 里，只有它自己会上报；切成系统 TTS 后
 * 顶栏和气泡的波形没人点亮。抽出来，两个引擎都往这里报。
 */
object VoiceState {

    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    @Volatile var playing: Boolean = false
        private set

    /** 正在朗读的行号：气泡靠它认领（整数比较，不依赖文本是否一字不差） */
    @Volatile var currentRowId: Long = 0L
        private set

    /** 订阅播放态变化（true=正在放，false=结束/被打断） */
    fun observe(l: (Boolean) -> Unit) {
        listeners.add(l)
    }

    /** 认领行号：开始准备朗读时先记下来，真正出声前 currentRowId 就已是本条 */
    fun claim(rowId: Long) {
        if (rowId > 0L) currentRowId = rowId
    }

    fun set(on: Boolean) {
        playing = on
        for (l in listeners) {
            try {
                l(on)
            } catch (_: Exception) {
            }
        }
    }
}
