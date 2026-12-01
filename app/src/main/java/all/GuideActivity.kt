package io.github.aixtin.nyral

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import io.github.aixtin.nyral.R
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import com.umeng.message.PushAgent

/**
 * 首启引导页（配置向导版）：
 * Step0 亮点介绍 + 聊天/Agent 模式双卡 + 协议同意区；
 * Step1 选择模型服务商（独立一屏，顶部标题栏返回；复用 ApiConfig 预设三家 + 自定义入口）；
 * Step2 填写 API Key（? 说明首次默认展开、官网跳转、测试连接），完成或稍后配置后进入权限页。
 * 老用户（已看过引导）直接透传进主界面。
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
    internal val selectedGuideModels = mutableListOf<String>()
    // 顶部 Tab 栏引用
    internal val tabViews = mutableListOf<TextView>()
    internal val tabBars = mutableListOf<View>()

    // Step3 完成与设置: 权限列表 + 模式选择引用
    internal var listBox: LinearLayout? = null
    /** Step3 总进度: 摘要文字 + 细进度条(2026-11-30 引导页改版) */
    internal var permSummary: TextView? = null
    internal var permProgressBar: LinearLayout? = null
    /** 折叠的分组(默认收起"高级与扩展": 12 项平铺太长, 常用项不该被淹没) */
    internal val collapsedGroups = mutableSetOf(PermSpec.GROUP_ADV)
    /** root 授权状态: -1=检测中/未知, 0=未授权, 1=已授权(首帧取进程缓存, 后台重探) */
    internal var rootGranted = when (RootCheck.cachedGranted()) {
        true -> 1
        false -> 0
        else -> -1
    }
    /** 设备是否具备 root 环境: 仅后台探测, 主线程读缓存(避免列表首帧卡在 su 子进程) */
    internal var deviceRooted = RootCheck.cachedRooted() ?: false
    /** 本次进程内是否已用 root 自动补齐过自身权限(仅一次, 幂等) */
    @Volatile internal var rootAutoGranted = false
    /** 进入 Step3(完成与设置) 前所在的步骤: 返回按钮按来源回跳 */
    internal var step3SourceStep = 2


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        ModeConfig.init(this)
        // 已看过引导（老用户/升级安装）直接进主界面，不再展示
        if (prefs().getBoolean("guide_done", false)) {
            if (prefs().getInt("policy_version", 0) < Agreements.POLICY_VERSION) {
                // 隐私政策升版（新增友盟+SDK 披露）：老用户需重新同意后才能继续使用
                showAgreementDialog(
                    getString(R.string.guide_privacy),
                    Agreements.privacyText(this),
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
            setPadding(dp(24), 0, dp(24), dp(20))
        }
        scrollView = ScrollView(this).apply {
            addView(rootContent)
            isFillViewport = true
            clipToPadding = false
        }
        // 底部固定操作栏：每步主按钮（开始授权/下一步/完成）始终可见，不随内容滚动，
        // 矮屏机型无需滑动即可操作，实现不同屏幕高度自适应
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.SURFACE)
            setPadding(dp(24), dp(10), dp(24), dp(10))
        }
        root.addView(buildTabBar(), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomBar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        showStep(0)
    }

    override fun onResume() {
        super.onResume()
        if (step == 3) {
            refreshPerms()
            probeRoot()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (step != 3) return
        refreshPerms()
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, getString(R.string.perm_04), Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val REQ_RUNTIME = 2001
    }
}
