package com.grokies.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.grokies.widget.routing.DeepLinkRouter
import kotlinx.coroutines.launch

/** Shows a Grokie's last message when its conversation could not be opened in Grok Bot. */
class BotDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableTransparentEdgeToEdge()

        val botId = intent.getStringExtra(DeepLinkRouter.EXTRA_BOT_ID).orEmpty()
        val deepLink = intent.getStringExtra(DeepLinkRouter.EXTRA_DEEP_LINK).orEmpty()

        setContent {
            GrokiesTheme {
                BotDetailScreen(botId = botId, deepLink = deepLink)
            }
        }
    }
}

@Composable
private fun BotDetailScreen(botId: String, deepLink: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var grokie by remember { mutableStateOf<GrokieUi?>(null) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(botId) {
        grokie = loadGrokies(context).firstOrNull { it.item.id == botId }
        loaded = true
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            PrimaryButton(
                text = "Abrir en Grok Bot",
                onClick = {
                    if (DeepLinkRouter.openInGrokBot(context, botId, deepLink) == null) {
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(GROK_BOT_MISSING_MESSAGE)
                        }
                    }
                },
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = ScreenMargin, vertical = 16.dp),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(start = ScreenMargin, end = ScreenMargin, top = 32.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val current = grokie
            if (current != null) {
                GrokieAvatar(avatar = current.avatar, size = 104.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = current.item.name,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(32.dp))
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 22.dp,
                        topEnd = 22.dp,
                        bottomEnd = 22.dp,
                        bottomStart = 6.dp,
                    ),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.align(Alignment.Start),
                ) {
                    Text(
                        text = current.item.summary,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    )
                }
            } else if (loaded) {
                Text(
                    text = "No se encontró el mensaje de este Grokie",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
