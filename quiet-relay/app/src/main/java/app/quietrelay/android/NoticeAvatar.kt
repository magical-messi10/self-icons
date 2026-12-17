package app.quietrelay.android

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import app.quietrelay.android.core.PrivateIcon
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal object NoticeAvatar {
    @Suppress("DEPRECATION")
    fun extract(context: Context, n: Notification): ByteArray? = runCatching {
        val e = n.extras ?: return null
        val group = e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        val data = e.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (data != null && data.size !in 1..32) return null
        val latest = data?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it) }
            ?.withIndex()?.filter { !it.value.text.isNullOrBlank() || it.value.dataUri != null }
            ?.maxWithOrNull(compareBy<IndexedValue<Notification.MessagingStyle.Message>> { it.value.timestamp }.thenBy { it.index })?.value
        if (data != null && latest?.senderPerson == null) return null
        val title = e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        val senderImage = latest?.senderPerson?.icon
        // Non-MessagingStyle chat notifications can provide only a local large icon.
        if (data == null && n.category != Notification.CATEGORY_MESSAGE && n.shortcutId.isNullOrBlank()) return null
        if (group && title.isNullOrBlank()) return null
        val useLarge = group || senderImage == null
        if (!group && !title.isNullOrBlank() && e.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, true)) return null
        val candidate = if (useLarge) n.getLargeIcon() else senderImage
        val bitmapIcon = candidate?.takeIf { it.type == Icon.TYPE_BITMAP || it.type == Icon.TYPE_ADAPTIVE_BITMAP } ?: return null
        val rendered = render(bitmapIcon.loadDrawable(context) ?: return null) ?: return null
        try {
            if (useLarge) {
                if (group && senderImage != null) {
                    if (senderImage.type != Icon.TYPE_BITMAP && senderImage.type != Icon.TYPE_ADAPTIVE_BITMAP) return null
                    val member = render(senderImage.loadDrawable(context) ?: return null) ?: return null
                    try { if (nearSame(rendered, member)) return null } finally { member.recycle() }
                }
                val appIcon = runCatching { context.packageManager.getApplicationIcon("com.tencent.mm") }.getOrNull()
                val appImage = appIcon?.let(::render)
                if (appImage != null) {
                    try { if (nearSame(rendered, appImage)) return null } finally { appImage.recycle() }
                }
            }
            val buffer = ByteArrayOutputStream()
            if (!rendered.compress(Bitmap.CompressFormat.JPEG, 77, buffer) || buffer.size() !in 32..PrivateIcon.maxBytes) return null
            buffer.toByteArray()
        } finally { rendered.recycle() }
    }.getOrNull()

    fun synthetic(): ByteArray? {
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(b)
            c.drawColor(Color.rgb(23, 53, 47))
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(199, 241, 119)
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 4f
            }
            c.drawCircle(26f, 25f, 13f, p)
            p.color = Color.rgb(221, 239, 229)
            c.drawCircle(38f, 39f, 13f, p)
            val body = ByteArrayOutputStream()
            if (!b.compress(Bitmap.CompressFormat.JPEG, 80, body)) return null
            return body.toByteArray().takeIf { it.size in 32..PrivateIcon.maxBytes }
        } finally { b.recycle() }
    }

    private fun render(d: Drawable): Bitmap? {
        val w = d.intrinsicWidth
        val h = d.intrinsicHeight
        if (w !in 1..1024 || h !in 1..1024) return null
        val out = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            out.eraseColor(Color.WHITE)
            val f = max(64f / w, 64f / h)
            val width = (w * f).roundToInt()
            val height = (h * f).roundToInt()
            d.setBounds((64 - width) / 2, (64 - height) / 2, (64 + width) / 2, (64 + height) / 2)
            d.draw(Canvas(out))
            return out
        } catch (exception: Exception) {
            out.recycle(); throw exception
        }
    }

    private fun nearSame(a: Bitmap, b: Bitmap): Boolean {
        var delta = 0
        for (y in 4 until 64 step 8) for (x in 4 until 64 step 8) {
            val left = a.getPixel(x, y)
            val right = b.getPixel(x, y)
            delta += kotlin.math.abs(Color.red(left) - Color.red(right)) +
                kotlin.math.abs(Color.green(left) - Color.green(right)) +
                kotlin.math.abs(Color.blue(left) - Color.blue(right))
        }
        return delta / (64 * 3) < 14
    }
}
