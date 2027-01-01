package com.corejbh.pocketcorelite.core

import android.content.Context
import com.corejbh.pocketcorelite.node.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The settings that are about the window, not about a node. */
data class LiteSettingsState(
    val theme: AppTheme = AppTheme.DARK,
    /** On by default, as in PocketCore: screens stay out of the recent-apps thumbnail. */
    val screenPrivacy: Boolean = true
)

/**
 * The two SETTINGS choices that are not about the node, kept across restarts.
 *
 * Reads and writes touch the preference file off the main thread; until the read
 * lands the defaults are in force, which are the private ones.
 */
object LiteSettings {
    private const val PREFS = "lite-settings"
    private const val KEY_THEME = "theme"
    private const val KEY_SCREEN_PRIVACY = "screen_privacy"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LiteSettingsState())
    val state: StateFlow<LiteSettingsState> = _state.asStateFlow()

    private var appContext: Context? = null

    fun attach(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        scope.launch {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _state.value = LiteSettingsState(
                theme = AppTheme.fromName(prefs.getString(KEY_THEME, null)),
                screenPrivacy = prefs.getBoolean(KEY_SCREEN_PRIVACY, true)
            )
        }
    }

    fun setTheme(theme: AppTheme) {
        _state.update { it.copy(theme = theme) }
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_THEME, theme.name)?.apply()
    }

    fun setScreenPrivacy(enabled: Boolean) {
        _state.update { it.copy(screenPrivacy = enabled) }
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_SCREEN_PRIVACY, enabled)?.apply()
    }
}
