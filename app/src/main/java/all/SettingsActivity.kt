package io.github.aixtin.nyral

import io.github.aixtin.nyral.R

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 设置页（入口列表）— 与主页统一视觉（灰底 + 白色圆角卡片 + 自绘标题栏）
 * - SSH 配置 → SshConfigActivity
 * - 长期记忆 → MemoryListActivity
 * - 模型 API → ModelConfigActivity（每个模型单独配置）
 */
class SettingsActivity : Activity() {

    internal lateinit var modelSubtitle: TextView
    internal lateinit var memorySubtitle: TextView
    internal lateinit var summarySubtitle: TextView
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
    internal lateinit var permSubtitleView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ApiConfig.init(this)
        ModelUpdater.init(this)
        MemoryApiConfig.init(this)
        TitleConfig.init(this)
        UploadConfig.init(this)
        PersonaConfig.init(this)
        AvatarConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)

        // ---- 自绘标题栏 ----
        root.addView(Ui.titleBar(this, getString(R.string.settings_title)))

        ModeConfig.init(this)
        // ---- 内容区 ----
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // 分组1：连接
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_conn)))
        val cardConn = Ui.card(this)
        cardConn.addView(settingsItem(getString(R.string.settings_ssh_config), "", R.drawable.ic_settings_ssh, 0, {
            startActivity(Intent(this@SettingsActivity, SshConfigActivity::class.java))
        }))
        cardConn.addView(settingsItem(getString(R.string.settings_mcp), mcpStatus(), R.drawable.ic_settings_mcp, 0, {
            startActivity(Intent(this@SettingsActivity, McpConfigActivity::class.java))
        }) { mcpSubtitleView = it })
        cardConn.addView(settingsItem(getString(R.string.settings_search), searchStatus(), R.drawable.ic_settings_doc, 16, {
            startActivity(Intent(this@SettingsActivity, SearchConfigActivity::class.java))
        }) { searchSubtitle = it })
        cardConn.addView(settingsItem(getString(R.string.settings_memory), getString(R.string.settings_memory_count, MemoryDb(this).count()), R.drawable.ic_settings_memory, 1, {
            startActivity(Intent(this@SettingsActivity, MemoryListActivity::class.java))
        }) { memorySubtitle = it })
        cardConn.addView(settingsItem(getString(R.string.settings_memory_index), summaryStatus(), R.drawable.ic_settings_memory_index, 2, {
            startActivity(Intent(this@SettingsActivity, MemorySummaryActivity::class.java))
        }) { summarySubtitle = it })
        cardConn.addView(settingsItem(getString(R.string.settings_files), "", R.drawable.ic_guide_folder, 3, {
            startActivity(Intent(this@SettingsActivity, FileListActivity::class.java))
        }))
        content.addView(cardConn)

        // 分组2：模型 API
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_model)))
        val cardModel = Ui.card(this)
        cardModel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, ModelConfigActivity::class.java))
            }
            Ui.press(this)
            addView(ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_settings_model)
                setColorFilter(Ui.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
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
        cardModel.addView(settingsItem(getString(R.string.settings_mem_model), getString(R.string.settings_mem_model_sub, MemoryApiConfig.statusText()) + " · " + ModelUpdater.statusText(), R.drawable.ic_settings_mem_model, 6, {
            startActivity(Intent(this@SettingsActivity, MemModelConfigActivity::class.java))
        }) { memModelSubtitle = it })
        content.addView(cardModel)

        // 分组3：AI 生成(2026-11-04)
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_ai)))
        val cardGen = Ui.card(this)
        cardGen.addView(settingsItem(getString(R.string.settings_gen_config), "", R.drawable.ic_settings_gen, 15, {
            startActivity(Intent(this@SettingsActivity, GenConfigActivity::class.java))
        }))
        content.addView(cardGen)

        // 分组3.5：语音（2026-12-03 首版，系统 TTS）
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_voice)))
        content.addView(buildVoiceCard())

        // 分组4：数据备份(2026-11-02)
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_data)))
        val cardData = Ui.card(this)
        cardData.addView(settingsItem(getString(R.string.settings_backup), "", R.drawable.ic_settings_upload, 8, {
            startBackupFlow()
        }))
        cardData.addView(settingsItem(getString(R.string.settings_restore), "", R.drawable.ic_settings_restore, 4, {
            startRestoreFlow()
        }))
        content.addView(cardData)

        // 分组5：其他
        content.addView(Ui.groupLabel(this, getString(R.string.settings_group_other)))
        val cardAbout = Ui.card(this)
        cardAbout.addView(settingsItem(getString(R.string.settings_log), "", R.drawable.ic_settings_log, 5, {
            startActivity(Intent(this@SettingsActivity, LogActivity::class.java))
        }))
        cardAbout.addView(settingsItem(getString(R.string.settings_upload_size), getString(R.string.settings_upload_size_sub, UploadConfig.maxMb()), R.drawable.ic_settings_upload, 14, {
            showUploadSizeEdit()
        }) { uploadSizeSub = it })
        cardAbout.addView(settingsItem(getString(R.string.settings_token), getString(R.string.settings_token_sub), R.drawable.ic_settings_token, 7, {
            showTokenStats()
        }) { tokenSubtitle = it })
        debugBox = LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(settingsItem(getString(R.string.settings_debug), DebugServer.statusText(this@SettingsActivity), R.drawable.ic_settings_debug, 11, {
                showDebugDialog()
            }) { debugSubtitle = it })
        }
        debugBox.visibility = if (DebugServer.unlocked(this)) View.VISIBLE else View.GONE
        cardAbout.addView(debugBox)
        // 权限管理: 查看/补开全部依赖权限(部分手机长时间不用会自动收回)
        cardAbout.addView(settingsItem(getString(R.string.settings_perm), getString(R.string.settings_perm_sub), R.drawable.ic_settings_perm, 9, {
            startActivity(Intent(this@SettingsActivity, PermissionsActivity::class.java))
        }) { permSubtitleView = it })
        cardAbout.addView(settingsItem(getString(R.string.settings_about), "", R.drawable.ic_settings_about, 3, {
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
        if (::memorySubtitle.isInitialized) {
            memorySubtitle.text = getString(R.string.settings_memory_count, MemoryDb(this).count())
        }
        if (::summarySubtitle.isInitialized) {
            summarySubtitle.text = summaryStatus()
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
    internal fun searchSubtitleReady() = ::searchSubtitle.isInitialized

    internal fun debugSubtitleReady() = ::debugSubtitle.isInitialized
    internal fun debugBoxReady() = ::debugBox.isInitialized
    internal fun tokenSubtitleReady() = ::tokenSubtitle.isInitialized
    internal fun uploadSizeSubReady() = ::uploadSizeSub.isInitialized
    internal fun memModelSubtitleReady() = ::memModelSubtitle.isInitialized

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
