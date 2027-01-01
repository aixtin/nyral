package io.github.aixtin.nyral

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.rounded
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.memory.BackgroundBackfill
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.fmtDate
import io.github.aixtin.nyral.settings.AvatarConfig
import io.github.aixtin.nyral.settings.PersonaConfig

/**
 * 记忆日记页 — 原生阅读视图(第一批)。
 * 封面点开 → 页头(No.丝带+日期+标签+定稿角标+⋯菜单) → 正文(散文/概要时间线) →
 * 底部翻页(页点/回到最新) + 目录跳章。编辑器与翻页动画属第二三批。
 * 数据层 MemoryDbDiary 不动; 撕页/清空沿用原语义(撕页不删记忆, 清空连记忆一起清)。
 * 视觉走 Ui 令牌(Discord 风格, 随主题), 结构照 diary.html 原型。
 */
class DiaryActivity : Activity() {

    internal val pages = ArrayList<DiaryPg>()
    internal var since = ""
    internal var current = -1   // -1 = 合书(封面)

    internal lateinit var closedBook: FrameLayout
    internal val pageEdges = mutableListOf<View>()
    internal lateinit var coverSince: TextView
    internal lateinit var coverAvatar: TextView
    internal lateinit var coverStats: TextView
    internal lateinit var coverTitle: TextView
    internal lateinit var coverQuote: TextView
    internal lateinit var openBook: FrameLayout
    internal lateinit var pageHeaderBox: LinearLayout
    internal lateinit var pageBody: LinearLayout
    internal lateinit var pageScroll: ScrollView
    internal lateinit var summaryHolder: FrameLayout
    internal lateinit var pageContent: LinearLayout
    internal lateinit var slideLayer: FrameLayout
    internal lateinit var coverLayer: FrameLayout
    internal var slide: DiarySlide? = null
    internal var slideAnim: ValueAnimator? = null
    internal var coverAnim: ValueAnimator? = null
    internal var tracking = false
    internal var boundaryDrag = false
    // 相邻页快照缓存(只留前后两页): 起手那一帧不用现渲染邻页
    internal val pageSnapshots = HashMap<Int, Bitmap>()
    internal var precacheToken = 0
    internal val pageRadii by lazy { floatArrayOf(dp(4).toFloat(), dp(4).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(4).toFloat(), dp(4).toFloat()) }
    /** 封面自身的圆角(左书脊 6dp, 右 10dp), 垫底时别拿内页半径切它 */
    internal val coverRadii by lazy { floatArrayOf(dp(6).toFloat(), dp(6).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(10).toFloat(), dp(6).toFloat(), dp(6).toFloat()) }
    internal lateinit var navBar: LinearLayout
    internal lateinit var btnClose: TextView
    internal lateinit var btnToc: TextView
    internal lateinit var navDate: TextView
    internal lateinit var navDots: LinearLayout
    internal lateinit var btnPrev: TextView
    internal lateinit var btnNext: TextView
    internal lateinit var backfillBar: LinearLayout
    internal lateinit var backfillText: TextView
    internal lateinit var backfillToggle: TextView

    internal fun dp(v: Int): Int = Ui.dp(this, v)

    internal fun alpha(c: Int, a: Int): Int = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private var backCallback: OnBackInvokedCallback? = null

    // lateinit 初始化状态: 扩展文件里访问不到 ::x.isInitialized, 经这里转手
    internal fun coverTitleIsInit(): Boolean = ::coverTitle.isInitialized
    internal fun coverAvatarIsInit(): Boolean = ::coverAvatar.isInitialized
    internal fun backfillBarIsInit(): Boolean = ::backfillBar.isInitialized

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
            text = getString(R.string.diary_title)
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
            text = getString(R.string.diary_close)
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
            text = getString(R.string.diary_toc)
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
            text = getString(R.string.diary_back_latest)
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


    internal fun fmtDate(ymd: String): DiaryFmt {
        if (ymd.length < 10) return DiaryFmt("", "", "", "")
        val parts = ymd.split("-")
        val y = parts[0].toIntOrNull() ?: return DiaryFmt("", "", "", "")
        val m = parts[1].toIntOrNull() ?: return DiaryFmt("", "", "", "")
        val d = parts[2].toIntOrNull() ?: return DiaryFmt("", "", "", "")
        val cal = java.util.Calendar.getInstance().apply {
            clear()
            set(y, m - 1, d)
        }
        val locale = resources.configuration.locales[0]
        if (locale.language.startsWith("zh")) {
            val wd = arrayOf("日", "一", "二", "三", "四", "五", "六")[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
            return DiaryFmt("${m}月${d}日", "${m}月${d}日 星期$wd", parts[0], "星期$wd")
        }
        // 非中文按 locale 排: 英文是 Dec 23 / Wednesday, Dec 23
        val md = java.text.SimpleDateFormat("MMM d", locale).format(cal.time)
        val wd = java.text.SimpleDateFormat("EEEE", locale).format(cal.time)
        return DiaryFmt(md, "$wd, $md", parts[0], wd)
    }
}
