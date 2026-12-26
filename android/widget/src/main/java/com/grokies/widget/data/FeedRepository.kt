package com.grokies.widget.data

import android.content.Context
import androidx.core.util.AtomicFile
import com.grokies.widget.bridge.NativeGrokWidgetCore
import com.grokies.widget.model.RenderOptions
import com.grokies.widget.model.StatusCounts
import com.grokies.widget.model.WidgetSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class LiveBotEntry(
    val id: String,
    val name: String,
    val status: String,
    val summary: String,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deep_link") val deepLink: String,
)

@Serializable
private data class LiveFeedDocument(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("generated_at") val generatedAt: Long,
    val source: String = "grok-bot-notifications",
    val bots: List<LiveBotEntry> = emptyList(),
)

/** Stores the Grokies captured from notifications on this device and builds widget snapshots. */
class FeedRepository private constructor(private val appContext: Context) {

    private val configStore = SecureFeedConfigStore.getInstance(appContext)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        // Left behind by versions that could download a remote feed.
        File(File(appContext.filesDir, "grokies"), "cached_feed_record.json").delete()
    }

    private val _liveRevision = MutableStateFlow(0)

    /** Increments whenever a notification is recorded, so an open screen can reload. */
    val liveRevision: StateFlow<Int> = _liveRevision.asStateFlow()

    private val liveNotificationsFile: File
        get() = File(File(appContext.filesDir, "grokies"), "live_notifications_feed.json")

    /**
     * Upserts a Grokie message captured locally by `GrokBotNotificationListener`
     * from `ai.x.grok.bot` notifications.
     */
    suspend fun recordLiveNotificationBot(
        botId: String,
        name: String,
        summary: String,
        status: String,
        updatedAtSecs: Long,
    ) = withContext(Dispatchers.IO) {
        val safeId = botId.trim()
        if (!NativeGrokWidgetCore.isValidBotId(safeId)) return@withContext
        val safeName = NativeGrokWidgetCore.sanitizeForStorage(name, 64)
        val safeSummary = NativeGrokWidgetCore.sanitizeForStorage(summary, 240)
        if (safeName.isEmpty() || safeSummary.isEmpty()) return@withContext

        var changed = false
        fileMutex.withLock {
            val current = readLiveFeedLocked()
            val existing = current.bots.firstOrNull { it.id == safeId }
            if (existing != null && updatedAtSecs < existing.updatedAt) {
                return@withLock
            }
            val updatedEntry = LiveBotEntry(
                id = safeId,
                name = safeName,
                status = status,
                summary = safeSummary,
                updatedAt = updatedAtSecs,
                deepLink = "grokbot://app/v1/prompt?id=$safeId",
            )
            val merged = (current.bots.filterNot { it.id == safeId } + updatedEntry)
                .sortedByDescending { it.updatedAt }
                .take(MAX_LIVE_BOTS)
            val nextDoc = LiveFeedDocument(
                schemaVersion = 1,
                generatedAt = maxOf(updatedAtSecs, System.currentTimeMillis() / 1000L),
                bots = merged,
            )
            writeAtomicText(liveNotificationsFile, json.encodeToString(nextDoc))
            changed = true
        }
        if (changed) {
            _liveRevision.update { it + 1 }
        }
    }

    /**
     * Builds a snapshot from the stored Grokies.
     * [privacyMode] overrides the stored widget preference (the app shows full messages).
     */
    suspend fun loadSnapshot(
        maxItems: Int = MAX_LIVE_BOTS,
        privacyMode: Boolean? = null,
    ): Result<WidgetSnapshot> = withContext(Dispatchers.IO) {
        fileMutex.withLock {
            buildLiveSnapshotLocked(
                nowSecs = System.currentTimeMillis() / 1000L,
                options = RenderOptions(
                    maxItems = maxItems,
                    privacyMode = privacyMode ?: configStore.load().privacyMode,
                ),
            )
        }
    }

    fun encodeSnapshot(snapshot: WidgetSnapshot): String = json.encodeToString(snapshot)

    fun decodeSnapshot(raw: String): WidgetSnapshot? = runCatching {
        json.decodeFromString<WidgetSnapshot>(raw)
    }.getOrNull()

    /** Having no Grokies yet is a normal state, so it yields an empty snapshot, not an error. */
    private fun buildLiveSnapshotLocked(
        nowSecs: Long,
        options: RenderOptions,
    ): Result<WidgetSnapshot> {
        val liveDoc = readLiveFeedLocked()
        if (liveDoc.bots.isEmpty()) {
            return Result.success(
                WidgetSnapshot(
                    schemaVersion = liveDoc.schemaVersion,
                    generatedAt = nowSecs,
                    renderedAt = nowSecs,
                    updatedRelative = "ahora",
                    isStale = false,
                    totalBots = 0,
                    hiddenBots = 0,
                    counts = StatusCounts(),
                    items = emptyList(),
                ),
            )
        }
        return NativeGrokWidgetCore.buildSnapshot(
            feedJson = json.encodeToString(liveDoc),
            nowSecs = nowSecs,
            options = options,
        )
    }

    private fun readLiveFeedLocked(): LiveFeedDocument {
        val target = liveNotificationsFile
        if (!target.exists()) {
            return LiveFeedDocument(generatedAt = System.currentTimeMillis() / 1000L)
        }
        return runCatching {
            val bytes = AtomicFile(target).readFully()
            json.decodeFromString<LiveFeedDocument>(bytes.toString(Charsets.UTF_8))
        }.getOrElse {
            LiveFeedDocument(generatedAt = System.currentTimeMillis() / 1000L)
        }
    }

    private fun writeAtomicText(target: File, text: String) {
        target.parentFile?.mkdirs()
        val atomic = AtomicFile(target)
        val out = atomic.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (t: Throwable) {
            atomic.failWrite(out)
            throw t
        }
    }

    companion object {
        /** Maximum number of Grokies remembered from notifications. */
        const val MAX_LIVE_BOTS = 12

        private val fileMutex = Mutex()

        @Volatile
        private var instance: FeedRepository? = null

        fun getInstance(context: Context): FeedRepository =
            instance ?: synchronized(this) {
                instance ?: FeedRepository(context.applicationContext).also { instance = it }
            }
    }
}
