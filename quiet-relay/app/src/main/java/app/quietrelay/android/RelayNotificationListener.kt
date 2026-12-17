package app.quietrelay.android

import android.app.Notification
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.quietrelay.android.core.MessageInput
import app.quietrelay.android.core.NoticeHeader

class RelayNotificationListener : NotificationListenerService() {
    private val relay get() = (application as QuietRelayApp).relay

    override fun onListenerConnected() {
        super.onListenerConnected()
        relay.listenerChanged(true)
    }

    override fun onListenerDisconnected() {
        relay.listenerChanged(false)
        super.onListenerDisconnected()
        relay.reconnectListener()
    }

    override fun onDestroy() {
        relay.listenerChanged(false)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        val header = NoticeHeader(sbn.key, sbn.packageName,
            summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            ongoing = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
            category = n.category,
            currentProfile = sbn.user == Process.myUserHandle() || sbn.user.hashCode() == -1,
            eventTime = n.`when`)
        val capture = relay.capture(header, sbn.postTime) ?: return
        // Do not inspect extras until permission, scope and package gates have been satisfied.
        val input = runCatching { latestMessage(n) }.getOrDefault(MessageInput("", "", null))
        val avatar: (() -> ByteArray?)? = if (capture.header.source == "com.tencent.mm") ({ NoticeAvatar.extract(this, n) }) else null
        relay.offer(capture, input, avatar)
    }

    @Suppress("DEPRECATION")
    internal fun latestMessage(notification: Notification): MessageInput {
        val e = notification.extras ?: return MessageInput("", "", null)
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(180).orEmpty()
        val fallbackText = (e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() }
            ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.take(550).orEmpty()
        val messaging = e.getString(Notification.EXTRA_TEMPLATE)?.endsWith("MessagingStyle") == true ||
            e.containsKey(Notification.EXTRA_MESSAGES)
        if (messaging) {
            val msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES)?.let {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(it)
            }.orEmpty()
            // Android lists messages in posting order. Stable tie-breaking uses the last valid list position.
            val latest = msgs.withIndex().filter { !it.value.text.isNullOrBlank() || it.value.dataUri != null }
                .maxWithOrNull(compareBy<IndexedValue<Notification.MessagingStyle.Message>> { it.value.timestamp }.thenBy { it.index })?.value
            val msgText = latest?.text?.toString()?.takeIf { it.isNotBlank() }?.take(550) ?: fallbackText
            return MessageInput(title, msgText, latest?.timestamp, latest?.senderPerson?.name?.toString()?.take(180))
        }
        return MessageInput(title, fallbackText, null)
    }
}
