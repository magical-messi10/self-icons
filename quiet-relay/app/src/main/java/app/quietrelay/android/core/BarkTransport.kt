package app.quietrelay.android.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

enum class SubmitKind { ACCEPTED, REJECTED, RETRYABLE_REJECT, UNCERTAIN }
data class SubmitResult(val kind: SubmitKind, val retryAfterMillis: Long = 0L)

class BarkTransport private constructor(private val destination: HttpUrl) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // OkHttp can otherwise immediately reissue a 503 with Retry-After: 0.
            if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
        }
        .callTimeout(10, TimeUnit.SECONDS).connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS).build()

    fun send(encoded: String, register: ((() -> Unit) -> Boolean) = { true }): SubmitResult {
        val request = Request.Builder().url(destination)
            .post(encoded.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val call = client.newCall(request)
        if (!register(call::cancel)) return SubmitResult(SubmitKind.UNCERTAIN)
        return try {
            call.execute().use { reply ->
                val code = reply.code
                if (code == 429) {
                    val delay = reply.header("Retry-After")?.toLongOrNull()?.takeIf { it in 0..55 } ?: return@use SubmitResult(SubmitKind.REJECTED)
                    return@use SubmitResult(SubmitKind.RETRYABLE_REJECT, (delay * 1000).coerceAtLeast(1000))
                }
                if (!reply.isSuccessful) return@use SubmitResult(if (code >= 500) SubmitKind.UNCERTAIN else SubmitKind.REJECTED)
                val bytes = reply.peekBody(8193).bytes()
                if (bytes.isEmpty() || bytes.size > 8192) return@use SubmitResult(SubmitKind.UNCERTAIN)
                val biz = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)).getInt("code") }.getOrNull()
                val kind = when {
                    biz == 200 -> SubmitKind.ACCEPTED
                    biz in 400..499 -> SubmitKind.REJECTED
                    else -> SubmitKind.UNCERTAIN
                }
                SubmitResult(kind)
            }
        } catch (_: IOException) {
            SubmitResult(SubmitKind.UNCERTAIN)
        } catch (_: IllegalArgumentException) {
            SubmitResult(SubmitKind.REJECTED)
        }
    }

    companion object {
        fun official() = BarkTransport("https://api.day.app/push".toHttpUrl())
        internal fun forUnitTest(address: HttpUrl) = BarkTransport(address)
    }
}
