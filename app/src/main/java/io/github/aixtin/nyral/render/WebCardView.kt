package io.github.aixtin.nyral.render

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.chip
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.browser.BrowserHighlightView
import io.github.aixtin.nyral.memory.update

/**
 * 网页卡(2026-12-27 静止占位版): 气泡里只放截图占位图, 不跑活
 * WebView——atin 真机: 内嵌网页自己运行, 首次打开上滑到卡片处
 * 卡顿一下。截图由 WebCardSnapshot 离屏生成一次并落盘缓存, 历史
 * 重进/滚动回收直接读图; 双击/展开钮才建活 WebView 全屏玩,
 * 返回时截当前画面刷新占位并销毁活实例, 气泡恢复静止。
 * 两种目标同一张卡: works/ 本地作品、https 外部网页(浏览器内嵌
 * 气泡)。外部卡气泡内不画接管橙框、截图里也没有; 橙框只在全屏
 * 层出现, 标明这是活的外部页面。不给 JS 桥, HTML 批准不了门禁。
 * 代价明说: 全屏关掉再进, 游戏/页面状态重新加载(旧版搬同一
 * WebView 保状态, 但那正是气泡里常驻活实例卡顿的来源)。
 */
internal object WebCardView {

    val MARK = Any()
    private const val HOLDER_TAG = 0x6e797261 // 'nyra'
    // 接管高亮橙(与 BrowserHighlightView 同色): 只进全屏层, 不进气泡/截图
    internal const val TAKEOVER_ORANGE = 0xFFFF7043.toInt()

    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun create(context: Context, seg: MarkdownSegment.Web): View {
        val holder = WebCardHolder(context, seg)
        val card = FrameLayout(context).apply {
            tag = MARK
            background = GradientDrawable().apply {
                cornerRadius = dp(context, Ui.R_LG).toFloat()
                setColor(Ui.SURFACE)
                setStroke(dp(context, 1), Ui.STROKE)
            }
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, seg.heightDp)).apply {
                topMargin = dp(context, Ui.SP2); bottomMargin = dp(context, Ui.SP2)
            }
        }
        holder.card = card
        card.setTag(HOLDER_TAG, holder)
        // 静止占位: 先同步读缓存图上屏(滚动零负担), 没图先文字占位,
        // 卡片挂上窗口(滑到附近)才排队离屏生成——历史里一串卡不全挤
        // 在打开那一刻生成, 这正是首次上滑卡顿的根。生成好原地换图,
        // 与流式闭合/历史重进同一条路, 不反复加载。
        holder.showSnapshotOrPlaceholder()
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { holder.ensureSnapshot() }
            override fun onViewDetachedFromWindow(v: View) { /* 气泡无活实例, 无需回收 */ }
        })
        // 锁预览遮罩: 气泡内触摸只认双击展开, 单击/拖动归消息列表滚动
        card.addView(View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean { holder.expand(); return true }
            })
            setOnTouchListener { _, e -> detector.onTouchEvent(e); true }
        })
        // 左下角小提示: 静止预览要告诉使用者怎么进, 不然点了没反应像坏了;
        // 外部卡把域名写出来, 使用者一眼知道这是哪个站的截图
        card.addView(chip(context, holder.chipText()).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                marginStart = dp(context, 10); bottomMargin = dp(context, 10)
            }
        })
        // 右上角展开钮: 双击之外给一个看得见的入口, 不用猜手势
        card.addView(TextView(context).apply {
            text = "⛶"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Ui.TEXT); alpha = 0.75f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Ui.BG)
                setStroke(dp(context, 1), Ui.STROKE)
            }
            layoutParams = FrameLayout.LayoutParams(dp(context, 34), dp(context, 34)).apply {
                gravity = Gravity.TOP or Gravity.END
                marginEnd = dp(context, 10); topMargin = dp(context, 10)
            }
            setOnClickListener { holder.expand() }
        })
        return card
    }

    private fun chip(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text; textSize = 11f; gravity = Gravity.CENTER
        setTextColor(Ui.TEXT); alpha = 0.85f
        setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3))
        background = GradientDrawable().apply {
            cornerRadius = dp(context, 999).toFloat(); setColor(Ui.BG)
            setStroke(dp(context, 1), Ui.STROKE)
        }
    }

    fun update(view: View, seg: MarkdownSegment.Web): Boolean {
        if (view.tag !== MARK) return false
        val holder = view.getTag(HOLDER_TAG) as? WebCardHolder ?: return false
        if (holder.seg.path == seg.path && holder.seg.heightDp == seg.heightDp &&
            holder.seg.external == seg.external) {
            // 流式围栏闭合: 占位文字换截图生成, 与历史渲染同一路径
            if (holder.seg.pending && !seg.pending) {
                holder.seg = seg
                holder.showSnapshotOrPlaceholder()
                holder.ensureSnapshot()
            }
            return true
        }
        return false
    }
}

internal class WebCardHolder(
    internal val context: Context,
    var seg: MarkdownSegment.Web,
) {
    lateinit var card: FrameLayout
    private var content: View? = null
    internal var fullscreen = false

    internal fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun chipText(): String = if (seg.external) {
        val host = seg.path.substringAfter("://").substringBefore('/').substringBefore(':')
        "$host · 双击展开"
    } else if (DocCard.isDocCard(seg.path)) {
        // 文档/音频卡把文件名写在小牌上, 气泡里一眼知道是哪一份
        seg.path.substringAfterLast('/') + " · 双击展开"
    } else "双击展开"

    fun showSnapshotOrPlaceholder() {
        val bmp = if (seg.pending) null else WebCardSnapshot.cached(context, seg)
        if (bmp != null) showImage(bmp)
        else showText(if (seg.pending) "加载中…" else "预览生成中…双击可直接打开")
    }

    fun ensureSnapshot() {
        if (seg.pending || fullscreen) return
        WebCardSnapshot.ensure(context, seg, { bmp ->
            // 回调时卡片可能已回收/已全屏: 只在还挂着时换图, 不白屏不串图
            if (card.isAttachedToWindow && !fullscreen) showImage(bmp)
        }, {
            if (card.isAttachedToWindow && !fullscreen)
                showText("预览没生成出来，双击可直接打开")
        })
    }

    internal fun showImage(bmp: android.graphics.Bitmap) {
        val img = ImageView(context).apply {
            // 不裁边(2026-12-27 atin 真机: 文档卡左右字符被切): 截图按
            // 360dp 宽生成, 气泡卡实际更窄, CENTER_CROP 等比放大后
            // 左右各切一条。FIT_CENTER 整图缩进卡里, 宁可上下留一点
            // 底色边, 文档/网页文字一个字不裁。
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        swapContent(img)
    }

    private fun showText(text: String) {
        val tv = TextView(context).apply {
            this.text = text; textSize = Ui.FS_SM; gravity = Gravity.CENTER
            setTextColor(Ui.SUB)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        swapContent(tv)
    }

    private fun swapContent(v: View) {
        content?.let { card.removeView(it) }
        content = v
        card.addView(v, 0)
    }

    /** 双击/展开钮全屏: 见 WebCardFullscreen(顶栏/橙框/门禁/截图刷新) */
    fun expand() = expandCardFullscreen()
}
