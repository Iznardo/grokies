package com.grokies.widget.bridge

import android.net.Uri
import com.grokies.widget.BuildConfig
import com.grokies.widget.model.AvatarColor
import com.grokies.widget.model.AvatarShape
import com.grokies.widget.model.BotStatus
import com.grokies.widget.model.FfiEnvelope
import com.grokies.widget.model.RenderOptions
import com.grokies.widget.model.StatusCounts
import com.grokies.widget.model.WidgetBotItem
import com.grokies.widget.model.WidgetSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt

/**
 * Bridge to the Rust `grok_widget_core` JNI library (`libgrok_widget_core.so`).
 *
 * In release builds, the native Rust library is mandatory (fails closed if missing).
 * In debug builds only, a security-equivalent Kotlin fallback allows prototyping in
 * Android Studio before running `scripts/build-rust-android.sh`.
 */
object NativeGrokWidgetCore {

    private const val MAX_EPOCH_SECS = 4_102_444_800L
    private const val MAX_FUTURE_SKEW_SECS = 5 * 60L

    private val SAFE_ID_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val GROKBOT_DEEP_LINK_RE = Regex("^grokbot://app/v1/prompt\\?id=[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val ALLOWED_HTTPS_HOSTS = setOf("x.ai", "www.x.ai", "grok.com", "www.grok.com", "x.com", "www.x.com")

    private val RE_URL_CREDS = Regex("(?i)([a-z][a-z0-9+.-]*://)([^/\\s@]+)@")
    private val RE_AUTH_SCHEME = Regex("(?i)\\b(Bearer|Basic)[\\s:=]+[\"'`]?[^\\s`'\"\\\\,;()]+[\"'`]?")
    private val RE_PREFIX_SECRET = Regex(
        "\\b(?:sk-[A-Za-z0-9_-]{8,}|xai-[A-Za-z0-9_-]{8,}|ghp_[A-Za-z0-9]{12,}|gho_[A-Za-z0-9]{12,}|github_pat_[A-Za-z0-9_]{12,}|glpat-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{12,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{6,}(?:\\.[A-Za-z0-9_-]*)?)",
    )
    private val RE_KV_SECRET = Regex(
        "(?i)\\b([A-Za-z0-9_.-]{0,32}(?:token|api[_-]?key|secret|password|passwd|pwd|auth)[A-Za-z0-9_.-]{0,32})[\"']?\\s*([=:])\\s*(?:\"([^\"\\r\\n]{4,})\"|'([^'\\r\\n]{4,})'|([^\\s&`'\",;()]{4,}))",
    )

    fun isValidBotId(id: String): Boolean = SAFE_ID_RE.matches(id)

    /** Strips bidi/invisible control characters and redacts secrets before persisting notification text. */
    fun sanitizeForStorage(input: String, maxChars: Int): String {
        val redacted = redactSensitive(input)
        return redacted.replace(Regex("\\s+"), " ").trim().take(maxChars)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val isNativeLoaded: Boolean = try {
        System.loadLibrary("grok_widget_core")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic
    private external fun nativeBuildSnapshot(
        feedJson: String,
        nowSecs: Long,
        optionsJson: String,
    ): String

    fun buildSnapshot(
        feedJson: String,
        nowSecs: Long = System.currentTimeMillis() / 1000L,
        options: RenderOptions = RenderOptions(),
    ): Result<WidgetSnapshot> {
        return if (isNativeLoaded) {
            runCatching {
                val optionsJson = json.encodeToString(options)
                val response = nativeBuildSnapshot(feedJson, nowSecs, optionsJson)
                val envelope = json.decodeFromString<FfiEnvelope>(response)
                if (envelope.ok && envelope.snapshot != null) {
                    envelope.snapshot
                } else {
                    error(envelope.error ?: "Error desconocido en el núcleo nativo")
                }
            }
        } else if (BuildConfig.DEBUG) {
            runCatching {
                debugFallbackBuildSnapshot(feedJson, nowSecs, options)
            }
        } else {
            Result.failure(
                IllegalStateException(
                    "Falta libgrok_widget_core.so en esta build release. Ejecuta scripts/build-rust-android.sh.",
                ),
            )
        }
    }

    private data class ParsedBot(
        val id: String,
        val name: String,
        val emoji: String?,
        val avatarShape: AvatarShape,
        val avatarColor: AvatarColor,
        val status: BotStatus,
        val summary: String,
        val updatedAt: Long,
        val progress: Int?,
        val deepLink: String?,
    )

    private fun debugFallbackBuildSnapshot(
        feedJson: String,
        nowSecs: Long,
        options: RenderOptions,
    ): WidgetSnapshot {
        val root = json.parseToJsonElement(feedJson).jsonObject
        val schemaVersion = root["schema_version"]?.jsonPrimitive?.intOrNull
            ?: error("schema_version missing")
        require(schemaVersion == 1) { "Unsupported schema_version: $schemaVersion" }

        val generatedAt = root["generated_at"]?.jsonPrimitive?.longOrNull
            ?: error("generated_at missing")
        require(generatedAt in 1..MAX_EPOCH_SECS) { "Invalid generated_at: $generatedAt" }

        val parsedBots = root["bots"]?.jsonArray.orEmpty().mapNotNull { element ->
            parseBotLeniently(element as? JsonObject ?: return@mapNotNull null)
        }

        val ranked = parsedBots.sortedWith(
            compareBy<ParsedBot> { it.status.priority() }
                .thenByDescending { it.updatedAt }
                .thenBy { it.name.lowercase() }
                .thenBy { it.id },
        )

        val counts = StatusCounts(
            working = ranked.count { it.status == BotStatus.WORKING },
            awaitingUser = ranked.count { it.status == BotStatus.AWAITING_USER },
            error = ranked.count { it.status == BotStatus.ERROR },
            idle = ranked.count { it.status == BotStatus.IDLE },
            done = ranked.count { it.status == BotStatus.DONE },
        )

        val visible = ranked.take(options.maxItems)
        val items = visible.map { bot ->
            val safeLink = bot.deepLink?.takeIf { isSafeDeepLink(it) }
                ?: "grokbot://app/v1/prompt?id=${bot.id}"

            val summary = if (options.privacyMode || bot.summary.isBlank()) {
                bot.status.labelEs()
            } else {
                truncateText(bot.summary, options.maxSummaryChars, options.maxSummaryLines)
            }

            WidgetBotItem(
                id = bot.id,
                name = truncateText(bot.name, options.maxNameChars, 1),
                emoji = bot.emoji?.trim().orEmpty().ifEmpty { bot.status.defaultEmoji() },
                avatarShape = bot.avatarShape,
                avatarColor = bot.avatarColor,
                status = bot.status,
                statusLabel = bot.status.labelEs(),
                summary = summary,
                updatedAt = bot.updatedAt,
                relativeTime = formatRelative(bot.updatedAt, nowSecs),
                progress = bot.progress,
                deepLink = safeLink,
            )
        }

        val futureSkewed = generatedAt > nowSecs + MAX_FUTURE_SKEW_SECS
        val age = (nowSecs - generatedAt).coerceAtLeast(0L)

        return WidgetSnapshot(
            schemaVersion = schemaVersion,
            generatedAt = generatedAt,
            renderedAt = nowSecs,
            updatedRelative = formatRelative(generatedAt, nowSecs),
            isStale = futureSkewed || age > options.staleAfterSecs,
            totalBots = ranked.size,
            hiddenBots = (ranked.size - items.size).coerceAtLeast(0),
            counts = counts,
            items = items,
        )
    }

    private fun parseBotLeniently(obj: JsonObject): ParsedBot? {
        val id = obj["id"]?.jsonPrimitive?.content?.trim().orEmpty()
        val name = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (!SAFE_ID_RE.matches(id) || name.isEmpty()) return null

        val updatedAt = obj["updated_at"]?.jsonPrimitive?.longOrNull ?: return null
        if (updatedAt !in 1..MAX_EPOCH_SECS) return null

        val status = when (obj["status"]?.jsonPrimitive?.content) {
            "working" -> BotStatus.WORKING
            "awaiting_user" -> BotStatus.AWAITING_USER
            "error" -> BotStatus.ERROR
            "idle" -> BotStatus.IDLE
            "done" -> BotStatus.DONE
            else -> BotStatus.UNKNOWN
        }

        val progress = obj["progress"]?.jsonPrimitive?.doubleOrNull
            ?.takeIf { it.isFinite() }
            ?.roundToInt()
            ?.coerceIn(0, 100)

        val avatarShape = when (obj["avatar_shape"]?.jsonPrimitive?.content) {
            "triangle" -> AvatarShape.TRIANGLE
            "hexagon" -> AvatarShape.HEXAGON
            "droplet" -> AvatarShape.DROPLET
            "diamond" -> AvatarShape.DIAMOND
            "blob" -> AvatarShape.BLOB
            "pill" -> AvatarShape.PILL
            else -> AvatarShape.fromId(id)
        }
        val avatarColor = when (obj["avatar_color"]?.jsonPrimitive?.content) {
            "orange" -> AvatarColor.ORANGE
            "coral" -> AvatarColor.CORAL
            "brown" -> AvatarColor.BROWN
            "sky" -> AvatarColor.SKY
            "mint" -> AvatarColor.MINT
            "violet" -> AvatarColor.VIOLET
            else -> AvatarColor.fromId(id)
        }

        return ParsedBot(
            id = id,
            name = name,
            emoji = obj["emoji"]?.jsonPrimitive?.content,
            avatarShape = avatarShape,
            avatarColor = avatarColor,
            status = status,
            summary = obj["summary"]?.jsonPrimitive?.content.orEmpty(),
            updatedAt = updatedAt,
            progress = progress,
            deepLink = obj["deep_link"]?.jsonPrimitive?.content,
        )
    }

    private fun stripInvisibleAndBidi(input: String): String {
        val sb = StringBuilder(input.length)
        for (c in input) {
            val isCtrl = c.isISOControl() && c != '\n' && c != '\r' && c != '\t'
            val isBidiOrZeroWidth = c in '\u200B'..'\u200F' ||
                c in '\u202A'..'\u202E' ||
                c in '\u2066'..'\u2069' ||
                c == '\u061C' ||
                c == '\uFEFF'
            if (!isCtrl && !isBidiOrZeroWidth) {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun isSafeDeepLink(link: String): Boolean {
        val trimmed = link.trim()
        if (trimmed.isEmpty() || trimmed.length > 256) return false
        if (trimmed.any { it.isISOControl() || it.isWhitespace() || it == '\\' || it in '\u200B'..'\u200F' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' || it == '\u061C' || it == '\uFEFF' }) {
            return false
        }
        if (GROKBOT_DEEP_LINK_RE.matches(trimmed)) return true
        if (trimmed.startsWith("https://")) {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase().orEmpty()
            val validPort = uri.port == -1 || uri.port == 443
            return validPort && uri.userInfo.isNullOrEmpty() && host in ALLOWED_HTTPS_HOSTS
        }
        return false
    }

    private fun redactSensitive(input: String): String {
        var out = stripInvisibleAndBidi(input).take(2048)
        out = RE_URL_CREDS.replace(out, "$1[oculto]@")
        out = RE_AUTH_SCHEME.replace(out, "$1 [oculto]")
        out = RE_PREFIX_SECRET.replace(out, "[oculto]")
        out = RE_KV_SECRET.replace(out, "$1$2[oculto]")
        return out
    }

    private fun truncateText(input: String, maxChars: Int, maxLines: Int): String {
        val sanitized = redactSensitive(input)
        val lines = sanitized.lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""

        val lineTruncated = lines.size > maxLines
        val joined = lines.take(maxLines).joinToString("\n")
        if (joined.length <= maxChars && !lineTruncated) return joined
        return joined.take((maxChars - 1).coerceAtLeast(0)).trimEnd() + "…"
    }

    private fun formatRelative(timestampSecs: Long, nowSecs: Long): String {
        if (timestampSecs > nowSecs + MAX_FUTURE_SKEW_SECS) return "reloj desfasado"
        val delta = (nowSecs - timestampSecs).coerceAtLeast(0L)
        return when {
            delta < 45 -> "ahora"
            delta < 3600 -> "hace ${(delta / 60).coerceAtLeast(1)}m"
            delta < 86_400 -> "hace ${delta / 3600}h"
            delta < 86_400 * 30 -> "hace ${delta / 86_400}d"
            else -> "hace ${delta / (86_400 * 30)}mes"
        }
    }
}
