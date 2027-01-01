package io.github.aixtin.nyral.settings

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.app.NyralApp
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.chat.applyBubbleTheme
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.MainActivity
import io.github.aixtin.nyral.R

/**
 * 首启引导页（2026-12-22 改版，三步）：
 * Step0 欢迎（名片头 + 三条亮点 + 猫娘一句话 + 协议合订本勾选）；
 * Step1 选择模型服务商（复用 ApiConfig 预设三家 + 自定义入口）；
 * Step2 填写 API Key（说明、官网跳转、测试连接），完成或稍后配置直接进 App。
 * 权限屏已删除：权限改到干活时再要（定时任务首次创建检查单、慢放球开关、
 * 文件工具返回值点名）。模式选择已删除：默认全宽皮肤，进 App 在外观里换。
 * 老使用者（已看过引导）直接透传进主界面，不重新引导。
 */
class GuideActivity : Activity() {

    internal fun prefs() = getSharedPreferences("app_prefs", MODE_PRIVATE)

    internal var rootContent: LinearLayout? = null
    internal var bottomBar: LinearLayout? = null
    internal var step = 0
    internal var selectedProvider: ApiConfig.Provider? = null

    // Step1 服务商列表的选中态刷新引用
    internal val providerList = mutableListOf<ApiConfig.Provider>()
    internal val providerCardViews = mutableListOf<LinearLayout>()
    internal val providerTitleViews = mutableListOf<TextView>()
    internal val providerSubViews = mutableListOf<TextView>()

    // Step2 引用
    internal var keyInput: EditText? = null        // Key 内联输入框：输入即写入 pendingKeys，回车拉取模型
    internal val pendingKeys = mutableMapOf<String, String>()          // 各服务商已确认密钥（providerId -> key）
    internal val fetchedModelsMap = mutableMapOf<String, List<String>>()  // 各服务商最近拉取到的实时模型列表
    internal val selectedModels = mutableMapOf<String, String>()       // 各服务商最终选中的模型
    internal var helpCard: LinearLayout? = null
    internal var connTv: TextView? = null
    internal var scrollView: ScrollView? = null
    internal var modelInput: TextView? = null      // 模型行：只读显示当前选中模型
    // 顶部 Tab 栏引用
    internal val tabBars = mutableListOf<View>()



    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        ModeConfig.init(this)
        // 已看过引导（老使用者/升级安装）直接进主界面，不再展示
        if (prefs().getBoolean("guide_done", false)) {
            if (prefs().getInt("policy_version", 0) < Agreements.POLICY_VERSION) {
                // 协议升版: 隐私政策和免责声明拼成一份, 老使用者一次读完、一次同意后才能继续
                showAgreementDialog(
                    getString(R.string.agr_upgrade_title),
                    Agreements.upgradeText(this),
                    onAgree = {
                        prefs().edit().putInt("policy_version", Agreements.POLICY_VERSION).apply()
                        (application as NyralApp).initUmengAfterConsent()
                        goMain(finishSelf = true)
                    },
                    onRefuse = {
                        Toast.makeText(this, getString(R.string.guide_agree_hint), Toast.LENGTH_LONG).show()
                        finish()
                    }
                )
            } else {
                goMain(finishSelf = true)
            }
            return
        }
        // 冷启动直达引导页时全局 token 尚未应用, 先按当前主题刷新（与 MainActivity 一致）
        val theme = ThemeManager.current(this)
        Ui.applyTheme(theme)
        applyBubbleTheme(theme)
        Ui.statusBar(this)
        val root = Ui.pageRoot(this)
        root.setBackgroundColor(Ui.BG)
        // edge-to-edge（targetSdk 36，API 35+ 强制）统一消费系统栏 inset：状态栏顶 + 导航栏底，
        // 否则矮屏/手势条/三键机型底部内容被导航栏遮挡（表现为“引导页超出屏幕底部”）
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
        }
        rootContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), 0, dp(28), dp(20))
        }
        scrollView = ScrollView(this).apply {
            addView(rootContent)
            isFillViewport = true
            clipToPadding = false
        }
        // 底部固定操作栏：每步主按钮（开始/下一步/完成）始终可见，不随内容滚动，
        // 矮屏机型无需滑动即可操作，实现不同屏幕高度自适应
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(28), dp(10), dp(28), dp(14))
        }
        root.addView(buildTabBar(), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomBar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        showStep(0)
    }


    companion object {
        const val REQ_RUNTIME = 2001
    }
}
