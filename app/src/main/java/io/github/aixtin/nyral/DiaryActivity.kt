package io.github.aixtin.nyral

import android.app.Activity
import android.app.Dialog
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.LightingColorFilter
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.view.animation.AccelerateInterpolator
import android.widget.ImageView
import android.widget.Button
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewOutlineProvider
import android.view.View
import android.view.ViewGroup
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 记忆日记页 — 原生阅读视图(第一批)。
 * 封面点开 → 页头(No.丝带+日期+标签+定稿角标+⋯菜单) → 正文(散文/概要时间线) →
 * 底部翻页(页点/回到最新) + 目录跳章。编辑器与翻页动画属第二三批。
 * 数据层 MemoryDbDiary 不动; 撕页/清空沿用原语义(撕页不删记忆, 清空连记忆一起清)。
 * 视觉走 Ui 令牌(Discord 风格, 随主题), 结构照 diary.html 原型。
 */
class DiaryActivity : Activity() {

    /** 页面模型: 同一天拆两页(prose 非空→日记页, daylog 非空→概要页), 与原型 buildPages 一致 */
    private class Pg(val date: String, val kind: String, val title: String,
                     val prose: List<String>, val daylog: List<DiaryLog>, val fin: Boolean)

    private val pages = ArrayList<Pg>()
    private var since = ""
    private var current = -1   // -1 = 合书(封面)

    private lateinit var closedBook: FrameLayout
    private val pageEdges = mutableListOf<View>()
    private lateinit var coverSince: TextView
    private lateinit var coverAvatar: TextView
    private lateinit var coverStats: TextView
    private lateinit var coverTitle: TextView
    private lateinit var coverQuote: TextView
    private lateinit var openBook: FrameLayout
    private lateinit var pageHeaderBox: LinearLayout
    private lateinit var pageBody: LinearLayout
    private lateinit var pageScroll: ScrollView
    private lateinit var summaryHolder: FrameLayout
    private lateinit var pageContent: LinearLayout
    private var pageDir = 0
    private lateinit var navBar: LinearLayout
    private lateinit var btnClose: TextView
    private lateinit var btnToc: TextView
    private lateinit var navDate: TextView
    private lateinit var navDots: LinearLayout
    private lateinit var btnPrev: TextView
    private lateinit var btnNext: TextView
    // 翻页动画: 动画期间只对 openBook 的位图快照做 3D 旋转, 文字不重排
    private lateinit var flipLayer: FrameLayout
    private var flipImg: ImageView? = null
    private var flipShadow: View? = null
    private var flipping = false
    private var flipPrev = 0
    private var flipDir = 1
    private var gestureP = 0f
    private var flipAnim: ValueAnimator? = null
    private var curlView: CurlOverlayView? = null
    // 翻动层圆角: 页面(书脊侧4/外侧10) 与 封面(书脊侧6/外侧10), 与书本背景一致
    private val pageRadii by lazy { floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat()) }
    private val coverRadii by lazy { floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(6).toFloat(), dp(6).toFloat()) }
    // 手势翻页状态
    private var downX = 0f; private var downY = 0f
    private var tracking = false
    private var touchSlop = 0
    // 松手物理: 手指横向速度 (px/ms, 指数平滑), 决定松手后翻页快慢与是否落定
    private var velX = 0f
    private var lastMoveX = 0f
    private var lastMoveT = 0L

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun alpha(c: Int, a: Int): Int = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private var backCallback: OnBackInvokedCallback? = null

    /** 书槽: 拦截横向手势驱动翻页; 纵向滚动与点击不拦截 */
    private inner class FlipSlot(ctx: Context) : FrameLayout(ctx) {
        fun trackVelocity(ev: MotionEvent) {
            val dt = (ev.eventTime - lastMoveT).coerceAtLeast(1L)
            val inst = (ev.x - lastMoveX) / dt
            velX = 0.7f * velX + 0.3f * inst
            lastMoveX = ev.x; lastMoveT = ev.eventTime
        }
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y
                    velX = 0f; lastMoveX = ev.x; lastMoveT = ev.eventTime
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX; val dy = ev.y - downY
                    if (!tracking && !flipping && openBook.visibility == View.VISIBLE &&
                        totalPages() > 1 &&
                        kotlin.math.abs(dx) > touchSlop &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.4f) {
                        tracking = true
                        velX = 0f; lastMoveX = ev.x; lastMoveT = ev.eventTime
                        beginGestureFlip(if (dx < 0) 1 else -1)
                    }
                    if (tracking) { trackVelocity(ev); updateGestureFlip(dx); return true }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (tracking) { trackVelocity(ev); tracking = false; updateGestureFlip(ev.x - downX); endGestureFlip(); return true }
                }
            }
            return false
        }
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (tracking) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> { trackVelocity(ev); updateGestureFlip(ev.x - downX) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        trackVelocity(ev); tracking = false; endGestureFlip()
                    }
                }
                return true
            }
            return super.onTouchEvent(ev)
        }
    }

    /** 视图快照: 把当前显示内容画成位图 */
    private fun captureView(v: View, fill: Int? = null): Bitmap? {
        val w = v.width; val h = v.height
        if (w <= 0 || h <= 0) return null
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        // 先铺不透明底色再画内容: 封面渐变左上是 alpha 26 的半透色, 在屏幕上有窗口底
        // 托着看不出, 单独截成位图翻动时就成了描图纸。圆角不用担心, roundCorners
        // 在这之后裁, 角外照样透明, 不会把书页填成方角。
        if (fill != null) c.drawColor(fill)
        v.draw(c)
        return b
    }

    private fun captureBook(): Bitmap? = captureView(openBook, Ui.SURFACE)

    /** 同步排版: 新渲染的页面先强制 measure/layout, 再截图才不会是白页 */
    private fun forceLayoutNow() {
        val w = openBook.width; val h = openBook.height
        if (w <= 0 || h <= 0) return
        openBook.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        openBook.layout(openBook.left, openBook.top, openBook.right, openBook.bottom)
    }

    /** 开始一次翻页: dir=1 向后翻(旧页从外缘卷向书脊), dir=-1 往前翻(旧页从书脊侧卷回) */
    private fun beginFlip(target: Int, dir: Int) {
        if (target < 0 || target >= totalPages() || flipping) return
        flipping = true
        flipPrev = current
        flipDir = dir
        run { // 卷页: API 33+ 走 AGSL, 低版本走 Canvas 网格回退
            // dir=-1 倒放: 快照用目标页, 动画 p 从 1 -> 0, 页面从左侧卷入向右铺平
            val old = if (dir == -1) {
                renderPage(target)
                pageScroll.scrollTo(0, 0)
                forceLayoutNow()
                captureBook()
            } else captureBook()
            current = target
            if (dir == -1) renderPage(flipPrev) else renderPage(target)
            updateNav(target)
            pageScroll.scrollTo(0, 0)
            if (old != null) {
                val nxt = if (dir == 1) {
                    val keep = current
                    current = target
                    renderPage(target)
                    pageScroll.scrollTo(0, 0)
                    forceLayoutNow()
                    val b = captureBook()
                    current = keep
                    // 卷起来的旧页下面必须垫目标页: 落定时屏幕就是目标页, 卷页途中露出的也是它。
                    // 之前这里又把 flipPrev 渲染了回去, endFlipOverlay 对 dir=1 又不补渲染,
                    // 结果向前翻完屏幕还是旧页、页码已经是新页。弹回那条路不用担心,
                    // endFlipOverlay(commit=false) 本来就会 renderPage(flipPrev)。
                    b
                } else {
                    // dir=-1: 往前翻时背面透印的是正在离开的当前页 (页面下方的纸)
                    forceLayoutNow()
                    captureBook()
                }
                startCurlOverlay(roundCorners(old, pageRadii), dir, nxt?.let { roundCorners(it, pageRadii) })
                return
            }
            flipping = false; return
        }
        if (dir == 1) {
            val old = captureBook()
            current = target
            renderPage(target)
            updateNav(target)
            pageScroll.scrollTo(0, 0)
            if (old != null) startFlipOverlay(old, 0f) else { flipping = false; return }
        } else {
            renderPage(target)
            val fresh = captureBook()
            renderPage(flipPrev)
            pageScroll.scrollTo(0, 0)
            if (fresh != null) startFlipOverlay(fresh, -90f) else { flipping = false; return }
        }
    }

    /** 覆盖层: 页面位图 + 翻动侧阴影, 盖在 openBook 上 */
    /** 位图按书本圆角裁角, 翻动时与页面圆角一致 */
    private fun roundCorners(bmp: Bitmap, radii: FloatArray): Bitmap {
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val path = Path()
        path.addRoundRect(RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()),
            radii, Path.Direction.CW)
        c.clipPath(path)
        c.drawBitmap(bmp, 0f, 0f, null)
        return out
    }

    private fun startFlipOverlay(bmp: Bitmap, from: Float, radii: FloatArray = pageRadii) {
        flipLayer.removeAllViews()
        val img = ImageView(this).apply {
            setImageBitmap(roundCorners(bmp, radii))
            pivotX = 0f
            pivotY = openBook.height / 2f
            cameraDistance = resources.displayMetrics.density * 8000f
            rotationY = from
        }
        val shadow = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, Color.BLACK)).apply {
                cornerRadii = radii
            }
            alpha = 0f
        }
        flipLayer.addView(img, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        flipLayer.addView(shadow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        flipImg = img; flipShadow = shadow
        flipLayer.clipChildren = false
        var vp = flipLayer.parent as? ViewGroup
        while (vp != null) { vp.clipChildren = false; vp = vp.parent as? ViewGroup }
        flipLayer.alpha = 1f
        flipLayer.visibility = View.VISIBLE
    }

    /** p: 0(未翻)→1(翻完); dir=1 页绕左缘转走, dir=-1 从 -90 转回 */
    private fun applyFlipProgress(p: Float, dir: Int) {
        val img = flipImg ?: return
        img.rotationY = -90f * p * dir
        flipShadow?.alpha = (0.30f * p).coerceIn(0f, 1f)
        flipLayer.alpha = if (p > 0.92f) (1f - p) / 0.08f else 1f
    }

    // 圆柱卷页: 页面绕一根与折线平行的圆柱弯折, 屏幕点沿折线法线到折线的距离 q
    // 分三段逆映射回弧长 s: 悬空翻板 / 圆柱正反面 / 未卷平铺。模型结构是标准圆柱
    // 卷曲; 自由参数均为手感定档的调参值, 不是推导结果——起手倾角 12°、卷区跨度
    // 0.7 倍页宽、过顶角 π/40 (翻板近水平悬在 2r 高度)、明暗深度 0.3, 都按页宽
    // 与手势行程调出来的。
    private val CURL_AGSL = """
        uniform shader uTex;
        uniform shader uNext;
        uniform float2 uPage;
        uniform float uP;
        uniform float uMirror;
        uniform float3 uPaper;

        half4 main(float2 fragCoord) {
            float W = uPage.x;
            float H = uPage.y;
            float p = clamp(uP, 0.0, 1.0);
            if (p < 0.0005) return sample(uTex, fragCoord);
            float x = fragCoord.x;
            float y = fragCoord.y;
            if (uMirror > 0.5) x = W - x;

            // 折线倾角随进度线性回正: 起手 12° 为手感定档, 收尾水平
            float slope = 0.2126 * (1.0 - p);
            float norm = sqrt(1.0 + slope * slope);
            float nx = 1.0 / norm;
            float ny = slope / norm;
            float bend = 0.7 * W;  // 卷区跨度: 页宽七成, 手感定档
            float arcLen = bend / norm;
            float th = 3.0630528;  // 圆柱包角 = π - π/40, 过顶角手感定档
            float rc = arcLen / th;
            float fold = W - (W + bend) * p;

            // 透视: 掀起部分朝相机抬起, 采样点绕页面中心按 (1 + z/相机距) 外扩
            // 先用屏幕点估卷起高度包络 (折线处 0, 外缘 2rc), 相机距离 7 页宽
            float qe = (x - fold) * nx - (y - H * 0.5) * ny;
            float ze = 2.0 * rc * clamp(qe / rc, 0.0, 1.0);
            float2 ctr = float2(W * 0.5, H * 0.5);
            float2 pt = ctr + (float2(x, y) - ctr) * (1.0 + ze / (7.0 * W));
            x = pt.x; y = pt.y;

            // 采样点沿法线方向到折线的有符号距离
            float q = (x - fold) * nx - (y - H * 0.5) * ny;
            float sMax = (W - fold) * nx + (H * 0.5) * abs(ny);
            float XarcEnd = rc * sin(th);
            float flapLen = sMax - arcLen;

            float s = 0.0;
            float back = 0.0;
            float z = 0.0;
            bool vis = false;
            bool cyl = false;
            // 翻板段: 完全卷离页面的部分
            if (flapLen > 0.0 && q >= XarcEnd - flapLen && q <= XarcEnd) {
                s = arcLen + (XarcEnd - q);
                back = 1.0;
                z = 2.0 * rc;
                vis = true;
            } else if (q > XarcEnd && q < rc) {
                // 圆柱段: 正反两面各占半圈
                float asq = asin(clamp(q / rc, -1.0, 1.0));
                float sD = rc * (3.14159265 - asq);
                float sR = rc * asq;
                if (sD <= sMax) {
                    s = sD; back = 1.0; z = rc * (1.0 + cos(asq)); vis = true; cyl = true;
                } else if (sR <= sMax) {
                    s = sR; back = 0.0; z = rc * (1.0 - cos(asq)); vis = true; cyl = true;
                }
            } else if (q <= XarcEnd) {
                // 未卷起的平铺段 (延伸到圆柱内缘, 避免圆柱转角不足留下缝隙)
                s = q;
                vis = true;
            }
            if (!vis) {
                // 纸下投影: 卷起的纸在下一页上投一小条软影, 离卷边越远越淡
                float d = q - rc;
                // 投影随收尾淡出: p 接近 1 时纸已经卷走, 不淡出就会在左侧留一条灰带盖着字
                float sf = clamp((1.0 - p) / 0.18, 0.0, 1.0) * clamp(p / 0.05, 0.0, 1.0);
                if (d >= 0.0 && d < 64.0) return half4(0.0, 0.0, 0.0, half(0.13 * sf * (1.0 - d / 64.0)));
                return half4(0.0);
            }

            // 逆映射回源坐标
            float2 src = float2(x, y) + (s - q) * float2(nx, -ny);
            // 翻板段的 sMax 带了 H/2*|ny| 的宽松量, 不少像素的源坐标其实已经跑到
            // 页宽外面。CLAMP 采样会拿到 roundCorners 裁过的透明边缘, 而翻板段在
            // 上面又是优先于平铺段的, 结果那条带直接透到底下的页: 向前翻时底下是
            // 目标页还不显眼, 往回翻时回来那张纸盖不住概要页, 两页字强叠加。
            // 源坐标越界就说明这儿根本没有翻板, 回落到本该在下面的平铺段。
            if ((src.x < 0.0 || src.x > W || src.y < 0.0 || src.y > H) && q <= XarcEnd) {
                s = q; back = 0.0; z = 0.0;
                src = float2(x, y);
            }
            if (uMirror > 0.5) src.x = W - src.x;
            half4 c = sample(uTex, src);
            // 翻板/圆柱背面是纸, 不该带着快照边缘的抗锯齿 alpha 漏光
            if (back > 0.5 && src.x >= 0.0 && src.x <= W && src.y >= 0.0 && src.y <= H) c.a = 1.0;

            // 背面: 主体是纸色, 内容只透三成。之前是七成旧页加三成下一页直接混,
            // 两页字都跟正文一样黑, 翻起来的部分盖到哪儿哪儿就是双层字。
            if (back > 0.5) {
                float2 nsrc = float2(x, y);
                if (uMirror > 0.5) nsrc.x = W - nsrc.x;
                half4 nc = sample(uNext, nsrc);
                half3 show = mix(c.rgb, nc.rgb, half(0.25));
                c.rgb = mix(half3(uPaper), show, half(0.30));
            }

            // 圆柱明暗: 只作用于圆柱段, 沿弧长的正弦平方带; 平铺段与翻板段不着色
            if (cyl) {
                float ph = 3.14159265 * s / arcLen;
                float shade = 0.3 * sin(ph) * sin(ph);
                c.rgb = mix(c.rgb, half3(0.5), half(shade));
            }

            // 掀起边缘的暗边
            if (z > 10.0) {
                float2 e = min(src, float2(W, H) - src) * 0.5;
                float border = clamp(1.0 - min(e.x, e.y), 0.0, 1.0);
                c.rgb = mix(c.rgb, half3(0.5), half(0.5 * border));
            }
            return c;
        }
    """

    /** 卷页视图: API 33+ 快照进 AGSL 逐像素逆映射; 低版本 Canvas 网格条带正向映射 */
    private inner class CurlOverlayView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private var shader: RuntimeShader? = null
        private var snap: Bitmap? = null
        private var nextBmp: Bitmap? = null
        private var cdir = 1
        private var agsl = false
        private var ready = false
        var p = 0f
            set(v) {
                field = v
                if (ready) { if (agsl) shader?.setFloatUniform("uP", v); invalidate() }
            }

        fun setNextSnapshot(b: Bitmap) { nextBmp = b }
        fun setSnapshot(bmp: Bitmap, dir: Int) {
            snap = bmp; cdir = dir
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    val sh = RuntimeShader(CURL_AGSL)
                    sh.setFloatUniform("uPage", openBook.width.toFloat(), openBook.height.toFloat())
                    sh.setFloatUniform("uMirror", 0f)
                    sh.setFloatUniform("uPaper", Color.red(Ui.SURFACE) / 255f,
                        Color.green(Ui.SURFACE) / 255f, Color.blue(Ui.SURFACE) / 255f)
                    sh.setInputShader("uTex", BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                    val nb = nextBmp
                    if (nb != null) sh.setInputShader("uNext", BitmapShader(nb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                    else sh.setInputShader("uNext", BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
                    shader = sh
                    paint.shader = sh
                    agsl = true
                    ready = true
                    return
                } catch (e: Throwable) { agsl = false }
            }
            ready = !bmp.isRecycled && bmp.width > 0
        }

        override fun onDraw(canvas: Canvas) {
            if (!ready) return
            // 卷页只画在页面矩形内: 裁掉越界部分, 条带高度始终与页面重合
            canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
            if (agsl) { canvas.drawPaint(paint); return }
            drawMeshCurl(canvas, snap ?: return)
        }

        /**
         * Canvas 回退 (API < 33): 与 AGSL 同一套圆柱逆映射。
         * 关键观察: 卷曲映射里 Δ(q)=s-q 只依赖法线坐标 q, 同一列共享,
         * 所以先转入折线法线坐标系, 平铺段整块画, 卷起段逐列重采样 — 无需网格拼接。
         */
        private fun drawMeshCurl(canvas: Canvas, b: Bitmap) {
            val W = openBook.width.toFloat()
            val H = openBook.height.toFloat()
            val pp = p.coerceIn(0f, 1f)
            if (pp < 0.0005f) { canvas.drawBitmap(b, 0f, 0f, paint); return }
            if (pp > 0.9995f) return
            val slope = kotlin.math.tan(Math.toRadians(12.0)).toFloat() * (1f - pp)
            val norm = kotlin.math.sqrt(1f + slope * slope)
            val nx = 1f / norm
            val ny = slope / norm
            val ang = Math.toDegrees(Math.atan(slope.toDouble())).toFloat()
            val bend = 0.7f * W  // 卷区跨度: 页宽七成, 手感定档
            val arcLen = bend / norm
            val th = (Math.PI - Math.PI / 40.0).toFloat()  // 圆柱包角 = π - π/40, 过顶角手感定档, 与 AGSL 一致
            val rc = arcLen / th
            val fold = W - (W + bend) * pp
            val xArcEnd = rc * kotlin.math.sin(Math.PI / 40.0).toFloat()
            val sMax = (W - fold) * nx + (H / 2f) * ny
            val flapLen = sMax - arcLen
            val nb = nextBmp
            val nbn = nb
            val big = 4f * (W + H)  // 法线坐标系里的宽松边界, 只起裁剪作用

            // 进入折线法线坐标系: 原点(fold, H/2), a 轴沿法线 (a = q), c 轴沿折线
            canvas.save()
            canvas.translate(fold, H / 2f)
            canvas.rotate(-ang)

            // 源内容画进法线坐标系的变换: 先转回屏幕系再旋转
            fun srcInto() { canvas.rotate(ang); canvas.translate(-fold, -H / 2f) }

            // 平铺段 (q <= xArcEnd): 旋转后的旧页一次画完; 掀起板随后逐列盖上来
            canvas.save()
            canvas.clipRect(-big, -big, xArcEnd, big)
            srcInto()
            canvas.drawBitmap(b, 0f, 0f, paint)
            canvas.restore()

            // 卷起段: 逐列逆映射。flap 段 (q∈[xArcEnd-flapLen, xArcEnd]) 盖在平铺页上
            val qLo = if (flapLen > 0f) xArcEnd - flapLen else xArcEnd
            val qHi = rc
            if (qHi > qLo + 0.5f) {
                val dq = ((qHi - qLo) / 160f).coerceAtLeast(1.5f)
                // 明暗带: mix(c, 0.5灰, shade) → LightingColorFilter(mul=1-shade, add=0.5*shade), 量化缓存
                // 注意 mul/add 是 0xRRGGBB 颜色, 每字节一个通道, 必须三通道同值展开
                val shades = Array(33) { lvl ->
                    val sh = lvl / 32f
                    val m = (255f * (1f - sh)).toInt().coerceIn(0, 255)
                    val a = (127.5f * sh).toInt()
                    LightingColorFilter(m * 0x010101, a * 0x010101)
                }
                val cpOld = Paint(paint)
                val cpNext = if (nbn != null) Paint(paint) else null
                cpNext?.alpha = 20  // 下一页在透印里只占一小部分, 跟 AGSL 对齐
                val paperPaint = Paint(paint).apply { colorFilter = PorterDuffColorFilter(Ui.SURFACE, PorterDuff.Mode.SRC_IN) }
                var q = qLo
                while (q < qHi) {
                    val q2 = minOf(q + dq, qHi)
                    var s = 0f; var back = false; var vis = false; var shade = 0f; var cyl = false
                    if (flapLen > 0f && q >= xArcEnd - flapLen && q <= xArcEnd) {
                        s = arcLen + (xArcEnd - q); back = true; vis = true
                    } else if (q > xArcEnd && q < rc) {
                        val asq = kotlin.math.asin((q / rc).coerceIn(-1f, 1f))
                        val sD = rc * (3.14159265f - asq)
                        val sR = rc * asq
                        if (sD <= sMax) { s = sD; back = true; vis = true; cyl = true }
                        else if (sR <= sMax) { s = sR; vis = true; cyl = true }
                    }
                    if (vis) {
                        if (cyl) {
                            val ph = (Math.PI * s / arcLen).toFloat()
                            shade = (0.3f * kotlin.math.sin(ph) * kotlin.math.sin(ph)).coerceAtMost(1f)
                        } else { shade = 0f }
                        val flt = if (shade > 0.004f) shades[(shade * 32f).toInt().coerceIn(1, 32)] else null
                        val delta = s - q
                        cpOld.alpha = if (back) 77 else 255
                        canvas.save()
                        canvas.clipRect(q, -big, q2, big)
                        canvas.translate(delta, 0f)
                        srcInto()
                        // 背面先用同一张位图的形状铺满纸色, 内容再以三成强度画上去
                        if (back) canvas.drawBitmap(b, 0f, 0f, paperPaint)
                        cpOld.colorFilter = flt
                        canvas.drawBitmap(b, 0f, 0f, cpOld)
                        canvas.restore()
                        if (back && nbn != null && cpNext != null) {
                            // 背面透印: 下一页按屏幕位置采样 (不随卷曲位移)
                            canvas.save()
                            canvas.clipRect(q, -big, q2, big)
                            srcInto()
                            cpNext.colorFilter = flt
                            canvas.drawBitmap(nbn, 0f, 0f, cpNext)
                            canvas.restore()
                        }
                    }
                    q = q2
                }
            }
            // 纸下投影: 卷边右侧一小条软影盖在露出的下一页上, 与 AGSL 同宽同浓度
            val sf = (((1f - pp) / 0.18f).coerceIn(0f, 1f) * (pp / 0.05f).coerceIn(0f, 1f))
            canvas.drawRect(rc, -big, rc + 64f, big, Paint().apply {
                shader = LinearGradient(rc, 0f, rc + 64f, 0f,
                    Color.argb((33f * sf).toInt(), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            })
            canvas.restore()
        }
    }

    /** 收尾: commit=true 落定到 target, 否则弹回 flipPrev; target<0 = 合书 */
    private fun endFlipOverlay(commit: Boolean, target: Int, dir: Int) {
        flipLayer.visibility = View.GONE
        flipLayer.removeAllViews()
        flipImg = null; flipShadow = null
        curlView = null
        flipping = false
        if (target < 0) return
        if (commit) {
            current = target
            if (dir == -1) { renderPage(target); pageScroll.scrollTo(0, 0) }
            updateNav(target)
        } else {
            current = flipPrev
            renderPage(flipPrev)
            pageScroll.scrollTo(0, 0)
            updateNav(flipPrev)
        }
    }

    /** 卷页覆盖层: AGSL 圆柱卷曲着色器逐像素逆映射旧页快照 */
    private fun startCurlOverlay(bmp: Bitmap, dir: Int, nextBmp: Bitmap? = null) {
        flipLayer.removeAllViews()
        val v = CurlOverlayView(this)
        // 顺序不能换: setSnapshot 里就把着色器的 uNext 绑死了, 下一页得先传进去,
        // 不然 AGSL 路径的背面透印绑的是旧页自己 (Canvas 回退读字段, 反而一直是对的)。
        if (nextBmp != null) v.setNextSnapshot(nextBmp)
        v.setSnapshot(bmp, dir)
        flipLayer.addView(v, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        flipLayer.clipChildren = false
        var vp = flipLayer.parent as? ViewGroup
        while (vp != null) { vp.clipChildren = false; vp = vp.parent as? ViewGroup }
        flipLayer.alpha = 1f
        flipLayer.visibility = View.VISIBLE
        if (dir == -1) v.p = 1f  // 倒放: 目标页初始完全卷起(不可见)
        curlView = v
    }

    private fun animateFlip(to: Float, dir: Int, onEnd: () -> Unit) {
        flipAnim?.cancel()
        val curl = curlView
        val from = if (curl != null) curl.p else (flipImg?.rotationY ?: 0f) / (-90f * dir)
        // 卷页路径统一用覆盖层 p 空间: dir=-1 倒放, 调用方传进度 to, 换算 p = 1 - to
        val pTo = if (curl != null && dir == -1) 1f - to else to
        val a = ValueAnimator.ofFloat(from, pTo).apply {
            duration = if (curl != null) 450 else 300
            interpolator = if (curl != null) PathInterpolator(0.3f, 0.1f, 0.4f, 1f)
                else if (to > from) DecelerateInterpolator() else AccelerateInterpolator()
            addUpdateListener { v ->
                val np = v.animatedValue as Float
                if (curl != null) curl.p = np
                else applyFlipProgress(np, dir)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) onEnd()
                }
            })
        }
        flipAnim = a
        a.start()
    }

    // ===== 手势翻页 =====

    private fun beginGestureFlip(dir: Int) {
        val target = current + dir
        if (target < 0 || target >= totalPages()) return
        beginFlip(target, dir)
    }

    private fun updateGestureFlip(dx: Float) {
        val cv = curlView
        if (cv != null) {
            val span = openBook.width * 0.8f
            val raw = if (flipDir == 1) -dx / span else dx / span
            gestureP = raw.coerceIn(0.02f, 1f)
            cv.p = if (flipDir == -1) 1f - gestureP else gestureP
            return
        }
        val img = flipImg ?: return
        val span = openBook.width * 0.8f
        val raw = if (flipDir == 1) -dx / span else dx / span
        gestureP = raw.coerceIn(0.02f, 1f)
        applyFlipProgress(gestureP, flipDir)
    }

    private fun endGestureFlip() {
        val cv = curlView
        if (cv == null && flipImg == null) return
        // 松手物理: 手指速度换算成翻页进度速度 (进度/ms); 停顿超过 120ms 视为静止
        val stale = android.os.SystemClock.uptimeMillis() - lastMoveT > 120L
        val vx = if (stale) 0f else velX
        val span = (openBook.width * 0.8f).coerceAtLeast(1f)
        val vProg = (if (flipDir == 1) -vx else vx) / span
        // 快速正方向甩动 → 直接落定; 快速反向甩动 → 弹回; 否则看过半不过半
        val commit = vProg > 0.0035f || (vProg >= -0.0035f && gestureP >= 0.4f)
        val to = if (commit) 1f else 0f
        // dir=-1 倒放: 覆盖层 p 与进度反向, commit 时 p->0 铺平, 弹回时 p->1 卷走
        val pFrom = if (flipDir == -1) 1f - gestureP else gestureP
        val pTo = if (flipDir == -1) 1f - to else to
        val dist = kotlin.math.abs(to - gestureP)
        // 时长 = 剩余距离 / 松手速度: 快甩快收, 慢松慢合; 无速度时退回固定手感
        val durMs = if (kotlin.math.abs(vProg) > 0.0004f)
            (dist / kotlin.math.abs(vProg)).toLong().coerceIn(120L, 480L)
        else (180 * dist).toLong().coerceAtLeast(60L)
        val a = ValueAnimator.ofFloat(pFrom, pTo).apply {
            duration = durMs
            // 松手后带初速度滑向目标, 减速收尾
            interpolator = if (cv != null) DecelerateInterpolator(1.6f)
                else if (to > pFrom) DecelerateInterpolator() else AccelerateInterpolator()
            addUpdateListener { v ->
                val np = v.animatedValue as Float
                if (cv != null) cv.p = np else applyFlipProgress(np, flipDir)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) endFlipOverlay(commit, flipPrev + flipDir, flipDir)
                }
            })
        }
        flipAnim = a
        a.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // targetSdk 36 起系统返回走 OnBackInvokedCallback, onBackPressed 不再被调用
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = OnBackInvokedCallback { onBack() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        AvatarConfig.init(this)
        PersonaConfig.init(this)
        Ui.statusBar(this)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            if (Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val top = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
                    val bottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                    v.setPadding(0, top, 0, bottom)
                    insets
                }
            }
        }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(main, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // ---- 顶部栏: 返回 | 居中标题+⋯ | 合上/目录 (FrameLayout 三层叠放, 标题绝对居中) ----
        val topBar = FrameLayout(this).apply {
            setPadding(dp(8), dp(10), dp(12), dp(6))
        }
        topBar.addView(ImageView(this).apply {
            setImageResource(R.drawable.lucide_arrow_left)
            setColorFilter(Ui.TEXT)
            setPadding(dp(10), dp(4), dp(14), dp(4))
            isClickable = true
            Ui.press(this)
            setOnClickListener { onBack() }
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL))
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            Ui.press(this)
            setOnClickListener { coverMenu() }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "记忆"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
        })
        titleRow.addView(TextView(this).apply {
            text = "⋯"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTextColor(Ui.SUB)
            setPadding(dp(6), dp(2), dp(2), dp(2))
        })
        titleBox.addView(titleRow)
        titleBox.addView(TextView(this).apply {
            text = "MEMORY · DIARY"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9f)
            setTextColor(Ui.SUB)
        })
        topBar.addView(titleBox, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val topRight = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        btnClose = TextView(this).apply {
            text = "合上"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Ui.TEXT)
            background = Ui.rounded(Ui.INPUT_BG, 17, this@DiaryActivity)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            visibility = View.GONE
            isClickable = true
            Ui.press(this)
            setOnClickListener { closeBook() }
        }
        topRight.addView(btnClose)
        btnToc = TextView(this).apply {
            text = "目录"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Color.WHITE)
            background = Ui.rounded(Ui.PRIMARY, 17, this@DiaryActivity)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            visibility = View.GONE
            isClickable = true
            Ui.press(this)
            setOnClickListener { showToc() }
        }
        topRight.addView(btnToc, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        topBar.addView(topRight, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        main.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- 舞台: 固定书槽, 封面与内页共用同一位置 ----
        val stage = FrameLayout(this)
        val slot = FlipSlot(this).apply {
            clipChildren = false
            clipToPadding = false
            touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        }
        stage.addView(slot, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(20); marginEnd = dp(20)
            topMargin = dp(20); bottomMargin = dp(20)
        })
        main.addView(stage, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 页边厚度: 只在打开时垫在书下, 封面状态不显示(顶部会露边)
        for ((off, a) in listOf(6 to 90, 3 to 140)) {
            val edge = View(this).apply {
                visibility = View.GONE
                background = GradientDrawable().apply {
                    cornerRadii = floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                        dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat())
                    setColor(alpha(Ui.SURFACE, a))
                    setStroke(dp(1), alpha(Ui.PRIMARY, 36))
                }
                translationX = dp(off).toFloat()
                translationY = dp(off).toFloat()
            }
            pageEdges.add(edge)
            slot.addView(edge, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        buildClosedBook(slot)
        buildOpenBook(slot)

        // ---- 底部翻页 ----
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(16))
            visibility = View.INVISIBLE
        }
        btnPrev = navArrow("‹")
        btnPrev.setOnClickListener { changePage(-1) }
        navBar.addView(btnPrev)
        val navCenter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        navDate = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Ui.SUB)
            gravity = Gravity.CENTER
        }
        navCenter.addView(navDate)
        navDots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        navCenter.addView(navDots, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(5), 0, dp(5))
        })
        navCenter.addView(TextView(this).apply {
            text = "回到最新一页 ›"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.PRIMARY)
            gravity = Gravity.CENTER
            isClickable = true
            Ui.press(this)
            setOnClickListener { goToPage(totalPages() - 1) }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        navBar.addView(navCenter, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnNext = navArrow("›")
        btnNext.setOnClickListener { changePage(1) }
        navBar.addView(btnNext)
        main.addView(navBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        reloadPages()
    }

    /** 封面(合上的书): 书脊+渐变封面+内框线+猫头像+书名 */
    private fun buildClosedBook(slot: FrameLayout) {
        closedBook = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(alpha(Ui.PRIMARY, 26), Ui.SURFACE)).apply {
                cornerRadii = floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                    dp(10).toFloat(), dp(10).toFloat(), dp(6).toFloat(), dp(6).toFloat())
                setStroke(dp(1), alpha(Ui.PRIMARY, 64))
            }
            isClickable = true
            Ui.press(this)
            setOnClickListener { openBook() }
        }
        // 左侧书脊
        closedBook.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(alpha(Ui.BG, 255), alpha(Ui.PRIMARY, 18))).apply {
                cornerRadii = floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), 0f, 0f, 0f, 0f, dp(6).toFloat(), dp(6).toFloat())
            }
        }, FrameLayout.LayoutParams(dp(18), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        // 内框装饰线
        closedBook.addView(View(this).apply {
            background = Ui.roundedBorder(alpha(Ui.PRIMARY, 90), 4, 1, this@DiaryActivity)
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(26), dp(14), dp(14), dp(14))
        })
        // 内框第二道细线(双线框)
        closedBook.addView(View(this).apply {
            background = Ui.roundedBorder(alpha(Ui.PRIMARY, 44), 3, 1, this@DiaryActivity)
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            setMargins(dp(31), dp(19), dp(19), dp(19))
        })
        // 右上书签丝带
        closedBook.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(alpha(Ui.PRIMARY, 215), alpha(Ui.PRIMARY, 120))).apply {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(3).toFloat(), dp(3).toFloat(), dp(3).toFloat(), dp(3).toFloat())
            }
        }, FrameLayout.LayoutParams(dp(20), dp(180), Gravity.TOP or Gravity.END).apply {
            marginEnd = dp(38)
        })
        val cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(30), dp(36), dp(30), dp(36))
        }
        cover.addView(TextView(this).apply {
            text = "MEMORY · DIARY"
            maxLines = 1
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f)
            setTextColor(alpha(Ui.PRIMARY, 190))
            letterSpacing = 0.32f
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        })
        // 弹性留白: 显示大小最小时书变高, 内容上下撑开不挤在中间
        cover.addView(View(this), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.2f))
        coverAvatar = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 52f)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        refreshCoverAvatar()
        val avatarRing = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), alpha(Ui.PRIMARY, 150))
            }
        }
        avatarRing.addView(coverAvatar, FrameLayout.LayoutParams(dp(140), dp(140), Gravity.CENTER))
        cover.addView(avatarRing, LinearLayout.LayoutParams(dp(150), dp(150)).apply {
            bottomMargin = dp(24)
        })
        coverTitle = TextView(this).apply {
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(16), 0, dp(16), 0)
        }
        refreshCoverTitle()
        cover.addView(coverTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        coverSince = TextView(this).apply {
            maxLines = 1
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.PRIMARY)
            letterSpacing = 0.15f
        }
        cover.addView(coverSince, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(10), 0, dp(7))
        })
        coverStats = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.SUB)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(16), 0, dp(16), 0)
        }
        cover.addView(coverStats, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        coverQuote = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(alpha(Ui.TEXT, 165))
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.45f)
            setPadding(dp(18), 0, dp(18), 0)
        }
        cover.addView(coverQuote, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(26), 0, 0)
        })
        cover.addView(View(this), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        cover.addView(TextView(this).apply {
            text = "点一下翻开 ›"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(Ui.SUB)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        closedBook.addView(cover, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        slot.addView(closedBook, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    /** 按显示宽度截断名字(中文/emoji=2, 英文/数字/符号=1), 保证后缀不被挤出屏幕 */
    private fun displayAiName(maxWidth: Int): String {
        var name = PersonaConfig.aiName().trim()
        if (name.isEmpty()) name = PersonaConfig.DEFAULT_NAME
        var width = 0
        val sb = StringBuilder()
        var i = 0
        while (i < name.length) {
            val cp = Character.codePointAt(name, i)
            val w = if (cp >= 0x1100) 2 else 1
            if (width + w > maxWidth) {
                sb.append("…")
                break
            }
            sb.appendCodePoint(cp)
            width += w
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** 封面书名跟随 AI 名字; 长名缩字号+截断, 防撑爆布局 */
    private fun refreshCoverTitle() {
        if (!::coverTitle.isInitialized) return
        val shown = displayAiName(16)
        coverTitle.text = shown + " 的日记"
        // 实测宽度自适应字号: 长名自动缩小, 保证「的日记」完整在可视区内
        coverTitle.letterSpacing = if (shown.length <= 8) 0.12f else 0.02f
        var size = 22f
        while (size > 11f) {
            coverTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
            val w = coverTitle.paint.measureText(coverTitle.text.toString()) +
                coverTitle.letterSpacing * size * resources.displayMetrics.density *
                coverTitle.text.length
            if (w <= dp(218)) break
            size -= 1f
        }
        coverTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size)
    }

    /** 封面头像跟随软件内 AI 头像; 没设置时回退 🐱 */
    private fun refreshCoverAvatar() {
        if (!::coverAvatar.isInitialized) return
        val custom = AvatarConfig.avatarDrawable(AvatarConfig.aiAvatarFile(), dp(140))
        if (custom != null) {
            coverAvatar.text = ""
            coverAvatar.background = custom
        } else {
            coverAvatar.text = ""
            coverAvatar.background = AvatarConfig.letterDrawable(
                "🐱", alpha(Ui.PRIMARY, 36), dp(140),
                strokeColor = alpha(Ui.PRIMARY, 128), strokePx = dp(2).toFloat())
        }
    }

    /** 打开的书: 左装订条 + 内容滚动区(当前页整页重建) */
    private fun buildOpenBook(slot: FrameLayout) {
        openBook = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                    dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat())
                setColor(Ui.SURFACE)
                setStroke(dp(1), alpha(Ui.PRIMARY, 50))
            }
            visibility = View.GONE
            elevation = dp(10).toFloat()
        }
        // 左侧装订感
        openBook.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(alpha(Ui.BG, 255), Color.TRANSPARENT))
        }, FrameLayout.LayoutParams(dp(16), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        // 页头固定在滚动区外, 只有正文滑动
        pageContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pageHeaderBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(30), dp(22), dp(22), 0)
        }
        pageContent.addView(pageHeaderBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pageScroll = ScrollView(this).apply {
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        pageBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(30), dp(6), dp(22), dp(22))
        }
        pageScroll.addView(pageBody, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        val bodyFrame = FrameLayout(this)
        bodyFrame.addView(pageScroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 概要卡片框固定, 只有卡片内时间线滑动
        summaryHolder = FrameLayout(this).apply {
            visibility = View.GONE
            setPadding(dp(30), dp(6), dp(22), dp(22))
        }
        bodyFrame.addView(summaryHolder, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 页头下方渐隐: 只在正文真的滑上去时出现, 在顶部/不需滑动时完全透明
        val headerFade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Ui.SURFACE, Color.TRANSPARENT))
            isClickable = false
            alpha = 0f
        }
        bodyFrame.addView(headerFade, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, dp(20), Gravity.TOP))
        pageScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            headerFade.alpha = (scrollY.toFloat() / dp(20)).coerceIn(0f, 1f)
        }
        pageContent.addView(bodyFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        openBook.addView(pageContent, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        slot.addView(openBook, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 翻页覆盖层: 盖在 openBook 上, 只在动画期间可见
        flipLayer = FrameLayout(this).apply {
            visibility = View.GONE
            elevation = dp(20).toFloat()
        }
        slot.addView(flipLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun navArrow(ch: String): TextView = TextView(this).apply {
        text = ch
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
        gravity = Gravity.CENTER
        setTextColor(Ui.SUB)
        background = Ui.roundedBorder(alpha(Ui.TEXT, 26), 21, 1, this@DiaryActivity)
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
    }

    // ===== 数据 =====

    private fun totalPages(): Int = if (pages.isEmpty()) 1 else pages.size

    private fun reloadPages() {
        pages.clear()
        since = ""
        try {
            val db = MemoryDb(this)
            for (p in db.diaryPages()) {
                if (since.isEmpty()) since = p.date
                if (p.prose.isNotEmpty()) pages.add(Pg(p.date, "diary", p.title, p.prose, p.daylog, p.final))
                if (p.daylog.isNotEmpty()) pages.add(Pg(p.date, "daylog", p.title, p.prose, p.daylog, p.final))
            }
        } catch (e: Exception) {
            LogStore.e(LogStore.MEM, "日记读取失败: ${e.message}")
        }
        val days = pages.map { it.date }.distinct().size
        val latest = pages.maxOfOrNull { it.date } ?: ""
        coverSince.text = when {
            since.isEmpty() -> "——"
            latest.isEmpty() || latest == since -> since.replace("-", ".")
            else -> since.replace("-", ".") + "  –  " + latest.replace("-", ".")
        }
        fun fmtCount(n: Int): String = when {
            n >= 100_000_000 -> String.format("%.1f亿", n / 100_000_000.0)
            n >= 10_000 -> String.format("%.1f万", n / 10_000.0)
            else -> n.toString()
        }
        coverStats.text = if (pages.isEmpty()) "还没有记录"
        else "已记录 ${fmtCount(days)} 天 · 共 ${fmtCount(pages.size)} 页"
        val quote = pages.lastOrNull { it.kind == "diary" && it.prose.isNotEmpty() }
            ?.prose?.firstOrNull { it.isNotBlank() }?.trim()
        coverQuote.text = if (quote.isNullOrEmpty()) "「把每一天，都认真记下来。」"
        else "「" + quote.substringBefore("。").take(44) + "」"
        if (current >= 0) goToPage(current.coerceAtMost(totalPages() - 1))
    }

    // ===== 翻页 =====

    private fun openBook() {
        // 封面翻开: 封面位图盖在新页上转走
        val cover = if (totalPages() > 0) captureView(closedBook, Ui.BG) else null
        pageEdges.forEach { it.visibility = View.VISIBLE }
        closedBook.visibility = View.GONE
        openBook.visibility = View.VISIBLE
        navBar.visibility = View.VISIBLE
        btnClose.visibility = View.VISIBLE
        btnToc.visibility = View.VISIBLE
        goToPage(0, animate = false)
        if (cover != null) {
            flipping = true
            startFlipOverlay(cover, 0f, coverRadii)
            animateFlip(1f, 1) { endFlipOverlay(true, 0, 1) }
        }
    }

    private fun closeBook() {
        // 合书: 封面从书脊左侧顺时针扫回来盖住书页, 与翻开互为镜像
        // 翻页中途按返回: 先取消在飞的卷页并清掉它的状态, 不然两个覆盖层抢 flipLayer,
        // 而且 curlView 还留着的话 animateFlip 会去驱动卷页, 不是合书的封面图。
        // 动画的监听里有 cancelled 标记, 取消后不会再回调 endFlipOverlay 渲染页面。
        flipAnim?.cancel(); flipAnim = null
        tracking = false; flipping = false
        curlView = null; flipImg = null; flipShadow = null
        flipLayer.removeAllViews(); flipLayer.visibility = View.GONE
        current = -1
        closedBook.visibility = View.VISIBLE
        // 封面刚才一直是 GONE, 没参与排版, 直接截图可能拿到 0 尺寸或者过时的边界
        // (合书动画因此直接跳变)。它跟 openBook 同槽同尺寸, 按 openBook 的尺寸强制排一遍再截。
        if (openBook.width > 0 && openBook.height > 0) {
            closedBook.measure(
                View.MeasureSpec.makeMeasureSpec(openBook.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(openBook.height, View.MeasureSpec.EXACTLY))
            closedBook.layout(openBook.left, openBook.top, openBook.right, openBook.bottom)
        }
        val cover = if (totalPages() > 0) captureView(closedBook, Ui.BG) else null
        // 动画期间底下必须还是内页: 之前这里先把 openBook 藏掉、真封面留着可见,
        // 内页瞬间消失, 快照只是在一模一样的封面上空扫一遍, 动画盖了个寂寞。
        // 现在跟翻开严格镜像: 翻开是封面 0 -> -90 转走露出内页, 合上就是 -90 -> 0
        // 从书脊扫回来盖住内页, 落定那一帧才换成真封面。原来的 -180 还多出半程,
        // 那半程封面在书脊左侧、基本在屏幕外, 露出来的部分是正面镜像。
        closedBook.visibility = View.GONE
        navBar.visibility = View.INVISIBLE
        btnClose.visibility = View.GONE
        btnToc.visibility = View.GONE
        if (cover != null) {
            flipping = true
            startFlipOverlay(cover, -90f, coverRadii)
            animateFlip(0f, -1) {
                closedBook.visibility = View.VISIBLE
                openBook.visibility = View.GONE
                pageEdges.forEach { it.visibility = View.GONE }
                endFlipOverlay(true, -1, -1)
            }
        } else {
            closedBook.visibility = View.VISIBLE
            openBook.visibility = View.GONE
            pageEdges.forEach { it.visibility = View.GONE }
        }
    }

    private fun changePage(d: Int) {
        val target = current + d
        if (target < 0 || target >= totalPages() || flipping) return
        beginFlip(target, d)
        animateFlip(1f, d) { endFlipOverlay(true, target, d) }
    }

    private fun goToPage(i: Int, animate: Boolean = true) {
        if (i < 0 || i >= totalPages()) return
        val dir = pageDir; pageDir = 0
        current = i
        renderPage(i)
        updateNav(i)
        pageScroll.scrollTo(0, 0)
        if (!animate) {
            pageContent.animate().cancel()
            pageContent.translationX = 0f
            pageContent.alpha = 1f
            return
        }
        // 翻页微动效: 方向感知轻滑 + 淡入, 克制
        pageContent.animate().cancel()
        pageContent.translationX = dp(12 * dir).toFloat()
        pageContent.alpha = 0f
        pageContent.animate().translationX(0f).alpha(1f).setDuration(180).start()
    }

    private fun renderPage(i: Int) {
        pageHeaderBox.removeAllViews()
        pageBody.removeAllViews()
        summaryHolder.removeAllViews()
        if (pages.isEmpty()) {
            pageHeaderBox.visibility = View.GONE
            summaryHolder.visibility = View.GONE
            pageScroll.visibility = View.VISIBLE
            pageBody.addView(TextView(this).apply {
                text = "还没有可以写的日子，等我们的对话攒出第一页喵。"
                textSize = Ui.FS_BASE
                setTextColor(Ui.SUB)
                setLineSpacing(0f, 1.6f)
            })
            return
        }
        val p = pages[i]
        pageHeaderBox.visibility = View.VISIBLE
        pageHeaderBox.addView(pageHeader(i, p))
        if (p.kind == "diary") {
            summaryHolder.visibility = View.GONE
            pageScroll.visibility = View.VISIBLE
            for (s in p.prose) {
                pageBody.addView(TextView(this).apply {
                    text = s
                    textSize = Ui.FS_BASE
                    setTextColor(Ui.TEXT)
                    setLineSpacing(0f, 1.7f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(16)
                    }
                })
            }
        } else {
            pageScroll.visibility = View.GONE
            summaryHolder.visibility = View.VISIBLE
            summaryHolder.addView(summaryBox(p), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    /** 页头: No.丝带 + 日期/星期/标签/定稿角标 + ⋯菜单 */
    private fun pageHeader(i: Int, p: Pg): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            }
        }
        val f = fmtDate(p.date)
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(0f, 0f, dp(5).toFloat(), dp(5).toFloat(), dp(5).toFloat(), dp(5).toFloat(), 0f, 0f)
                setColor(Ui.PRIMARY)
            }
            setPadding(dp(9), dp(7), dp(9), dp(12))
            addView(TextView(this@DiaryActivity).apply {
                text = "No."
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9f)
                setTextColor(alpha(Color.WHITE, 217))
            })
            addView(TextView(this@DiaryActivity).apply {
                text = String.format("%02d", i + 1)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
        })
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        meta.addView(TextView(this).apply {
            text = f.md
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT)
        })
        val sub = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sub.addView(TextView(this).apply {
            text = "${f.y} · ${f.wd}"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.SUB)
        })
        sub.addView(TextView(this).apply {
            text = if (p.kind == "diary") "日记" else "今日概要"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Ui.FS_CAP)
            setTextColor(Ui.PRIMARY)
            background = GradientDrawable().apply {
                setColor(alpha(Ui.PRIMARY, 38))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        if (p.fin) {
            sub.addView(TextView(this).apply {
                text = "定稿"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
                setTextColor(Ui.PRIMARY)
                background = Ui.roundedBorder(alpha(Ui.PRIMARY, 102), 8, 1, this@DiaryActivity)
                setPadding(dp(6), dp(1), dp(6), dp(1))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            })
        }
        meta.addView(sub)
        row.addView(meta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "⋯"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 17f)
            setTextColor(Ui.SUB)
            setPadding(dp(6), dp(2), dp(2), dp(2))
            isClickable = true
            Ui.press(this)
            setOnClickListener { pageMenu(i) }
        })
        return row
    }

    /** 概要页: 卡片 + 时间线(圆点+竖线) */
    private fun summaryBox(p: Pg): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.INPUT_BG, Ui.R_MD, this@DiaryActivity)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        title.addView(TextView(this).apply {
            text = displayAiName(16) + " 的今日概要"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.PRIMARY)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        title.addView(TextView(this).apply {
            text = "DAY LOG"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
            setTextColor(Ui.SUB)
            letterSpacing = 0.1f
        })
        box.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        })
        val timeline = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (k in p.daylog.indices) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            // 左列: 圆点 + 连接线(最后一条不画线)
            val rail = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            rail.addView(View(this@DiaryActivity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Ui.PRIMARY)
                }
            }, LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                topMargin = dp(5)
            })
            if (k < p.daylog.size - 1) {
                rail.addView(View(this@DiaryActivity).apply {
                    setBackgroundColor(alpha(Ui.PRIMARY, 50))
                }, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    setMargins(0, dp(4), 0, 0)
                })
            }
            item.addView(rail, LinearLayout.LayoutParams(dp(9), ViewGroup.LayoutParams.MATCH_PARENT))
            item.addView(TextView(this).apply {
                text = if (p.daylog[k].t.isBlank()) p.daylog[k].text else "${p.daylog[k].t} ${p.daylog[k].text}"
                textSize = Ui.FS_SM
                setTextColor(Ui.TEXT)
                setLineSpacing(0f, 1.5f)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            })
            timeline.addView(item, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = if (k < p.daylog.size - 1) dp(13) else 0
            })
        }
        val timelineScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        timelineScroll.addView(timeline, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        val timelineFrame = FrameLayout(this)
        timelineFrame.addView(timelineScroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val timelineFade = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Ui.INPUT_BG, Color.TRANSPARENT))
            isClickable = false
            alpha = 0f
        }
        timelineFrame.addView(timelineFade, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, dp(16), Gravity.TOP))
        timelineScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            timelineFade.alpha = (scrollY.toFloat() / dp(16)).coerceIn(0f, 1f)
        }
        box.addView(timelineFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return box
    }

    private fun updateNav(i: Int) {
        val total = totalPages()
        navDate.text = if (pages.isEmpty()) "" else fmtDate(pages[i].date).full
        navDots.removeAllViews()
        // 页点太多放不下: 只显示以当前页为中心的窗口
        val win = 15
        val from = (i - win / 2).coerceAtLeast(0)
        val to = (from + win).coerceAtMost(total)
        for (k in from until to) {
            navDots.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (k == i) Ui.PRIMARY else alpha(Ui.PRIMARY, 76))
                }
            }, LinearLayout.LayoutParams(dp(5), dp(5)).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        btnPrev.isEnabled = i > 0
        btnPrev.alpha = if (i > 0) 1f else 0.25f
        btnNext.isEnabled = i < total - 1
        btnNext.alpha = if (i < total - 1) 1f else 0.25f
    }

    // ===== 目录 =====

    private fun showToc() {
        if (pages.isEmpty()) return
        val (dlg, box) = Ui.dialog(this, "目录", 0.65)
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (i in pages.indices) {
            val p = pages[i]
            val f = fmtDate(p.date)
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(12), dp(10), dp(12))
                isClickable = true
                Ui.press(this)
                setOnClickListener {
                    dlg.dismiss()
                    if (current < 0) openBook()
                    goToPage(i)
                }
                addView(TextView(this@DiaryActivity).apply {
                    text = String.format("%02d", i + 1)
                    textSize = Ui.FS_SM
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.PRIMARY)
                    layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                addView(LinearLayout(this@DiaryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@DiaryActivity).apply {
                        text = p.title.ifEmpty { if (p.kind == "diary") "日记" else "今日概要" }
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
                        setTextColor(Ui.TEXT)
                    })
                    addView(TextView(this@DiaryActivity).apply {
                        text = "${f.md} · ${if (p.kind == "diary") "日记" else "概要"}"
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Ui.FS_CAP)
                        setTextColor(Ui.SUB)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        scroll.addView(list)
        box.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    // ===== ⋯ 菜单与确认(编辑本页属第三批, 本批只有撕页/清空) =====

    private fun coverMenu() {
        val (dlg, box) = Ui.dialog(this, "Nyral 的日记")
        box.addView(menuItem("清空日记", true) {
            dlg.dismiss()
            confirmClearAll()
        })
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    private fun pageMenu(i: Int) {
        val p = pages.getOrNull(i) ?: return
        val f = fmtDate(p.date)
        val (dlg, box) = Ui.dialog(this, "No." + String.format("%02d", i + 1) + " " + f.md)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(menuItem("删除本页", true) {
            dlg.dismiss()
            confirmDelete(i)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(menuItem("编辑本页", false) {
            dlg.dismiss()
            showEditor(i)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
        })
        box.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    private fun menuItem(label: String, danger: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
            gravity = Gravity.CENTER
            setTextColor(if (danger) Ui.DANGER else Ui.TEXT)
            setPadding(dp(10), dp(14), dp(10), dp(14))
            isClickable = true
            Ui.press(this)
            setOnClickListener { onClick() }
        }

    /** 弹窗底部并排按钮行: 取消 + 危险操作各占一半, 中间留 10dp 间距 */
    private fun buttonRow(box: LinearLayout, dlg: Dialog, dangerLabel: String, onDanger: () -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.dialogCancelBtn(this, "取消") { dlg.dismiss() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Ui.dangerBtn(this, dangerLabel, onDanger),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            })
        box.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** 编辑本页: 标题 + 散文正文(空行分段), 概要时间线不动; 保存后定稿, 不再被自动重写 */
    private fun showEditor(i: Int) {
        val p = pages.getOrNull(i) ?: return
        if (p.kind == "daylog") { showDaylogEditor(i, p); return }
        val (dlg, box) = Ui.dialog(this, "编辑 No." + String.format("%02d", i + 1), 0.8)
        val titleInput = EditText(this).apply {
            hint = "标题"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(Ui.TEXT)
            setText(p.title)
            background = Ui.rounded(Ui.INPUT_BG, 12, this@DiaryActivity)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setSingleLine(true)
        }
        box.addView(titleInput)
        val proseInput = EditText(this).apply {
            hint = "正文, 空行分段"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(Ui.TEXT)
            setLineSpacing(0f, 1.5f)
            setText(p.prose.joinToString("\n\n"))
            background = Ui.rounded(Ui.INPUT_BG, 12, this@DiaryActivity)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 6
        }
        box.addView(proseInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        box.addView(Ui.dialogText(this, "保存后这页算定稿, 不会再被自动重写。"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.dialogCancelBtn(this, "取消") { dlg.dismiss() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Ui.primaryBtn(this, "保存") {
            dlg.dismiss()
            val title = titleInput.text.toString().trim()
            val prose = proseInput.text.toString().split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
            val proseJson = JSONArray().apply { prose.forEach { put(it) } }.toString()
            val daylogJson = JSONArray().apply {
                p.daylog.forEach { l -> put(JSONObject().put("t", l.t).put("text", l.text)) }
            }.toString()
            try {
                MemoryDb(this).saveDiaryPageFinal(p.date, title, proseJson, daylogJson)
            } catch (e: Exception) {
                LogStore.e(LogStore.MEM, "日记编辑保存失败 ${p.date}: ${e.message}")
            }
            reloadPages()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
        })
        box.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    /** 概要页编辑: 时间+条目逐行改, ✕ 删行, ＋ 加行 */
    private fun showDaylogEditor(i: Int, p: Pg) {
        val (dlg, box) = Ui.dialog(this, "编辑 No." + String.format("%02d", i + 1), 0.8)
        val titleInput = EditText(this).apply {
            hint = "标题"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(Ui.TEXT)
            setText(p.title)
            background = Ui.rounded(Ui.INPUT_BG, 12, this@DiaryActivity)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setSingleLine(true)
        }
        box.addView(titleInput)
        val rows = ArrayList<Pair<EditText, EditText>>()  // (时间, 条目)
        val rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun addRow(t: String, text: String) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val timeIn = EditText(this).apply {
                hint = "时间"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f)
                setTextColor(Ui.TEXT)
                setText(t)
                background = Ui.rounded(Ui.INPUT_BG, 12, this@DiaryActivity)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setSingleLine(true)
            }
            line.addView(timeIn, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
            val textIn = EditText(this).apply {
                hint = "条目"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTextColor(Ui.TEXT)
                setText(text)
                background = Ui.rounded(Ui.INPUT_BG, 12, this@DiaryActivity)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setSingleLine(true)
            }
            line.addView(textIn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            })
            val del = TextView(this@DiaryActivity).apply {
                setText("✕")
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
                setTextColor(Ui.SUB)
                setPadding(dp(10), dp(8), dp(2), dp(8))
                setOnClickListener {
                    rowsBox.removeView(line)
                    rows.remove(timeIn to textIn)
                }
            }
            line.addView(del)
            rows.add(timeIn to textIn)
            rowsBox.addView(line, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }
        p.daylog.forEach { addRow(it.t, it.text) }
        val scroll = ScrollView(this)
        scroll.addView(rowsBox, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        box.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        box.addView(TextView(this).apply {
            setText("＋ 加一条")
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
            setTextColor(Ui.PRIMARY)
            setPadding(0, dp(8), 0, dp(4))
            setOnClickListener { addRow("", "") }
        })
        box.addView(Ui.dialogText(this, "保存后这页算定稿, 不会再被自动重写。"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.dialogCancelBtn(this, "取消") { dlg.dismiss() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Ui.primaryBtn(this, "保存") {
            dlg.dismiss()
            val title = titleInput.text.toString().trim()
            val daylogJson = JSONArray().apply {
                rows.forEach { (tIn, xIn) ->
                    val t = tIn.text.toString().trim()
                    val x = xIn.text.toString().trim()
                    if (x.isNotEmpty()) put(JSONObject().put("t", t).put("text", x))
                }
            }.toString()
            val proseJson = JSONArray().apply { p.prose.forEach { put(it) } }.toString()
            try {
                MemoryDb(this).saveDiaryPageFinal(p.date, title, proseJson, daylogJson)
            } catch (e: Exception) {
                LogStore.e(LogStore.MEM, "日记编辑保存失败 ${p.date}: ${e.message}")
            }
            reloadPages()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
        })
        box.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    private fun confirmDelete(i: Int) {
        val p = pages.getOrNull(i) ?: return
        val f = fmtDate(p.date)
        val (dlg, box) = Ui.dialog(this, "删除本页")
        box.addView(Ui.dialogText(this, "撕掉 ${f.full.ifEmpty { p.date }} 这一页? 这页不会再长回来, 但它仍记得那天的事。"))
        buttonRow(box, dlg, "删除") {
            dlg.dismiss()
            try {
                MemoryDb(this).deleteDiaryPage(p.date)
            } catch (e: Exception) {
                LogStore.e(LogStore.MEM, "日记删页失败 ${p.date}: ${e.message}")
            }
            reloadPages()
        }
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    private fun confirmClearAll() {
        val (dlg, box) = Ui.dialog(this, "清空日记")
        box.addView(Ui.dialogText(this, "整本日记和底下的记忆将一起被清空, 无法恢复。确定吗?"))
        buttonRow(box, dlg, "全部清空") {
            dlg.dismiss()
            try {
                val db = MemoryDb(this)
                db.clearAll()
                db.clearDiaryTables()
            } catch (e: Exception) {
                LogStore.e(LogStore.MEM, "日记清空失败: ${e.message}")
            }
            closeBook()
            reloadPages()
        }
        Ui.blurBehind(this, dlg)
        dlg.show()
    }

    // ===== 返回键: 书开着先合书, 否则退出 =====

    private fun onBack() {
        if (current >= 0) closeBook() else finish()
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        onBack()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshCoverAvatar()
        refreshCoverTitle()
        reloadPages()
    }

    // ===== 日期格式(与原型 fmtDate 一致) =====

    private class Fmt(val md: String, val full: String, val y: String, val wd: String)

    private fun fmtDate(ymd: String): Fmt {
        if (ymd.length < 10) return Fmt("", "", "", "")
        val parts = ymd.split("-")
        val y = parts[0].toIntOrNull() ?: return Fmt("", "", "", "")
        val m = parts[1].toIntOrNull() ?: return Fmt("", "", "", "")
        val d = parts[2].toIntOrNull() ?: return Fmt("", "", "", "")
        val cal = java.util.Calendar.getInstance().apply {
            clear()
            set(y, m - 1, d)
        }
        val wd = arrayOf("日", "一", "二", "三", "四", "五", "六")[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        return Fmt("${m}月${d}日", "${m}月${d}日 星期$wd", parts[0], "星期$wd")
    }
}
