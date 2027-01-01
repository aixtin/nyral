package io.github.aixtin.nyral.files

import android.view.View
import io.github.aixtin.nyral.MainActivity

/** 判断触摸点是否落在附件预览条可视区域内(点击预览条/×按钮只删附件, 不应收键盘) */
internal fun MainActivity.isTouchInsideAttachPreview(rawX: Float, rawY: Float): Boolean {
    val v = attachPreviewWrap
    if (v.visibility != View.VISIBLE) return false
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    return rawX >= loc[0] && rawX <= loc[0] + v.width &&
            rawY >= loc[1] && rawY <= loc[1] + v.height
}
