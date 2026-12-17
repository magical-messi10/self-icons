package app.quietrelay.android.core

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class Mode { REMINDER, FULL }
enum class FilterMode { ALLOWLIST, BLOCKLIST, ALL }
enum class RelayTarget { WATCH, PHONE }
enum class PhoneState { LOCKED, UNLOCKED }
enum class ObservedTarget { WATCH, PHONE, BOTH }

data class DeviceState(val interactive: Boolean?, val deviceLocked: Boolean?)
data class NoticeHeader(
    val key: String, val source: String, val summary: Boolean, val ongoing: Boolean,
    val category: String?, val currentProfile: Boolean = true, val eventTime: Long = 0L
)
data class MessageInput(val title: String, val text: String, val messageTime: Long?, val sender: String? = null)
data class DisplayMessage(val title: String, val body: String, val appLogo: String? = null, val privateIcon: PrivateIcon? = null)
data class Policy(
    val enabled: Boolean = false, val accessGranted: Boolean = false,
    val listenerConnected: Boolean = false, val verified: Boolean = false,
    val lockedOnly: Boolean = true, val rules: Map<String, Mode> = emptyMap(),
    val systemBlockedSources: Set<String> = emptySet(), val skipOngoing: Boolean = true,
    val filterMode: FilterMode = FilterMode.ALLOWLIST, val blockedApps: Set<String> = emptySet()
)

object RelayRules {
    val generic = DisplayMessage("Quiet Relay", "有一条新通知")
    private val blockedCategories = setOf("call", "missed_call", "sys")
    private val sensitive = Regex(
        """(?iu)(验证码|动态码|一次性密码|支付密码|登录口令|密码重置|重置密码|one[ -]?time\s+(?:passcode|password|code)|verification\s+code|security\s+code|\botp\b|\bpassword\s+reset\b|(?:身份证|银行卡|卡号)\s*[:：]?\s*\d{6,})"""
    )
    private val longNumber = Regex("""(?<!\d)(?:[0-9][ -]?){13,19}(?!\d)""")
    private val invisible = Regex("""[\p{Cc}\p{Cf}&&[^\n\t]]""")
    private val unpairedSurrogates = Regex("""[\x{D800}-\x{DFFF}]""")
    fun blocked(source: String, extra: Set<String> = emptySet()): Boolean =
        SourcePolicy.classify(source, extra) != SourceLimit.NONE
    fun screenAllowed(policy: Policy, state: DeviceState): Boolean =
        !policy.lockedOnly || state.interactive == false || state.deviceLocked == true

    fun safeHeader(h: NoticeHeader, skipOngoing: Boolean = true): Boolean = h.currentProfile && !h.summary &&
        h.category !in blockedCategories && (!skipOngoing || !h.ongoing && h.category !in setOf("service", "progress", "transport"))

    fun isMessageFresh(header: NoticeHeader, messageTime: Long?, now: Long, sms: Boolean): Boolean {
        if (!sms && header.category != "msg") return true
        val latest = maxOf(header.eventTime, messageTime ?: 0L)
        return latest <= 0L || now - latest <= 60_000L
    }

    fun modeFor(source: String, policy: Policy): Mode? {
        if (blocked(source, policy.systemBlockedSources)) return null
        return when (policy.filterMode) {
            FilterMode.ALLOWLIST -> policy.rules[source]
            FilterMode.BLOCKLIST -> if (source in policy.blockedApps) null else policy.rules[source] ?: Mode.REMINDER
            FilterMode.ALL -> policy.rules[source] ?: Mode.REMINDER
        }
    }

    fun canInspect(header: NoticeHeader, policy: Policy, state: DeviceState): Boolean =
        policy.enabled && policy.accessGranted && policy.listenerConnected && policy.verified &&
            safeHeader(header, policy.skipOngoing) &&
            modeFor(header.source, policy) != null &&
            screenAllowed(policy, state)

    fun message(mode: Mode, input: MessageInput): DisplayMessage {
        if (mode == Mode.REMINDER) return generic
        val title = clean(input.title, 72)
        val body = clean(input.text, 290)
        val sender = clean(input.sender.orEmpty(), 48)
        val inspection = input.title + "\n" + input.text + "\n" + sender
        if (body.isBlank() || body.matches(Regex("[0-9]{4,8}")) ||
            sensitive.containsMatchIn(inspection) || longNumber.containsMatchIn(inspection)) return generic
        val showSender = sender.isNotEmpty() && !title.contains(sender) && !body.startsWith(sender + "：") && !body.startsWith(sender + ":")
        return DisplayMessage(title.ifBlank { sender.ifBlank { generic.title } },
            if (showSender && title.isNotEmpty()) "$sender：$body" else body)
    }

    private fun clean(input: String, maxChars: Int): String {
        val safe = input.take(maxChars + 2).replace(invisible, "").trim().take(maxChars)
        return safe.replace(unpairedSurrogates, "")
    }
}

class DuplicateGuard(
    private val expiryMillis: Long = 90_000L,
    private val capacity: Int = 192,
    initialKey: ByteArray? = null,
    initialEntries: List<Pair<String, Long>> = emptyList()
) {
    private val processKey = initialKey?.takeIf { it.size == 32 }?.copyOf() ?: ByteArray(32).also(SecureRandom()::nextBytes)
    private val seen = LinkedHashMap<String, Long>()

    init {
        initialEntries.takeLast(capacity).forEach { (id, ts) ->
            if (id.isNotBlank() && ts > 0L) seen[id] = ts
        }
    }

    @Synchronized fun contains(event: NoticeHeader, message: MessageInput, time: Long): Boolean {
        prune(time)
        return seen.containsKey(token(event, message))
    }

    @Synchronized fun record(event: NoticeHeader, message: MessageInput, time: Long) {
        prune(time)
        remember(token(event, message), time)
    }

    @Synchronized fun snapshot(time: Long): List<Pair<String, Long>> {
        prune(time)
        return seen.entries.map { it.key to it.value }
    }

    @Synchronized fun accept(event: NoticeHeader, message: MessageInput, time: Long): Boolean {
        prune(time)
        val id = token(event, message)
        if (seen.containsKey(id)) return false
        remember(id, time)
        return true
    }

    @Synchronized fun clear() = seen.clear()

    private fun prune(time: Long) {
        seen.entries.removeAll { time - it.value >= expiryMillis || time < it.value }
    }

    private fun remember(id: String, time: Long) {
        seen[id] = time
        while (seen.size > capacity) seen.remove(seen.keys.first())
    }

    private fun token(event: NoticeHeader, message: MessageInput): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(processKey, "HmacSHA256"))
        listOf(
            event.source,
            event.key,
            event.eventTime.takeIf { it > 0L }?.toString().orEmpty(),
            message.messageTime?.toString().orEmpty(),
            message.title,
            message.text,
            message.sender.orEmpty()
        ).forEach {
            val input = it.toByteArray(Charsets.UTF_8)
            mac.update(ByteBuffer.allocate(4).putInt(input.size).array())
            mac.update(input)
            input.fill(0)
        }
        return Base64.getEncoder().withoutPadding().encodeToString(mac.doFinal().copyOf(16))
    }
}

object VerificationRules {
    fun canMark(target: RelayTarget, phone: PhoneState, observed: ObservedTarget, phoneStayedSilent: Boolean) = when (target) {
        RelayTarget.WATCH -> observed == ObservedTarget.WATCH && phoneStayedSilent
        RelayTarget.PHONE -> observed == ObservedTarget.PHONE ||
            phone == PhoneState.LOCKED && observed == ObservedTarget.WATCH
    }
}
