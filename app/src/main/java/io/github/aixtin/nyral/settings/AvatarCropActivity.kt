package io.github.aixtin.nyral.settings


import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.applyZoom
import io.github.aixtin.nyral.app.clampCropRectToImage
import io.github.aixtin.nyral.app.clampImageCover
import io.github.aixtin.nyral.app.cropBitmap
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.drawGrid
import io.github.aixtin.nyral.app.drawOutsideMask
import io.github.aixtin.nyral.app.hitHandle
import io.github.aixtin.nyral.app.initTransform
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.primaryBtn
import io.github.aixtin.nyral.app.resizeCrop
import io.github.aixtin.nyral.debug.handle
import io.github.aixtin.nyral.files.BitmapLoader
import io.github.aixtin.nyral.R

/**
 * 头像 1:1 自由裁剪页
 * - 由设置页选图后启动，展示原图 + 1:1 正方形裁剪框
 * - 图片支持双指缩放 / 单指拖动
 * - 裁剪框支持整体拖动、四角与四边缩放（始终保持 1:1）
 * - 框外区域半透明暗化，确认后输出裁剪结果临时文件返回给设置页
 *
 * Intent 参数：
 * - EXTRA_URI   相册返回的图片 Uri
 * - EXTRA_IS_AI true=裁剪 AI 头像 false=裁剪使用者头像
 *
 * 返回：
 * - RESULT_OK + EXTRA_RESULT_PATH = 裁剪后 1:1 正方形 PNG 临时文件绝对路径
 */
class AvatarCropActivity : Activity() {

    companion object {
        const val EXTRA_URI = "crop_uri"
        const val EXTRA_IS_AI = "crop_is_ai"
        const val EXTRA_RESULT_PATH = "crop_result_path"
        const val REQ_CROP = 3100
    }

    private lateinit var cropView: CropImageView
    private var isAi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent?.getParcelableExtra(EXTRA_URI)
            }
        }.getOrNull() ?: intent?.getStringExtra(EXTRA_URI)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri == null) { finish(); return }
        isAi = intent?.getBooleanExtra(EXTRA_IS_AI, false) ?: false

        window.statusBarColor = Color.parseColor("#141414")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        val root = Ui.pageRoot(this)
        root.setBackgroundColor(Color.parseColor("#141414"))

        // 顶部深色标题栏
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.parseColor("#141414"))
            addView(ImageView(this@AvatarCropActivity).apply {
                setImageResource(R.drawable.lucide_arrow_left)
                setColorFilter(Color.WHITE)
                setPadding(dp(12), 0, dp(14), 0)
                setOnClickListener { finish() }
            })
            addView(TextView(this@AvatarCropActivity).apply {
                text = if (isAi) getString(R.string.crop_title_ai) else getString(R.string.crop_title)
                textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@AvatarCropActivity).apply {
                text = getString(R.string.crop_hint)
                textSize = 12f
                setTextColor(0xFFAAAAAA.toInt())
            })
        })

        // 中部裁剪区
        cropView = CropImageView(this)
        root.addView(cropView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部操作区
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(14), dp(24), dp(18))
            setBackgroundColor(Color.parseColor("#141414"))
        }
        bottom.addView(Ui.dialogCancelBtn(this, getString(R.string.dialog_cancel)) { finish() })
        val confirmBtn = Ui.primaryBtn(this, getString(R.string.crop_done)) { doCrop() }
        bottom.addView(confirmBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(24) })
        root.addView(bottom)

        setContentView(root)

        loadBitmap(uri)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 采样解码原图，限制最长边 <= 2048 防 OOM；一次读入字节后离线解码，规避跨 Activity Uri 授权/二次打开流失败 */
    private fun loadBitmap(uri: Uri) {
        try {
            val bytes: ByteArray? = when (uri.scheme) {
                "file" -> runCatching { uri.path?.let { java.io.File(it).readBytes() } }.getOrNull()
                else -> contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes == null || bytes.isEmpty()) {
                Toast.makeText(this, getString(R.string.cb_err_read), Toast.LENGTH_SHORT).show()
                finish(); return
            }
            val bmp = BitmapLoader.decodeSampledBytes(bytes, 2048)
            if (bmp == null) {
                Toast.makeText(this, getString(R.string.cb_err_read), Toast.LENGTH_SHORT).show()
                finish(); return
            }
            cropView.setBitmap(bmp)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.crop_err_decode, e.message), Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /** 从裁剪框输出 1:1 正方形并写临时文件返回（压缩挪到后台线程，避免主线程阻塞 ANR） */
    private fun doCrop() {
        val out = cropView.cropBitmap() ?: run {
            Toast.makeText(this, getString(R.string.crop_err_fail), Toast.LENGTH_SHORT).show(); return
        }
        Thread {
            try {
                val tmp = File(cacheDir, "avatar_crop_${System.currentTimeMillis()}.png")
                FileOutputStream(tmp).use { fos ->
                    out.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                runOnUiThread {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT_PATH, tmp.absolutePath))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.crop_err_save, e.message), Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (!out.isRecycled) out.recycle()
            }
        }.start()
    }
}

/**
 * 1:1 自由裁剪 View
 * - 图片 fitCenter 到视图内，支持双指缩放、单指拖动
 * - 裁剪框保持正方形：可整体拖动、拖动四角/四边缩放
 * - 绘制：图片 → 框外暗化遮罩 → 白色框线 + 手柄
 */
class CropImageView(context: Context) : View(context) {

    internal var src: Bitmap? = null

    // 图片变换：src 坐标 -> view 坐标
    internal val matrix = Matrix()
    // 裁剪框（view 坐标，1:1 正方形）
    internal val cropRect = RectF()

    internal val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
    }
    internal val maskPaint = Paint().apply {
        color = Color.parseColor("#99000000")
    }
    internal val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(2f)
        color = Color.WHITE
    }
    internal val gridPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(1f)
        color = Color.parseColor("#66FFFFFF")
    }
    internal val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    // 手势状态
    internal var mode = MODE_NONE
    internal var lastX = 0f
    internal var lastY = 0f
    internal var downPointerDist = 0f
    internal var downRect = RectF()
    internal var activeHandle = -1
    internal var downMatrix = Matrix()
    internal var downFocusX = 0f
    internal var downFocusY = 0f
    internal var downScale = 1f

    companion object {
        internal const val MODE_NONE = 0
        internal const val MODE_DRAG_IMAGE = 1
        internal const val MODE_DRAG_CROP = 2
        internal const val MODE_RESIZE_CROP = 3
        internal const val MODE_PINCH = 4

        internal const val HANDLE_NONE = -1
        internal const val HANDLE_LT = 0
        internal const val HANDLE_RT = 1
        internal const val HANDLE_RB = 2
        internal const val HANDLE_LB = 3
        internal const val HANDLE_T = 4
        internal const val HANDLE_R = 5
        internal const val HANDLE_B = 6
        internal const val HANDLE_L = 7
    }

    fun setBitmap(bmp: Bitmap) {
        src = bmp
        if (width > 0 && height > 0) initTransform()
        else requestLayout()
        invalidate()
    }

    internal fun dpf(v: Float): Float = v * resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        initTransform()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = src ?: return

        // 底图
        canvas.drawColor(Color.parseColor("#141414"))
        canvas.drawBitmap(bmp, matrix, paint)

        // 框外暗化遮罩（裁剪框外四个矩形区域）
        drawOutsideMask(canvas, width.toFloat(), height.toFloat())

        // 九宫格线
        drawGrid(canvas, cropRect)

        // 裁剪框边框
        canvas.drawRect(cropRect, framePaint)

        // 四角手柄（小方块）
        val hs = dpf(6f)
        val corners = arrayOf(
            floatArrayOf(cropRect.left, cropRect.top),
            floatArrayOf(cropRect.right, cropRect.top),
            floatArrayOf(cropRect.right, cropRect.bottom),
            floatArrayOf(cropRect.left, cropRect.bottom)
        )
        for ((x, y) in corners) {
            canvas.drawRect(RectF(x - hs, y - hs, x + hs, y + hs), handlePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = src ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = MODE_NONE
                lastX = event.x
                lastY = event.y
                downRect.set(cropRect)
                downMatrix.set(matrix)

                val handle = hitHandle(event.x, event.y)
                if (handle != HANDLE_NONE) {
                    mode = MODE_RESIZE_CROP
                    activeHandle = handle
                } else if (cropRect.contains(event.x, event.y)) {
                    mode = MODE_DRAG_CROP
                } else {
                    mode = MODE_DRAG_IMAGE
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    mode = MODE_PINCH
                    val d = dist(event)
                    downPointerDist = if (d > 1f) d else 1f
                    downRect.set(cropRect)
                    downMatrix.set(matrix)
                    downScale = currentScale()
                    downFocusX = (event.getX(0) + event.getX(1)) / 2f
                    downFocusY = (event.getY(0) + event.getY(1)) / 2f
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (mode) {
                    MODE_DRAG_IMAGE -> {
                        matrix.postTranslate(event.x - lastX, event.y - lastY)
                        lastX = event.x
                        lastY = event.y
                        clampImageCover()
                        invalidate()
                    }
                    MODE_DRAG_CROP -> {
                        // 无条件钳制：即使裁剪框大于图片显示区域，也由 clampCropRectToImage 收缩回图片内
                        cropRect.offset(event.x - lastX, event.y - lastY)
                        clampCropRectToImage()
                        lastX = event.x
                        lastY = event.y
                        invalidate()
                    }
                    MODE_RESIZE_CROP -> resizeCrop(event.x, event.y)
                    MODE_PINCH -> {
                        if (event.pointerCount == 2) {
                            val d = dist(event)
                            val scale = downScale * (d / downPointerDist)
                            // 限制缩放范围
                            val clamped = scale.coerceIn(0.4f, 8f)
                            applyZoom(downFocusX, downFocusY, clamped, downMatrix, downRect)
                            invalidate()
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 双指结束回落到单指拖动模式；完全抬起后复位
                if (mode == MODE_PINCH && event.pointerCount >= 2) {
                    // 还有一根手指在屏幕上
                    mode = MODE_DRAG_IMAGE
                    lastX = event.x
                    lastY = event.y
                } else {
                    mode = MODE_NONE
                }
                activeHandle = HANDLE_NONE
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun currentScale(): Float {
        val v = FloatArray(9)
        matrix.getValues(v)
        return v[Matrix.MSCALE_X]
    }

    private fun dist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    internal fun abs(v: Float) = if (v < 0) -v else v
}