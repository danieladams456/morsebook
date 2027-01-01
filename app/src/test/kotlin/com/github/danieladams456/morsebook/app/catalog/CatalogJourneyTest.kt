package com.github.danieladams456.morsebook.app.catalog

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.github.danieladams456.morsebook.app.ui.COVER_FALLBACK_TEST_TAG
import com.github.danieladams456.morsebook.app.ui.COVER_THUMBNAIL_TEST_TAG
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.google.protobuf.ByteString
import morsebook.v1.CoverArt
import androidx.room.Room
import com.github.danieladams456.morsebook.DEFAULT_SAMPLE_RATE_HZ
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.MorsePcmStream
import com.github.danieladams456.morsebook.StreamOptions
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.CatalogBrowser
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_FIELD_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_PLACEHOLDER
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.data.ReadingDatabase
import com.github.danieladams456.morsebook.app.data.loadReading
import com.github.danieladams456.morsebook.app.playback.AudioDevice
import com.github.danieladams456.morsebook.app.playback.progress
import com.github.danieladams456.morsebook.app.playback.PlaybackController
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import morsebook.v1.CatalogEntry
import morsebook.v1.SourceType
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
class CatalogJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun thumbnailsFollowTheInstalledEditionOffline() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val bytes = ByteString.newOutput().apply {
            check(Bitmap.createBitmap(48, 72, Bitmap.Config.RGB_565)
                .compress(Bitmap.CompressFormat.WEBP_LOSSY, 20, this))
        }.toByteString()
        val alice = standardEntry()
        val edition = alice.metadata.toBuilder()
            .setCoverArt(CoverArt.newBuilder().setThumbnailWebp(bytes)).build()
        val corrupt = edition.toBuilder().setId("se-broken").setTitle("Broken")
            .setCoverArt(CoverArt.newBuilder().setThumbnailWebp(ByteString.copyFromUtf8("bad"))).build()
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { output ->
            CatalogBook(edition, listOf(edition, alice.editions.last())).writeEntryTo(output)
            CatalogBook(corrupt).writeEntryTo(output)
            for (number in 1..20) catalogBook(number, "Title $number", "Author", "").writeEntryTo(output)
            CatalogBook(edition.toBuilder().setId("se-long").setTitle("Long title ".repeat(10)).build())
                .writeEntryTo(output)
        }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(app.library.books.collectAsStateWithLifecycle().value, app.playback, catalogFactory = {
                    CatalogBrowserModel(app.coordinator, { ContentSearch.open(index.inputStream()) }, fixtureImporter())
                })
            }
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("author")
        waitFor("Alice")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag("cover-thumbnail", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val cover = ui.onNodeWithTag("cover-thumbnail", useUnmergedTree = true)
        cover.assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(72.dp)
        ui.onNodeWithText("Alice").assertHeightIsEqualTo(96.dp)
        ui.onNodeWithText("Broken").assertIsDisplayed()
        ui.onNode(
            hasTestTag(COVER_FALLBACK_TEST_TAG) and hasAnyAncestor(hasTestTag("catalog-row-se-broken")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(72.dp)
        ui.onNode(
            hasTestTag(COVER_THUMBNAIL_TEST_TAG) and hasAnyAncestor(hasTestTag("catalog-row-se-broken")),
            useUnmergedTree = true,
        ).assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        cover.assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(22)
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag("cover-thumbnail", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        cover.assertIsDisplayed()
        ui.onNodeWithText("Long title ", substring = true).assertHeightIsAtLeast(97.dp)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Two")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag("cover-thumbnail", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        cover.assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor("Library")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag("cover-thumbnail", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        cover.assertIsDisplayed()
        assertEquals(bytes, app.library.books.value.single().metadata.coverArt.thumbnailWebp)
    }

    @Test fun searchAddStandardEditionAndReadSecondChapter() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { standardEntry().writeEntryTo(it) }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = {
                    CatalogBrowserModel(app.coordinator, { ContentSearch.open(index.inputStream()) }, fixtureImporter())
                })
            }
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("author")
        waitFor("Alice")
        ui.onNodeWithText("Alice").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertExists()
        ui.onNodeWithText("Standard Ebooks").assertDoesNotExist()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Two")
        ui.onNodeWithText("Two").performClick()
        waitFor("Down the rabbit hole.")
        ui.onNodeWithContentDescription("Play").assertExists()
        assertEquals("se-alice", app.library.books.value.single().id)
    }

    private fun <T> withDatabase(block: (ReadingDatabase) -> T): T {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val db = Room.databaseBuilder(app, ReadingDatabase::class.java, "catalog-test.db")
            .allowMainThreadQueries().build()
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    @Test fun standardEditionSurvivesRestartAndResumesAtSelectedWord() {
        val folder = temp.newFolder()
        val entry = standardEntry()
        val installed = LocalLibrary(folder).add(entry, importer = fixtureImporter())
        assertEquals(fixtureStandardRevision, installed.metadata.revision)
        assertEquals(listOf("One", "Two"), installed.chapters.map { it.title })
        val key = ChapterKey(entry.id, "2")
        val offset = "Down the ".length
        withDatabase { it.reading().started(key, offset) }
        val offline = LocalLibrary(folder)
        val reading = withDatabase { db ->
            loadReading(offline.books.value, db.reading()) { error("Unexpected load") }
        }
        assertEquals(key, reading.lastPlayed)
        val text = offline.loadChapterText(key.book, key.chapter)
        assertEquals("Down the rabbit hole.", text)
        val stream = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
        assertEquals(offset, stream.seekToWord(reading.bookmarks.getValue(key))?.start)
        assertEquals(1, stream.read(SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ), ShortArray(1)).framesWritten)
    }

    @Test fun stagedRepairAlignsRoomProgressAndPreview() = withDatabase { db ->
        val entry = CatalogBook(standardEntry().editions.last())
        val dao = db.reading()
        val key = ChapterKey(entry.id, "1")
        val silent = object : AudioDevice {
            override fun acquireFocus() = error("Unexpected playback")
            override fun abandonFocus() = Unit
            override fun open() = error("Unexpected playback")
        }
        for ((source, offset, range) in listOf(
            Triple("A End", 18, 2..4),
            Triple("A Longer T", 5, 2..7),
            Triple("A ... T", 3, 0..0),
            Triple("A 😀 T", 3, 0..0),
            Triple("A 😀 End", 6, 5..7)
        )) {
            val folder = temp.newFolder()
            LocalLibrary(folder).addGutenberg(entry) { "Chapter I\n\nOriginal long chapter." }
            dao.started(key, offset)
            assertTrue(folder.resolve("${entry.id}/1.txt").delete())
            val library = LocalLibrary(folder, repairHistory = dao::repairBook)
            library.addGutenberg(entry) { "Chapter I\n\n$source" }
            val text = library.loadChapterText(key.book, key.chapter)
            assertEquals(source, text)
            val expected = range.first
            assertEquals(expected, dao.chapters().single().offset)
            val history = loadReading(library.books.value, dao) { error("Already repaired") }
            val player = PlaybackController({ text }, silent)
            player.restore(history)
            assertEquals(expected.toFloat() / text.length, player.state.progress(key, text.length))
            val preview = player.preview(key, player.state.bookmarks.getValue(key))
            assertEquals(expected, preview.word?.start)
            assertEquals(range.last + 1, preview.word?.endExclusive)
        }
    }

    @Test fun repairRestoresProgressAtPlayableWordStarts() = withDatabase { db ->
        val entry = standardEntry()
        val folder = temp.newFolder()
        LocalLibrary(folder).add(entry, importer = fixtureImporter())
        val key = ChapterKey(entry.id, "1")
        val read = ChapterKey(entry.id, "2")
        val dao = db.reading()
        dao.started(key, 12)
        dao.setRead(read, true)
        assertTrue(folder.resolve("${entry.id}/1.txt").delete())
        val library = LocalLibrary(folder, repairHistory = dao::repairBook)
        library.add(entry, importer = fixtureImporter())
        val history = loadReading(library.books.value, dao) { error("Offset should already be resolved") }
        assertEquals(0, history.bookmarks[key])
        assertEquals(setOf(read), history.readChapters)
        assertEquals(key, history.lastPlayed)
        val other = ChapterKey("pg-11", "1")
        dao.checkpoint(other, 9)
        dao.repairBook(library.books.value.single(), reset = true) { error("Unexpected load") }
        assertEquals(null, dao.lastPlayed())
        assertEquals(listOf(other.book), dao.chapters().map { it.book })
    }

    @Test fun libraryRepairFindsTheExactGroupedEditionAndRestoresLiveHistory() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val pg = CatalogBook(entry.editions.last())
        val folder = app.filesDir.resolve("books")
        LocalLibrary(folder).addGutenberg(pg) { "Chapter I\n\nOriginal." }
        assertTrue(folder.resolve("${pg.id}/1.txt").delete())
        val key = ChapterKey(pg.id, "1")
        kotlinx.coroutines.runBlocking(Dispatchers.IO) { app.reading.started(key, 7) }
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { entry.writeEntryTo(it) }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(app.library.books.collectAsState().value, app.playback,
                    catalogFactory = {
                        CatalogBrowserModel(app.coordinator, { ContentSearch.open(index.inputStream()) },
                            GutenbergImporter { "Chapter I\n\nNew." })
                    }, deleteBook = app.coordinator::deleteBook,
                    unavailable = app.library.unavailableTitles.collectAsState().value)
            }
        }
        waitFor("Unable to load")
        ui.onNodeWithText(pg.title).performClick()
        ui.onNodeWithText("Repair book").performClick()
        waitFor("Chapter I")
        waitFor { app.playback.state.value.bookmarks[key] == 0 }
        assertEquals(key, app.playback.state.value.lastPlayed)
        assertEquals(pg.id, app.library.books.value.single().id)
    }

    @Test fun fallbackAsksBeforeResetAndReusesTheConfirmedDownload() {
        val folder = temp.newFolder()
        val entry = standardEntry()
        val pg = CatalogBook(entry.editions.last())
        LocalLibrary(folder).addGutenberg(pg) { "Old." }
        assertTrue(folder.resolve("${pg.id}/1.txt").delete())
        val actions = mutableListOf<Boolean>()
        val library = LocalLibrary(folder, repairHistory = { _, reset, _ -> actions += reset })
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { entry.writeEntryTo(it) }
        val attempts = AtomicInteger()
        val model = CatalogBrowserModel(LibraryCoordinator(library), { ContentSearch.open(index.inputStream()) },
            ProviderImporter(GutenbergImporter { attempts.incrementAndGet(); "Chapter I\n\nNew." },
                StandardEbooksImporter(fakeCallFactory { _, _ -> throw IOException("Offline") })))
        model.select(entry)
        ui.setContent { MorsebookTheme { CatalogBrowser(model, {}, {}) } }
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Reset and repair")
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(actions.isEmpty())
        assertTrue(library.books.value.isEmpty())
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Reset and repair")
        ui.onNodeWithText("Reset and repair").performClick()
        waitFor("Using Project Gutenberg")
        assertEquals(2, attempts.get())
        assertEquals(listOf(true), actions)
        assertEquals("New.", library.loadChapterText(pg.id, "1"))
    }

    @Test fun fallbackDisclosesStandardEbooksAfterGutenbergFails() {
        val library = LocalLibrary(temp.newFolder())
        val editions = standardEntry().editions.reversed()
        val entry = CatalogBook(editions.first(), editions)
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { entry.writeEntryTo(it) }
        val model = CatalogBrowserModel(LibraryCoordinator(library), { ContentSearch.open(index.inputStream()) },
            ProviderImporter(GutenbergImporter { throw IOException("Offline") }, fixtureImporter()))
        model.select(entry)
        ui.setContent { MorsebookTheme { CatalogBrowser(model, {}, {}) } }
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Using Standard Ebooks")
        ui.onNodeWithText("($standardSlug)", substring = true).assertIsDisplayed()
        ui.onNodeWithText("https://", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Continue").performClick()
        assertEquals("se-alice", model.openedBook)
    }

    @Test fun fallbackDisclosesAndReusesOnlyTheGroupedGutenbergCopy() {
        val library = LocalLibrary(temp.newFolder())
        val entry = standardEntry()
        val other = CatalogBook(entry.editions.last())
        library.addGutenberg(other) { "Other text." }
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { entry.writeEntryTo(it) }
        val model = CatalogBrowserModel(LibraryCoordinator(library), { ContentSearch.open(index.inputStream()) },
            ProviderImporter(GutenbergImporter { error("Already installed") },
                StandardEbooksImporter(fakeCallFactory { _, _ -> throw IOException("Offline") })))
        model.select(entry)
        ui.setContent { MorsebookTheme { CatalogBrowser(model, {}, {}) } }
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertExists()
        ui.onNodeWithText("Standard Ebooks").assertDoesNotExist()
        ui.onNodeWithText("This edition is in your Library.").assertDoesNotExist()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Using Project Gutenberg")
        assertEquals(null, model.openedBook)
        ui.onNodeWithText("Continue").performClick()
        assertEquals(other.id, model.openedBook)
        assertEquals(listOf(other.id), library.books.value.map { it.id })
    }


    @Test fun packagedIndexInstallsIntoAnEmptyLibraryAndReopensOffline() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val catalog = openCatalog(app)
        val result = catalog.search("london wild call").single { it.editions.any { b -> b.id == "pg-215" } }
        assertEquals(result.editions.first(), result.metadata)
        val book = CatalogBook(result.editions.first { it.id == "pg-215" }, result.editions)
        val preferred = book.editions.first()
        assertEquals(SourceType.STANDARD_EBOOKS, preferred.source.type)
        assertEquals(215, book.number)
        assertEquals(book.metadata, book.editions.first { it.source.type == SourceType.PROJECT_GUTENBERG })
        assertTrue(app.library.books.value.isEmpty())
        assertEquals("pg-${book.number}", book.id)
        val folder = temp.newFolder()
        LocalLibrary(folder).addGutenberg(book) { number ->
            assertEquals(book.number, number)
            "Chapter I\n\nInto the wild."
        }
        val installed = LocalLibrary(folder).books.value.single()
        assertEquals(book.metadata, installed.metadata.toBuilder().clearChapters().build())
    }

    @Test fun groupedCatalogLeavesLegacyEditionAndPlaybackIntact() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val folder = temp.newFolder()
        File("src/fixtures/assets/books/pg-215").copyRecursively(folder.resolve("pg-215"))
        val original = LocalLibrary(folder).books.value.single().metadata
        assertEquals("pg-215", original.id)
        val key = ChapterKey("pg-215", "01")
        val offset = "CHAPTER I. Into the ".length
        withDatabase { it.reading().started(key, offset) }

        val results = openCatalog(app).search("london wild call")
        assertTrue(results.single { it.editions.any { b -> b.id == key.book } }.id.startsWith("se-"))
        val reopened = LocalLibrary(folder)
        assertEquals(original, reopened.books.value.single().metadata)
        val history = withDatabase { db ->
            loadReading(reopened.books.value, db.reading()) { error("Valid bookmark needs only metadata") }
        }
        assertEquals(key, history.lastPlayed)
        assertEquals(key, history.playbackState().lastPlayed)
        val text = reopened.loadChapterText(key.book, key.chapter)
        assertTrue(text.startsWith("CHAPTER I. Into the Primitive"))
        val stream = MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
        assertEquals(offset, stream.seekToWord(history.bookmarks.getValue(key))?.start)
        assertEquals(1, stream.read(SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ), ShortArray(1)).framesWritten)
    }

    private fun waitFor(text: String) = ui.waitUntil(10000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitFor(condition: () -> Boolean) = ui.waitUntil(10000) {
        ui.waitForIdle()
        condition()
    }

    private fun CatalogBook.writeEntryTo(output: GZIPOutputStream) =
        CatalogEntry.newBuilder().addAllEditions(editions).build().writeDelimitedTo(output)

    @Test fun pendingDeletionBlocksTheSameCatalogEdition() {
        val folder = temp.newFolder()
        val library = LocalLibrary(folder)
        val book = catalogBook(215, "The Call of the Wild", "Jack London", "")
        library.addGutenberg(book) { "Text." }
        assertFailsWith<IllegalStateException> {
            library.delete(book.id) {
                folder.resolve(book.id).writeText("blocks rollback")
                error("Room")
            }
        }
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { book.writeEntryTo(it) }
        val model = CatalogBrowserModel(LibraryCoordinator(library), { ContentSearch.open(index.inputStream()) }) { error("Unexpected download") }
        model.select(book)
        ui.setContent { MorsebookTheme { CatalogBrowser(model, {}, {}) } }
        ui.onNodeWithText("Deletion pending. Will retry at startup.").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Add to Library").assertDoesNotExist()
    }

    @Test fun oneLoadThroughDetailsAndRecreationUntilBackOrOpen() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val file = temp.newFile()
        GZIPOutputStream(file.outputStream()).use { output ->
            for (number in 200..220) catalogBook(number, "Title $number", "Writer", "Subject")
                .writeEntryTo(output)
        }
        app.library.addGutenberg(catalogBook(215, "Title 215", "Writer", "Subject")) { "Already installed." }
        val loads = AtomicInteger()
        val cleared = AtomicInteger()
        val ready = CountDownLatch(1)
        val factory = {
            CatalogBrowserModel(app.coordinator, {
                check(Looper.myLooper() != Looper.getMainLooper())
                loads.incrementAndGet()
                check(ready.await(15, TimeUnit.SECONDS))
                ContentSearch.open(file.inputStream())
            }) { error("Already installed") }.apply { addCloseable { cleared.incrementAndGet() } }
        }
        val scenario = ui.activityRule.scenario
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    MorsebookTheme { LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = factory) }
                }
            }
            ui.waitForIdle()
        }
        render()
        waitFor("Library")
        assertEquals(0, loads.get())
        ui.onNodeWithContentDescription("Find Books").performClick()
        waitFor { loads.get() == 1 }
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("Writ")
        ui.mainClock.advanceTimeBy(200)
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("er")
        ready.countDown()
        waitFor("Title 200")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        ui.onNodeWithText("Title 214").performClick()
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertExists()
        scenario.recreate()
        render()
        ui.onNodeWithText("Title 214").assertExists()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNode(hasSetTextAction()).assert(hasText("Writer"))
        ui.onNodeWithText("Title 214").assertIsDisplayed()
        ui.onNodeWithText("Title 215").performScrollTo().performClick()
        ui.onNodeWithText("Open in Library").assertExists()
        ui.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, loads.get())
        assertEquals(0, cleared.get())
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor("Library")
        waitFor { cleared.get() == 1 }

        ui.onNodeWithContentDescription("Find Books").performClick()
        waitFor { loads.get() == 2 }
        ui.onNodeWithText("Title 214").assertDoesNotExist()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("215")
        waitFor("Title 215")
        ui.onNodeWithText("Title 215").performClick()
        ui.onNodeWithText("This edition is in your Library.").assertExists()
        ui.onNodeWithText("Open in Library").performClick()
        waitFor { cleared.get() == 2 }
        assertEquals(2, loads.get())
    }

    @Test fun exitingCancelsSearchEvenWhenTheIndexIsStillReturningResults() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val index = object : ContentSearch {
            override fun search(query: String, limit: Int): List<CatalogBook> {
                started.countDown()
                check(finish.await(15, TimeUnit.SECONDS))
                return listOf(catalogBook(11, "Late result", "", ""))
            }
        }
        lateinit var browser: CatalogBrowserModel
        ui.setContent {
            LibraryBrowser(app.library.books.collectAsState().value, app.playback, catalogFactory = {
                CatalogBrowserModel(app.coordinator, { index }) { error("Unexpected download") }
                    .also { browser = it }
            })
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("late")
        waitFor { started.count == 0L }
        val previous = browser
        val scope = previous.viewModelScope.coroutineContext.job
        try {
            ui.onNodeWithContentDescription("Back").performClick()
            waitFor("Library")
            waitFor { scope.isCancelled }
            ui.onNodeWithContentDescription("Find Books").performClick()
            ui.waitForIdle()
            assertTrue(browser !== previous)
        } finally {
            finish.countDown()
        }
        waitFor { scope.isCompleted }
        assertTrue(previous.results.isEmpty())
        ui.onNodeWithText("Late result").assertDoesNotExist()
    }

    @Test fun searchInspectRetryAddAndOpenChapter() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use {
            catalogBook(11, "Alice in Wonderland", "Lewis Carroll", "Fantasy").writeEntryTo(it)
        }
        var attempts = 0
        val cleared = AtomicInteger()
        val factory = {
            CatalogBrowserModel(app.coordinator, { ContentSearch.open(index.inputStream()) }, ProviderImporter(GutenbergImporter {
                if (++attempts == 1) throw IOException("Offline")
                "Chapter I\n\nDown the rabbit hole."
            })).apply { addCloseable { cleared.incrementAndGet() } }
        }
        ui.setContent {
            MorsebookTheme {
                LibraryBrowser(app.library.books.collectAsState().value, app.playback,
                    catalogFactory = factory, deleteBook = app.coordinator::deleteBook)
            }
        }
        waitFor("Library")
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("carroll alice")
        waitFor("Alice in Wonderland")
        ui.onNodeWithText("Alice in Wonderland").performClick()
        ui.onNodeWithText("Fantasy").assertExists()
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Couldn’t add this edition. Check your connection and try again.")
        assertEquals(0, cleared.get())
        ui.onNodeWithText("Add to Library").performClick()
        waitFor("Chapter I")
        waitFor { cleared.get() == 1 }
        ui.onNodeWithText("Chapter I").performClick()
        waitFor("Down the rabbit hole.")
        ui.onNodeWithContentDescription("Play").assertExists()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Delete book").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Chapter I").assertExists()
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Delete book").performClick()
        ui.onNodeWithText("Delete").performClick()
        waitFor("Library")
        ui.onNodeWithText("Alice in Wonderland").assertDoesNotExist()
        kotlin.test.assertNull(app.playback.state.value.lastPlayed)
        kotlin.test.assertNull(app.playback.state.value.activeChapter)
    }

    @Test fun repairRouteSkipsInitialSearchFocusAndKeyboardShow() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val pg = CatalogBook(entry.editions.last())
        val folder = app.filesDir.resolve("books")
        LocalLibrary(folder).addGutenberg(pg) { "Chapter I\n\nOriginal." }
        assertTrue(folder.resolve("${pg.id}/1.txt").delete())
        val index = temp.newFile()
        GZIPOutputStream(index.outputStream()).use { entry.writeEntryTo(it) }
        val indexReady = CountDownLatch(1)
        var showCalls = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() { showCalls++ }
            override fun hide() = Unit
        }
        try {
            ui.setContent {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    MorsebookTheme {
                        LibraryBrowser(
                            app.library.books.collectAsState().value,
                            app.playback,
                            catalogFactory = {
                                CatalogBrowserModel(
                                    app.coordinator,
                                    {
                                        check(indexReady.await(10, TimeUnit.SECONDS))
                                        ContentSearch.open(index.inputStream())
                                    },
                                    GutenbergImporter { "Chapter I\n\nNew." },
                                )
                            },
                            deleteBook = app.coordinator::deleteBook,
                            unavailable = app.library.unavailableTitles.collectAsState().value,
                        )
                    }
                }
            }
            waitFor("Unable to load")
            ui.onNodeWithText(pg.title).performClick()
            ui.onNodeWithText("Repair book").performClick()
            waitFor("Finding edition…")
            ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertDoesNotExist()
            assertEquals(0, showCalls)
            indexReady.countDown()
            waitFor("Chapter I")
            assertEquals(0, showCalls)
        } finally {
            indexReady.countDown()
        }
    }
}
