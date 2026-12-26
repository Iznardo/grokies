package com.grokies.widget.data

import android.content.Context
import android.content.SharedPreferences

data class FeedConfig(
    val privacyMode: Boolean = false,
    val bgOpacityPercent: Int = DEFAULT_BG_OPACITY_PERCENT,
) {
    companion object {
        const val DEFAULT_BG_OPACITY_PERCENT = 82
    }
}

/** Persists the widget appearance in private SharedPreferences. */
class SecureFeedConfigStore private constructor(appContext: Context) {

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // Earlier versions could keep a remote feed URL and its token on the device.
        appContext.deleteSharedPreferences(LEGACY_TOKEN_PREFS_NAME)
        if (LEGACY_KEYS.any(prefs::contains)) {
            prefs.edit().apply { LEGACY_KEYS.forEach(::remove) }.apply()
        }
    }

    fun load(): FeedConfig = FeedConfig(
        privacyMode = prefs.getBoolean(KEY_PRIVACY_MODE, false),
        bgOpacityPercent = prefs
            .getInt(KEY_BG_OPACITY, FeedConfig.DEFAULT_BG_OPACITY_PERCENT)
            .coerceIn(30, 100),
    )

    fun save(config: FeedConfig) {
        prefs.edit()
            .putBoolean(KEY_PRIVACY_MODE, config.privacyMode)
            .putInt(KEY_BG_OPACITY, config.bgOpacityPercent.coerceIn(30, 100))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "grokies_feed_settings"
        private const val KEY_PRIVACY_MODE = "privacy_mode"
        private const val KEY_BG_OPACITY = "bg_opacity_percent"

        private const val LEGACY_TOKEN_PREFS_NAME = "grokies_encrypted_token"
        private val LEGACY_KEYS =
            listOf("source_mode", "use_demo_fixture", "feed_url", "animate_working_bots")

        @Volatile
        private var instance: SecureFeedConfigStore? = null

        fun getInstance(context: Context): SecureFeedConfigStore =
            instance ?: synchronized(this) {
                instance ?: SecureFeedConfigStore(context.applicationContext).also { instance = it }
            }
    }
}
