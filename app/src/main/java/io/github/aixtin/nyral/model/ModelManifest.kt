package io.github.aixtin.nyral.model

import io.github.aixtin.nyral.Diag as Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import io.github.aixtin.nyral.app.input
import io.github.aixtin.nyral.memory.MemoryEmbedder
import io.github.aixtin.nyral.memory.add
import io.github.aixtin.nyral.memory.update
import io.github.aixtin.nyral.R

// ModelUpdater 拆出: manifest 拉取 + ECDSA 签名校验 + HTTP 工具
internal fun jsonArrayToList(a: JSONArray): List<String> {
    val out = ArrayList<String>()
    for (i in 0 until a.length()) out.add(a.getString(i))
    return out
}

// ---- manifest 拉取 + ECDSA 签名校验(校验原始字节, 签名文件为 manifest.sig) ----
/** manifest.json 的签名文件与 manifest 同级, 即 manifest.sig, 不能简单拼接 ".sig" */
internal fun sigUrlOf(manifestUrl: String): String =
    if (manifestUrl.endsWith("manifest.json"))
        manifestUrl.dropLast("manifest.json".length) + "manifest.sig"
    else manifestUrl + ".sig"

/** manifest 里的远程文件名 -> filesDir 下的本地文件名(必须与 MemoryEmbedder 读取名一致) */
internal fun localNameOf(remote: String): String = when (remote) {
    "model_quantized.onnx" -> "bge_model.onnx"
    "vocab.txt" -> "bge_vocab.txt"
    else -> remote
}
internal fun fetchVerifiedManifest(): JSONObject? {
    var lastErr = ""
    // 两轮: WiFi/移动数据切换的瞬间首个请求常被 abort, 立刻重来一次即可, 不必等下次冷启动
    for (round in 1..2) {
        for (url in ModelUpdater.MANIFEST_URLS) {
            try {
                val raw = httpGetBytes(url) ?: continue
                val sigText = httpGetText(sigUrlOf(url))?.trim() ?: continue
                if (verifySig(raw, sigText)) {
                    return JSONObject(String(raw, Charsets.UTF_8))
                } else {
                    lastErr = "签名校验失败"
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "网络错误"
                Log.w(ModelUpdater.TAG, "manifest 源失败(第 $round 轮) $url: $e")
            }
        }
        if (round == 1) {
            // 断网时别把两轮耗完, 直接交给外层"离线不惩罚"分支
            if (ModelUpdater.isOfflineText(lastErr)) {
                ModelUpdater.lastError = lastErr
                return null
            }
            Thread.sleep(2000L)
        }
    }
    ModelUpdater.lastError = lastErr
    return null
}

internal fun verifySig(canonical: ByteArray, sigB64: String): Boolean {
    return try {
        val ctx = ModelUpdater.app ?: return false
        val der = ctx.resources.openRawResource(R.raw.nyral_model_pub).use { it.readBytes() }
        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initVerify(pubKey)
        sig.update(canonical)
        sig.verify(android.util.Base64.decode(sigB64, android.util.Base64.DEFAULT))
    } catch (e: Exception) {
        Log.e(ModelUpdater.TAG, "verifySig 异常", e)
        false
    }
}

internal fun httpGetText(urlStr: String): String? =
    httpGetBytes(urlStr)?.toString(Charsets.UTF_8)

internal fun httpGetBytes(urlStr: String, connectTimeoutMs: Int = 8000, readTimeoutMs: Int = 20000): ByteArray? {
    val client = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()
    val req = Request.Builder().url(urlStr)
        .header("User-Agent", "Nyral-Android")
        .build()
    client.newCall(req).execute().use { resp ->
        if (resp.code != 200) throw RuntimeException("HTTP ${resp.code}")
        return resp.body?.bytes() ?: throw RuntimeException("empty body")
    }
}

internal fun md5(f: File): String {
    val md = java.security.MessageDigest.getInstance("MD5")
    f.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        var n: Int
        while (input.read(buf).also { n = it } != -1) md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
