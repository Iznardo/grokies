package com.grokies.widget.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.datastore.preferences.core.MutablePreferences
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.grokies.widget.data.FeedRepository
import com.grokies.widget.data.SecureFeedConfigStore
import com.grokies.widget.ui.GrokiesGlanceWidget
import com.grokies.widget.ui.WidgetStateKeys
import java.util.concurrent.TimeUnit

/** Periodically redraws the widget from the messages stored on this device. */
class FeedSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        WidgetStateUpdater.rerenderFromCache(applicationContext)
        return Result.success()
    }
}

object WidgetStateUpdater {
    suspend fun updateAll(context: Context, transform: (MutablePreferences) -> Unit) {
        val appContext = context.applicationContext
        val manager = GlanceAppWidgetManager(appContext)
        val ids = manager.getGlanceIds(GrokiesGlanceWidget::class.java)
        ids.forEach { glanceId ->
            updateAppWidgetState(appContext, glanceId) { prefs ->
                transform(prefs)
            }
            GrokiesGlanceWidget().update(appContext, glanceId)
        }
    }

    /**
     * Immediately re-renders all active widgets from stored data after settings,
     * avatar changes, or incoming Grok Bot notifications.
     */
    suspend fun rerenderFromCache(context: Context) {
        val appContext = context.applicationContext
        val config = SecureFeedConfigStore.getInstance(appContext).load()
        val repository = FeedRepository.getInstance(appContext)
        val encoded = repository.loadSnapshot(maxItems = FeedRepository.MAX_LIVE_BOTS)
            .getOrNull()
            ?.let { repository.encodeSnapshot(it) }

        updateAll(appContext) { prefs ->
            prefs[WidgetStateKeys.PRIVACY_MODE] = config.privacyMode
            prefs[WidgetStateKeys.BG_OPACITY_PERCENT] = config.bgOpacityPercent
            prefs[WidgetStateKeys.RENDER_NONCE] = System.currentTimeMillis()
            if (encoded != null) {
                prefs[WidgetStateKeys.SNAPSHOT_JSON] = encoded
            } else {
                prefs.remove(WidgetStateKeys.SNAPSHOT_JSON)
            }
        }
    }
}

object FeedSyncScheduler {
    private const val PERIODIC_WORK_NAME = "grokies_periodic_feed_sync"
    private const val MANUAL_WORK_NAME = "grokies_manual_feed_sync"

    suspend fun ensurePeriodicSyncIfWidgetsExist(context: Context) {
        val ids = GlanceAppWidgetManager(context.applicationContext)
            .getGlanceIds(GrokiesGlanceWidget::class.java)
        if (ids.isNotEmpty()) {
            ensurePeriodicSync(context)
        }
    }

    fun ensurePeriodicSync(context: Context) {
        val request = PeriodicWorkRequestBuilder<FeedSyncWorker>(
            repeatInterval = 15,
            repeatIntervalTimeUnit = TimeUnit.MINUTES,
        ).build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun triggerImmediateSync(context: Context) {
        val builder = OneTimeWorkRequestBuilder<FeedSyncWorker>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            builder.build(),
        )
    }

    fun cancelPeriodicSync(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC_WORK_NAME)
    }
}

class SilentSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_SILENT_SYNC) {
            FeedSyncScheduler.triggerImmediateSync(context)
        }
    }

    companion object {
        const val ACTION_SILENT_SYNC = "com.grokies.widget.ACTION_SILENT_SYNC"
    }
}

/**
 * Automatically redraws active widgets right after app install/update
 * so the user never has to manually refresh after an update.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            FeedSyncScheduler.ensurePeriodicSync(context)
            FeedSyncScheduler.triggerImmediateSync(context)
        }
    }
}
