package com.grokies.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.grokies.widget.data.AvatarCache
import com.grokies.widget.data.FeedConfig
import com.grokies.widget.data.FeedRepository
import com.grokies.widget.data.SecureFeedConfigStore
import com.grokies.widget.model.AvatarColor
import com.grokies.widget.model.AvatarShape
import com.grokies.widget.notifications.GrokBotNotificationListener
import com.grokies.widget.routing.DeepLinkRouter
import com.grokies.widget.sync.FeedSyncScheduler
import com.grokies.widget.sync.WidgetStateUpdater
import com.grokies.widget.ui.GrokieAvatarRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val GROK_BOT_PACKAGE = "ai.x.grok.bot"

private val OPACITY_OPTIONS = listOf(100, 82, 65, 45)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableTransparentEdgeToEdge()
        setContent {
            GrokiesTheme {
                GrokiesApp()
            }
        }
    }
}

@Composable
private fun GrokiesApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasAccess by remember { mutableStateOf(GrokBotNotificationListener.isEnabled(context)) }
    var resumeCount by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAccess = GrokBotNotificationListener.isEnabled(context)
                resumeCount++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (hasAccess) {
        MainScreen(resumeCount)
    } else {
        PermissionScreen(onActivate = { GrokBotNotificationListener.openSettings(context) })
    }
}

@Composable
private fun PermissionScreen(onActivate: () -> Unit) {
    val avatar = remember {
        GrokieAvatarRenderer.render(AvatarShape.TRIANGLE, AvatarColor.ORANGE, sizePx = 512)
            .asImageBitmap()
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = ScreenMargin, vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                GrokieAvatar(avatar = avatar, size = 144.dp)
                Spacer(Modifier.height(32.dp))
                Text(
                    text = "Grokies necesita acceso a tus notificaciones para mostrar los mensajes de Grok Bot.",
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
            }
            PrimaryButton(text = "Activar notificaciones", onClick = onActivate)
        }
    }
}

@Composable
private fun MainScreen(resumeCount: Int) {
    val context = LocalContext.current
    val configStore = remember { SecureFeedConfigStore.getInstance(context) }
    val repository = remember { FeedRepository.getInstance(context) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val repaintLock = remember { Mutex() }
    val liveRevision by repository.liveRevision.collectAsState()

    // Both stay null until their first load, so nothing is drawn with placeholder values.
    var config by remember { mutableStateOf<FeedConfig?>(null) }
    var grokies by remember { mutableStateOf<List<GrokieUi>?>(null) }
    var pendingAvatarBotId by rememberSaveable { mutableStateOf<String?>(null) }

    // Serialized so that quick successive taps always end on the latest saved settings.
    suspend fun repaintWidget() = repaintLock.withLock {
        WidgetStateUpdater.rerenderFromCache(context)
    }

    fun showMessage(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    fun saveConfig(updated: FeedConfig) {
        config = updated
        configStore.save(updated)
        scope.launch { repaintWidget() }
    }

    fun openGrokBotApp() {
        if (!openGrokBot(context)) showMessage(GROK_BOT_MISSING_MESSAGE)
    }

    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        val botId = pendingAvatarBotId
        pendingAvatarBotId = null
        if (uri != null && botId != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    AvatarCache.saveFromUri(context, botId, uri)
                }
                if (saved) {
                    grokies = loadGrokies(context)
                    repaintWidget()
                } else {
                    showMessage("No se pudo abrir la foto")
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        config = withContext(Dispatchers.IO) { configStore.load() }
        repaintWidget()
        FeedSyncScheduler.ensurePeriodicSyncIfWidgetsExist(context)
    }

    // Refreshes on return to the app and whenever a notification lands while it is open.
    LaunchedEffect(resumeCount, liveRevision) {
        grokies = loadGrokies(context)
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(top = 12.dp, bottom = 32.dp),
        ) {
            val list = grokies
            val currentConfig = config

            // The empty state has its own button to open Grok Bot.
            TopBar(showOpenGrokBot = !list.isNullOrEmpty(), onOpenGrokBot = ::openGrokBotApp)

            if (list != null && currentConfig != null) {
                Spacer(Modifier.height(12.dp))
                if (list.isEmpty()) {
                    EmptyGrokies(onOpenGrokBot = ::openGrokBotApp)
                } else {
                    list.forEach { grokie ->
                        GrokieRow(
                            grokie = grokie,
                            onOpen = {
                                DeepLinkRouter.openBot(context, grokie.item.id, grokie.item.deepLink)
                            },
                            onChangePhoto = {
                                pendingAvatarBotId = grokie.item.id
                                avatarPicker.launch("image/*")
                            },
                            onRestoreAvatar = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        AvatarCache.deleteCustom(context, grokie.item.id)
                                    }
                                    grokies = loadGrokies(context)
                                    repaintWidget()
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(48.dp))
                WidgetSettings(config = currentConfig, onChange = ::saveConfig)
            }
        }
    }
}

private fun openGrokBot(context: Context): Boolean {
    val intent = context.packageManager.getLaunchIntentForPackage(GROK_BOT_PACKAGE) ?: return false
    return runCatching { context.startActivity(intent) }.isSuccess
}

@Composable
private fun TopBar(showOpenGrokBot: Boolean, onOpenGrokBot: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = ScreenMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Grokies",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (showOpenGrokBot) {
            Button(
                onClick = onOpenGrokBot,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text("Abrir Grok Bot")
            }
        }
    }
}

@Composable
private fun EmptyGrokies(onOpenGrokBot: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text(
            text = "Tus Grokies aparecerán aquí cuando te envíen un mensaje.",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        PrimaryButton(text = "Abrir Grok Bot", onClick = onOpenGrokBot)
    }
}

@Composable
private fun GrokieRow(
    grokie: GrokieUi,
    onOpen: () -> Unit,
    onChangePhoto: () -> Unit,
    onRestoreAvatar: () -> Unit,
) {
    val item = grokie.item
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Abrir en Grok Bot", onClick = onOpen)
            .heightIn(min = 72.dp)
            .padding(horizontal = ScreenMargin, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GrokieAvatar(avatar = grokie.avatar, size = 44.dp)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp),
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.summary.replace('\n', ' '),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PhotoMenu(
            name = item.name,
            canRestore = grokie.hasCustomAvatar,
            onChangePhoto = onChangePhoto,
            onRestoreAvatar = onRestoreAvatar,
        )
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PhotoMenu(
    name: String,
    canRestore: Boolean,
    onChangePhoto: () -> Unit,
    onRestoreAvatar: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                painter = painterResource(R.drawable.ic_more),
                contentDescription = "Opciones de foto de $name",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp),
        ) {
            DropdownMenuItem(
                text = { Text("Cambiar foto") },
                onClick = {
                    expanded = false
                    onChangePhoto()
                },
            )
            if (canRestore) {
                DropdownMenuItem(
                    text = { Text("Restaurar avatar") },
                    onClick = {
                        expanded = false
                        onRestoreAvatar()
                    },
                )
            }
        }
    }
}

@Composable
private fun WidgetSettings(config: FeedConfig, onChange: (FeedConfig) -> Unit) {
    Column {
        Text(
            text = "Opacidad del widget",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = ScreenMargin),
        )
        Spacer(Modifier.height(12.dp))
        OpacitySelector(
            opacity = config.bgOpacityPercent,
            onSelect = { onChange(config.copy(bgOpacityPercent = it)) },
        )
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = config.privacyMode,
                    role = Role.Switch,
                    onValueChange = { onChange(config.copy(privacyMode = it)) },
                )
                .heightIn(min = 56.dp)
                .padding(horizontal = ScreenMargin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Ocultar mensajes en el widget",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = config.privacyMode,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.secondary,
                    checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                ),
            )
        }
    }
}

@Composable
private fun OpacitySelector(opacity: Int, onSelect: (Int) -> Unit) {
    // Older versions could store other values; mark the closest option.
    val selected = OPACITY_OPTIONS.minBy { abs(it - opacity) }

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin),
    ) {
        Row(
            modifier = Modifier
                .padding(4.dp)
                .selectableGroup(),
        ) {
            OPACITY_OPTIONS.forEach { percent ->
                val isSelected = percent == selected
                Surface(
                    shape = CircleShape,
                    color = if (isSelected) MaterialTheme.colorScheme.surfaceBright else Color.Transparent,
                    contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    shadowElevation = if (isSelected) 1.dp else 0.dp,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelect(percent) },
                            )
                            .heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("$percent%", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
