package io.github.aixtin.nyral

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** 私钥字段：文件导入与折叠状态（SshConfigActivity 扩展）。 */

/** 私钥字段折叠状态: content=真实密钥内容, fileName=导入文件名, folded=是否折叠 */
internal class KeyFieldState(
    var content: String,
    var fileName: String?,
    var folded: Boolean,
    var toggleBtn: TextView? = null,
    var delBtn: TextView? = null,
    var suppress: Boolean = false
)

private lateinit var configList: LinearLayout
private var configs: MutableList<SshConfigStore.SshConfig> = mutableListOf()
private var pendingKeyField: EditText? = null
private val keyStates = mutableMapOf<EditText, KeyFieldState>()


internal fun SshConfigActivity.openKeyFilePicker(field: EditText) {
    pendingKeyField = field
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }
    startActivityForResult(intent, SshConfigActivity.REQ_IMPORT_KEY)
}

internal fun SshConfigActivity.queryDisplayName(uri: Uri): String? {
    return try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (e: Exception) { null }
}

/** 按折叠状态刷新私钥输入框: 折叠=只读单行省略号显示文件名+删除按钮, 展开=可编辑显示密钥内容 */
internal fun SshConfigActivity.updateKeyField(et: EditText, btn: TextView?) {
    val st = keyStates[et] ?: return
    if (st.fileName == null) {
        btn?.visibility = View.INVISIBLE
        st.delBtn?.visibility = View.GONE
        return
    }
    btn?.visibility = View.VISIBLE
    st.suppress = true
    if (st.folded) {
        et.isEnabled = false
        et.setSingleLine(true)
        et.ellipsize = TextUtils.TruncateAt.END
        et.setText(st.fileName ?: "")
        st.delBtn?.visibility = View.VISIBLE
        btn?.text = "﹀"
    } else {
        et.isEnabled = true
        et.setSingleLine(false)
        et.ellipsize = null
        et.setMinLines(1)
        et.setMaxLines(Integer.MAX_VALUE)
        et.setText(st.content)
        st.delBtn?.visibility = View.GONE
        btn?.text = "︿"
    }
    st.suppress = false
}


