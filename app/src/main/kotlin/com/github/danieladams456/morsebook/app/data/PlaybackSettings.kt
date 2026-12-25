package com.github.danieladams456.morsebook.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.SynthesisOptions
import kotlinx.coroutines.flow.first
import java.io.IOException

internal fun playbackSettingsStore() = preferencesDataStore(
    name = "playback",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)
private val Context.settingsStore by playbackSettingsStore()
private val wpm = intPreferencesKey("wpm")
private val toneHz = intPreferencesKey("tone_hz")

internal class PlaybackSettings(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsStore)

    suspend fun load(): SynthesisOptions {
        val preferences = try {
            store.data.first()
        } catch (_: IOException) {
            emptyPreferences()
        }
        return SynthesisOptions(
            preferences[wpm]?.takeIf { it in WPM_RANGE } ?: DEFAULT_WPM,
            preferences[toneHz]?.takeIf { it in TONE_HZ_RANGE } ?: DEFAULT_TONE_HZ
        )
    }

    suspend fun save(settings: SynthesisOptions) {
        store.edit {
            it[wpm] = settings.wpm
            it[toneHz] = settings.toneHz
        }
    }
}
