package app.quietrelay.android.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class AvatarSettings(val origin: HttpUrl, val uploadKey: String, val enabled: Boolean) {
    companion object {
        private val keyShape = Regex("[A-Za-z0-9_-]{32,128}")
        fun parse(originRaw: String, key: String, enabled: Boolean): AvatarSettings? {
            if (originRaw.length > 260 || key.length > 128 || !keyShape.matches(key)) return null
            val url = originRaw.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.encodedPath != "/" || url.query != null || url.fragment != null) return null
            return AvatarSettings(url, key, enabled)
        }
    }
}

/** Only issued by the validated avatar response. Public app logos remain a separate allowlist. */
class PrivateIcon internal constructor(internal val url: String) {
    companion object {
        internal const val maxBytes = 8192
        private val idShape = Regex("[A-Za-z0-9_-]{32}")
        internal fun from(origin: HttpUrl, id: String): PrivateIcon? = id.takeIf(idShape::matches)?.let {
            PrivateIcon(origin.newBuilder().addPathSegment("v1").addPathSegment("icons").addPathSegment(it).build().toString())
        }
    }
}

internal class AvatarTransport(private val client: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(1800, TimeUnit.MILLISECONDS).connectTimeout(1000, TimeUnit.MILLISECONDS)
    .readTimeout(1200, TimeUnit.MILLISECONDS).writeTimeout(1200, TimeUnit.MILLISECONDS)
    .build()) {

    fun put(avatar: AvatarSettings, jpeg: ByteArray, register: ((() -> Unit) -> Boolean)): PrivateIcon? {
        if (jpeg.size !in 32..PrivateIcon.maxBytes || jpeg[0] != 0xff.toByte() || jpeg[1] != 0xd8.toByte()) return null
        val request = Request.Builder().url(avatar.origin.newBuilder().addPathSegment("v1").addPathSegment("icons").build())
            .header("Authorization", "Bearer " + avatar.uploadKey)
            .post(jpeg.toRequestBody("image/jpeg".toMediaType())).build()
        val call = client.newCall(request)
        if (!register(call::cancel)) return null
        return try {
            call.execute().use { response ->
                if (response.code != 201) return null
                val raw = response.peekBody(513).bytes()
                if (raw.size !in 1..512) return null
                val id = JSONObject(String(raw, Charsets.UTF_8)).getString("id")
                PrivateIcon.from(avatar.origin, id)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
    }
}
