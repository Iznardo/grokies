package com.grokies.widget.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.grokies.widget.bridge.NativeGrokWidgetCore
import com.grokies.widget.data.AvatarCache
import com.grokies.widget.data.FeedRepository
import com.grokies.widget.routing.NotificationIntentCache
import com.grokies.widget.sync.WidgetStateUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Listens exclusively to notifications posted by `ai.x.grok.bot` on the user's device.
 * Processes notifications sequentially off the binder/main thread, bounds bitmap decoding,
 * sanitizes text against spoofing/secrets, and refreshes the Glance widget immediately.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GrokBotNotificationListener : NotificationListenerService() {

    // Sequential IO dispatcher prevents out-of-order notification overwrites.
    private val serialDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serialDispatcher)

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        active
            .filter { it.packageName in TARGET_PACKAGES }
            .sortedBy { it.postTime }
            .forEach { sbn -> ingestNotification(sbn) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName !in TARGET_PACKAGES) return
        ingestNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName !in TARGET_PACKAGES) return
        val notification = sbn.notification ?: return
        val extracted = extractBotMeta(notification) ?: return
        NotificationIntentCache.remove(extracted.botId)
    }

    private fun ingestNotification(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val meta = extractBotMeta(notification) ?: return
        NotificationIntentCache.put(meta.botId, notification.contentIntent)

        val timestampSecs = (sbn.postTime / 1000L).takeIf { it > 0L }
            ?: (System.currentTimeMillis() / 1000L)

        // Heavy icon decoding and disk I/O run sequentially on IO, never on the binder thread.
        scope.launch {
            val avatar = extractAvatarBitmap(notification)
            if (avatar != null) {
                try {
                    AvatarCache.saveBitmap(applicationContext, meta.botId, avatar)
                } finally {
                    if (!avatar.isRecycled) avatar.recycle()
                }
            }

            val repo = FeedRepository.getInstance(applicationContext)
            repo.recordLiveNotificationBot(
                botId = meta.botId,
                name = meta.name,
                summary = meta.summary,
                status = meta.inferredStatus,
                updatedAtSecs = timestampSecs,
            )

            WidgetStateUpdater.rerenderFromCache(applicationContext)
        }
    }

    private data class ExtractedBotMeta(
        val botId: String,
        val name: String,
        val summary: String,
        val inferredStatus: String,
    )

    private fun extractBotMeta(notification: Notification): ExtractedBotMeta? {
        val extras = notification.extras ?: return null

        val messagingStyle = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)
        val latestMsg = messagingStyle?.messages?.lastOrNull()

        val rawTitle = latestMsg?.person?.name?.toString()
            ?: messagingStyle?.conversationTitle?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: return null

        val rawText = latestMsg?.text?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: return null

        val cleanName = NativeGrokWidgetCore.sanitizeForStorage(rawTitle, 64)
        val cleanText = NativeGrokWidgetCore.sanitizeForStorage(rawText, 240)
        if (cleanName.isEmpty() || cleanText.isEmpty()) return null

        val botId = slugifyId(cleanName)
        val lower = cleanText.lowercase(Locale.ROOT)
        val inferredStatus = when {
            (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
                lower.contains("trabajando") || lower.contains("analizando") || lower.contains("working") -> "working"
            lower.contains("error") || lower.contains("timeout") || lower.contains("falló") -> "error"
            lower.contains("aprueba") || lower.contains("confirma") || lower.contains("pide") || lower.contains("?") -> "awaiting_user"
            else -> "done"
        }

        return ExtractedBotMeta(
            botId = botId,
            name = cleanName,
            summary = cleanText,
            inferredStatus = inferredStatus,
        )
    }

    private fun extractAvatarBitmap(notification: Notification): Bitmap? {
        val messagingStyle = NotificationCompat.MessagingStyle
            .extractMessagingStyleFromNotification(notification)
        val latestMsg = messagingStyle?.messages?.lastOrNull()

        val personIcon = latestMsg?.person?.icon
        if (personIcon != null) {
            runCatching {
                val drawable = personIcon.loadDrawable(this)
                if (drawable != null) return drawableToBoundedBitmap(drawable)
            }
        }
        val largeIcon: Icon? = notification.getLargeIcon()
        if (largeIcon != null) {
            runCatching {
                val drawable = largeIcon.loadDrawable(this)
                if (drawable != null) return drawableToBoundedBitmap(drawable)
            }
        }
        return null
    }

    private fun drawableToBoundedBitmap(drawable: Drawable): Bitmap? {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val src = drawable.bitmap
            if (src.width <= 0 || src.height <= 0) return null
            val software = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.config == Bitmap.Config.HARDWARE) {
                src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            } else {
                src
            }
            val maxDim = maxOf(software.width, software.height)
            if (maxDim <= MAX_AVATAR_DECODE_PX) {
                return if (software === src) software.copy(Bitmap.Config.ARGB_8888, false) else software
            }
            val scale = MAX_AVATAR_DECODE_PX.toFloat() / maxDim.toFloat()
            val w = (software.width * scale).toInt().coerceIn(1, MAX_AVATAR_DECODE_PX)
            val h = (software.height * scale).toInt().coerceIn(1, MAX_AVATAR_DECODE_PX)
            val scaled = Bitmap.createScaledBitmap(software, w, h, true)
            if (software !== src && software !== scaled) software.recycle()
            return scaled
        }

        val intrinsicW = drawable.intrinsicWidth.takeIf { it > 0 } ?: DEFAULT_AVATAR_PX
        val intrinsicH = drawable.intrinsicHeight.takeIf { it > 0 } ?: DEFAULT_AVATAR_PX
        val maxIntrinsic = maxOf(intrinsicW, intrinsicH)
        val scale = if (maxIntrinsic > MAX_AVATAR_DECODE_PX) {
            MAX_AVATAR_DECODE_PX.toFloat() / maxIntrinsic.toFloat()
        } else {
            1f
        }
        val w = (intrinsicW * scale).toInt().coerceIn(DEFAULT_AVATAR_PX, MAX_AVATAR_DECODE_PX)
        val h = (intrinsicH * scale).toInt().coerceIn(DEFAULT_AVATAR_PX, MAX_AVATAR_DECODE_PX)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    private fun slugifyId(name: String): String {
        val slug = name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-', '.')
            .take(48)
        if (slug.isNotEmpty() && slug[0].isLetterOrDigit()) {
            return slug
        }
        val unsignedHex = name.hashCode().toUInt().toString(16)
        return "grokie-$unsignedHex"
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val DEFAULT_AVATAR_PX = 128
        private const val MAX_AVATAR_DECODE_PX = 512

        val TARGET_PACKAGES = setOf("ai.x.grok.bot")

        fun isEnabled(context: Context): Boolean {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            val expected = ComponentName(context, GrokBotNotificationListener::class.java)
                .flattenToString()
            return enabledListeners.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
