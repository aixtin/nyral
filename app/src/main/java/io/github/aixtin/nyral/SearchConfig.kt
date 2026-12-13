package io.github.aixtin.nyral

import android.content.Context
import io.github.aixtin.nyral.Diag as Log

/**
 * 搜索后端配置(2026-12-08): Tavily API Key。
 * 填了 key 时 web_search 优先走 Tavily 接口, 空结果/失败自动回落内置多引擎网页检索;
 * 留空则只用内置引擎。key 经 Android Keystore(AES-GCM) 加密落盘, 不存明文;
 * 旧版明文读到即迁移为密文并抹掉(对齐 VoiceConfig 模式)。
 */
object SearchConfig {
    private const val TAG = "NyralSearch"
    private const val PREF = "search_config"
    private const val K_TAVILY_ENC = "tavily_key_enc"
    private const val K_TAVILY_LEGACY = "tavily_key"

    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
    }

    private fun prefs() = app?.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun tavilyKey(): String {
        val p = prefs() ?: return ""
        val enc = p.getString(K_TAVILY_ENC, null).orEmpty()
        if (enc.isNotEmpty()) {
            val dec = KeyStoreCrypto.decrypt(enc)
            if (dec.isNotEmpty()) return dec
            // 密文解不开(Keystore 被系统重置/换机迁移), 抹掉坏密文走明文兜底
            Log.w(TAG, "tavily key decrypt failed, drop enc")
            p.edit().remove(K_TAVILY_ENC).apply()
        }
        val legacy = p.getString(K_TAVILY_LEGACY, null).orEmpty()
        if (legacy.isNotEmpty()) {
            setTavilyKey(legacy)
            return legacy
        }
        return ""
    }

    fun setTavilyKey(key: String) {
        val v = key.trim()
        prefs()?.edit()
            ?.putString(K_TAVILY_ENC, KeyStoreCrypto.encrypt(v))
            ?.remove(K_TAVILY_LEGACY)
            ?.apply()
    }

    fun configured(): Boolean = tavilyKey().isNotBlank()
}
