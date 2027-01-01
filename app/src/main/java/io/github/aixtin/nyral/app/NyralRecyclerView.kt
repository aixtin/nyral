package io.github.aixtin.nyral.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.recyclerview.widget.RecyclerView

/** 同一时刻只有聊天列表会收到触摸: 供没有宿主引用的兜底渲染路径(如 liveTick)判断"手指按住" */
internal var chatTouchHold = false

// v8.4 插桩取证版已清版(2026-09-18 全面扫描): scrollBy/fling/scrollTo 等入口的
// Log.getStackTraceString(全栈抓取)在流式追底/键盘动画期间每帧执行, 是主线程卡顿掉帧
// 的重要因素(疑似长气泡吸底跳跃残留诱因)。类壳保留, 行为回归原生 RecyclerView。
class NyralRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    /** 手指是否按在列表上(2026-12-12 抄底): 只在 dispatchTouchEvent 层记录, 不承载任何业务状态。
     *  旧实现在 OnTouchListener 里维护"使用者接管"粘性标记——气泡/工具卡/折叠头等可点击子视图会
     *  消费按下与抬起, 列表只偶尔收到 MOVE, 标记一旦置真就再也清不掉, 打字机停在半截、收尾与
     *  自动滚动一并挂死(真机取证 12-12 16:58 卡在 797/811 近两小时)。
     *  dispatchTouchEvent 是事件入口, 子视图消费与否都会经过, 因此抬起/取消必然复位。 */
    @Volatile
    internal var fingerDown = false
        private set

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> fingerDown = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingerDown = false
        }
        chatTouchHold = fingerDown
        return super.dispatchTouchEvent(ev)
    }

    /** 兜底复位: 行替换/窗口脱离时可能收不到 UP, 脱离即视为松手 */
    override fun onDetachedFromWindow() {
        fingerDown = false
        chatTouchHold = false
        super.onDetachedFromWindow()
    }
}
