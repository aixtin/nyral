package io.github.aixtin.nyral

import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.LinearLayoutManager

/**
 * 旋转后的贴底过渡(2026-12-12 使用者复现: 输出/思考中旋转再转回, 之后不再自动滚)。
 *
 * 旋转不重建 Activity([MainActivity.onConfigurationChanged] 只重算浮层), 视口宽高与 IME
 * 全都变了, 但思考静默期没有打字机 tick, alignTurnToViewport 根本不会被调用;
 * 一次性 preDraw 同样无效——实测首帧拿到的还是旧视口(viewH=1132), 键盘随后重新弹起
 * 又会压一次视口。所以在过渡窗口内逐帧补, 直到布局与键盘都稳定。
 *
 * 只服务自动跟随态: 使用者上翻阅读中旋转必须保持阅读位, 不能拽回底部。
 */
internal fun MainActivity.rotationFollowBottom() {
    if (scrollUserScrolled || chatAdapter.itemCount == 0) return
    val deadline = SystemClock.uptimeMillis() + ROTATION_FOLLOW_MS
    chatRec.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            val alive = !scrollUserScrolled && SystemClock.uptimeMillis() <= deadline
            if (alive) {
                rotationFollowStep()
            } else {
                chatRec.viewTreeObserver.removeOnPreDrawListener(this)
            }
            return true
        }
    })
}

/** 单帧贴底补偿: 末行底部超过视口底就滚回, gap<=0 不动 */
private fun MainActivity.rotationFollowStep() {
    val lm = chatRec.layoutManager as? LinearLayoutManager ?: return
    val lastChild = lm.findViewByPosition(chatAdapter.itemCount - 1) ?: return
    val gap = lastChild.bottom - (chatRec.height - chatRec.paddingBottom)
    if (gap > 0) {
        chatRec.scrollBy(0, gap)
        scrollLog("rotation follow dy=$gap viewH=${chatRec.height}")
    }
}
