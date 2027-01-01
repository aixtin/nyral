@file:Suppress("MagicNumber")

package io.github.aixtin.nyral.app

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import kotlin.math.abs
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.MainActivity

/**
 * 左抽屉跟手拖拽 —— 全应用唯一的抽屉手势入口。
 *
 * 契约:
 *  - 只产出 [MainActivity.drawerP], 一根手指不直接碰 View(位移/缩放全在 renderDrawer);
 *  - 越界走橡皮筋, 最多溢出 0.18, 不会拖出黑边;
 *  - 抬手按速度判定: >420px/s 认方向, 否则看过没过半, 交给弹簧吸附。
 */
internal class DrawerDragController(private val act: MainActivity) {

    private companion object {
        const val MODE_NONE = 0
        const val MODE_OPEN = 1    // 关态: 左缘起手右拖
        const val MODE_CLOSE = 2   // 开态: 任意位置左拖
        /** 左缘起手区(与 Activity 声明的系统手势排除区同宽) */
        const val EDGE_DP = 48
        /** 吸附速度阈值 px/s */
        const val FLING_VX = 420f
        /** 水平分量达到垂直的 70% 即接管(手指不会笔直滑) */
        const val SLOPE = 0.7f
        /** 橡皮筋最大溢出(progress) */
        const val OVER_MAX = 0.18f
    }

    private val slop = ViewConfiguration.get(act).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    private var mode = MODE_NONE
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var startP = 0f
    private var startOpen = false
    private val w get() = act.DRAWER_WIDTH.toFloat()

    fun isDragging() = dragging

    fun onIntercept(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(ev)
            MotionEvent.ACTION_MOVE -> if (mode != MODE_NONE && !dragging && tryLock(ev)) return true
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> reset()
        }
        return false
    }

    fun onTouch(ev: MotionEvent): Boolean {
        if (!dragging) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                dragTo(ev.rawX - downX)
            }
            MotionEvent.ACTION_UP -> {
                tracker?.addMovement(ev)
                tracker?.computeCurrentVelocity(1000)
                release(tracker?.xVelocity ?: 0f)
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                // 系统抢占(返回手势/父容器拦截): 回到起手前的状态, 不按当前进度吸附
                act.animateDrawerTo(startOpen)
                reset()
            }
        }
        return true
    }

    private fun onDown(ev: MotionEvent) {
        tracker?.recycle()
        tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
        dragging = false
        downX = ev.rawX
        downY = ev.rawY
        startP = act.drawerP
        startOpen = act.drawerOpen
        mode = when {
            // Token 面板 / 浏览器全屏层占用时左抽屉手势休眠, 避免多层抢手势;
            // 胶囊态不挡: 使用者翻历史时左抽屉照常可用
            act.tokenMask.visibility == View.VISIBLE -> MODE_NONE
            act.browserPage.open && !act.browserPage.capsuled -> MODE_NONE
            act.drawerOpen -> MODE_CLOSE
            downX <= act.dp(EDGE_DP) -> MODE_OPEN
            else -> MODE_NONE
        }
    }

    private fun tryLock(ev: MotionEvent): Boolean {
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        val dirOk = if (mode == MODE_OPEN) dx > 0 else dx < 0
        if (!dirOk || abs(dx) <= slop || abs(dx) <= abs(dy) * SLOPE) return false
        dragging = true
        act.cancelDrawerAnim()
        if (mode == MODE_OPEN) {
            // 同 openDrawer 前置: 收键盘 + 刷新会话列表(面板此刻才可见, p 仍为 0)
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(act.window.decorView.windowToken, 0)
            act.refreshSessionList()
            act.prepareDrawerOpen()
        }
        // 拦截瞬间的当前 MOVE 会被系统吞掉(只给子 View 发 CANCEL), 立即按当前位移定位,
        // 否则慢速拖动要落后一个事件才跟手(实测 dx=-100 被吞)
        dragTo(dx)
        tracker?.addMovement(ev)
        return true
    }

    private fun dragTo(dx: Float) {
        act.drawerP = rubber(startP + dx / w)
        act.renderDrawer()
    }

    /** 越界橡皮筋: 最多溢出 OVER_MAX, 越拉越沉 */
    private fun rubber(p: Float): Float {
        if (p in 0f..1f) return p
        val over = if (p < 0f) -p else p - 1f
        val soft = OVER_MAX * over / (OVER_MAX + over)
        return if (p < 0f) -soft else 1f + soft
    }

    private fun release(vx: Float) {
        val open = when {
            vx > FLING_VX -> true
            vx < -FLING_VX -> false
            else -> act.drawerP > 0.5f
        }
        act.animateDrawerTo(open, vx)
    }

    fun reset() {
        mode = MODE_NONE
        dragging = false
        tracker?.recycle()
        tracker = null
    }
}
