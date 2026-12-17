package app.quietrelay.android.core

import org.junit.Assert.*
import org.junit.Test

class DeviceDirectoryTest {
    private val phone = Destination("p", RelayTarget.PHONE, "我的 iPhone", lockedChecked = true, unlockedChecked = true)
    private val watch = Destination("w", RelayTarget.WATCH, "我的表", lockedChecked = true, unlockedChecked = true)
    private val book = DeviceBook().save(phone)!!.save(watch)!!

    @Test fun two_verified_devices_never_create_two_delivery_targets() {
        assertEquals(phone, book.selectedForDelivery())
        assertEquals(watch, book.select("w")!!.selectedForDelivery())
        assertEquals(phone, book.find("p"))
        assertEquals(watch, book.find("w"))
    }
    @Test fun disabling_or_removing_primary_does_not_select_another() {
        val disabled = book.save(phone.copy(available = false))!!
        assertNull(disabled.selectedForDelivery())
        assertNull(disabled.select("p"))
        assertEquals("p", disabled.primaryId)
        val removed = book.remove("p")
        assertNull(removed.selectedForDelivery())
        assertEquals(watch, removed.find("w"))
    }
    @Test fun credentials_change_only_invalidate_that_devices_verification() {
        val changed = book.save(watch.rotated())!!
        assertEquals(2L, changed.find("w")!!.keyVersion)
        assertFalse(changed.find("w")!!.verified)
        assertEquals(phone, changed.selectedForDelivery())
        assertEquals("w", changed.select("w")!!.selectedForDelivery()?.id)
        assertFalse(changed.find("w")!!.verified)
        assertTrue(changed.find("p")!!.verified)
    }
    @Test fun renaming_switching_or_reenabling_preserves_verification() {
        val named = book.save(watch.copy(name = "外出用"))!!.select("w")!!
        val stepped = named.save(named.find("w")!!.copy(available = false))!!
        val restored = stepped.save(stepped.find("w")!!.copy(available = true))!!
        assertTrue(restored.selectedForDelivery()!!.verified)
        assertEquals("外出用", restored.selectedForDelivery()!!.name)
    }
    @Test fun system_sms_is_classified_without_hiding_normal_system_apps() {
        val discovered = setOf("com.vendor.application.inbox")
        assertEquals(SourceLimit.SMS, SourcePolicy.classify("com.vendor.application.inbox", discovered))
        assertEquals(SourceLimit.SMS, SourcePolicy.classify("com.android.messaging", emptySet()))
        assertEquals(SourceLimit.SMS, SourcePolicy.classify("com.android.mms.service", emptySet()))
        assertEquals(SourceLimit.NONE, SourcePolicy.classify("com.vendor.systemcalendar", discovered))
        assertEquals(SourceLimit.NONE, SourcePolicy.classify("com.example.multipurpose.messaging", discovered))
        assertEquals(SourceLimit.SYSTEM, SourcePolicy.classify("com.android.systemui", discovered))
    }
    @Test fun app_logos_allow_only_exact_public_sources_and_are_optional() {
        val icon = AppLogos.urlFor("com.tencent.mm", true)!!
        assertTrue(icon.startsWith("https://raw.githubusercontent.com/magical-messi10/self-icons/"))
        assertTrue(AppLogos.accepts(icon))
        assertNull(AppLogos.urlFor("com.tencent.mm", false))
        assertEquals(AppLogos.urlFor("com.android.mms", true), AppLogos.urlFor("fixture.messages", true, sms = true))
        assertEquals(AppLogos.urlFor("com.android.mms", true), AppLogos.urlFor("com.android.mms.service", true))
        assertNull(AppLogos.urlFor("fixture.messages", false, sms = true))
        assertNull(AppLogos.urlFor("fixture.messages", true))
        assertNull(AppLogos.urlFor("com.tencent.MM", true))
        assertNull(AppLogos.urlFor("com.tencent.mm/../../portrait.jpg", true))
        assertFalse(AppLogos.accepts("https://example.com/private-avatar.png"))
    }
}
