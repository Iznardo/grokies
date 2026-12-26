package com.grokies.widget.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.grokies.widget.data.AvatarCache
import com.grokies.widget.data.FeedRepository
import com.grokies.widget.data.SecureFeedConfigStore
import com.grokies.widget.model.WidgetBotItem
import com.grokies.widget.model.WidgetSnapshot
import com.grokies.widget.routing.BotRouterActivity
import com.grokies.widget.routing.DeepLinkRouter
import com.grokies.widget.sync.FeedSyncScheduler
import com.grokies.widget.sync.WidgetStateUpdater

object WidgetStateKeys {
    val SNAPSHOT_JSON = stringPreferencesKey("snapshot_json")
    val PRIVACY_MODE = booleanPreferencesKey("privacy_mode")
    val BG_OPACITY_PERCENT = intPreferencesKey("bg_opacity_percent")
    val RENDER_NONCE = longPreferencesKey("render_nonce")
}

private enum class LayoutTier {
    SINGLE_2X2,
    TRIO_4X2,
}

private object GrokiesTheme {
    val textPrimary = ColorProvider(day = Color(0xFF17191C), night = Color(0xFFF6F7F9))

    fun surface(opacityPercent: Int) =
        ColorProvider(
            day = Color(0xFFF5F6F8).copy(alpha = opacityPercent.coerceIn(30, 100) / 100f),
            night = Color(0xFF14171D).copy(alpha = opacityPercent.coerceIn(30, 100) / 100f),
        )

    fun bubble(opacityPercent: Int) =
        ColorProvider(
            day = Color(0xFFFFFFFF).copy(
                alpha = ((opacityPercent.coerceIn(30, 100) + 16).coerceAtMost(100) / 100f).coerceAtLeast(0.84f),
            ),
            night = Color(0xFF2D323D).copy(
                alpha = ((opacityPercent.coerceIn(30, 100) + 16).coerceAtMost(100) / 100f).coerceAtLeast(0.84f),
            ),
        )
}

class GrokiesGlanceWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = FeedRepository.getInstance(context)
        val config = SecureFeedConfigStore.getInstance(context).load()
        val cachedSnapshot = repository.loadSnapshot(maxItems = FeedRepository.MAX_LIVE_BOTS).getOrNull()

        provideContent {
            val prefs = currentState<Preferences>()
            @Suppress("UNUSED_VARIABLE")
            val renderNonce = prefs[WidgetStateKeys.RENDER_NONCE] ?: 0L
            val privacyMode = prefs[WidgetStateKeys.PRIVACY_MODE] ?: config.privacyMode
            val bgOpacity = prefs[WidgetStateKeys.BG_OPACITY_PERCENT] ?: config.bgOpacityPercent
            val snapshot = prefs[WidgetStateKeys.SNAPSHOT_JSON]
                ?.let { repository.decodeSnapshot(it) }
                ?: cachedSnapshot

            val size = LocalSize.current
            val tier = if (size.width < 200.dp) {
                LayoutTier.SINGLE_2X2
            } else {
                LayoutTier.TRIO_4X2
            }

            GrokiesWidgetContent(
                snapshot = snapshot,
                privacyMode = privacyMode,
                bgOpacityPercent = bgOpacity,
                tier = tier,
            )
        }
    }
}

@Composable
private fun GrokiesWidgetContent(
    snapshot: WidgetSnapshot?,
    privacyMode: Boolean,
    bgOpacityPercent: Int,
    tier: LayoutTier,
) {
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GrokiesTheme.surface(bgOpacityPercent))
            .cornerRadius(28.dp)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (snapshot == null || snapshot.items.isEmpty()) {
            EmptyState(failed = snapshot == null)
        } else {
            val recentBots = snapshot.items.sortedByDescending { it.updatedAt }
            when (tier) {
                LayoutTier.SINGLE_2X2 -> {
                    GrokieTile(
                        item = recentBots.first(),
                        privacyMode = privacyMode,
                        bgOpacityPercent = bgOpacityPercent,
                        visibleCount = 1,
                        isNarrowWidget = true,
                        modifier = GlanceModifier.fillMaxSize(),
                    )
                }

                LayoutTier.TRIO_4X2 -> {
                    val topThree = recentBots.take(3)
                    val visibleCount = topThree.size
                    Row(
                        modifier = GlanceModifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        topThree.forEachIndexed { index, item ->
                            if (index > 0) {
                                Spacer(modifier = GlanceModifier.width(if (visibleCount == 2) 12.dp else 8.dp))
                            }
                            GrokieTile(
                                item = item,
                                privacyMode = privacyMode,
                                bgOpacityPercent = bgOpacityPercent,
                                visibleCount = visibleCount,
                                isNarrowWidget = false,
                                modifier = GlanceModifier.defaultWeight(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GrokieTile(
    item: WidgetBotItem,
    privacyMode: Boolean,
    bgOpacityPercent: Int,
    visibleCount: Int,
    isNarrowWidget: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val context = LocalContext.current
    val routeIntent = Intent(context, BotRouterActivity::class.java).apply {
        data = Uri.parse("grokies://route/${Uri.encode(item.id)}")
        putExtra(DeepLinkRouter.EXTRA_BOT_ID, item.id)
        putExtra(DeepLinkRouter.EXTRA_DEEP_LINK, item.deepLink)
    }

    val customAvatar = AvatarCache.load(context, item.id)
    val avatarBitmap = GrokieAvatarRenderer.render(
        shape = item.avatarShape,
        color = item.avatarColor,
        customAvatar = customAvatar,
        sizePx = 144,
    )
    if (customAvatar != null && customAvatar !== avatarBitmap && !customAvatar.isRecycled) {
        customAvatar.recycle()
    }
    val bubbleText = if (privacyMode) item.statusLabel else item.summary

    // Scale typography & geometry proportionally to the available width (1, 2, or 3 Grokies)
    val bubbleTextSp = when {
        isNarrowWidget -> 13.sp
        visibleCount == 1 -> 16.sp
        visibleCount == 2 -> 14.sp
        else -> 13.sp
    }
    val nameTextSp = when {
        isNarrowWidget -> 14.sp
        visibleCount == 1 -> 15.5.sp
        visibleCount == 2 -> 14.5.sp
        else -> 14.sp
    }
    val bubbleHeightDp = when {
        !isNarrowWidget && visibleCount == 1 -> 84.dp
        !isNarrowWidget && visibleCount == 2 -> 78.dp
        else -> 76.dp
    }
    val avatarSizeDp = when {
        !isNarrowWidget && visibleCount == 1 -> 86.dp
        !isNarrowWidget && visibleCount == 2 -> 82.dp
        else -> 78.dp
    }
    val avatarTopOffsetDp = bubbleHeightDp - 10.dp
    val stackHeightDp = avatarTopOffsetDp + avatarSizeDp
    val horizontalPadDp = if (!isNarrowWidget && visibleCount == 1) 14.dp else 2.dp

    Column(
        modifier = modifier
            .clickable(actionStartActivity(routeIntent))
            .padding(horizontal = horizontalPadDp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(stackHeightDp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = GlanceModifier.padding(top = avatarTopOffsetDp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(avatarBitmap),
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = GlanceModifier.size(avatarSizeDp),
                )
            }

            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(bubbleHeightDp)
                    .background(GrokiesTheme.bubble(bgOpacityPercent))
                    .cornerRadius(22.dp)
                    .padding(horizontal = if (visibleCount == 1) 16.dp else 9.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = bubbleText,
                    style = TextStyle(
                        color = GrokiesTheme.textPrimary,
                        fontSize = bubbleTextSp,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 3,
                )
            }
        }

        Spacer(modifier = GlanceModifier.height(6.dp))

        Text(
            text = item.name,
            style = TextStyle(
                color = GrokiesTheme.textPrimary,
                fontSize = nameTextSp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyState(failed: Boolean) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .clickable(actionRunCallback<RefreshActionCallback>())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (failed) "No se pudieron cargar los mensajes" else "Aún no hay mensajes",
            style = TextStyle(
                color = GrokiesTheme.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

class RefreshActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        WidgetStateUpdater.rerenderFromCache(context)
    }
}

class GrokiesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GrokiesGlanceWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FeedSyncScheduler.ensurePeriodicSync(context)
        FeedSyncScheduler.triggerImmediateSync(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: android.appwidget.AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val activeIds = appWidgetManager.getAppWidgetIds(
            android.content.ComponentName(context, GrokiesWidgetReceiver::class.java),
        )
        if (activeIds.isNotEmpty()) {
            FeedSyncScheduler.ensurePeriodicSync(context)
            FeedSyncScheduler.triggerImmediateSync(context)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        FeedSyncScheduler.cancelPeriodicSync(context)
    }
}
