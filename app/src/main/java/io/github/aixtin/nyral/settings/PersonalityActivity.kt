package io.github.aixtin.nyral.settings


import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import io.github.aixtin.nyral.app.Ui
import io.github.aixtin.nyral.app.card
import io.github.aixtin.nyral.app.dangerBtn
import io.github.aixtin.nyral.app.dialog
import io.github.aixtin.nyral.app.dialogCancelBtn
import io.github.aixtin.nyral.app.dp
import io.github.aixtin.nyral.app.groupLabel
import io.github.aixtin.nyral.app.hint
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.app.pageRoot
import io.github.aixtin.nyral.app.statusBar
import io.github.aixtin.nyral.app.titleBar
import io.github.aixtin.nyral.model.copyTo
import io.github.aixtin.nyral.R

/**
 * AI 个性化 — 纯 AI 侧资料页。
 * - 顶部资料卡：AI 头像（居中），点击弹更换窗口
 * - 下方分组：AI 名字、AI 人设（页面内平面化输入框）
 * 头像选择/裁剪流程仅处理 AI 侧（相册选图→拷私有目录→裁剪→落盘）；
 * 使用者侧资料（头像/名字/爱好）独立在 UserProfileActivity，
 * 由聊天页点击使用者头像直接进入。
 */
class PersonalityActivity : Activity() {

    internal lateinit var aiNameInput: EditText
    internal var aiNameReady = false
    internal lateinit var aiPersonaInput: EditText
    internal var personaInputReady = false
    private var pendingPickFile: File? = null
    private var pendingAvatarIsAi = false
    private var personaCardContainer: LinearLayout? = null
    private var personaCardRef: LinearLayout? = null
    private lateinit var scrollView: ScrollView
    private val REQ_AVATAR_AI = 3002

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PersonaConfig.init(this)
        UserConfig.init(this)
        AvatarConfig.init(this)
        Ui.statusBar(this)

        val root = Ui.pageRoot(this)
        root.addView(Ui.titleBar(this, getString(R.string.persona_title)))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFillViewport = true
        }
        scrollView = scroll
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- 资料卡：AI(左) / 使用者(右) 双头像并排 ----
        personaCardContainer = content
        personaCardRef = personaCard()
        content.addView(personaCardRef)

        // ---- 分组：身份信息 ----
        content.addView(Ui.groupLabel(this, getString(R.string.persona_group_info)))
        val cardInfo = Ui.card(this)
        // AI 名字：平面化输入框（内嵌编辑，仿 AI 人设，无需弹窗）
        cardInfo.addView(TextView(this).apply {
            text = getString(R.string.persona_ai_name)
            textSize = 15f
            setTextColor(Ui.TEXT)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(12), dp(12), 0)
        })
        cardInfo.addView(aiNameEdit(PersonaConfig.aiName()))
        cardInfo.addView(aiNameHint())

        // AI 人设：平面化输入框（直接内嵌编辑，无需弹窗）
        cardInfo.addView(TextView(this).apply {
            text = getString(R.string.persona_ai_persona)
            textSize = 15f
            setTextColor(Ui.TEXT)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(12), dp(12), 0)
        })
        cardInfo.addView(personaEdit(PersonaConfig.aiPersona(), { input ->
            aiPersonaInput = input
        }))
        cardInfo.addView(personaHint())
        content.addView(cardInfo)

        setContentView(root)
    }

    /** 资料卡：AI 头像（居中），点击弹更换窗口 */
    // ==================== 头像更换（含相册→裁剪→落盘） ====================

    internal fun showAvatarDialog() {
        val has = AvatarConfig.hasAiAvatar()
        val (dlg, box) = Ui.dialog(this, getString(R.string.persona_change_ai))
        box.addView(Ui.hint(this, if (has) getString(R.string.persona_current_custom) else getString(R.string.persona_current_default)))
        val vstack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        vstack.addView(Ui.dialogCancelBtn(this, getString(R.string.persona_pick_album), {
            dlg.dismiss()
            pendingAvatarIsAi = true
            val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
            try {
                startActivityForResult(i, REQ_AVATAR_AI)
            } catch (e: Exception) {
                Toast.makeText(this@PersonalityActivity, getString(R.string.persona_err_album, e.message), Toast.LENGTH_SHORT).show()
            }
        }))
        if (has) {
            val restoreBtn = Ui.dangerBtn(this, getString(R.string.persona_restore_default), {
                AvatarConfig.clearAiAvatar()
                dlg.dismiss()
                rebuildPersonaCard()
                Toast.makeText(this@PersonalityActivity, getString(R.string.persona_toast_restored), Toast.LENGTH_SHORT).show()
            })
            restoreBtn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            vstack.addView(restoreBtn)
        }
        box.addView(vstack)
        dlg.show()
    }

    /** 重建资料卡头部，使头像与名字同步刷新 */
    internal fun rebuildPersonaCard() {
        personaCardContainer?.let { container ->
            val idx = container.indexOfChild(personaCardRef)
            if (idx >= 0) {
                container.removeViewAt(idx)
                container.addView(personaCard(), idx)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data == null) return

        // 裁剪页返回：拿到 1:1 正方形临时文件并落盘
        if (requestCode == AvatarCropActivity.REQ_CROP) {
            // 清理选图临时副本(无论成功失败)
            pendingPickFile?.delete()
            pendingPickFile = null
            val path = data.getStringExtra(AvatarCropActivity.EXTRA_RESULT_PATH)
            if (path == null) return
            val file = File(path)
            val ok = AvatarConfig.setAiAvatarFromSquare(file)
            Toast.makeText(this, if (ok) getString(R.string.persona_avatar_updated) else getString(R.string.persona_avatar_failed), Toast.LENGTH_SHORT).show()
            rebuildPersonaCard()
            file.delete()
            return
        }

        if (data.data == null) return
        // 相册选图返回：先把图片拷贝到应用私有目录再跳裁剪页
        // (直接传相册 Uri 时跨 Activity 的临时读取授权不稳定, 裁剪页二次解码易失败退出; 拷贝后可离线解码)
        val uri = data.data!!
        var localFile: File? = null
        try {
            val dst = File(cacheDir, "avatar_pick_${System.currentTimeMillis()}.img")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dst).use { out -> input.copyTo(out) }
            }
            if (dst.length() > 0) localFile = dst
        } catch (e: Exception) {
            // 拷贝失败(罕见), 回退直接传 Uri, 由裁剪页兜底提示
            localFile = null
        }
        try {
            val i = Intent(this, AvatarCropActivity::class.java).apply {
                putExtra(AvatarCropActivity.EXTRA_URI, localFile?.let { Uri.fromFile(it) } ?: uri)
                putExtra(AvatarCropActivity.EXTRA_IS_AI, pendingAvatarIsAi)
            }
            startActivityForResult(i, AvatarCropActivity.REQ_CROP)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.persona_err_crop, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    internal fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
