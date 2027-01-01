package io.github.aixtin.nyral

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
// Media3 ExoPlayer: 自带纯 Java MP4/容器解析, 绕开系统 MediaPlayer/MediaExtractor 对部分转发视频的拒绝
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.Diag as Log
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.blurBehind
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.open
import io.github.aixtin.nyral.debug.touch
/** 长按进入"原文本模式": 弹窗展示该条消息的原始文本, 在该模式下自由选择/复制全文或片段;
 *  AI 输出(打字机活跃)期间长按不弹窗(09-25): 打字中长按多为"想按住暂停/滑动阅读",
 *  复制窗抢占触摸会打断滚动让位; 静态(输出完成)后再放行长按复制 */
internal fun MainActivity.makeCopyable(tv: TextView, textProvider: () -> String = { tv.text.toString() }) {
    // 拦截长按, 进入原文本模式(不启用系统文本选择, 避免两套交互冲突)
    tv.setOnLongClickListener(longPressRawListener("copyable") { openRawText(textProvider()) })
}

/**
 * 长按原文本的统一监听(2026-12-20): 打字守卫与一行诊断日志收在一处。
 * 此前流式/静态/makeCopyable 三处各写一份守卫, 且长按没进监听时日志全空白,
 * 复现了也只能靠推(12-20 真机日志取证)。日志只记入口/视图类型/守卫值/是否弹窗, 不记内容。
 */
internal fun MainActivity.longPressRawListener(entry: String, open: () -> Unit): View.OnLongClickListener =
    longPressRawListener(entry, { aiTypewriting() }, open)

/** 同上, 守卫抽成参数供触摸分发测试直接验真监听(不造替身) */
internal fun longPressRawListener(
    entry: String,
    typewriting: () -> Boolean,
    open: () -> Unit,
): View.OnLongClickListener =
    View.OnLongClickListener { v ->
        val typing = typewriting()
        Log.i("NyralLP", "longPress entry=" + entry + " view=" + v.javaClass.simpleName +
            " typewriting=" + typing + " popup=" + !typing)
        if (typing) return@OnLongClickListener false
        // 链接段长按后抬手不能再把链接打开: LinkMovementMethod 在 UP 时按坐标重新找
        // 链接跨度直接点击, 不看选区也不管长按有没有先弹窗(2026-12-20 触摸分发测试
        // 抓到, 清选区没用)。记一笔, bindLongPressTree 挂的触摸监听把紧接着的 UP 吞掉
        longPressedViews[v] = true
        open()
        true
    }

/**
 * 把长按监听挂到整棵段视图树上(容器 + 每段 + 表格内部的每个单元格)。
 *
 * 只挂容器和直接子段不够(2026-12-20 真机复现后定位): 带链接/卡片跨度的文字段会
 * 自己消费触摸, 长按到不了外层; 表格更彻底——HorizontalScrollView 的 onTouchEvent
 * 不走 View 的长按检测, 监听挂在它身上永远不触发, 必须落到单元格上。
 * 单元格长按与横滑不冲突: 移动超过 touch slop 后横滑容器会拦截手势并取消子视图的
 * 长按计时, 纵向列表滚动同理。
 */
/** 刚触发过长按的视图: 紧接着的 UP 要吞掉, 免得链接/卡片在抬手时被顺手点开 */
private val longPressedViews = java.util.WeakHashMap<View, Boolean>()

// 触摸监听不处理点击本身, 只吞长按后那一下抬手, 点击仍走 TextView 自己的链路
@android.annotation.SuppressLint("ClickableViewAccessibility")
internal fun bindLongPressTree(root: View, listener: View.OnLongClickListener) {
    root.setOnLongClickListener(listener)
    root.isLongClickable = true
    if (root is TextView) {
        // 只拦长按后的那一下抬手, 其余触摸原样放行(点链接、横滑、列表滚动都不受影响)
        root.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> longPressedViews.remove(v)
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    if (longPressedViews.remove(v) == true) return@setOnTouchListener true
            }
            false
        }
    }
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) bindLongPressTree(root.getChildAt(i), listener)
    }
}

/** "原文本模式"对话框: 只读展示原始文本, 支持长按/手柄自由选择复制片段 */
internal fun MainActivity.openRawText(text: String, source: String? = activeRecallSource) { // RECALLSRC_V1
    val tv = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(Ui.TEXT)
        setTextIsSelectable(true)
        setHighlightColor(0x6633B5E5)
        setPadding(dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4), dp(Ui.SP4))
        typeface = Typeface.MONOSPACE
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val bg = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(Ui.INPUT_BG)
    }
    val scroll = ScrollView(this).apply {
        addView(tv) // 背景上移到 panel, 避免圆角叠加 RECALLSRC_V1
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = bg
    }
    val src = source?.trim().orEmpty()
    if (src.isNotEmpty()) {
        val title = TextView(this).apply {
            this.text = src
            textSize = 12f
            setTextColor((Ui.TEXT and 0x00FFFFFF) or 0x99000000.toInt())
            setPadding(dp(14), dp(10), dp(14), 0)
            maxLines = 2
        }
        panel.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }
    panel.addView(scroll, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    d.setContentView(panel)
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(0))
        setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.7f).toInt())
    }
    Ui.blurBehind(this, d)
    d.show()
}
