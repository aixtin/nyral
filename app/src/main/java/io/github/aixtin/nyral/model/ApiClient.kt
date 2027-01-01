package io.github.aixtin.nyral.model

import io.github.aixtin.nyral.Diag as Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import io.github.aixtin.nyral.debug.key

/**
 * ApiClient: 统一 JSON 网络封装（2026-09-05 代码体检后新增；2026-11-29 迁移到 OkHttp）。
 *
 * OkHttp 迁移说明：
 *   - 原 HttpURLConnection 手写样板（超时/流读取/错误流分流/连接清理）由 OkHttp 接管，
 *     客户端进程内单例，连接池与 TLS 会话自动复用。
 *   - 对外 API（postJson/getJson/bearer/HttpError）与语义保持不变，调用点无需改动。
 *   - 每次请求可传 connectMs/readMs 覆盖超时（OkHttp 按请求派生 client，不共享实例）。
 *   - 非 2xx 语义与原来一致：返回 Result.failure(HttpError(code, body))，body 为响应体原文(截断)。
 *   - 流式 SSE 主对话链路(LocalEngine)、文件上传/下载、MCP 长连接暂不在此列，后续批次迁移。
 *
 * 典型用法：
 *   ApiClient.postJson(url, body, headers = ApiClient.bearer(key), readMs = 20_000)
 *     .getOrElse { throw /* 或就地处理 */ }; 错误对象可用 as? ApiClient.HttpError 得到 code+body。
 */
object ApiClient {

    private const val TAG = "ApiClient"

    /** 进程内共享客户端：连接池/线程池复用，默认超时取各调用点最常见的值。 */
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private const val MAX_BODY_LOG = 300

    /** 非 2xx 响应：code 为状态码，body 为响应体原文(截断)。 */
    class HttpError(val code: Int, val body: String) :
        RuntimeException("HTTP $code: ${body.take(MAX_BODY_LOG)}")

    /** 构造 Bearer 鉴权头。 */
    fun bearer(token: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $token")

    /** POST JSON body，解析响应为 JSONObject。 */
    fun postJson(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        connectMs: Int = 10_000,
        readMs: Int = 60_000,
    ): Result<JSONObject> =
        request("POST", url, body, headers, connectMs, readMs) { JSONObject(it) }

    /** GET 并解析响应为 JSONObject。 */
    fun getJson(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectMs: Int = 10_000,
        readMs: Int = 15_000,
    ): Result<JSONObject> =
        request("GET", url, null, headers, connectMs, readMs) { JSONObject(it) }

    private fun clientFor(connectMs: Int, readMs: Int): OkHttpClient =
        if (connectMs == 10_000 && readMs == 60_000) baseClient else
            baseClient.newBuilder()
                .connectTimeout(connectMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(readMs.toLong(), TimeUnit.MILLISECONDS)
                .build()

    private fun <T> request(
        method: String,
        url: String,
        body: String?,
        headers: Map<String, String>,
        connectMs: Int,
        readMs: Int,
        parse: (String) -> T,
    ): Result<T> = try {
        val builder = Request.Builder().url(url)
        when (method) {
            "POST" -> builder.post(
                (body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
            )
            else -> builder.get()
        }
        if (headers.containsKey("Accept").not()) builder.header("Accept", "application/json")
        headers.forEach { (k, v) -> builder.header(k, v) }

        clientFor(connectMs, readMs).newCall(builder.build()).execute().use { resp ->
            val code = resp.code
            val respBody = resp.body?.string() ?: ""
            Log.w(TAG, "$method $url -> $code")
            if (code !in 200..299) {
                Log.w(TAG, "  非2xx body len=${respBody.length} (M6 脱敏)")
                return Result.failure(HttpError(code, respBody))
            }
            try {
                Result.success(parse(respBody))
            } catch (e: Exception) {
                Result.failure(RuntimeException("响应解析失败: ${e.message}", e))
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "$method $url 请求异常: ${e.message}")
        Result.failure(e)
    }
}
