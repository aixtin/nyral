package io.github.aixtin.nyral.settings


import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import io.github.aixtin.nyral.app.TokenStore
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.arrow
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.itemSub
import io.github.aixtin.nyral.app.itemTitle
import io.github.aixtin.nyral.app.press
import io.github.aixtin.nyral.app.settingsCard
import io.github.aixtin.nyral.app.settingsPageRoot
import io.github.aixtin.nyral.app.settingsTitleBar
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.debug.DebugServer
import io.github.aixtin.nyral.debug.LogActivity
import io.github.aixtin.nyral.files.FileListActivity
import io.github.aixtin.nyral.files.UploadConfig
import io.github.aixtin.nyral.gate.PermissionsActivity
import io.github.aixtin.nyral.memory.MemModelConfigActivity
import io.github.aixtin.nyral.memory.MemoryApiConfig
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.GenConfigActivity
import io.github.aixtin.nyral.model.LimitsConfig
import io.github.aixtin.nyral.model.ModelConfigActivity
import io.github.aixtin.nyral.model.ModelUpdater
import io.github.aixtin.nyral.tools.McpConfigActivity
import io.github.aixtin.nyral.tools.SshConfigActivity
import io.github.aixtin.nyral.voice.buildVoiceCard
import io.github.aixtin.nyral.DiaryActivity
import io.github.aixtin.nyral.R
import io.github.aixtin.nyral.SearchConfigActivity

/**
 * 设置页（入口列表）— 与主页统一视觉（灰底 + 白色圆角卡片 + 自绘标题栏）
 * - SSH 配置 → SshConfigActivity
 * - 记忆日记 → DiaryActivity
 * - 模型 API → ModelConfigActivity（每个模型单独配置）
 */
class SettingsActivity : Activity() {

    internal lateinit var modelSubtitle: TextView
    internal lateinit var diarySubtitle: TextView
    internal lateinit var mcpSubtitleView: TextView
    internal lateinit var memModelSubtitle: TextView

    internal val memHandler = Handler(Looper.getMainLooper())
    internal val memTicker = object : Runnable {
        override fun run() {
            refreshMemModelSubtitle()
            memHandler.postDelayed(this, 1000L)
        }
    }
    internal lateinit var tokenSubtitle: TextView
    internal lateinit var debugSubtitle: TextView
    internal lateinit var debugBox: LinearLayout
    internal lateinit var uploadSizeSub: TextView
    internal lateinit var contextLimitSub: TextView
    internal lateinit var toolRoundsSub: TextView
    internal lateinit var permSubtitleView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        ModelUpdater.init(this)
        MemoryApiConfig.init(this)
        TitleConfig.init(this)
        UploadConfig.init(this)
        LimitsConfig.init(this)
        PersonaConfig.init(this)
        AvatarConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.settingsPageRoot(this)

        // ---- 自绘标题栏 ----
        root.addView(Ui.settingsTitleBar(this, getString(R.string.settings_title)))

        ModeConfig.init(this)
        // ---- 内容区 ----
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // 分组1：连接
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_conn)))
        val cardConn = Ui.settingsCard(this)
        cardConn.addView(settingsItem(getString(R.string.settings_ssh_config), "", R.drawable.ic_settings_ssh, {
            startActivity(Intent(this@SettingsActivity, SshConfigActivity::class.java))
        }))
        cardConn.addView(settingsItem(getString(R.string.settings_mcp), mcpStatus(), R.drawable.ic_settings_mcp, {
            startActivity(Intent(this@SettingsActivity, McpConfigActivity::class.java))
        }) { mcpSubtitleView = it })
        cardConn.addView(settingsItem(getString(R.string.settings_search), searchStatus(), R.drawable.ic_settings_doc, {
            startActivity(Intent(this@SettingsActivity, SearchConfigActivity::class.java))
        }) { searchSubtitle = it })
        cardConn.addView(settingsItem(getString(R.string.settings_diary), diaryStatus(), R.drawable.ic_settings_memory, {
            startActivity(Intent(this@SettingsActivity, DiaryActivity::class.java))
        }) { diarySubtitle = it })
        cardConn.addView(settingsItem(getString(R.string.settings_files), "", R.drawable.ic_guide_folder, {
            startActivity(Intent(this@SettingsActivity, FileListActivity::class.java))
        }))
        content.addView(cardConn)

        // 分组2：模型 API
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_model)))
        val cardModel = Ui.settingsCard(this)
        cardModel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isClickable = true
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, ModelConfigActivity::class.java))
            }
            Ui.press(this)
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_settings_model)
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            })
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(14), 0, dp(8), 0)
                }
                addView(Ui.itemTitle(this@SettingsActivity, getString(R.string.settings_model_config)))
                modelSubtitle = Ui.itemSub(this@SettingsActivity, getString(R.string.settings_model_current, ApiConfig.providerLabel(ApiConfig.providerId()), ApiConfig.model()))
                addView(modelSubtitle)
            })
            addView(Ui.arrow(this@SettingsActivity))
        })
        cardModel.addView(settingsItem(getString(R.string.settings_mem_model), getString(R.string.settings_mem_model_sub, MemoryApiConfig.statusText()) + " · " + ModelUpdater.statusText(), R.drawable.ic_settings_mem_model, {
            startActivity(Intent(this@SettingsActivity, MemModelConfigActivity::class.java))
        }) { memModelSubtitle = it })
        cardModel.addView(settingsItem(getString(R.string.settings_context_limit), getString(R.string.settings_context_limit_sub, LimitsConfig.contextTokens()), R.drawable.ic_settings_context, {
            showContextLimitEdit()
        }) { contextLimitSub = it })
        cardModel.addView(settingsItem(getString(R.string.settings_tool_rounds), getString(R.string.settings_tool_rounds_sub, LimitsConfig.toolRounds()), R.drawable.ic_settings_rounds, {
            showToolRoundsEdit()
        }) { toolRoundsSub = it })
        content.addView(cardModel)

        // 分组3：AI 生成(2026-11-04)
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_ai)))
        val cardGen = Ui.settingsCard(this)
        cardGen.addView(settingsItem(getString(R.string.settings_gen_config), "", R.drawable.ic_settings_gen, {
            startActivity(Intent(this@SettingsActivity, GenConfigActivity::class.java))
        }))
        content.addView(cardGen)

        // 分组3.5：语音（2026-12-03 首版，系统 TTS）
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_voice)))
        content.addView(buildVoiceCard())

        // 分组4：数据备份(2026-11-02)
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_data)))
        val cardData = Ui.settingsCard(this)
        cardData.addView(settingsItem(getString(R.string.settings_backup), "", R.drawable.ic_settings_upload, {
            startBackupFlow()
        }))
        cardData.addView(settingsItem(getString(R.string.settings_restore), "", R.drawable.ic_settings_restore, {
            startRestoreFlow()
        }))
        content.addView(cardData)

        // 分组5：其他
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_other)))
        val cardAbout = Ui.settingsCard(this)
        cardAbout.addView(settingsItem(getString(R.string.settings_log), "", R.drawable.ic_settings_log, {
            startActivity(Intent(this@SettingsActivity, LogActivity::class.java))
        }))
        cardAbout.addView(settingsItem(getString(R.string.settings_upload_size), getString(R.string.settings_upload_size_sub, UploadConfig.maxMb()), R.drawable.ic_settings_upload, {
            showUploadSizeEdit()
        }) { uploadSizeSub = it })
        cardAbout.addView(settingsItem(getString(R.string.settings_token), getString(R.string.settings_token_sub), R.drawable.ic_settings_token, {
            showTokenStats()
        }) { tokenSubtitle = it })
        debugBox = LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(settingsItem(getString(R.string.settings_debug), DebugServer.statusText(this@SettingsActivity), R.drawable.ic_settings_debug, {
                showDebugDialog()
            }) { debugSubtitle = it })
        }
        debugBox.visibility = if (DebugServer.unlocked(this)) View.VISIBLE else View.GONE
        cardAbout.addView(debugBox)
        // 权限管理: 查看/补开全部依赖权限(部分手机长时间不用会自动收回)
        cardAbout.addView(settingsItem(getString(R.string.settings_perm), getString(R.string.settings_perm_sub), R.drawable.ic_settings_perm, {
            startActivity(Intent(this@SettingsActivity, PermissionsActivity::class.java))
        }) { permSubtitleView = it })
        cardAbout.addView(settingsItem(getString(R.string.settings_about), "", R.drawable.ic_settings_about, {
            startActivity(Intent(this@SettingsActivity, AboutActivity::class.java))
        }))
        content.addView(cardAbout)

        root.addView(ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    // ===== 数据备份/还原(2026-11-02) =====
    internal var pendingBackupPassword: String? = null
    internal var restoreRawFile: File? = null

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data?.data == null) return
        when (requestCode) {
            9101 -> data.data?.let { uri -> Thread { doBackup(uri) }.start() }
            9102 -> data.data?.let { uri -> Thread { doRestore(uri) }.start() }
        }
    }


    override fun onPause() {
        super.onPause()
        memHandler.removeCallbacks(memTicker)
    }

    override fun onResume() {
        super.onResume()
        // 从子页返回后仅刷新文本；禁止 recreate（会导致窗口无限重建闪屏黑屏）
        if (::modelSubtitle.isInitialized) {
            modelSubtitle.text = getString(R.string.settings_model_current, ApiConfig.providerLabel(ApiConfig.providerId()), ApiConfig.model())
        }
        if (::memModelSubtitle.isInitialized) {
            refreshMemModelSubtitle()
            memHandler.removeCallbacks(memTicker)
            memHandler.post(memTicker)
        }
        if (::diarySubtitle.isInitialized) {
            diarySubtitle.text = diaryStatus()
        }
        if (::mcpSubtitleView.isInitialized) {
            mcpSubtitleView.text = mcpStatus()
        }
        if (::searchSubtitle.isInitialized) {
            searchSubtitle.text = searchStatus()
        }
        if (::tokenSubtitle.isInitialized) {
            val s = TokenStore.stats(this)
            val a = TokenStore.auxStats(this)
            tokenSubtitle.text = getString(R.string.settings_token_total, s.total, a.total)
        }
        if (::debugBox.isInitialized) {
            debugBox.visibility = if (DebugServer.unlocked(this)) View.VISIBLE else View.GONE
        }
        if (::permSubtitleView.isInitialized) {
            permSubtitleView.text = permStatus()
        }
    }





    internal lateinit var searchSubtitle: TextView

    internal fun debugSubtitleReady() = ::debugSubtitle.isInitialized
    internal fun debugBoxReady() = ::debugBox.isInitialized
    internal fun tokenSubtitleReady() = ::tokenSubtitle.isInitialized
    internal fun uploadSizeSubReady() = ::uploadSizeSub.isInitialized
    internal fun contextLimitSubReady() = ::contextLimitSub.isInitialized
    internal fun toolRoundsSubReady() = ::toolRoundsSub.isInitialized
    internal fun memModelSubtitleReady() = ::memModelSubtitle.isInitialized

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
