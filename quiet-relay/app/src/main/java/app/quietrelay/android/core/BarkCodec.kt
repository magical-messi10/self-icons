package app.quietrelay.android.core

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

object BarkCodec {
    private val routeShape = Regex("[A-Za-z0-9_-]{10,128}")
    private val aesShape = Regex("[!-~]{32}")
    fun validRouteKey(value: String): Boolean = routeShape.matches(value)
    fun parseRouteKey(raw: String): String? {
        val trimmed = raw.trim()
        if (validRouteKey(trimmed)) return trimmed
        // Only the official service is supported. Never silently retarget a self-hosted URL.
        val url = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        if (!url.scheme.equals("https", true) || !url.host.equals("api.day.app", true) ||
            url.rawUserInfo != null || url.port !in setOf(-1, 443)) return null
        return url.rawPath?.removePrefix("/")?.substringBefore("/")?.takeIf(::validRouteKey)
    }
    fun validContentKey(value: String): Boolean = aesShape.matches(value)
    fun encode(deviceKey: String, key: String, nonce: String, content: DisplayMessage): String {
        require(validRouteKey(deviceKey) && validContentKey(key) && Nonces.valid(nonce))
        val icon = content.privateIcon?.url ?: content.appLogo?.takeIf(AppLogos::accepts)
        val plaintext = ("{\"title\":" + JSONObject.quote(content.title) +
            ",\"body\":" + JSONObject.quote(content.body) +
            (icon?.let { ",\"icon\":" + JSONObject.quote(it) } ?: "") + "}").toByteArray(Charsets.UTF_8)
        val keyBytes = key.toByteArray(Charsets.US_ASCII)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonce.toByteArray(Charsets.US_ASCII)))
            val ciphertext = Base64.getEncoder().encodeToString(c.doFinal(plaintext))
            return JSONObject().put("device_key", deviceKey).put("ciphertext", ciphertext)
                .put("iv", nonce).toString()
        } finally {
            plaintext.fill(0)
            keyBytes.fill(0)
        }
    }
}

object Nonces {
    private const val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_-"
    const val limit = 16_777_216
    private val secure = SecureRandom()
    fun prefix(): String = "A" + randomText(7)
    fun generatedContentKey(): String = randomText(32)
    fun valid(value: String): Boolean = value.length == 12 && value.all { it in alphabet }
    private fun randomText(size: Int) = buildString(size) { repeat(size) { append(alphabet[secure.nextInt(alphabet.length)]) } }
    // Android reserves a durable per-pair counter before constructing the wire payload.
    // Desktop Gate 0 uses D, so it never collides with Android's A namespace.
    fun encode(prefix: String, counter: Int): String {
        require(prefix.length == 8 && prefix[0] == 'A' && prefix.all { it in alphabet } && counter in 0 until limit)
        return prefix + buildString(4) {
            for (shift in 18 downTo 0 step 6) append(alphabet[(counter ushr shift) and 63])
        }
    }
}
