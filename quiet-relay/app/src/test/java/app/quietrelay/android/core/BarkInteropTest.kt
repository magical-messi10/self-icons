package app.quietrelay.android.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BarkInteropTest {
    private val asciiKey = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".take(32)
    private val nonce = "A12345670000"
    private val payload = DisplayMessage("无隐私测试", "合成样本 123456")

    @Test fun field_shape_and_CryptoSwift_format_are_interoperable() {
        val e = BarkCodec.encode("fake_route_key_1234", asciiKey, nonce, payload)
        val out = JSONObject(e)
        assertEquals(setOf("device_key", "ciphertext", "iv"), out.keys().asSequence().toSet())
        assertEquals("fake_route_key_1234", out.getString("device_key"))
        assertFalse(out.has("isArchive"))
        assertEquals(nonce, out.getString("iv"))
        assertFalse(e.contains("无隐私"))
        val encrypted = Base64.getDecoder().decode(out.getString("ciphertext"))
        val expected = "RFDe2GfJ2n1I9jbnBhvOoAH8xZiICVVmsSd9MUd4+dsab1OLYOo+TZ8DakXEtB+n+Nagmr9Tg/I9K4BRI83niMS4i3Xyi6M3"
        assertEquals(expected, out.getString("ciphertext"))
        val decipher = Cipher.getInstance("AES/GCM/NoPadding")
        decipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(asciiKey.toByteArray(Charsets.US_ASCII), "AES"), GCMParameterSpec(128, nonce.toByteArray()))
        val decoded = JSONObject(String(decipher.doFinal(encrypted), Charsets.UTF_8))
        assertEquals(payload.title, decoded.getString("title"))
        assertEquals(payload.body, decoded.getString("body"))
        assertFalse(decoded.has("isArchive"))

        encrypted[0] = (encrypted[0].toInt() xor 1).toByte()
        decipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(asciiKey.toByteArray(Charsets.US_ASCII), "AES"), GCMParameterSpec(128, nonce.toByteArray()))
        assertThrows(javax.crypto.AEADBadTagException::class.java) { decipher.doFinal(encrypted) }
    }

    @Test fun trusted_logo_stays_inside_ciphertext_and_private_or_unknown_images_are_excluded() {
        val logo = AppLogos.urlFor("com.tencent.mm", true)!!
        val device = "fake_route_key_1234"
        fun decryptInner(encoded: String): JSONObject {
            val out = JSONObject(encoded)
            assertFalse(out.has("icon"))
            assertFalse(encoded.contains("github"))
            assertFalse(encoded.contains("com.tencent.mm"))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(asciiKey.toByteArray(Charsets.US_ASCII), "AES"),
                GCMParameterSpec(128, nonce.toByteArray()))
            return JSONObject(String(cipher.doFinal(Base64.getDecoder().decode(out.getString("ciphertext"))), Charsets.UTF_8))
        }
        assertEquals(logo, decryptInner(BarkCodec.encode(device, asciiKey, nonce, payload.copy(appLogo = logo))).getString("icon"))
        assertFalse(decryptInner(BarkCodec.encode(device, asciiKey, nonce, payload)).has("icon"))
        assertFalse(decryptInner(BarkCodec.encode(device, asciiKey, nonce, payload.copy(appLogo = "https://example.com/avatar.png"))).has("icon"))
    }

    @Test fun no_shorter_key_or_silent_different_mode_is_accepted() {
        assertThrows(IllegalArgumentException::class.java) { BarkCodec.encode("valid_key_123", "too-short", nonce, payload) }
        assertThrows(IllegalArgumentException::class.java) { BarkCodec.encode("valid_key_123", asciiKey, "fixed", payload) }
        assertThrows(IllegalArgumentException::class.java) { BarkCodec.encode("https://api.day.app/foo", asciiKey, nonce, payload) }
    }

    @Test fun single_destination_uses_fixed_request_path_with_no_plaintext_or_redirect_replay() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/moved"))
            val transport = BarkTransport.forUnitTest(server.url("/push"))
            val result = transport.send(BarkCodec.encode("fake_route_key_1234", asciiKey, nonce, payload))
            assertEquals(SubmitKind.REJECTED, result.kind)
            assertEquals(1, server.requestCount)
            val received = server.takeRequest()
            assertEquals("POST", received.method)
            assertEquals("/push", received.path)
            assertFalse(received.body.readUtf8().contains("合成"))
        }
    }

    @Test fun service_acceptance_and_explicitly_retryable_rejection_are_distinct() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"code":200,"message":"success"}"""))
            server.enqueue(MockResponse().setBody("""{"code":400,"message":"business rejection"}"""))
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2"))
            val transport = BarkTransport.forUnitTest(server.url("/push"))
            val wire = BarkCodec.encode("fake_route_key_1234", asciiKey, nonce, payload)
            assertEquals(SubmitKind.ACCEPTED, transport.send(wire).kind)
            assertEquals(SubmitKind.REJECTED, transport.send(wire).kind)
            val rejection = transport.send(wire)
            assertEquals(SubmitKind.RETRYABLE_REJECT, rejection.kind)
            assertEquals(2000L, rejection.retryAfterMillis)
        }
    }

    @Test fun encoded_nonce_counter_advances_within_the_reserved_alphabet() {
        assertEquals("A12345670000", Nonces.encode("A1234567", 0))
        assertEquals("A12345670001", Nonces.encode("A1234567", 1))
        assertEquals("A12345670010", Nonces.encode("A1234567", 64))
        assertThrows(IllegalArgumentException::class.java) { Nonces.encode("A1234567", Nonces.limit) }
    }
    @Test fun server_error_is_not_replayed_or_mistaken_for_delivery() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody("""{"code":200}"""))
            val transport = BarkTransport.forUnitTest(server.url("/push"))
            val result = transport.send(BarkCodec.encode("fake_route_key_1234", asciiKey, nonce, payload))
            assertEquals(SubmitKind.UNCERTAIN, result.kind)
            assertEquals(1, server.requestCount)
        }
    }
}
