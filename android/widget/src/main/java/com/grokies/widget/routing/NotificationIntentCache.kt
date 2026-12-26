package com.grokies.widget.routing

import android.app.PendingIntent

/**
 * Bounded in-memory LRU cache of the latest verified `contentIntent` provided by
 * `ai.x.grok.bot` notifications per Grokie ID.
 */
object NotificationIntentCache {
    private const val MAX_ENTRIES = 32
    private const val TRUSTED_CREATOR_PACKAGE = "ai.x.grok.bot"

    private val lock = Any()
    private val intents = object : LinkedHashMap<String, PendingIntent>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PendingIntent>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    fun put(botId: String, pendingIntent: PendingIntent?) {
        if (botId.isBlank()) return
        synchronized(lock) {
            if (pendingIntent == null) {
                intents.remove(botId)
            } else if (pendingIntent.creatorPackage == TRUSTED_CREATOR_PACKAGE) {
                intents[botId] = pendingIntent
            }
        }
    }

    fun get(botId: String): PendingIntent? = synchronized(lock) { intents[botId] }

    fun remove(botId: String) {
        if (botId.isBlank()) return
        synchronized(lock) {
            intents.remove(botId)
        }
    }
}
