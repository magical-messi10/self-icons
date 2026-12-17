package app.quietrelay.android.core

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class RelayUpdateTest {
    @Test fun parseOnlySupportedBarkUrls() {
        val key = "test_device_key_01"
        assertEquals(key, BarkCodec.parseRouteKey(" $key "))
        assertEquals(key, BarkCodec.parseRouteKey("https://api.day.app/$key/通知标题/正文?x=1"))
        for (bad in listOf("https://example.com/$key", "http://api.day.app/$key",
            "https://api.day.app@example.org/$key", "https://api.day.app/push", "https://api.day.app/")) {
            assertNull(BarkCodec.parseRouteKey(bad))
        }
    }

    @Test fun filtersAndModes() {
        val p = FilterOptions()
        val input = MessageInput("合成会话", "限时优惠", 1L, "甲")
        assertNull(p.skip(input))
        assertNotNull(p.copy(ads = true).skip(input))
        assertNotNull(p.copy(keywords = setOf("优惠")).skip(input))
        assertNotNull(p.copy(blockedSenders = setOf("甲")).skip(input))
        assertNull(p.copy(blockedSenders = setOf("甲甲")).skip(input))
        assertEquals("甲：限时优惠", RelayRules.message(Mode.FULL, input).body)
        val h = NoticeHeader("key", "example.message", false, true, "service")
        assertFalse(RelayRules.safeHeader(h))
        assertTrue(RelayRules.safeHeader(h, false))
        assertFalse(RelayRules.safeHeader(h.copy(category = "call"), false))

        val now = 1_700_000_000_000L
        val smsHeader = NoticeHeader("k", "com.android.mms.service", false, false, "msg", eventTime = now - 120_000L)
        assertFalse(RelayRules.isMessageFresh(smsHeader, now - 120_000L, now, true))
        assertTrue(RelayRules.isMessageFresh(smsHeader, now - 5_000L, now, true))
        assertTrue(RelayRules.isMessageFresh(smsHeader.copy(eventTime = 0L), null, now, true))
        assertTrue(RelayRules.isMessageFresh(smsHeader.copy(category = null), null, now, false))

        val key = ByteArray(32) { (it + 1).toByte() }
        val longGuard = DuplicateGuard(expiryMillis = 86_400_000L, capacity = 512, initialKey = key)
        assertFalse(longGuard.contains(smsHeader, input, 10L))
        longGuard.record(smsHeader, input, 10L)
        assertTrue(longGuard.contains(smsHeader, input, 3_600_000L))
        // Different notification timestamp with identical text is treated as a new message.
        assertFalse(longGuard.contains(smsHeader.copy(eventTime = now - 60_000L), input, 3_600_000L))
        val restored = DuplicateGuard(86_400_000L, 512, key, longGuard.snapshot(3_600_000L))
        assertTrue(restored.contains(smsHeader, input, 3_600_000L))
    }

    @Test fun redactionNeverUploadsAnAvatar() {
        val src = "com.tencent.mm"
        val normal = MessageInput("合成会话", "消息", null)
        val secret = normal.copy(text = "验证码 123456")
        assertFalse(mayUseAvatar(src, Mode.FULL, RelayRules.message(Mode.FULL, secret)))
        assertFalse(mayUseAvatar(src, Mode.REMINDER, RelayRules.message(Mode.REMINDER, normal)))
        assertTrue(mayUseAvatar(src, Mode.FULL, RelayRules.message(Mode.FULL, normal)))
    }

    @Test fun independentNotificationsProceedWhileOneWaitsAndCancellationFreesCapacity() = runBlocking {
        val queue = DeliveryQueue(this, 3)
        val gate = CompletableDeferred<Unit>()
        val other = CompletableDeferred<Unit>()
        val order = mutableListOf<Int>()
        assertTrue(queue.offer("a") { gate.await(); order.add(1) })
        assertTrue(queue.offer("a") { order.add(2) })
        assertTrue(queue.offer("b") { other.complete(Unit) })
        assertFalse(queue.offer("c") { fail() })
        withTimeout(2000) { other.await() }
        assertTrue(order.isEmpty())
        gate.complete(Unit)
        withTimeout(2000) { while (order.size < 2) yield() }
        assertEquals(listOf(1, 2), order)
        assertTrue(queue.offer("a") { awaitCancellation() })
        assertEquals(1, queue.cancel())
        assertTrue(queue.offer("a") { order.add(3) })
    }
}
