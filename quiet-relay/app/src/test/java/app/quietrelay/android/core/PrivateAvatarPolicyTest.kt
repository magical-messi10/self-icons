package app.quietrelay.android.core

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrivateAvatarPolicyTest {
    private val token = "fictional_upload_secret_001234567890"
    private fun config() = AvatarSettings.parse("https://owner-avatar.example:8443", token, true)!!

    @Test fun acceptsOnlyHttpsOriginsWithoutEmbeddedSecretsOrPaths() {
        for (host in listOf("http://a.example", "https://a.example/public", "https://a.example/?secret=x",
            "https://user@a.example", "https://a.example/#fragment"))
            assertNull(AvatarSettings.parse(host, token, true))
        assertNull(AvatarSettings.parse("https://a.example", "short", true))
        assertEquals("owner-avatar.example", config().origin.host)
    }

    @Test fun referenceKeepsSameHostAndRejectsExternalLinksOrAlternatePaths() {
        val id = "ABCDEFGHIJKLMNOPQRSTUVWXYZ123456"
        val href = PrivateIcon.from(config().origin, id)?.url
        assertEquals("https://owner-avatar.example:8443/v1/icons/"+id, href)
        assertNull(PrivateIcon.from(config().origin, "https://other.example/icon.jpg"))
        assertNull(PrivateIcon.from(config().origin, "../anything"))
    }

    @Test fun encryptedAvatarReplacesTheOneIconFieldAndNeverExposesEndpointOrKey() {
        val id = "ABCDEFGHIJKLMNOPQRSTUVWXYZ123456"
        val icon = PrivateIcon.from(config().origin, id)!!
        val logo = AppLogos.urlFor("com.tencent.mm", true)!!
        val key = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
        val nonce = "A12345670000"
        val wire = BarkCodec.encode("example_device_valid", key, nonce, DisplayMessage("Fixture", "Image sample", logo, icon))
        assertFalse(wire.contains("owner-avatar.example"))
        assertFalse(wire.contains(token))
        assertFalse(wire.contains(logo))
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), GCMParameterSpec(128,nonce.toByteArray()))
        val cipher = Base64.getDecoder().decode(JSONObject(wire).getString("ciphertext"))
        val inner = JSONObject(String(c.doFinal(cipher), Charsets.UTF_8))
        assertEquals(icon.url, inner.getString("icon"))
        assertFalse(inner.has("avatar"))
        assertFalse(inner.has("isArchive"))
        assertEquals(3, inner.length())
    }
}
