package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Automatically saves YouTube Music tracks to offline storage while they are playing. */
object YtmSaveOnPlayPref {
    private const val PREF = "settings_prefs"
    private const val KEY = "ytm_save_while_playing"

    var on by mutableStateOf(
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getBoolean(KEY, false)
        }.getOrDefault(false),
    )
        private set

    fun set(context: Context, enabled: Boolean) {
        if (on == enabled) return
        on = enabled
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, enabled)
            .apply()
    }
}
