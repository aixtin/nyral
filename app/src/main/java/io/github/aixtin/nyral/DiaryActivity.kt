package io.github.aixtin.nyral

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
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
    private var pageDir = 0
    private lateinit var navBar: LinearLayout
    private lateinit var btnClose: TextView
    private lateinit var btnToc: TextView
    private lateinit var navDate: TextView
    private lateinit var navDots: LinearLayout
    private lateinit var btnPrev: TextView
    private lateinit var btnNext: TextView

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
        pageEdges.forEach { it.visibility = View.VISIBLE }
        closedBook.visibility = View.GONE
        openBook.visibility = View.VISIBLE
        navBar.visibility = View.VISIBLE
        btnClose.visibility = View.VISIBLE
        btnToc.visibility = View.VISIBLE
        goToPage(0)
    }

    private fun closeBook() {
        pageEdges.forEach { it.visibility = View.GONE }
        current = -1
        closedBook.visibility = View.VISIBLE
        openBook.visibility = View.GONE
        navBar.visibility = View.INVISIBLE
        btnClose.visibility = View.GONE
        btnToc.visibility = View.GONE
    }

    private fun changePage(d: Int) { pageDir = d; goToPage(current + d) }

    private fun goToPage(i: Int) {
        if (i < 0 || i >= totalPages()) return
        val dir = pageDir; pageDir = 0
        current = i
        renderPage(i)
        updateNav(i)
        pageScroll.scrollTo(0, 0)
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
