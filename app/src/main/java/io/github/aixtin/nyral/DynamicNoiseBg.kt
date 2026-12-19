package io.github.aixtin.nyral

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import android.view.Choreographer
import android.view.View
import java.util.Random
import kotlin.math.sin

/**
 * 主界面动态噪声渐变背景: 在静态背景之上叠加低强度流动噪声,
 * 缓慢流动 + 细腻颗粒 + 轻微呼吸感, 亮度与色相与原背景保持一致。
 * - API 33+: AGSL RuntimeShader 逐像素计算噪声渐变;
 * - API < 33: 预生成可无缝平铺的噪声位图, 低频平移 + alpha 呼吸, 不逐帧重算噪声。
 * 性能纪律: 帧率上限 30fps; 未挂载/不可见时暂停 Choreographer 循环。
 */
internal class NoiseGradientView(context: Context) : View(context) {

    private var colA = 0
    private var colB = 0
    private var hasColors = false

    /** 累计动画时间(秒): 暂停恢复不跳变, 单帧增量封顶防长时间卡顿后噪声跳帧 */
    private var animTime = 0f
    private var running = false
    private var lastFrameNs = 0L

    // AGSL 路径(API 33+)
    private var agsl: RuntimeShader? = null
    private val agslPaint = Paint()

    // 位图回退路径(API < 33)
    private var flowShader1: BitmapShader? = null
    private var flowShader2: BitmapShader? = null
    private var grainShader: BitmapShader? = null
    private var flowBmp: Bitmap? = null
    private var grainBmp: Bitmap? = null
    private val basePaint = Paint()
    private val layerPaint = Paint()
    private var baseShader: LinearGradient? = null
    private var baseW = 0
    private var baseH = 0
    private val flowM1 = Matrix()
    private val flowM2 = Matrix()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNs: Long) {
            if (!shouldRun()) {
                running = false
                return
            }
            val delta = frameTimeNs - lastFrameNs
            if (delta >= FRAME_INTERVAL_MS * 1_000_000L) {
                lastFrameNs = frameTimeNs
                animTime += (delta / 1_000_000_000f).coerceAtMost(0.05f)
                invalidate()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** 按当前背景类型更新噪声层: null=自定义壁纸, 隐藏并暂停; 非空=以双色为基底的噪声渐变 */
    internal fun updateBackground(colors: Pair<Int, Int>?) {
        if (colors == null) {
            hasColors = false
            if (visibility != GONE) visibility = GONE
            stopLoop()
            return
        }
        if (visibility != VISIBLE) visibility = VISIBLE
        if (!hasColors || colors.first != colA || colors.second != colB) {
            colA = colors.first
            colB = colors.second
            hasColors = true
            baseShader = null
            if (Build.VERSION.SDK_INT >= 33) agsl = null else buildFallbackBitmaps()
        }
        startLoop()
    }

    override fun onDraw(canvas: Canvas) {
        if (!hasColors) return
        if (Build.VERSION.SDK_INT >= 33) drawAgsl(canvas) else drawFallback(canvas)
    }

    private fun shouldRun(): Boolean =
        hasColors && isAttachedToWindow && windowVisibility == VISIBLE && isShown

    private fun startLoop() {
        if (running || !shouldRun()) return
        running = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopLoop() {
        if (running) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            running = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        startLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        startLoop()
    }

    // ===== AGSL 路径 =====

    // 调用方 onDraw 已按 SDK_INT >= 33 分派, 注解把这个事实告诉 lint
    @RequiresApi(33)
    private fun drawAgsl(canvas: Canvas) {
        val sh = agsl ?: RuntimeShader(NOISE_AGSL).also { agsl = it }
        sh.setFloatUniform("uRes", width.toFloat(), height.toFloat())
        sh.setFloatUniform("uTime", animTime)
        sh.setFloatUniform("uColA", ch(colA, 16), ch(colA, 8), ch(colA, 0))
        sh.setFloatUniform("uColB", ch(colB, 16), ch(colB, 8), ch(colB, 0))
        sh.setFloatUniform("uAmp", NOISE_AMP)
        agslPaint.shader = sh
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), agslPaint)
    }

    // ===== 位图回退路径 =====

    private fun drawFallback(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // 底层: 与静态背景一致的 TL_BR 线性渐变(纯色底时两色相近, 观感即纯色)
        if (baseShader == null || baseW != width || baseH != height) {
            baseW = width
            baseH = height
            baseShader = LinearGradient(0f, 0f, w, h, colA, colB, Shader.TileMode.CLAMP)
        }
        basePaint.shader = baseShader
        canvas.drawRect(0f, 0f, w, h, basePaint)
        val t = animTime
        // 流动层1: 低频平移 + 呼吸 alpha(周期约 11s)
        val s1 = flowShader1 ?: return
        flowM1.setScale(FLOW_SCALE, FLOW_SCALE)
        flowM1.postTranslate(t * 5f, t * 3.2f)
        s1.setLocalMatrix(flowM1)
        layerPaint.shader = s1
        layerPaint.alpha = (92 + 20 * sin(t * 0.57f)).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, layerPaint)
        // 流动层2: 反向不同速, 视差流动(周期约 13s)
        val s2 = flowShader2 ?: return
        flowM2.setScale(FLOW_SCALE * 1.5f, FLOW_SCALE * 1.5f)
        flowM2.postTranslate(-t * 3.4f, t * 4.1f)
        s2.setLocalMatrix(flowM2)
        layerPaint.shader = s2
        layerPaint.alpha = (72 + 18 * sin(t * 0.48f + 1.7f)).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, layerPaint)
        // 颗粒层: 静态细颗粒(1px 级), 不逐帧重算
        val s3 = grainShader ?: return
        layerPaint.shader = s3
        layerPaint.alpha = GRAIN_ALPHA
        canvas.drawRect(0f, 0f, w, h, layerPaint)
        layerPaint.shader = null
    }

    /** 生成可无缝平铺的噪声位图(网格取模环绕保证平铺无接缝) + 1px 细颗粒位图 */
    private fun buildFallbackBitmaps() {
        val oldFlow = flowBmp
        val oldGrain = grainBmp
        val s = 256
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val n1 = 6
        val n2 = 12
        val rnd = Random(20261218L)
        val g1 = FloatArray(n1 * n1) { rnd.nextFloat() }
        val g2 = FloatArray(n2 * n2) { rnd.nextFloat() }
        val px = IntArray(s * s)
        for (y in 0 until s) {
            for (x in 0 until s) {
                val v = tileNoise(x / s.toFloat() * n1, y / s.toFloat() * n1, g1, n1) * 0.62f +
                    tileNoise(x / s.toFloat() * n2, y / s.toFloat() * n2, g2, n2) * 0.38f
                px[y * s + x] = lerpColor(colA, colB, v.coerceIn(0f, 1f))
            }
        }
        bmp.setPixels(px, 0, s, 0, 0, s, s)
        val gs = 128
        val grain = Bitmap.createBitmap(gs, gs, Bitmap.Config.ARGB_8888)
        val gp = IntArray(gs * gs)
        for (i in gp.indices) gp[i] = lerpColor(colA, colB, rnd.nextFloat())
        grain.setPixels(gp, 0, gs, 0, 0, gs, gs)
        flowBmp = bmp
        grainBmp = grain
        flowShader1 = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        flowShader2 = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        grainShader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        oldFlow?.recycle()
        oldGrain?.recycle()
    }

    /** 周期性值噪声: 网格索引取模环绕, 位图左右/上下平铺无缝 */
    private fun tileNoise(x: Float, y: Float, grid: FloatArray, n: Int): Float {
        val xi = x.toInt()
        val yi = y.toInt()
        val xf = x - xi
        val yf = y - yi
        val u = xf * xf * (3f - 2f * xf)
        val v = yf * yf * (3f - 2f * yf)
        fun at(i: Int, j: Int): Float = grid[(j % n) * n + (i % n)]
        val a = at(xi, yi)
        val b = at(xi + 1, yi)
        val c = at(xi, yi + 1)
        val d = at(xi + 1, yi + 1)
        return (a * (1f - u) + b * u) * (1f - v) + (c * (1f - u) + d * u) * v
    }

    private fun ch(c: Int, shift: Int): Float = (c shr shift and 0xFF) / 255f

    private fun lerpColor(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    companion object {
        private const val FRAME_INTERVAL_MS = 33L   // 30fps 上限
        private const val NOISE_AMP = 0.42f         // 噪声对渐变混合的扰动幅度
        private const val FLOW_SCALE = 2.6f         // 回退路径噪声位图放大倍数(决定噪声频率)
        private const val GRAIN_ALPHA = 24           // 回退路径颗粒层透明度(0-255)

        private val NOISE_AGSL = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float3 uColA;
            uniform float3 uColB;
            uniform float uAmp;

            float hash(float2 p) {
                float3 p3 = fract(float3(p.x, p.y, p.x) * 0.1031);
                p3 += dot(p3, float3(p3.y, p3.z, p3.x) + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }
            float vnoise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float2 u = f * f * (3.0 - 2.0 * f);
                float a = hash(i);
                float b = hash(i + float2(1.0, 0.0));
                float c = hash(i + float2(0.0, 1.0));
                float d = hash(i + float2(1.0, 1.0));
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }
            float fbm(float2 p) {
                return 0.6 * vnoise(p) + 0.3 * vnoise(p * 2.1 + 19.7) + 0.1 * vnoise(p * 4.3 + 47.2);
            }
            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / uRes;
                float t = uTime;
                float n = fbm(uv * float2(2.6, 2.2) + float2(t * 0.04, t * 0.028));
                float m = clamp(uv.x * 0.55 + uv.y * 0.45 + (n - 0.5) * uAmp, 0.0, 1.0);
                float3 col = mix(uColA, uColB, m);
                float g = (hash(fragCoord + float2(fract(t * 0.011) * 61.7, 0.0)) - 0.5) * 0.045;
                return half4(clamp(col + g, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        /** 纯色底的噪声渐变第二色: 原色微暗一档, 色相不变 */
        internal fun subtleDarker(c: Int): Int {
            fun d(v: Int) = (v * 0.90f).toInt().coerceIn(0, 255)
            return Color.rgb(d(Color.red(c)), d(Color.green(c)), d(Color.blue(c)))
        }
    }
}
