package com.github.danieladams456.morsebook.app.data

import android.content.Context
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.playback.HistoryStatus
import com.github.danieladams456.morsebook.app.playback.PlaybackRuntime
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackSettingsTest {
    private val defaults = SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ)
    private val Context.testStore by playbackSettingsStore()

    @Test fun corruptPreferencesRecoverAndAcceptTheNextEdit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.preferencesDataStoreFile("playback")
        file.parentFile!!.mkdirs()
        file.writeBytes(byteArrayOf(0x80.toByte()))

        val settings = PlaybackSettings(context.testStore)
        assertEquals(defaults, settings.load())
        val edited = SynthesisOptions(27, 750)
        settings.save(edited)
        assertEquals(edited, settings.load())
    }

    @Test fun failedReadReturnsCoreDefaults() = runBlocking {
        val store = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("unavailable") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                error("A read failure should not overwrite preferences")
        }
        assertEquals(defaults, PlaybackSettings(store).load())
    }

    @Test fun unavailableSettingsDirectoryKeepsLibraryUsableAndReportsUnsavedEdit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = context.preferencesDataStoreFile("playback").parentFile!!
        directory.writeText("blocks the settings directory")
        val worker = Executors.newSingleThreadScheduledExecutor()
        try {
            val runtime = PlaybackRuntime(context, worker, PlaybackSettings(context.testStore))
            worker.submit {}.get(10, TimeUnit.SECONDS)
            assertEquals(HistoryStatus.Loaded, runtime.state.value.historyStatus)
            runtime.adjustSettings(wpmDelta = 1)
            worker.submit {}.get(10, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(DEFAULT_WPM + 1, runtime.state.value.settings.wpm)
            assertEquals("Settings couldn’t be saved", ShadowToast.getTextOfLatestToast())
        } finally {
            worker.shutdownNow()
        }
    }
}
