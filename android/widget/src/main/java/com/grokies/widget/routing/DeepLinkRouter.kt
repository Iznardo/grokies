package com.grokies.widget.routing

import android.app.Activity
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Safely routes widget and app taps following a hardened fallback hierarchy:
 * 0. Verified `PendingIntent` from `ai.x.grok.bot` notification (with API 34+ BAL opt-in).
 * 1. Strict `grokbot://app/v1/prompt?id=<safe-id>` pinned to `ai.x.grok.bot`, or canonical
 *    allowlisted `https://` on port 443 with `CATEGORY_BROWSABLE`.
 * 2. Installed Grok Bot / Grok launcher intent.
 * 3. In-app detail fallback (`ACTION_OPEN_BOT_DETAIL`).
 */
object DeepLinkRouter {

    const val ACTION_OPEN_BOT_DETAIL = "com.grokies.action.OPEN_BOT_DETAIL"
    const val EXTRA_BOT_ID = "extra_bot_id"
    const val EXTRA_DEEP_LINK = "extra_deep_link"

    private const val GROK_BOT_PACKAGE = "ai.x.grok.bot"
    private val KNOWN_GROK_PACKAGES = listOf("ai.x.grok.bot", "ai.x.grok")
    private val ALLOWED_HTTPS_HOSTS = setOf("x.ai", "www.x.ai", "grok.com", "www.grok.com", "x.com", "www.x.com")
    private val GROKBOT_DEEP_LINK_RE = Regex("^grokbot://app/v1/prompt\\?id=[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

    enum class RouteOutcome {
        NOTIFICATION_INTENT,
        DEEP_LINK,
        GROK_APP_FALLBACK,
        IN_APP_DETAIL_FALLBACK,
    }

    fun openBot(context: Context, botId: String, deepLink: String): RouteOutcome {
        openInGrokBot(context, botId, deepLink)?.let { return it }

        val detailIntent = Intent(ACTION_OPEN_BOT_DETAIL).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_BOT_ID, botId)
            putExtra(EXTRA_DEEP_LINK, deepLink.trim())
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStartActivity(context, detailIntent)
        return RouteOutcome.IN_APP_DETAIL_FALLBACK
    }

    fun openInGrokBot(context: Context, botId: String, deepLink: String): RouteOutcome? {
        NotificationIntentCache.get(botId)?.let { pending ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                        )
                        .toBundle()
                    pending.send(context, 0, null, null, null, null, opts)
                } else {
                    pending.send()
                }
                return RouteOutcome.NOTIFICATION_INTENT
            } catch (_: Throwable) {
                NotificationIntentCache.remove(botId)
            }
        }

        val trimmed = deepLink.trim()

        if (GROKBOT_DEEP_LINK_RE.matches(trimmed)) {
            val pinnedIntent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                setPackage(GROK_BOT_PACKAGE)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, pinnedIntent)) {
                return RouteOutcome.DEEP_LINK
            }
        } else if (isAllowedHttpsUri(trimmed)) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, webIntent)) {
                return RouteOutcome.DEEP_LINK
            }
        }

        for (pkg in KNOWN_GROK_PACKAGES) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent != null && tryStartActivity(context, launchIntent)) {
                return RouteOutcome.GROK_APP_FALLBACK
            }
        }

        return null
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun hasUnsafeUriChars(uri: String): Boolean {
        return uri.any { c ->
            c.isISOControl() ||
                c.isWhitespace() ||
                c == '\\' ||
                c in '\u200B'..'\u200F' ||
                c in '\u202A'..'\u202E' ||
                c in '\u2066'..'\u2069' ||
                c == '\u061C' ||
                c == '\uFEFF'
        }
    }

    private fun isAllowedHttpsUri(uri: String): Boolean {
        if (!uri.startsWith("https://") || uri.length > 256 || hasUnsafeUriChars(uri)) return false
        val parsed = Uri.parse(uri)
        val host = parsed.host?.lowercase().orEmpty()
        val validPort = parsed.port == -1 || parsed.port == 443
        return validPort && parsed.userInfo.isNullOrEmpty() && host in ALLOWED_HTTPS_HOSTS
    }
}

/**
 * Lightweight transparent trampoline Activity launched by Glance `actionStartActivity`
 * so deep-link routing runs from a foreground Activity context instead of a broadcast callback.
 */
class BotRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val botId = intent.getStringExtra(DeepLinkRouter.EXTRA_BOT_ID).orEmpty()
        val deepLink = intent.getStringExtra(DeepLinkRouter.EXTRA_DEEP_LINK).orEmpty()
        if (botId.isNotBlank()) {
            DeepLinkRouter.openBot(this, botId, deepLink)
        }
        finish()
    }
}
