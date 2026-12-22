package io.github.aixtin.nyral

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.View
import android.view.ViewGroup
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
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
    private lateinit var slideLayer: FrameLayout
    private lateinit var coverLayer: FrameLayout
    // 覆盖式翻页在飞状态; null = 没在翻
    private class Slide(val dir: Int, val from: Int, val target: Int,
                        val under: ImageView, val top: ImageView,
                        val shade: View, val edge: View) {
        var progress = 0f
        var willCommit = false
    }
    private var slide: Slide? = null
    private var slideAnim: ValueAnimator? = null
    private var coverAnim: ValueAnimator? = null
    private var tracking = false
    private var boundaryDrag = false
    // 相邻页快照缓存(只留前后两页): 起手那一帧不用现渲染邻页
    private val pageSnapshots = HashMap<Int, Bitmap>()
    private var precacheToken = 0
    private val pageRadii by lazy { floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat()) }
    private lateinit var navBar: LinearLayout
    private lateinit var btnClose: TextView
    private lateinit var btnToc: TextView
    private lateinit var navDate: TextView
    private lateinit var navDots: LinearLayout
    private lateinit var btnPrev: TextView
    private lateinit var btnNext: TextView
    private lateinit var backfillBar: LinearLayout
    private lateinit var backfillText: TextView
    private lateinit var backfillToggle: TextView

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun alpha(c: Int, a: Int): Int = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private var backCallback: OnBackInvokedCallback? = null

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
        BackgroundBackfill.init(this)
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
        val stage = FrameLayout(this).apply {
            // 必须关: stage 默认会把 slot 整个裁回 slot 的方框里, 书的投影和
            // 页边厚度探出去的部分全被切掉, 只剩圆角外侧那一小块暗色直角
            clipChildren = false
            clipToPadding = false
        }
        val slot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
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

        // ---- 补写脚注: 欠账多时才出现的一行小字 + 暂停开关 ----
        // 不弹窗、不进书里: 书是用来读的, 后台在烧谁的钥匙这种事放在书外脚注就够了。
        // 一轮能清完的欠账不出这行, 暂停了则一直留着, 不然使用者找不到继续的入口。
        backfillBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(2), dp(24), dp(2))
            visibility = View.GONE
        }
        backfillText = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.SUB)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        backfillBar.addView(backfillText, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        backfillToggle = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Ui.PRIMARY)
            setPadding(dp(12), dp(6), dp(4), dp(6))
            isClickable = true
            Ui.press(this)
            setOnClickListener {
                BackgroundBackfill.setPaused(!BackgroundBackfill.isPaused())
                refreshBackfillHint()
            }
        }
        backfillBar.addView(backfillToggle)
        main.addView(backfillBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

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
        openBook = BookFrame().apply {
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(),
                    dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat())
                setColor(Ui.SURFACE)
                setStroke(dp(1), alpha(Ui.PRIMARY, 50))
            }
            visibility = View.GONE
            elevation = dp(10).toFloat()
            // 覆盖翻页的页面滑出书框的部分必须裁掉, 圆角也跟着裁。
            // 不能靠背景 GradientDrawable 的 outline: 它用的是四角不同的
            // cornerRadii, 系统给的 outline 是个方矩形, 静止时背景本身有圆角
            // 看不出来, 一滑动快照和压暗层就把四角填方了。这里自己给路径。
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val path = Path()
                    path.addRoundRect(
                        RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                        pageRadii, Path.Direction.CW)
                    outline.setPath(path)
                }
            }
            clipToOutline = true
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
        slideLayer = FrameLayout(this).apply { visibility = View.GONE }
        openBook.addView(slideLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        slot.addView(openBook, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 封面滑动层在书槽一级(底下是真内页), 按书框圆角裁:
        // 封面滑出书框的部分切掉, 跟内页覆盖翻页同一套几何
        coverLayer = CoverLayer().apply {
            visibility = View.GONE
            // 真凶是 elevation: openBook 有 10dp 投影高度, 这层没高度,
            // 封面整个被压在内页底下, 只在书外探个头(录屏抽帧实锤)。
            // 高度给到内页之上。但带 elevation 的层 clipChildren 不生效,
            // 封面会滑出书框外(录屏实锤), 所以 CoverLayer 在绘制时
            // 用书框圆角路径硬裁一遍。
            elevation = dp(12).toFloat()
            clipChildren = true
        }
        slot.addView(coverLayer, FrameLayout.LayoutParams(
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
        pageSnapshots.clear()
        precacheToken++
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
        refreshBackfillHint()
    }

    /** 脚注那行字: 欠账超过一轮的量才出, 暂停状态一直出(继续的入口不能藏没了) */
    private fun refreshBackfillHint() {
        if (!::backfillBar.isInitialized) return
        val paused = BackgroundBackfill.isPaused()
        val backlog = DiaryWriter.backlogDays(this)
        if (!BackgroundBackfill.shouldShowHint(backlog, paused)) {
            backfillBar.visibility = View.GONE
            return
        }
        backfillText.text = when {
            paused && backlog > 0 -> getString(R.string.diary_backfill_paused, backlog)
            paused -> getString(R.string.diary_backfill_paused_none)
            else -> getString(
                R.string.diary_backfill_hint, backlog, BackgroundBackfill.DIARY_PER_ROUND
            )
        }
        backfillToggle.text = getString(
            if (paused) R.string.diary_backfill_resume else R.string.diary_backfill_pause
        )
        backfillBar.visibility = View.VISIBLE
    }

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

    /** 封面滑动层: 绘制时按书框圆角硬裁, elevation 也逃不出去 */
    private inner class CoverLayer : FrameLayout(this@DiaryActivity) {
        private val clipPath = Path()
        override fun dispatchDraw(canvas: Canvas) {
            clipPath.reset()
            clipPath.addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()),
                pageRadii, Path.Direction.CW)
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
        }
    }

    /** 书框: 横向手势归翻页, 纵向放行给正文滚动 */
    private inner class BookFrame : FrameLayout(this@DiaryActivity) {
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
                    if (slideAnim != null) settleSlideNow()
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(ev)
                    if (tracking) return true
                    if (decided || current < 0 || coverAnim != null) return false
                    val dx = ev.x - downX; val dy = ev.y - downY
                    if (kotlin.math.abs(dx) > touchSlop &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f) {
                        decided = true
                        tracking = true
                        beginDrag(if (dx < 0) 1 else -1)
                        updateDrag(dx)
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
            if (!tracking) return super.onTouchEvent(ev)
            tracker?.addMovement(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> updateDrag(ev.x - downX)
                MotionEvent.ACTION_UP -> {
                    tracking = false
                    val t = tracker
                    t?.computeCurrentVelocity(1000)
                    endDrag(t?.xVelocity ?: 0f)
                    tracker?.recycle(); tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    tracking = false
                    endDrag(0f, cancelled = true)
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
    private inner class SlideEdgeShadow : View(this@DiaryActivity) {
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
                intArrayOf(Color.TRANSPARENT, alpha(Color.BLACK, 7), alpha(Color.BLACK, 34)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            // 纵向: 顶底各 14dp 淡出, 影子到纸角附近就散没了
            val f = (dp(14).toFloat() / h).coerceAtMost(0.25f)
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

    private fun captureView(v: View, fill: Int): Bitmap? {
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

    private fun roundCorners(bmp: Bitmap, radii: FloatArray): Bitmap {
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
    private fun slideSheet(bmp: Bitmap): Bitmap {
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

    private fun forceLayoutNow() {
        val w = openBook.width; val h = openBook.height
        if (w <= 0 || h <= 0) return
        openBook.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        openBook.layout(openBook.left, openBook.top, openBook.right, openBook.bottom)
    }

    private fun timelineScrollView(): ScrollView? {
        fun walk(v: View): ScrollView? {
            if (v is ScrollView) return v
            if (v is ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k))?.let { return it }
            return null
        }
        return walk(summaryHolder)
    }

    /** 当前页实况快照(带真实滚动位置) */
    private fun liveSnapshot(): Bitmap? =
        captureView(openBook, Ui.SURFACE)?.let { roundCorners(it, pageRadii) }

    /**
     * 某一页在顶部的快照。没缓存就同步换渲染截一张再换回来——全程在一个帧里
     * 做完, 屏幕上不会闪。换回来时把正文/时间线滚动位置原样恢复。
     */
    private fun snapshotPage(i: Int): Bitmap? {
        if (i < 0 || i >= totalPages()) return null
        pageSnapshots[i]?.let { if (it.width == openBook.width && it.height == openBook.height) return it }
        if (i == current) return liveSnapshot()
        val keep = current
        val bodyY = pageScroll.scrollY
        val timeY = timelineScrollView()?.scrollY ?: 0
        renderPage(i)
        pageScroll.scrollTo(0, 0)
        forceLayoutNow()
        val bmp = liveSnapshot()
        if (keep >= 0) {
            renderPage(keep)
            forceLayoutNow()
            pageScroll.scrollTo(0, bodyY)
            timelineScrollView()?.scrollTo(0, timeY)
        }
        if (bmp != null) {
            pageSnapshots[i] = bmp
            // 只留当前页的邻居, 一张全屏位图好几 MB, 别攒一本
            pageSnapshots.keys.retainAll(setOf(current - 1, current + 1, i))
        }
        return bmp
    }

    /** 落定后闲时把前后页拍好, 起手那一帧只截当前页 */
    private fun precacheNeighbors() {
        val token = ++precacheToken
        val page = current
        openBook.postDelayed({
            if (token != precacheToken || current != page || slide != null ||
                tracking || coverAnim != null || openBook.visibility != View.VISIBLE) return@postDelayed
            snapshotPage(page + 1)
            openBook.post({
                if (token == precacheToken && current == page && slide == null && !tracking)
                    snapshotPage(page - 1)
            })
        }, 140L)
    }

    // ---- 覆盖翻页本体 ----

    private fun beginSlide(dir: Int): Boolean {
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
        // 压暗层带书页圆角; 接缝软影单独画, 理由见 SlideEdgeShadow
        val shade = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadii = pageRadii
                setColor(Color.BLACK)
            }
            alpha = 0f
        }
        val edge = SlideEdgeShadow()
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
        slide = Slide(dir, current, target, under, top, shade, edge)
        applySlide(0f)
        return true
    }

    /** p: 0 = 还在原页, 1 = 翻完 */
    private fun applySlide(p: Float) {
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

    private fun animateSlide(commit: Boolean) {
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

    private fun finishSlide(commit: Boolean) {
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
    private fun settleSlideNow() {
        val s = slide ?: return
        slideAnim?.cancel()
        slideAnim = null
        finishSlide(s.willCommit)
    }

    // ---- 手势 ----

    private fun beginDrag(dir: Int) {
        boundaryDrag = !beginSlide(dir)
    }

    private fun updateDrag(dx: Float) {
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

    private fun endDrag(velocityX: Float, cancelled: Boolean = false) {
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

    // ---- 开合书与跳转 ----

    /** 封面自身的圆角(左书脊 6dp, 右 10dp), 垫底时别拿内页半径切它 */
    private val coverRadii by lazy { floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(6).toFloat(), dp(6).toFloat()) }

    /** 按已知尺寸强制排一遍没参与过布局的视图, 好同步截图 */
    private fun forceLayout(v: View, ref: View) {
        if (ref.width <= 0 || ref.height <= 0) return
        v.measure(
            View.MeasureSpec.makeMeasureSpec(ref.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(ref.height, View.MeasureSpec.EXACTLY))
        v.layout(ref.left, ref.top, ref.right, ref.bottom)
    }

    private fun openBook() {
        if (coverAnim != null || current >= 0) return
        val cover = captureView(closedBook, Ui.BG)?.let { roundCorners(it, coverRadii) }
        pageEdges.forEach { it.visibility = View.VISIBLE }
        closedBook.visibility = View.GONE
        openBook.visibility = View.VISIBLE
        navBar.visibility = View.VISIBLE
        btnClose.visibility = View.VISIBLE
        btnToc.visibility = View.VISIBLE
        goToPage(0)
        // 刚进日记页时 openBook 从没参与过布局(GONE), width 还是 0。
        // 旧代码直接拿这个 0 当滑行距离, 封面原地不动等动画播完才消失,
        // 看着就是"卡一下直接跳内页"。同一次 Activity 里开过书再合上,
        // 宽度留着, 所以只在重新进入时犯。这里按封面尺寸强制排版,
        // 内页快照和滑行距离都拿到真值。
        if (openBook.width <= 0) forceLayout(openBook, closedBook) else forceLayoutNow()
        val page = liveSnapshot()
        if (cover != null && page != null) animateCover(cover, page, opening = true) {}
    }

    private fun closeBook() {
        if (coverAnim != null) return
        // 翻页中途返回: 先按已定方向落定并清层, 合书滑走的才是干净的内页
        if (slide != null) settleSlideNow()
        tracking = false; boundaryDrag = false
        pageContent.translationX = 0f
        if (current < 0) return
        val page = liveSnapshot()
        current = -1
        // 封面一直 GONE 没参与排版, 按 openBook 尺寸强制排一遍再截
        closedBook.visibility = View.VISIBLE
        forceLayout(closedBook, openBook)
        val cover = captureView(closedBook, Ui.BG)?.let { roundCorners(it, coverRadii) }
        // 动画期间封面快照垫底, 内页整张向右滑走露出它, 落定才换真封面
        closedBook.visibility = View.GONE
        navBar.visibility = View.INVISIBLE
        btnClose.visibility = View.GONE
        btnToc.visibility = View.GONE
        fun done() {
            closedBook.visibility = View.VISIBLE
            openBook.visibility = View.GONE
            pageEdges.forEach { it.visibility = View.GONE }
        }
        if (cover != null && page != null) animateCover(cover, page, opening = false) { done() } else done()
    }

    /**
     * 封面跟内页同一套覆盖滑动, 方向也对齐(2026-12-19 真机纠正)。
     *
     * 整本书只有一种方向语言, 跟 applySlide 一模一样:
     * 往后走, 新内容整张从右侧滑进来盖住旧的; 往前退, 当前内容整张
     * 向右滑走露出底下的。所以打开书等于向后翻一页——封面垫底,
     * 内页从右侧滑进来; 合上等于往前翻——封面还是垫底, 内页向右
     * 滑走。移动的永远是内页那张纸, 封面只做底页的视差和压暗。
     * 旧版让封面自己滑, 打开像往前翻、合上像往后翻, 跟内页正好拧着。
     */
    private fun animateCover(cover: Bitmap, page: Bitmap, opening: Boolean, onEnd: () -> Unit) {
        coverAnim?.cancel()
        coverLayer.removeAllViews()
        fun img(b: Bitmap) = ImageView(this).apply {
            setImageBitmap(b)
            scaleType = ImageView.ScaleType.FIT_XY
        }
        val under = img(cover)
        val shade = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadii = coverRadii
                setColor(Color.BLACK)
            }
            alpha = 0f
        }
        val edge = SlideEdgeShadow()
        val top = img(slideSheet(page))
        val full = { FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT) }
        coverLayer.addView(under, full())
        coverLayer.addView(shade, full())
        coverLayer.addView(edge, FrameLayout.LayoutParams(
            dp(8), FrameLayout.LayoutParams.MATCH_PARENT))
        coverLayer.addView(top, full())
        coverLayer.visibility = View.VISIBLE
        // 滑行距离拿快照的真实宽度, 不读可能还没布局的视图
        val w = page.width.toFloat()
        fun apply(p: Float) {
            // p: 0 = 封面盖满(合着), 1 = 内页盖满(开着); 公式照抄 applySlide
            if (opening) {
                top.translationX = w * (1f - p)
                under.translationX = -w * 0.07f * p
                shade.alpha = 0.10f * p
            } else {
                // 合上时 p 从 0 走到 1 表示退完, 对应 applySlide 的 dir=-1
                top.translationX = w * p
                under.translationX = -w * 0.07f * (1f - p)
                shade.alpha = 0.10f * (1f - p)
            }
            shade.translationX = under.translationX
            edge.translationX = top.translationX - dp(8)
            edge.alpha = if (top.translationX <= 0f || top.translationX >= w) 0f else 1f
        }
        apply(0f)
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = UiMotion.DURATION_PAGE_SLIDE
            interpolator = UiMotion.easeOut()
            addUpdateListener { apply(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    coverAnim = null
                    coverLayer.removeAllViews()
                    coverLayer.visibility = View.GONE
                    if (!cancelled || !opening) onEnd()
                    if (opening && current >= 0) precacheNeighbors()
                }
            })
        }
        coverAnim = a
        a.start()
    }

    private fun changePage(d: Int) {
        if (coverAnim != null || current < 0) return
        // 连点不锁死: 在飞的那页先落定, 再翻下一页
        if (slide != null) settleSlideNow()
        if (beginSlide(d)) animateSlide(true)
    }

    /** 直接跳转(目录/回到最新/数据刷新): 不演翻页, 瞬间到位 */
    private fun goToPage(i: Int) {
        if (i < 0 || i >= totalPages()) return
        if (slide != null) {
            slideAnim?.cancel(); slideAnim = null
            slide = null
            slideLayer.removeAllViews()
            slideLayer.visibility = View.GONE
        }
        current = i
        pageContent.visibility = View.VISIBLE
        pageContent.translationX = 0f
        pageContent.alpha = 1f
        renderPage(i)
        pageScroll.scrollTo(0, 0)
        updateNav(i)
        precacheNeighbors()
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
        box.addView(Ui.dialogText(this, "概要时间线暂不在这里改; 保存后这页算定稿, 不会再被自动重写。"))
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
