package app.quietrelay.android

import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AvatarCandidateTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val synthetic = "fixture_avatar_only_key_0123456789"
    @Test fun savingDoesNotExposeCredentialsOrReuseAcrossOrigin() {
        val context = object : ContextWrapper(app) {
            private val namespace = "offline_avatar_" + UUID.randomUUID()
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                super.getSharedPreferences(namespace, mode)
        }
        val store = RelayStore(context)
        assertNull(store.avatar())
        assertTrue(store.setAvatar("https://fixture-owner.example", synthetic, false))
        assertFalse(store.avatar()!!.enabled)
        val sealed = context.getSharedPreferences("relay_v1", Context.MODE_PRIVATE).getString("avatar_scope_v1", "")!!
        assertFalse(sealed.contains(synthetic))
        assertFalse(sealed.contains("fixture-owner"))
        assertFalse(store.setAvatar("https://unrelated.example", "", true))
        assertTrue(store.setAvatar("https://fixture-owner.example", "", true))
        assertTrue(store.avatar()!!.enabled)
        assertTrue(store.forgetAvatar())
        assertNull(store.avatar())
    }

    @Test fun realExtractorUsesLatestSenderAndDoesNotLoadContentUriOrStaleGroupMember() {
        val older = Person.Builder().setName("Fixture One").setIcon(tile(Color.BLUE)).build()
        val newer = Person.Builder().setName("Fixture Two").setIcon(tile(Color.GREEN)).build()
        val jpeg = NoticeAvatar.extract(app, notification(false, older, newer))
        assertNotNull(jpeg)
        val result = android.graphics.BitmapFactory.decodeByteArray(jpeg!!, 0, jpeg.size)
        assertEquals(64, result.width)
        assertTrue(Color.green(result.getPixel(31, 31)) > 200)
        val pointer = Person.Builder().setName("Fixture URI").setIcon(Icon.createWithContentUri("content://offline.invalid/image")).build()
        assertNull(NoticeAvatar.extract(app, notification(false, older, pointer)))
        assertNull(NoticeAvatar.extract(app, notification(true, older, newer)))
    }

    @Test fun expandedChatUsesLongBodyAndLocalLargeIcon() {
        val n = Notification.Builder(app, "fixture").setSmallIcon(android.R.drawable.ic_dialog_email)
            .setCategory(Notification.CATEGORY_MESSAGE).setContentText("short")
            .setStyle(Notification.BigTextStyle().bigText("long body fixture"))
            .setLargeIcon(tile(Color.RED)).build()
        assertEquals("long body fixture", RelayNotificationListener().latestMessage(n).text)
        assertNotNull(NoticeAvatar.extract(app, n))
        val red = Person.Builder().setName("Group Member").setIcon(tile(Color.RED)).build()
        val group = Notification.Builder(app, "fixture").setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(Notification.MessagingStyle(red).setConversationTitle("Group").setGroupConversation(true)
                .addMessage("body", 10L, red)).setLargeIcon(tile(Color.RED)).build()
        assertNull(NoticeAvatar.extract(app, group))
    }

    private fun tile(color: Int): Icon = Icon.createWithBitmap(Bitmap.createBitmap(48,48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
    private fun notification(group: Boolean, older: Person, newer: Person): Notification {
        val style = Notification.MessagingStyle(Person.Builder().setName("Fixture Self").build()).setGroupConversation(group)
        if(group) style.setConversationTitle("Fixture Group")
        style.addMessage("Sample one", 1, older)
        style.addMessage("Sample two", 2, newer)
        return Notification.Builder(app, "fixture").setSmallIcon(android.R.drawable.ic_dialog_email).setStyle(style).build()
    }
}

@RunWith(AndroidJUnit4::class)
class AvatarSettingsUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @Test fun enablingNeedsOwnerOriginAndExplicitSetup() {
        ui.onNodeWithTag("tab-rules").performClick()
        ui.onNodeWithText("通知显示").performClick()
        ui.onNodeWithText("微信头像").performClick()
        ui.onNodeWithText("自己的 HTTPS 图源", substring = false).assertIsDisplayed()
        ui.onNodeWithText("保存图源", substring = false).assertIsNotEnabled()
        ui.onNodeWithText("取消", substring = false).performClick()
    }
}
