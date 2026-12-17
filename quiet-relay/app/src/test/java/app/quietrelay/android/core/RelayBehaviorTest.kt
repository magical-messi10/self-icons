package app.quietrelay.android.core

import org.junit.Assert.*
import org.junit.Test

class RelayBehaviorTest {
    private val pkg = "com.example.chat"
    private val event = NoticeHeader("android-internal-key", pkg, false, false, "msg")
    private fun policy(mode: Mode = Mode.REMINDER) = Policy(true, true, true, true, true, mapOf(pkg to mode))
    private val locked = DeviceState(interactive = true, deviceLocked = true)
    private val sample = MessageInput("SYNTHETIC_AUTHOR", "SYNTHETIC_TEXT", 120L)

    @Test fun new_installation_and_unverified_target_fail_closed() {
        assertFalse(RelayRules.canInspect(event, Policy(), locked))
        assertFalse(RelayRules.canInspect(event, policy().copy(verified = false), locked))
        assertFalse(RelayRules.canInspect(event, policy().copy(accessGranted = false), locked))
        assertFalse(RelayRules.canInspect(event, policy().copy(listenerConnected = false), locked))
        assertFalse(RelayRules.canInspect(event.copy(source = "com.example.other"), policy(), locked))
    }

    @Test fun only_screenoff_or_authlocked_signals_allow_when_enabled() {
        assertTrue(RelayRules.canInspect(event, policy(), DeviceState(false, false)))
        assertTrue(RelayRules.canInspect(event, policy(), locked))
        assertFalse(RelayRules.canInspect(event, policy(), DeviceState(true, false)))
        assertFalse(RelayRules.canInspect(event, policy(), DeviceState(null, null)))
        assertTrue(RelayRules.canInspect(event, policy().copy(lockedOnly = false), DeviceState(null, null)))
    }

    @Test fun restricted_sources_workprofile_copies_and_nonmessages_do_not_pass() {
        listOf(
            event.copy(source = "com.android.messaging"), event.copy(source = "com.unionpay"),
            event.copy(category = "call"), event.copy(summary = true), event.copy(ongoing = true),
            event.copy(currentProfile = false)
        ).forEach { candidate ->
            val configured = policy().copy(rules = mapOf(candidate.source to Mode.FULL))
            assertFalse(candidate.toString(), RelayRules.canInspect(candidate, configured, locked))
        }
    }

    @Test fun minimal_and_sensitive_cases_never_use_source_text() {
        assertEquals(RelayRules.generic, RelayRules.message(Mode.REMINDER, sample))
        assertEquals(DisplayMessage("SYNTHETIC_AUTHOR", "SYNTHETIC_TEXT"), RelayRules.message(Mode.FULL, sample))
        assertEquals(RelayRules.generic, RelayRules.message(Mode.FULL, MessageInput("", "验证码 123456", null)))
        assertEquals(RelayRules.generic, RelayRules.message(Mode.FULL, MessageInput("验证码", "123456", null)))
        assertEquals(RelayRules.generic, RelayRules.message(Mode.FULL, MessageInput("", "123456", null)))
        assertEquals(RelayRules.generic, RelayRules.message(Mode.FULL, MessageInput("", "", null)))
        assertEquals("工单 408: https://example.com/x", RelayRules.message(Mode.FULL, MessageInput("", "工单 408: https://example.com/x", null)).body)
    }

    @Test fun same_key_repeat_is_suppressed_while_real_updates_and_other_notices_pass() {
        val guard = DuplicateGuard()
        assertTrue(guard.accept(event, sample, 10L))
        assertFalse(guard.accept(event, sample, 20L))
        val newer = sample.copy(text = "SYNTHETIC_NEW_MESSAGE")
        assertTrue(guard.accept(event, newer, 30L))
        assertFalse(guard.accept(event, sample, 40L))
        assertTrue(guard.accept(event.copy(key = "other-key"), sample, 50L))
        assertTrue(guard.accept(event, sample.copy(messageTime = 121L), 55L))
        assertTrue(guard.accept(event, sample, 100_000L))
    }
    @Test fun wrong_actual_destination_never_marks_watch_verified() {
        assertFalse(VerificationRules.canMark(RelayTarget.WATCH, PhoneState.UNLOCKED, ObservedTarget.PHONE, true))
        assertFalse(VerificationRules.canMark(RelayTarget.WATCH, PhoneState.LOCKED, ObservedTarget.WATCH, false))
        assertTrue(VerificationRules.canMark(RelayTarget.WATCH, PhoneState.LOCKED, ObservedTarget.WATCH, true))
        assertFalse(VerificationRules.canMark(RelayTarget.PHONE, PhoneState.UNLOCKED, ObservedTarget.WATCH, false))
        assertTrue(VerificationRules.canMark(RelayTarget.PHONE, PhoneState.LOCKED, ObservedTarget.WATCH, false))
        assertFalse(VerificationRules.canMark(RelayTarget.PHONE, PhoneState.LOCKED, ObservedTarget.BOTH, false))
    }

    @Test fun blocklist_and_allow_all_modes_default_to_reminder_and_keep_protections() {
        val blocklist = policy().copy(filterMode = FilterMode.BLOCKLIST, rules = mapOf(pkg to Mode.FULL), blockedApps = setOf("com.example.noisy"))
        assertEquals(Mode.FULL, RelayRules.modeFor(pkg, blocklist))
        assertEquals(Mode.REMINDER, RelayRules.modeFor("com.example.other", blocklist))
        assertNull(RelayRules.modeFor("com.example.noisy", blocklist))
        assertNull(RelayRules.modeFor("com.unionpay", blocklist))
        assertTrue(RelayRules.canInspect(event.copy(source = "com.example.other"), blocklist, locked))
        assertFalse(RelayRules.canInspect(event.copy(source = "com.example.noisy"), blocklist, locked))

        val allowAll = policy().copy(filterMode = FilterMode.ALL, rules = emptyMap(), blockedApps = setOf("com.example.noisy"))
        assertEquals(Mode.REMINDER, RelayRules.modeFor("com.example.noisy", allowAll))
        assertNull(RelayRules.modeFor("app.quietrelay.android", allowAll))
        assertNull(RelayRules.modeFor("com.android.messaging", allowAll))
    }
}
