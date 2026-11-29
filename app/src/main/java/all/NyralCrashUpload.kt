package io.github.aixtin.nyral

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 崩溃/ANR 日志落盘、弱网上传与公共目录导出（NyralApp 扩展）。 */

internal fun NyralApp.writeLocalCrash(text: String) {
    val dir = File(filesDir, "crash")
    dir.mkdirs()
    val f = File(dir, "crash_" + System.currentTimeMillis() + ".txt")
    f.writeText(text)
}

internal fun NyralApp.exportPendingCrashes() {
    // 单后台线程: 先上传云端(成功删源), 再对剩余源文件导出公共副本(失败保留源, 下次冷启动重试上传)
    Thread {
        // 崩溃上报开关(2026-10-21): 关闭时跳过上传与导出, 崩溃日志仅留私有目录
        if (!CrashReportConfig.enabled(this)) return@Thread
        try {
            val dir = File(filesDir, "crash")
            val marked = getSharedPreferences("crash_export", Context.MODE_PRIVATE)
            var files = dir.listFiles()?.filter { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_") || it.name.startsWith("frame_")) && it.name.endsWith(".txt") } ?: return@Thread
            if (files.isEmpty()) return@Thread
            // 1) 上传: 成功删源+标记; 失败保留源
            for (f in files) {
                if (marked.getBoolean("uploaded_" + f.name, false)) continue
                // 上次已被服务端拒(401/429): 不再重试, 只等导出, 避免每次冷启动白跑 4 次重试
                if (marked.getBoolean("authfailed_" + f.name, false)) continue
                if (uploadCrash(f)) {
                    marked.edit().putBoolean("uploaded_" + f.name, true).apply()
                    f.delete()
                }
            }
            // 2) 剩余源(上传失败/未尝试)导出副本到公共 Download/nyral_crash 供用户手动取, 不删源
            files = dir.listFiles()?.filter { it.isFile && (it.name.startsWith("crash_") || it.name.startsWith("anr_") || it.name.startsWith("frame_")) && it.name.endsWith(".txt") } ?: return@Thread
            for (f in files) {
                val key = "done_" + f.name
                if (marked.getBoolean(key, false)) continue
                if (exportToDownload(f)) marked.edit().putBoolean(key, true).apply()
            }
        } catch (ignored: Exception) {
        }
    }.apply { name = "crash-export-upload"; isDaemon = true }.start()
}

/**
 * 崩溃现场前 N 条日志。
 * 2026-11-10: 原先取 LogStore.snapshot()(纯内存环形缓冲), 进程一死缓存全丢, 线上报告里
 * recent log 只剩本次冷启动的一行 ModelUpdater.init, 完全无法定位。
 * 改取 history()(以落盘文件为权威历史 + 内存合并), 才能看到上次运行最后做了什么。
 */
internal fun NyralApp.recentLogs(max: Int = 40): String {
    return try {
        val list = try { LogStore.history(null) } catch (e: Exception) { LogStore.snapshot(null) }
        list.takeLast(max).joinToString("\n") { sanitizeLogLine(it.line()) }
    } catch (e: Exception) { "log unavailable" }
}

// 上传前清洗(2026-10-21): 守住 never PII 承诺——打码邮箱 / SSH user@host / URL query 参数值 / 绝对路径
private val emailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
private val userhostRegex = Regex("""[A-Za-z0-9_.\-]+@[A-Za-z0-9_.\-]+(?::\d+)?""")
private val queryParamValueRegex = Regex("""([?&][A-Za-z0-9_\-]+\s*=\s*)[^&\s\"'<>]+""")
private val absPathRegex = Regex("""(?:/[A-Za-z0-9_][A-Za-z0-9_.\-]*){2,}""")
private fun NyralApp.sanitizeLogLine(line: String): String {
    var s = line
    s = emailRegex.replace(s) { "[redacted]" }
    s = userhostRegex.replace(s) { "[redacted]" }
    s = queryParamValueRegex.replace(s) { m -> m.groupValues[1] + "[redacted]" }
    s = absPathRegex.replace(s) { "[redacted]" }
    return s
}

/**
 * 弱网上传(2026-10-20): 放宽超时 + 最多 attempts 次尝试, 指数退避(2s/4s/8s);
 * 全部失败返回 false, 由调用方保留源文件, 下次冷启动继续重试。
 */
private fun NyralApp.uploadCrash(f: File, attempts: Int = 4): Boolean {
    var last: Exception? = null
    for (i in 0 until attempts) {
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val body = f.readText()
            val req = Request.Builder()
                .url(UPLOAD_URL)
                .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .header("X-Auth-Token", CRASH_TOKEN)
                .header("X-Install-Id", installId)
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 200) return true
                // 服务端拒绝(401 token 不匹配 / 429 超配额): 原地重试无意义, 停止重试但【保留】本地日志——
                // 2026-11-06 修正: 原实现遇 401 直接 delete, 一旦包内 token 与服务端不一致(如本地构建占位符),
                // 用户崩溃证据被永久丢弃且无从排查; 现标记后跳过重试, 由下方导出流程留一份到 Download 供人工取回
                if (resp.code == 401 || resp.code == 429) {
                    LogStore.w("NyralApp", "崩溃上报被拒 HTTP " + resp.code + ", 保留本地副本: " + f.name)
                    getSharedPreferences("crash_export", Context.MODE_PRIVATE).edit()
                        .putBoolean("authfailed_" + f.name, true).apply()
                    return false
                }
                last = RuntimeException("http " + resp.code)
                Log.w("NyralApp", "upload crash http " + resp.code + " (attempt " + (i + 1) + "/" + attempts + ")")
            }
        } catch (e: Exception) {
            last = e
            Log.w("NyralApp", "upload crash failed (attempt " + (i + 1) + "/" + attempts + "): " + e.message)
        }
        if (i < attempts - 1) Thread.sleep(2000L shl i) // 2s, 4s, 8s 退避
    }
    Log.w("NyralApp", "upload crash give up after " + attempts + " attempts: " + (last?.message ?: "unknown"))
    return false
}

private fun NyralApp.exportToDownload(src: File): Boolean {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, src.name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/nyral_crash")
            }
            val uri: Uri? = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) return false
            contentResolver.openOutputStream(uri)?.use { os ->
                src.inputStream().use { it.copyTo(os) }
            }
            true
        } else {
            // Android 9 及以下: 直接写公共 Download(需 WRITE_EXTERNAL_STORAGE, 尽力而为)
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "nyral_crash")
            if (!dir.exists()) dir.mkdirs()
            src.copyTo(File(dir, src.name), overwrite = true)
            true
        }
    } catch (e: Exception) {
        Log.w("NyralApp", "export crash failed: " + e.message)
        false
    }
}


internal fun NyralApp.versionName(): String = try {
    packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
} catch (e: Exception) { "?" }

internal fun NyralApp.versionCode(): Int = try {
    if (Build.VERSION.SDK_INT >= 28) packageManager.getPackageInfo(packageName, 0).longVersionCode.toInt()
    else packageManager.getPackageInfo(packageName, 0).versionCode
} catch (e: Exception) { 0 }

internal fun NyralApp.now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
