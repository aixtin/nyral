package io.github.aixtin.nyral

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TextView
import io.github.aixtin.nyral.render.MarkdownContentRenderer
import io.github.aixtin.nyral.render.SegmentStreamApplier
import io.noties.markwon.Markwon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.touch
import io.github.aixtin.nyral.memory.add

/**
 * 长按复制时好时坏(2026-12-20 真机复现): 流式树只挂了外层容器, 文字段/表格吃掉
 * 触摸时长按到不了容器; 静态路径挂到直接子段为止, 表格的 HorizontalScrollView
 * 又不走 View 长按检测。这里用真实触摸分发钉住三处: 普通段、链接段、表格单元格,
 * 外加表格横滑不被单元格长按抢走。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class LongPressTreeTest {

    private val pressed = ArrayList<String>()
    // 用真监听: 守卫恒假, 弹窗动作记一笔。链接长按后抬手不该再打开链接, 靠它清选区
    private val listener = longPressRawListener("test", { false }) { pressed.add("popup") }

    private val activity: Activity by lazy {
        Robolectric.buildActivity(Activity::class.java).create().start().resume().visible().get()
    }

    private fun layout(root: View, width: Int = 900) {
        // 必须挂进窗口: 未 attach 的 View 长按计时只会进 RunQueue, 永远不跑
        activity.setContentView(root)
        shadowOf(Looper.getMainLooper()).idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    /** 视图中心在 root 坐标系里的位置(未挂窗口, 手动累加偏移并扣滚动) */
    private fun centerIn(root: View, target: View): Pair<Float, Float> {
        var x = target.width / 2f
        var y = target.height / 2f
        var v: View = target
        while (v !== root) {
            x += v.left - (v.parent as View).scrollX
            y += v.top - (v.parent as View).scrollY
            v = v.parent as View
        }
        return x to y
    }

    private fun touch(root: View, action: Int, x: Float, y: Float, downTime: Long) {
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        root.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun longPress(root: View, target: View) {
        val (x, y) = centerIn(root, target)
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, x, y, down)
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        touch(root, MotionEvent.ACTION_UP, x, y, down)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tap(root: View, target: View) {
        val (x, y) = centerIn(root, target)
        val down = SystemClock.uptimeMillis()
        touch(root, MotionEvent.ACTION_DOWN, x, y, down)
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.MILLISECONDS)
        touch(root, MotionEvent.ACTION_UP, x, y, down)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test
    fun `流式增量渲染后普通段链接段和表格单元格都能长按`() {
        val context: android.content.Context = activity
        val renderer = MarkdownContentRenderer(Markwon.builder(context).build(), Any()) { 900 }
        val applier = SegmentStreamApplier(renderer)
        val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        applier.bind(container)
        applier.afterApply = { bindLongPressTree(it, listener) }
        bindLongPressTree(container, listener)

        val head = "普通段落的文字在这里，够长好按。\n\n- 列表第一项\n- 列表第二项\n\n"
        val tail = "\n\n[这是一个很长很长的链接文字点我点我点我](https://example.com)"
        val table1 = "| 甲列标题 | 乙列标题 | 丙列标题 | 丁列标题 | 戊列标题 | 己列标题 |\n" +
            "| --- | --- | --- | --- | --- | --- |\n| 一 | 二 | 三 | 四 | 五 | 六 |"
        assertTrue(applier.apply(head + table1, true))
        // 末段原地更新长出新行新格: 只在建容器时挂一次必然漏掉这些格
        assertTrue(applier.apply(head + table1 + "\n| 七 | 八 | 九 | 十 | 十一 | 十二 |" + tail, false))

        // 整棵树每个视图都得可长按, 一个不漏
        for (v in allViews(container)) {
            assertTrue("漏挂长按: " + v.javaClass.simpleName, v.isLongClickable)
        }

        layout(container)
        val texts = allViews(container).filterIsInstance<TextView>()
        val plain = texts.first { it.text.contains("普通段落") }
        val link = texts.first { it.text.contains("链接文字") }
        val hsv = allViews(container).filterIsInstance<HorizontalScrollView>().first()
        val table = hsv.getChildAt(0) as TableLayout
        val lastRow = table.getChildAt(table.childCount - 1) as ViewGroup
        val newCell = lastRow.getChildAt(0)

        longPress(container, plain)
        assertEquals(listOf("popup"), pressed)
        pressed.clear()
        longPress(container, link)
        assertEquals("链接段长按被链接吃掉了", listOf("popup"), pressed)
        pressed.clear()
        longPress(container, newCell)
        assertEquals("表格单元格长按没触发", listOf("popup"), pressed)
        // 长按链接弹了窗, 就不能在抬手时顺手把链接也打开
        assertEquals("长按不该打开链接", null, shadowOf(activity).nextStartedActivity)
        // 普通点按链接照样打开, 长按监听没把点击抢走
        tap(container, link)
        assertTrue("点按链接没打开", shadowOf(activity).nextStartedActivity != null)
        applier.release()
    }

    @Test
    fun `表格横滑不被单元格长按抢走`() {
        val context: android.content.Context = activity
        val renderer = MarkdownContentRenderer(Markwon.builder(context).build(), Any()) { 900 }
        val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val md = "| 甲列标题很长 | 乙列标题很长 | 丙列标题很长 | 丁列标题很长 | 戊列标题很长 | 己列标题很长 | 庚列标题很长 |\n" +
            "| --- | --- | --- | --- | --- | --- | --- |\n" +
            "| 一一 | 二二 | 三三 | 四四 | 五五 | 六六 | 七七 |"
        for (s in renderer.segments(md)) container.addView(renderer.renderSegment(context, s, md, false))
        bindLongPressTree(container, listener)
        layout(container, 100)

        val hsv = allViews(container).filterIsInstance<HorizontalScrollView>().first()
        val table = hsv.getChildAt(0) as TableLayout
        assertTrue("表格得比容器宽才测得出横滑", table.width > hsv.width)
        val cell = (table.getChildAt(1) as ViewGroup).getChildAt(0)
        val (x, y) = centerIn(container, cell)
        val down = SystemClock.uptimeMillis()
        touch(container, MotionEvent.ACTION_DOWN, x, y, down)
        // 慢慢拖: 超过 touch slop 后横滑容器应拦截并取消单元格长按
        for (i in 1..10) {
            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.MILLISECONDS)
            touch(container, MotionEvent.ACTION_MOVE, x - i * 30f, y, down)
        }
        touch(container, MotionEvent.ACTION_UP, x - 300f, y, down)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("横滑时不该弹长按: " + pressed, pressed.isEmpty())
        assertTrue("表格没滑起来 scrollX=" + hsv.scrollX, hsv.scrollX > 0)
    }
}
