package io.github.aixtin.nyral

import android.view.View

/**
 * 附件相关辅助(2026-11-21): 底部附件抽屉整体下线, 改为 PopupWindow 弹窗(拍照/相册/文件),
 * 本文件只保留附件预览条辅助函数(聊天视口贴底跟随已并入 imeLiftToBottom, 2026-12-07)。
 */

/** 判断触摸点是否落在附件预览条可视区域内(点击预览条/×按钮只删附件, 不应收键盘) */
internal fun MainActivity.isTouchInsideAttachPreview(rawX: Float, rawY: Float): Boolean {
    val v = attachPreviewWrap
    if (v.visibility != View.VISIBLE) return false
    val loc = IntArray(2)
    v.getLocationOnScreen(loc)
    return rawX >= loc[0] && rawX <= loc[0] + v.width &&
            rawY >= loc[1] && rawY <= loc[1] + v.height
}
