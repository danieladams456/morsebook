package com.github.danieladams456.morsebook.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.github.danieladams456.morsebook.TONE_HZ_RANGE
import com.github.danieladams456.morsebook.WPM_RANGE
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.playback.DEFAULT_TEXT_MODE
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import kotlinx.coroutines.flow.first
import java.io.IOException

internal fun playbackSettingsStore() = preferencesDataStore(
    name = "playback",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)
private val Context.settingsStore by playbackSettingsStore()
private val wpm = intPreferencesKey("wpm")
private val toneHz = intPreferencesKey("tone_hz")
private val textMode = stringPreferencesKey("text_mode")

private inline fun <reified T> Preferences.getOrNull(key: Preferences.Key<T>): T? =
    asMap()[key] as? T

private fun PlaybackTextMode.toPreferenceValue(): String = when (this) {
    PlaybackTextMode.FullText -> "full_text"
    PlaybackTextMode.CompletedWords -> "completed_words"
    PlaybackTextMode.Hidden -> "hidden"
}

private fun parseTextMode(value: String?): PlaybackTextMode = when (value) {
    "full_text" -> PlaybackTextMode.FullText
    "completed_words" -> PlaybackTextMode.CompletedWords
    "hidden" -> PlaybackTextMode.Hidden
    else -> DEFAULT_TEXT_MODE
}

internal data class PlaybackPreferences(
    val synthesis: SynthesisOptions = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ),
    val textMode: PlaybackTextMode = DEFAULT_TEXT_MODE
)

internal class PlaybackSettings(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.settingsStore)

    suspend fun load(): PlaybackPreferences {
        val preferences = try {
            store.data.first()
        } catch (_: IOException) {
            emptyPreferences()
        }
        val synthesis = SynthesisOptions(
            preferences.getOrNull(wpm)?.takeIf { it in WPM_RANGE } ?: DEFAULT_WPM,
            preferences.getOrNull(toneHz)?.takeIf { it in TONE_HZ_RANGE } ?: DEFAULT_TONE_HZ
        )
        return PlaybackPreferences(synthesis, parseTextMode(preferences.getOrNull(textMode)))
    }

    suspend fun save(settings: PlaybackPreferences) {
        store.edit {
            it[wpm] = settings.synthesis.wpm
            it[toneHz] = settings.synthesis.toneHz
            it[textMode] = settings.textMode.toPreferenceValue()
        }
    }
}
