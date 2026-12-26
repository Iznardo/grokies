package com.grokies.app

import android.content.Context
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.grokies.widget.data.AvatarCache
import com.grokies.widget.data.FeedRepository
import com.grokies.widget.model.WidgetBotItem
import com.grokies.widget.ui.GrokieAvatarRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val GROK_BOT_MISSING_MESSAGE = "Grok Bot no está instalado en este móvil"

/** Shared side margin, so text, rows and buttons line up on every screen. */
internal val ScreenMargin = 20.dp

private val Terracotta = Color(0xFFC65D28)

// Roles: surfaceContainer = recessed pills and bubbles, surfaceBright = selected segment,
// secondary = a setting that is switched on, outlineVariant = hairlines.
private val LightColors = lightColorScheme(
    primary = Color(0xFF141414),
    onPrimary = Color.White,
    secondary = Terracotta,
    onSecondary = Color.White,
    background = Color.White,
    onBackground = Color(0xFF181818),
    surface = Color.White,
    onSurface = Color(0xFF181818),
    onSurfaceVariant = Color(0xFF787874),
    surfaceBright = Color.White,
    surfaceContainer = Color(0xFFF2F2F0),
    surfaceContainerHighest = Color(0xFFF2F2F0),
    outline = Color(0xFF787874),
    outlineVariant = Color(0xFFEAEAE6),
    inverseSurface = Color(0xFF181818),
    inverseOnSurface = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF4F4F2),
    onPrimary = Color(0xFF111214),
    secondary = Terracotta,
    onSecondary = Color.White,
    background = Color(0xFF111214),
    onBackground = Color(0xFFF4F4F2),
    surface = Color(0xFF111214),
    onSurface = Color(0xFFF4F4F2),
    onSurfaceVariant = Color(0xFF8E9196),
    surfaceBright = Color(0xFF3A3D44),
    surfaceContainer = Color(0xFF1D1F23),
    surfaceContainerHighest = Color(0xFF1D1F23),
    outline = Color(0xFF8E9196),
    outlineVariant = Color(0xFF292B30),
    inverseSurface = Color(0xFFF4F4F2),
    inverseOnSurface = Color(0xFF111214),
)

@Composable
internal fun GrokiesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}

internal fun ComponentActivity.enableTransparentEdgeToEdge() {
    val bars = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
}

/** A Grokie ready to draw: its avatar is already decoded off the main thread. */
internal class GrokieUi(
    val item: WidgetBotItem,
    val avatar: ImageBitmap,
    val hasCustomAvatar: Boolean,
)

/**
 * Loads every stored Grokie, newest first. Hiding messages only affects the home screen,
 * so the app always reads the full text.
 */
internal suspend fun loadGrokies(context: Context): List<GrokieUi> = withContext(Dispatchers.IO) {
    FeedRepository.getInstance(context)
        .loadSnapshot(maxItems = FeedRepository.MAX_LIVE_BOTS, privacyMode = false)
        .getOrNull()
        ?.items.orEmpty()
        .sortedByDescending { it.updatedAt }
        .map { item ->
            GrokieUi(
                item = item,
                avatar = GrokieAvatarRenderer.render(
                    shape = item.avatarShape,
                    color = item.avatarColor,
                    customAvatar = AvatarCache.load(context, item.id),
                    sizePx = 256,
                ).asImageBitmap(),
                hasCustomAvatar = AvatarCache.hasCustom(context, item.id),
            )
        }
}

/** The bitmap is already a circular crop on a transparent background. */
@Composable
internal fun GrokieAvatar(avatar: ImageBitmap, size: Dp, modifier: Modifier = Modifier) {
    Image(bitmap = avatar, contentDescription = null, modifier = modifier.size(size))
}

/** The single filled action of a screen. */
@Composable
internal fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}
