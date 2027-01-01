package io.github.aixtin.nyral.memory

import android.content.Context
import android.content.SharedPreferences
import io.github.aixtin.nyral.app.Secrets
import io.github.aixtin.nyral.debug.LogStore
import io.github.aixtin.nyral.debug.key
import io.github.aixtin.nyral.model.ApiConfig
import io.github.aixtin.nyral.model.ModelSnapshot
import io.github.aixtin.nyral.R

/**
 * 记忆辅助模型配置（独立于主对话 API）。
 * - 供后台补写（日记、索引精修）使用；知识沉淀跟主对话走，不读这里。
 * - 取配置只有一个入口 [snapshot]：独立配置启用且齐全才整套用它，缺任何一样整套回退主对话。
 *   旧版 model()/chatUrl()/apiKey() 三个入口各读一次、各回退一次，缺个钥匙就会拿主配置的
 *   钥匙去敲辅助的地址，已经删掉，别再加回来。
 */
object MemoryApiConfig {
    private const val PREF = "mem_api_config"
    private const val K_ENABLED = "enabled"
    private const val K_LABEL = "label"
    private const val K_BASE = "base"
    private const val K_KEY = "key"
    private const val K_MODEL = "model"
    private const val K_AUTH_TYPE = "auth_type"
    private const val K_AUTH_HEADER = "auth_header"

    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    data class Config(
        val enabled: Boolean,
        val label: String,
        val base: String,
        val key: String,
        val model: String,
        // 辅助配置以前没有鉴权方式，后台一律写死 Bearer；老配置读出来默认还是 bearer，行为不变
        val authType: String = "bearer",
        val authHeader: String = "Authorization"
    ) {
        /** 齐全到能整套用：启用 + 地址/钥匙/模型都有 */
        val isComplete: Boolean
            get() = enabled && base.isNotBlank() && key.isNotBlank() && model.isNotBlank()
    }

    fun load(): Config {
        val p = prefs() ?: return Config(false, "", "", "", "")
        // 一次把整张表拿出来再拆字段：逐个 getString 中间使用者存了新配置，会读到半套旧的半套新的
        val all = p.all
        fun str(k: String): String = all[k] as? String ?: ""
        val rawKey = str(K_KEY)
        // 安全加固: 辅助模型 Key 加密落盘; 旧明文兼容(解密失败按明文, 并迁移为加密)
        val decrypted = app?.let { Secrets.decrypt(rawKey) }
        val key = if (rawKey.isEmpty()) "" else decrypted ?: rawKey
        val cfg = Config(
            all[K_ENABLED] as? Boolean ?: false,
            str(K_LABEL),
            str(K_BASE),
            key,
            str(K_MODEL),
            str(K_AUTH_TYPE).ifBlank { "bearer" },
            str(K_AUTH_HEADER).ifBlank { "Authorization" }
        )
        if (rawKey.isNotEmpty() && decrypted == null) {
            runCatching { save(cfg, userAction = false) }
        }
        return cfg
    }

    fun save(c: Config, userAction: Boolean = true) {
        try {
            prefs()?.edit()?.apply {
                putBoolean(K_ENABLED, c.enabled)
                putString(K_LABEL, c.label)
                putString(K_BASE, c.base)
                putString(K_KEY, app?.let { Secrets.encrypt(c.key) } ?: c.key)
                putString(K_MODEL, c.model)
                putString(K_AUTH_TYPE, c.authType)
                putString(K_AUTH_HEADER, c.authHeader)
            }?.apply()
        } catch (e: Exception) {
            LogStore.e("SEC", "MemoryApiConfig save failed, skip disk write: " + (e.message ?: e.javaClass.simpleName))
        }
        // 使用者存了配置就当"再试一次"；旧明文迁移那种内部重存不算，别把黑名单悄悄清了
        if (userAction) BackgroundBackfill.onConfigSaved()
    }

    /** 独立配置是否真正可用（启用 + base/key/model 齐全） */
    fun isActive(): Boolean = load().isComplete

    /** 设置页副标题用：当前生效的辅助配置描述 */
    fun statusText(): String {
        val a = app ?: return ""
        val c = load()
        return if (c.isComplete) {
            if (c.label.isNotBlank()) a.getString(R.string.mem_enabled_label, c.label, c.model.trim())
            else a.getString(R.string.mem_enabled, c.model.trim())
        } else {
            a.getString(R.string.mem_follow_main, ApiConfig.model())
        }
    }

    /**
     * 后台补写这一条请求要用的整套配置。辅助配置只读一次，主配置也只读一次，
     * 二选一整套用，不拼。调用方每条请求开跑时拿一份新的，使用者中途切模型下一条就跟上。
     */
    internal fun snapshot(): ModelSnapshot =
        ModelSnapshot.resolveBackground(load(), ApiConfig.snapshot())
}
