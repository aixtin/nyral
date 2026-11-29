package io.github.aixtin.nyral

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import io.github.aixtin.nyral.animateDrawer
import io.github.aixtin.nyral.cancelDrawerAnim
import io.github.aixtin.nyral.setMainSink
// 抽屉跟手拖拽控制器(微信式): 关闭态左边缘右拖开 / 打开态遮罩或面板左拖关,
// 面板与遮罩 1:1 跟随手指, 抬手按 fling 速度/过半位置吸附;
// 替代旧 GestureDetector "fling 后播固定动画" 的迟滞手感
// ============================================================
internal class DrawerDragController(private val act: MainActivity) {
private companion object {
    const val EDGE_DP = 48          // 关闭态: 左边缘跟手响应区宽度(覆盖拇指肚起点; 该区已由 Activity 整块声明系统手势排除)
    const val MAX_ALPHA = 0.4f      // 遮罩最大透明度(= #66000000 的 0.4)
    const val FLING_VX = 500f       // 吸附速度阈值(px/s)
    const val SNAP_FRAC = 0.5f      // 吸附位置阈值(开过半则吸附到开)
}

internal val slop = android.view.ViewConfiguration.get(act).scaledTouchSlop
internal var tracker: android.view.VelocityTracker? = null
internal var mode = 0                // 0=无 2=待关(开态按下; 展开只走控件入口)
internal var dragging = false
internal var downX = 0f
internal var downY = 0f
internal var startTrans = 0f
internal var dragStartOpen = false   // 拖拽开始时抽屉的开合态, ACTION_CANCEL 时回弹到此态

internal val w get() = act.DRAWER_WIDTH.toFloat()

/** fling 兜底检测用: 正在跟手拖拽的序列不再触发 fling, 避免重复开关 */
fun isDragging() = dragging

/** root.onInterceptTouchEvent 调用: 水平拖拽超阈值时抢手势 */
fun onIntercept(ev: MotionEvent): Boolean {
    when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            tracker?.recycle()
            tracker = android.view.VelocityTracker.obtain()
            tracker?.addMovement(ev)
            dragging = false
            downX = ev.rawX
            downY = ev.rawY
            startTrans = act.drawerPanel.translationX
            // 2026-10-08 手势规则重定义: 抽屉展开只走控件入口, 取消左→右滑手势; 保留开态任意位置左滑跟手收
            mode = when {
                // Token 面板展开时不抢手势, 避免抽屉从面板下滑出
                act.tokenMask.visibility == View.VISIBLE -> 0
                // 浏览器(全屏接管)打开时抽屉手势整体休眠, 保证左右互斥
                act.browserPage.open -> 0
                // 开态全屏: 任意位置横滑都跟手收(斜率判定保竖滑)
                act.drawerOpen -> 2
                else -> 0
            }
        }
        MotionEvent.ACTION_MOVE -> {
            if (mode != 0 && !dragging) {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                // 方向锁定: 已开=左滑收回(展开只走控件), 同向滑动不接管
                val dirOk = when (mode) {
                    2 -> dx < 0
                    else -> false
                }
                // 放宽水平斜率(0.7): 人类手指滑动不笔直(斜向左上/右下), 若按 |dx|>|dy| 严格判定,
                // 斜向滑动会被放给下层消息列表滚动(用户反馈); 水平分量达到垂直 70% 即锁定为抽屉拖拽
                if (kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 0.7 && dirOk) {
                    dragging = true
                    beginDrag(false)
                    // 拦截瞬间的当前 MOVE 会被系统吞掉(只给子view发CANCEL, 不转交给本层onTouchEvent),
                    // 若不立即定位, 面板会滞后一个事件才跟手(注入实测: dx=-100 被吞, 跟手从 dx=-200 才启动)
                    // 立即按当前 dx 定位, 消除慢速拖动时面板跳变的"跟手消失"感
                    val trans0 = (startTrans + dx).coerceIn(-w, 0f)
                    act.drawerPanel.translationX = trans0
                    val frac0 = (trans0 + w) / w
                    act.drawerMask.visibility = View.VISIBLE
                    act.drawerMask.alpha = frac0
                    act.setMainSink(frac0)
                    tracker?.addMovement(ev)
                    return true
                }
            }
            tracker?.addMovement(ev)
        }
        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> reset()
    }
    return false
}

/** root.onTouchEvent 调用(拦截成功后): 面板/遮罩跟随手指 + 抬手吸附 */
fun onTouch(ev: MotionEvent): Boolean {
    if (!dragging) return false
    when (ev.actionMasked) {
        MotionEvent.ACTION_MOVE -> {
            tracker?.addMovement(ev)
            // 跟手: 未开 startTrans=-w 右滑 dx>0 展开; 已开 startTrans=0 左滑 dx<0 收回(反方向)
            val dx = ev.rawX - downX
            val trans = (startTrans + dx).coerceIn(-w, 0f)
            act.drawerPanel.translationX = trans
            val frac = (trans + w) / w
            act.drawerMask.visibility = View.VISIBLE
            // 遮罩 #66000000(40%黑) 满显=0.4黑, 与点击开合/吸附最终态一致
            act.drawerMask.alpha = frac
            act.setMainSink(frac)
        }
        MotionEvent.ACTION_UP -> {
            // 正常抬手: 按 fling 速度/过半位置吸附
            tracker?.addMovement(ev)
            tracker?.computeCurrentVelocity(1000)
            val vx = tracker?.xVelocity ?: 0f
            val frac = (act.drawerPanel.translationX + w) / w
            val open = when {
                vx > FLING_VX -> true  // 右滑快=展开(未开滑入; 已开中途反悔右甩也回展开)
                vx < -FLING_VX -> false
                frac > SNAP_FRAC -> true
                else -> false
            }
            snap(open)
            reset()
        }
        MotionEvent.ACTION_CANCEL -> {
            // 系统取消(全面屏返回手势抢占/父视图拦截等): 回弹到拖拽前状态, 不按当前位置吸附
            snap(dragStartOpen)
            reset()
        }
    }
    return true
}

internal fun beginDrag(openDir: Boolean) {
    dragStartOpen = !openDir   // 待开=从关拖起, 待关=从开拖起
    act.cancelDrawerAnim()
    if (openDir) {
        // 同 openDrawer 前置: 收键盘 + 刷新会话列表, 遮罩先显示
        val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(act.window.decorView.windowToken, 0)
        act.refreshSessionList()
        act.drawerMask.visibility = View.VISIBLE
    }
}

/** 抬手吸附: 剩余距离越短动画越快, 统一减速插值器 */
internal fun snap(open: Boolean) {
    act.drawerOpen = open
    val cur = act.drawerPanel.translationX
    val target = if (open) 0f else -w
    val dist = kotlin.math.abs(target - cur)
    val dur = (170 + 130 * (dist / w)).toLong().coerceIn(150, 300)
    // 三路联动(面板/遮罩/主界面下沉)统一交给 MainActivity 单动画驱动, 保证相位一致
    act.animateDrawer(open, dur)
}

internal fun reset() {
    mode = 0
    dragging = false
    tracker?.recycle()
    tracker = null
}
}
