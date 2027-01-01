package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_PLACEHOLDER
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.ui.COVER_FALLBACK_TEST_TAG
import com.github.danieladams456.morsebook.app.ui.COVER_THUMBNAIL_TEST_TAG
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverFileResolver
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import morsebook.v1.CatalogEntry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private fun portraitJpeg(width: Int = 800, height: Int = 1200): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(32, 64, 96))
        return try {
            ByteArrayOutputStream().also { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out))
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeIndex(vararg entries: CatalogBook) = temp.newFile().also { file ->
        GZIPOutputStream(file.outputStream()).use { out ->
            for (entry in entries) {
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
    }

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitFor(condition: () -> Boolean) = ui.waitUntil(10_000) {
        ui.waitForIdle()
        condition()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun bookDetailsPreviewCoalescesAcrossAddToLibraryAndPromotesSingleFetch() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = writeIndex(entry)
        val fetches = AtomicInteger()
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseCover = CompletableDeferred<CoverFetchResult>()
        val loader = CoverLoader(
            cache = CoverCache(temp.newFolder("covers")),
            fetcher = { url ->
                assertEquals(coverUrlFor(entry.metadata), url)
                fetches.incrementAndGet()
                fetchStarted.complete(Unit)
                releaseCover.await()
            },
        )
        val covers = CoverRepository(loader, { app.coordinator })

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            fixtureImporter(),
                            onBookInstalled = { id -> covers.promoteInstalledCover(id) },
                        )
                    },
                    fetchCoverPreview = { book -> covers.fetchPreview(book) },
                    ensureInstalledCover = { book -> covers.ensureInstalledCover(book) },
                )
            }
        }

        // Library and Find Books never trigger network cover fetches
        waitFor("Library")
        assertEquals(0, fetches.get())
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        waitFor("Alice")
        assertEquals(0, fetches.get())

        // Opening Book Details starts preview fetch
        ui.onNodeWithText("Alice").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).fetchSemanticsNodes().isNotEmpty() }
        waitFor { fetchStarted.isCompleted }
        assertEquals(1, fetches.get())

        // Add to Library completes text install immediately without waiting for slow cover fetch
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Two")
        val manifestFile = app.filesDir.resolve("books/${entry.id}/book.pb")
        val manifestBefore = manifestFile.readBytes()
        assertNull(app.library.books.value.single().coverFile)

        // Release the original in-flight cover fetch (kept alive across CatalogBrowser teardown)
        releaseCover.complete(CoverFetchResult.Bytes(portraitJpeg(800, 1200)))
        waitFor { app.library.books.value.single().coverFile != null }

        assertEquals(1, fetches.get())
        val coverFile = assertNotNull(app.library.books.value.single().coverFile)
        assertEquals(app.filesDir.resolve("books/${entry.id}/$COVER_IMAGE_FILENAME"), coverFile)
        assertContentEquals(manifestBefore, manifestFile.readBytes())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(coverFile.path, bounds)
        assertEquals("image/webp", bounds.outMimeType)
        assertEquals(600, bounds.outWidth)
        assertEquals(900, bounds.outHeight)
    }

    @Test fun backingOutOfBookDetailsCancelsInFlightPreviewFetch() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = writeIndex(entry)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val loader = CoverLoader(
            cache = CoverCache(temp.newFolder("covers")),
            fetcher = {
                started.complete(Unit)
                try {
                    CompletableDeferred<CoverFetchResult>().await()
                } catch (e: CancellationException) {
                    cancelled.complete(Unit)
                    throw e
                }
            },
        )
        val covers = CoverRepository(loader, { app.coordinator })

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            fixtureImporter(),
                            onBookInstalled = { id -> covers.promoteInstalledCover(id) },
                        )
                    },
                    fetchCoverPreview = { book -> covers.fetchPreview(book) },
                    ensureInstalledCover = { book -> covers.ensureInstalledCover(book) },
                )
            }
        }

        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        waitFor("Alice")
        ui.onNodeWithText("Alice").performClick()
        waitFor { started.isCompleted }

        ui.onNodeWithContentDescription("Back").performClick()
        waitFor { cancelled.isCompleted }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun transientFailureRetriesOnSubsequentBookNavigationAndSucceeds() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val pg = catalogBook(11, "Alice in Wonderland", "Lewis Carroll", "")
        app.library.addGutenberg(pg) { "Chapter I\n\nDown the rabbit hole." }

        val now = AtomicLong(1_000_000L)
        val fetches = AtomicInteger()
        val attemptsCompleted = AtomicInteger()
        val loader = CoverLoader(
            cache = CoverCache(temp.newFolder("covers"), clock = now::get),
            fetcher = {
                if (fetches.incrementAndGet() == 1) CoverFetchResult.Failed
                else CoverFetchResult.Bytes(portraitJpeg(400, 600))
            },
            clock = now::get,
        )
        val covers = CoverRepository(loader, { app.coordinator })

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    ensureInstalledCover = { book ->
                        covers.ensureInstalledCover(book)
                        attemptsCompleted.incrementAndGet()
                    },
                )
            }
        }

        waitFor("Library")
        assertEquals(0, fetches.get())

        // First navigation fails transiently -> no .cover-unavailable written
        ui.onNodeWithText("Alice in Wonderland").performClick()
        waitFor("Chapter I")
        waitFor { attemptsCompleted.get() == 1 }
        assertEquals(1, fetches.get())
        assertNull(app.library.books.value.single().coverFile)
        assertFalse(app.library.books.value.single().coverUnavailable)
        assertFalse(app.filesDir.resolve("books/${pg.id}/$COVER_UNAVAILABLE_FILENAME").exists())

        // Advance past cooldown, leave and reopen Book -> retries once and persists cover.img
        now.addAndGet(DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS)
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor("Library")
        ui.onNodeWithText("Alice in Wonderland").performClick()
        waitFor("Chapter I")
        waitFor { app.library.books.value.single().coverFile != null }
        assertEquals(2, fetches.get())

        // Reopening a third time uses durable coverFile with zero additional fetches
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor("Library")
        ui.onNodeWithText("Alice in Wonderland").performClick()
        waitFor("Chapter I")
        ui.waitForIdle()
        assertEquals(2, fetches.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun libraryGutenbergRowShowsFallbackInitiallyAndSwitchesToCoverWhenPromotedOffline() = runTest {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val pg = catalogBook(11, "Alice in Wonderland", "Lewis Carroll", "")
        assertTrue(pg.metadata.coverArt.thumbnailWebp.isEmpty)
        app.library.addGutenberg(pg) { "Chapter I\n\nDown the rabbit hole." }

        val fetches = AtomicInteger()
        val loader = CoverLoader(
            cache = CoverCache(temp.newFolder("covers")),
            fetcher = {
                fetches.incrementAndGet()
                CoverFetchResult.Bytes(portraitJpeg(400, 600))
            },
        )
        val covers = CoverRepository(loader, { app.coordinator })
        val resolver = CoverFileResolver(covers::resolveCoverFile)

        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(
                    books = app.library.books.collectAsStateWithLifecycle().value,
                    playback = app.playback,
                    coverBitmaps = app.coverBitmaps,
                    coverFileResolver = resolver,
                )
            }
        }

        // Library renders 2:3 fallback slot with zero network fetches
        waitFor("Library")
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(CoverArtSize.Compact.width)
            .assertHeightIsEqualTo(CoverArtSize.Compact.height)
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, fetches.get())

        // Promoting/saving durable books/<id>/cover.img reactively upgrades the Library row in place
        val stagedCover = temp.newFile("promoted.webp").apply {
            writeBytes(assertNotNull(transcodeCoverImage(portraitJpeg(400, 600))))
        }
        assertTrue(app.coordinator.saveCover(pg.id, stagedCover))
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(CoverArtSize.Compact.width)
            .assertHeightIsEqualTo(CoverArtSize.Compact.height)
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, fetches.get())
    }

    @Test fun disableCoverFetcherHookDisablesApplicationCoverLoaderBeforeInit() = runTest {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        app.disableCoverFetcher()
        assertFalse(app.coverLoader.isFetchingEnabled)
        val pg = catalogBook(11, "Alice in Wonderland", "Lewis Carroll", "")
        app.library.addGutenberg(pg) { "Chapter I\n\nOffline." }
        assertNull(app.covers.ensureInstalledCover(app.library.books.value.single()))
        assertFalse(app.filesDir.resolve("books/${pg.id}/$COVER_UNAVAILABLE_FILENAME").exists())
        assertFalse(app.library.books.value.single().coverUnavailable)
    }
}
