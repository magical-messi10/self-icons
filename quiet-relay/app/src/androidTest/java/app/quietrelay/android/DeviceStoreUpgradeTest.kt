package app.quietrelay.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.quietrelay.android.core.*
import app.quietrelay.android.core.PhoneState
import app.quietrelay.android.core.RelayTarget
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceStoreUpgradeTest {
    private fun isolated(): Context {
        val name = "offline_fixture_" + UUID.randomUUID()
        return object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(nameIgnored: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(name, mode)
        }
    }
    private val mockKey = "0123456789ABCDEFGHIJKLMNOPQRSTUV"

    @Test fun legacy_target_verification_rules_and_nonce_migrate_without_decrypting_or_resetting() {
        val context = isolated()
        val p = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE)
        p.edit().putString("target", "PHONE").putString("vault", "sealed-legacy-fixture")
            .putBoolean("verified_locked", true).putBoolean("verified_unlocked", true)
            .putBoolean("enabled", true).putBoolean("locked_only", false)
            .putInt("nonce_counter", 413).putString("nonce_prefix", "A1234567")
            .putLong("revision", 19).putString("rules", """{"com.example.chat":"REMINDER"}""").commit()
        val first = RelayStore(context).read()
        assertEquals(RelayTarget.PHONE, first.primary!!.route)
        assertTrue(first.verified)
        assertTrue(first.enabled)
        assertFalse(first.lockedOnly)
        assertFalse(first.logosEnabled)
        assertEquals(19L,first.revision)
        assertEquals(Mode.REMINDER, first.rules["com.example.chat"])
        assertEquals(413, p.getInt("nonce_counter", -1))
        val row = JSONObject(p.getString("device_book_v2", "{}")!!).getJSONArray("devices").getJSONObject(0)
        assertEquals("sealed-legacy-fixture", row.getString("vault"))
        assertFalse(p.contains("vault"))
        assertEquals(first, RelayStore(context).read())
    }

    @Test fun real_vault_configuration_switch_and_rotation_remain_independent() {
        val c = isolated()
        val store = RelayStore(c)
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.PHONE, "iPhone", "dummy_phone_route_01", mockKey))
        val phone = store.read().primary!!
        assertTrue(store.markVerified(phone.id, phone.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(phone.id, phone.keyVersion, PhoneState.UNLOCKED))
        assertTrue(store.setRule("com.example.chat", Mode.REMINDER))
        assertTrue(store.enable(store.read().revision, true))
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.WATCH, "手表", "dummy_watch_route_01", mockKey))
        val watch = store.read().book.devices.last()
        assertEquals(phone.id, store.read().primary!!.id)
        assertTrue(store.read().enabled)
        assertEquals(SaveDeviceResult.DUPLICATE, store.saveDevice(null, RelayTarget.WATCH, "重复", "dummy_phone_route_01", mockKey))
        assertTrue(store.markVerified(watch.id, watch.keyVersion, PhoneState.LOCKED))
        assertTrue(store.markVerified(watch.id, watch.keyVersion, PhoneState.UNLOCKED))
        assertTrue(store.choosePrimary(watch.id))
        assertTrue(store.read().enabled)
        assertEquals(SaveDeviceResult.SAVED,store.saveDevice(phone.id, RelayTarget.PHONE, "收件手机", null, null))
        assertTrue(store.read().book.find(phone.id)!!.verified)
        assertEquals(SaveDeviceResult.SAVED,store.saveDevice(phone.id, RelayTarget.PHONE, "收件手机", null, "ABCDEFGHIJKLMNOPQRSTUV0123456789"))
        assertFalse(store.read().book.find(phone.id)!!.verified)
        assertTrue(store.read().book.find(watch.id)!!.verified)
        assertTrue(store.available(watch.id,false))
        assertFalse(store.read().enabled)
        assertEquals(watch.id, store.read().primary!!.id)
        assertFalse(store.choosePrimary(watch.id))
        assertTrue(store.available(watch.id,true))
        assertTrue(store.read().book.find(watch.id)!!.verified)
        assertFalse(store.read().enabled)
        assertFalse(c.getSharedPreferences("relay_v1", Context.MODE_PRIVATE).getString("device_book_v2","")!!.contains("dummy_watch_route_01"))
    }

    @Test fun noProbeNeededAndFiltersPersistWithoutPlaintext() {
        val context = isolated()
        val store = RelayStore(context)
        assertEquals(SaveDeviceResult.SAVED, store.saveDevice(null, RelayTarget.WATCH, "Test",
            "https://api.day.app/syntheticDevice12/test", mockKey))
        assertFalse(store.read().verified)
        val sms = SmsGuard.configuration("fixture.sms", "", true, false, false)!!
        assertTrue(store.setSms(sms))
        assertTrue(store.enable(store.read().revision, true))
        val rev = store.read().revision
        assertTrue(store.logos(true))
        assertEquals(rev,store.read().revision)
        assertNotNull(store.envelope(rev, DisplayMessage("Test", "Fixture")))
        val filters = FilterOptions(true, keywords = setOf("fixtureTest"), blockedSenders = setOf("example contact"))
        assertTrue(store.setFilters(filters))
        val raw = context.getSharedPreferences("relay_v1",0).getString("filters_v1","")!!
        assertFalse(raw.contains("fixtureTest"))
        assertFalse(raw.contains("example contact"))
        val fresh = RelayStore(context)
        assertEquals(filters, fresh.read().filters)
        assertTrue(fresh.read().enabled)
        assertFalse(fresh.read().sms.limited)
        assertTrue(fresh.credentialIssues().isEmpty())
        val device = fresh.read().primary!!
        assertEquals(SaveDeviceResult.SAVED,fresh.saveDevice(device.id,device.route,"Test",null,"X".repeat(32)))
        assertFalse(fresh.read().enabled)
        assertTrue(fresh.enable(fresh.read().revision,true))
        val revealed = fresh.readCredentials(device.id)!!
        assertEquals("syntheticDevice12", revealed.routeKey)
        assertEquals("X".repeat(32), revealed.contentKey)
        assertEquals("synt••••ce12", fresh.previewCredentials(device.id)!!.routeKey)
        assertEquals(SaveDeviceResult.SAVED, fresh.saveDevice(device.id, RelayTarget.PHONE, "Test", null, null))
        assertEquals(RelayTarget.PHONE, fresh.read().primary!!.route)
        assertEquals("X".repeat(32), fresh.readCredentials(device.id)!!.contentKey)
    }
}
