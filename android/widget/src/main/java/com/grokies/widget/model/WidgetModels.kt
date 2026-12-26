package com.grokies.widget.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class BotStatus {
    @SerialName("working")
    WORKING,

    @SerialName("awaiting_user")
    AWAITING_USER,

    @SerialName("error")
    ERROR,

    @SerialName("idle")
    IDLE,

    @SerialName("done")
    DONE,

    @SerialName("unknown")
    UNKNOWN;

    fun priority(): Int = when (this) {
        WORKING -> 0
        AWAITING_USER -> 1
        ERROR -> 2
        IDLE -> 3
        DONE -> 4
        UNKNOWN -> 5
    }

    fun labelEs(): String = when (this) {
        WORKING -> "Trabajando"
        AWAITING_USER -> "Requiere acción"
        ERROR -> "Error"
        IDLE -> "En espera"
        DONE -> "Completado"
        UNKNOWN -> "Desconocido"
    }

    fun defaultEmoji(): String = when (this) {
        WORKING -> "⚡"
        AWAITING_USER -> "💬"
        ERROR -> "⚠️"
        IDLE -> "💤"
        DONE -> "✅"
        UNKNOWN -> "🤖"
    }
}

@Serializable
enum class AvatarShape {
    @SerialName("triangle")
    TRIANGLE,

    @SerialName("hexagon")
    HEXAGON,

    @SerialName("droplet")
    DROPLET,

    @SerialName("diamond")
    DIAMOND,

    @SerialName("blob")
    BLOB,

    @SerialName("pill")
    PILL;

    companion object {
        fun fromId(id: String): AvatarShape =
            entries[Math.floorMod(id.hashCode(), entries.size)]
    }
}

@Serializable
enum class AvatarColor {
    @SerialName("orange")
    ORANGE,

    @SerialName("coral")
    CORAL,

    @SerialName("brown")
    BROWN,

    @SerialName("sky")
    SKY,

    @SerialName("mint")
    MINT,

    @SerialName("violet")
    VIOLET;

    companion object {
        fun fromId(id: String): AvatarColor =
            entries[Math.floorMod(id.hashCode() * 31, entries.size)]
    }
}

@Serializable
data class RenderOptions(
    @SerialName("max_items") val maxItems: Int = 6,
    @SerialName("max_name_chars") val maxNameChars: Int = 18,
    @SerialName("max_summary_chars") val maxSummaryChars: Int = 140,
    @SerialName("max_summary_lines") val maxSummaryLines: Int = 3,
    @SerialName("stale_after_secs") val staleAfterSecs: Long = 20 * 60L,
    @SerialName("privacy_mode") val privacyMode: Boolean = false,
)

@Serializable
data class StatusCounts(
    val working: Int = 0,
    @SerialName("awaiting_user") val awaitingUser: Int = 0,
    val error: Int = 0,
    val idle: Int = 0,
    val done: Int = 0,
)

@Serializable
data class WidgetBotItem(
    val id: String,
    val name: String,
    val emoji: String = "🤖",
    @SerialName("avatar_shape") val avatarShape: AvatarShape = AvatarShape.TRIANGLE,
    @SerialName("avatar_color") val avatarColor: AvatarColor = AvatarColor.ORANGE,
    val status: BotStatus,
    @SerialName("status_label") val statusLabel: String,
    val summary: String,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("relative_time") val relativeTime: String,
    val progress: Int? = null,
    @SerialName("deep_link") val deepLink: String,
)

@Serializable
data class WidgetSnapshot(
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("generated_at") val generatedAt: Long,
    @SerialName("rendered_at") val renderedAt: Long,
    @SerialName("updated_relative") val updatedRelative: String,
    @SerialName("is_stale") val isStale: Boolean,
    @SerialName("total_bots") val totalBots: Int,
    @SerialName("hidden_bots") val hiddenBots: Int,
    val counts: StatusCounts,
    val items: List<WidgetBotItem>,
)

@Serializable
data class FfiEnvelope(
    val ok: Boolean,
    val snapshot: WidgetSnapshot? = null,
    val error: String? = null,
)
