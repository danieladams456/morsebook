package com.github.danieladams456.morsebook.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.PendingCleanup
import com.github.danieladams456.morsebook.app.catalog.ProviderImporter
import com.github.danieladams456.morsebook.app.catalog.openCatalog
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.Recovery
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme

class MainActivity : ComponentActivity() {
    private companion object {
        // Activity recreation keeps the route. A new process must initialize it from Room.
        val processId = java.util.UUID.randomUUID().toString()
        const val PROCESS_KEY = "morsebook.process"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PROCESS_KEY, processId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState?.takeIf { it.getString(PROCESS_KEY) == processId })
        val app = application as MorseApplication
        setContent {
            MorsebookTheme {
                val recovery by app.playback.recovery.collectAsStateWithLifecycle()
                if (recovery != Recovery.Ready) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
                            if (recovery == Recovery.Loading) CircularProgressIndicator()
                            else Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("Couldn’t open your library.", color = MaterialTheme.colorScheme.error)
                                Button(onClick = app.playback::retryRecovery) { Text("Retry") }
                            }
                        }
                    }
                    return@MorsebookTheme
                }
                val installed = app.coordinator
                val covers = app.covers
                val coverFileResolver = remember(covers) { CoverFileResolver(covers::resolveCoverFile) }
                val books by installed.books.collectAsStateWithLifecycle()
                val pending by installed.pendingDeletionTitles.collectAsStateWithLifecycle()
                val unavailable by installed.unavailableTitles.collectAsStateWithLifecycle()
                LibraryBrowser(
                    books = books,
                    playback = app.playback,
                    catalogFactory = {
                        CatalogBrowserModel(
                            installed,
                            { openCatalog(app) },
                            ProviderImporter(app.httpClient),
                            onBookInstalled = { id -> covers.promoteInstalledCover(id) },
                        )
                    },
                    deleteBook = { id ->
                        try {
                            installed.deleteBook(id)
                        } catch (failure: PendingCleanup) {
                            android.util.Log.w("Library", "Book deletion pending recovery", failure)
                            Toast.makeText(app, "Deletion incomplete. Will retry at startup.", Toast.LENGTH_LONG).show()
                        }
                    },
                    unavailable = unavailable,
                    pending = pending,
                    fetchCoverPreview = { book -> covers.fetchPreview(book) },
                    ensureInstalledCover = { book -> covers.ensureInstalledCover(book) },
                    coverBitmaps = app.coverBitmaps,
                    coverFileResolver = coverFileResolver,
                )
            }
        }
    }
}
