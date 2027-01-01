package io.github.aixtin.nyral

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.UiMotion
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.outline

// 记忆日记: 覆盖式翻页(滑动层/手势/快照/翻页本体, 自 DiaryActivity 纯重排拆出)

// ===== 翻页: 覆盖式平移 =====
//
// 2026-12-19 定的终版。仿真卷页(圆柱 AGSL + Canvas 回退)整套删掉了:
// 日记一天翻不了几页, 卷页再精致也是抢日记本身的注意力, 还背着折线/透印/
// 两条渲染路不一致一串维护账。卷页代码在 c4c18b8 和一串 backups_diary_* 里,
// 哪天想做设置选项随时能捞。
//
// 覆盖式的做法(阅读软件的常规档): 向后翻, 下一页整张从右侧滑进来盖住
// 当前页; 往前翻, 当前页向右滑走露出上一页。底下那页跟着挪一小截视差并
// 轻微压暗, 上面那页左缘带一条软影, 层次够了就不表演。页面都是位图快照,
// 跟手就是拖多少走多少, 低端机也只是两张图在挪。
// 封面开合也用同一套覆盖滑动, 整本书一种动作语言。

/** 覆盖翻页在飞状态; null = 没在翻(原 DiaryActivity.Slide) */
internal class DiarySlide(val dir: Int, val from: Int, val target: Int,
                          val under: ImageView, val top: ImageView,
                          val shade: View, val edge: View) {
    var progress = 0f
    var willCommit = false
}

/** 封面滑动层: 绘制时按书框圆角硬裁, elevation 也逃不出去 */
internal class DiaryCoverLayer(private val act: DiaryActivity) : FrameLayout(act) {
    private val clipPath = Path()
    override fun dispatchDraw(canvas: Canvas) {
        clipPath.reset()
        clipPath.addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()),
            act.pageRadii, Path.Direction.CW)
        canvas.clipPath(clipPath)
        super.dispatchDraw(canvas)
    }
}

/** 书框: 横向手势归翻页, 纵向放行给正文滚动 */
internal class DiaryBookFrame(private val act: DiaryActivity) : FrameLayout(act) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var decided = false   // 本次手势方向已定(纵向就不许半路改横向)
    private var tracker: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; decided = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                // 动画在飞时按下: 先瞬间落定, 不让手指等动画
                if (act.slideAnim != null) act.settleSlideNow()
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                if (act.tracking) return true
                if (decided || act.current < 0 || act.coverAnim != null) return false
                val dx = ev.x - downX; val dy = ev.y - downY
                if (kotlin.math.abs(dx) > touchSlop &&
                    kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f) {
                    decided = true
                    act.tracking = true
                    act.beginDrag(if (dx < 0) 1 else -1)
                    act.updateDrag(dx)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                if (kotlin.math.abs(dy) > touchSlop) decided = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle(); tracker = null
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!act.tracking) return super.onTouchEvent(ev)
        tracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> act.updateDrag(ev.x - downX)
            MotionEvent.ACTION_UP -> {
                act.tracking = false
                val t = tracker
                t?.computeCurrentVelocity(1000)
                act.endDrag(t?.xVelocity ?: 0f)
                tracker?.recycle(); tracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                act.tracking = false
                act.endDrag(0f, cancelled = true)
                tracker?.recycle(); tracker = null
            }
        }
        return true
    }
}


/**
 * 接缝软影: 移动页左缘投在底页上的影子。
 *
 * 不能用带圆角的 GradientDrawable。影子条只有 8dp 宽, 给它纸的
 * 10dp 圆角, 顶底会收成一个深色胶囊圆头, 还比纸先收圆, 在纸角
 * 旁边留一块白色缺口——2026-12-19 真机截图里接缝处的圆角缺口。
 *
 * 真纸的影子在角部是散开的, 不是硬弧线: 这里横向贴纸最暗、往外
 * 很快散掉, 纵向在接近顶底时把浓度淡到零。条子本身顶底是平的,
 * 书框的 outline 裁剪负责收边, 所以接缝处只有纸自己的那条弧。
 */
internal class DiarySlideEdgeShadow(private val act: DiaryActivity) : View(act) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fadePaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var bmp: Bitmap? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        bmp?.recycle()
        bmp = null
        if (w <= 0 || h <= 0) return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        // 横向: 大半路程几乎透明, 贴纸前一小截才暗下来
        paint.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(Color.TRANSPARENT, act.alpha(Color.BLACK, 7), act.alpha(Color.BLACK, 34)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        // 纵向: 顶底各 14dp 淡出, 影子到纸角附近就散没了
        val f = (act.dp(14).toFloat() / h).coerceAtMost(0.25f)
        fadePaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            floatArrayOf(0f, f, 1f - f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fadePaint)
        bmp = b
    }

    override fun onDraw(canvas: Canvas) {
        bmp?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }
}

// ---- 快照 ----

internal fun DiaryActivity.captureView(v: View, fill: Int): Bitmap? {
    val w = v.width; val h = v.height
    if (w <= 0 || h <= 0) return null
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(b)
    // 先铺不透明底色: 页面/封面背景都有半透渐变, 单独截成位图就是描图纸,
    // 盖上去会透出底下那页。圆角之后 roundCorners 再裁, 角外照样透明。
    c.drawColor(fill)
    v.draw(c)
    return b
}

internal fun DiaryActivity.roundCorners(bmp: Bitmap, radii: FloatArray): Bitmap {
    val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawBitmap(bmp, 0f, 0f, null)
    // 用抗锯齿圆角做 DST_IN, 不用 clipPath: 软件 Canvas 的 clipPath 边缘
    // 没抗锯齿, 小半径的角切出来毛糙得像直角
    // 遮罩必须先画满整张位图再 DST_IN。直接 drawPath 做 DST_IN 只影响
    // 路径盖住的像素, 圆角外的白底根本不会被擦掉——静止时被书框裁着
    // 看不见, 纸一滑起来, 圆角旁边就顶着一块白色方尖(2026-12-19 真机发现)。
    val mask = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
    val path = Path()
    path.addRoundRect(RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()),
        radii, Path.Direction.CW)
    Canvas(mask).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG))
    c.drawBitmap(mask, 0f, 0f, Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    })
    mask.recycle()
    return out
}

/**
 * 滑动中的那张纸。四角统一 10dp: 静止的书左缘是 4dp 的书脊小圆角,
 * 但纸一滑起来, 露在外面的正是这个书脊边, 4dp 加上软影贴着,
 * 眼睛读到的就是直角。纸离开书脊了, 就该是纸自己的圆角。
 * 新切的弧线上没有原图边框, 这里按书框的描边补一条。
 */
internal fun DiaryActivity.slideSheet(bmp: Bitmap): Bitmap {
    val r = dp(10).toFloat()
    val out = roundCorners(bmp, floatArrayOf(r, r, r, r, r, r, r, r))
    val c = Canvas(out)
    val inset = dp(1) / 2f
    val path = Path()
    path.addRoundRect(
        RectF(inset, inset, out.width - inset, out.height - inset),
        r, r, Path.Direction.CW)
    c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1).toFloat()
        color = alpha(Ui.PRIMARY, 50)
    })
    return out
}

internal fun DiaryActivity.forceLayoutNow() {
    val w = openBook.width; val h = openBook.height
    if (w <= 0 || h <= 0) return
    openBook.measure(
        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
    openBook.layout(openBook.left, openBook.top, openBook.right, openBook.bottom)
}

internal fun DiaryActivity.timelineScrollView(): ScrollView? {
    fun walk(v: View): ScrollView? {
        if (v is ScrollView) return v
        if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k))?.let { return it }
        return null
    }
    return walk(summaryHolder)
}

/** 当前页实况快照(带真实滚动位置) */
internal fun DiaryActivity.liveSnapshot(): Bitmap? =
    captureView(openBook, Ui.SURFACE)?.let { roundCorners(it, pageRadii) }

// ---- 覆盖翻页本体 ----

internal fun DiaryActivity.beginSlide(dir: Int): Boolean {
    if (slide != null || coverAnim != null || current < 0) return false
    val target = current + dir
    if (target < 0 || target >= totalPages() || openBook.width <= 0) return false
    val cur = liveSnapshot() ?: return false
    val other = snapshotPage(target) ?: return false
    // 向后: 当前页垫底, 下一页从右盖上来; 往前: 上一页垫底, 当前页滑走
    fun img(b: Bitmap) = ImageView(this).apply {
        setImageBitmap(b)
        scaleType = ImageView.ScaleType.FIT_XY
    }
    val under = img(if (dir == 1) cur else other)
    val top = img(slideSheet(if (dir == 1) other else cur))
    // 压暗层带书页圆角; 接缝软影单独画, 理由见 DiarySlideEdgeShadow
    val shade = View(this).apply {
        background = GradientDrawable().apply {
            cornerRadii = pageRadii
            setColor(Color.BLACK)
        }
        alpha = 0f
    }
    val edge = DiarySlideEdgeShadow(this)
    slideLayer.removeAllViews()
    val full = { FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT) }
    slideLayer.addView(under, full())
    slideLayer.addView(shade, full())
    slideLayer.addView(edge, FrameLayout.LayoutParams(
        dp(8), FrameLayout.LayoutParams.MATCH_PARENT))
    slideLayer.addView(top, full())
    slideLayer.visibility = View.VISIBLE
    pageContent.visibility = View.INVISIBLE
    slide = DiarySlide(dir, current, target, under, top, shade, edge)
    applySlide(0f)
    return true
}

/** p: 0 = 还在原页, 1 = 翻完 */
internal fun DiaryActivity.applySlide(p: Float) {
    val s = slide ?: return
    val w = openBook.width.toFloat()
    val v = p.coerceIn(0f, 1f)
    s.progress = v
    // 底页视差 7% 页宽、压暗最多 10%: 能感觉到层次, 不抢戏
    if (s.dir == 1) {
        s.top.translationX = w * (1f - v)
        s.under.translationX = -w * 0.07f * v
        s.shade.alpha = 0.10f * v
    } else {
        s.top.translationX = w * v
        s.under.translationX = -w * 0.07f * (1f - v)
        s.shade.alpha = 0.10f * (1f - v)
    }
    s.shade.translationX = s.under.translationX
    s.edge.translationX = s.top.translationX - dp(8)
    s.edge.alpha = if (s.top.translationX <= 0f || s.top.translationX >= w) 0f else 1f
}

internal fun DiaryActivity.animateSlide(commit: Boolean) {
    val s = slide ?: return
    s.willCommit = commit
    updateNav(if (commit) s.target else s.from)
    val to = if (commit) 1f else 0f
    val remaining = kotlin.math.abs(to - s.progress)
    slideAnim?.cancel()
    val a = ValueAnimator.ofFloat(s.progress, to).apply {
        duration = (110L + (UiMotion.DURATION_PAGE_SLIDE - 110L) * remaining).toLong()
            .coerceIn(110L, UiMotion.DURATION_PAGE_SLIDE)
        interpolator = UiMotion.easeOut()
        addUpdateListener { applySlide(it.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled && slide === s) finishSlide(commit)
            }
        })
    }
    slideAnim = a
    a.start()
}

internal fun DiaryActivity.finishSlide(commit: Boolean) {
    val s = slide ?: return
    slide = null
    slideAnim = null
    slideLayer.removeAllViews()
    slideLayer.visibility = View.GONE
    pageContent.visibility = View.VISIBLE
    pageContent.translationX = 0f
    if (commit) {
        current = s.target
        renderPage(s.target)
        pageScroll.scrollTo(0, 0)
    }
    // 弹回不用重渲染: pageContent 从头到尾都是原页, 滚动位置还在
    updateNav(current)
    precacheNeighbors()
}

/** 动画在飞时又来新意图(连点箭头/按下手指/合书): 按已定方向瞬间落定 */
internal fun DiaryActivity.settleSlideNow() {
    val s = slide ?: return
    slideAnim?.cancel()
    slideAnim = null
    finishSlide(s.willCommit)
}

// ---- 手势 ----

internal fun DiaryActivity.beginDrag(dir: Int) {
    boundaryDrag = !beginSlide(dir)
}

internal fun DiaryActivity.updateDrag(dx: Float) {
    val w = openBook.width.toFloat().coerceAtLeast(1f)
    if (boundaryDrag) {
        // 到头了: 阻尼跟一小截再弹回, 让手指知道没页了
        val max = dp(44).toFloat()
        pageContent.translationX = max * kotlin.math.tanh((dx * 0.45f / max).toDouble()).toFloat()
        return
    }
    val s = slide ?: return
    val slop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
    val eff = if (s.dir == 1) -(dx + slop) else dx - slop
    applySlide(eff / w)
}

internal fun DiaryActivity.endDrag(velocityX: Float, cancelled: Boolean = false) {
    if (boundaryDrag) {
        boundaryDrag = false
        pageContent.animate().translationX(0f).setDuration(180L)
            .setInterpolator(UiMotion.easeOut()).start()
        return
    }
    val s = slide ?: return
    if (cancelled) { animateSlide(false); return }
    // 甩动优先于位置: 往翻页方向甩就落定, 往回甩就弹回, 慢慢拖看过没过 35%
    val vDp = velocityX / resources.displayMetrics.density
    val vDir = if (s.dir == 1) -vDp else vDp
    val commit = when {
        vDir > 350f -> s.progress > 0.02f
        vDir < -350f -> false
        else -> s.progress >= 0.35f
    }
    animateSlide(commit)
}
