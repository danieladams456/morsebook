package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.FixtureApplication
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class CoverPipelineTest {
    @get:Rule val temp = TemporaryFolder()

    private val pgEntry = catalogBook(1342, "Pride and Prejudice", "Jane Austen", "")
    private val seEntry = standardEntry()

    private fun newCache(
        dir: File = temp.newFolder(),
        fetcher: CoverFetcher?,
        clock: () -> Long = System::currentTimeMillis,
    ) = CoverCache(
        directory = dir,
        fetcher = fetcher,
        clock = clock,
        transcode = { it },
    )

    @Test fun promotesCachedCoverIntoBookDirectoryWithoutModifyingBookPb() = runBlocking {
        val booksDir = temp.newFolder("books")
        val cacheDir = temp.newFolder("covers")
        val fetches = AtomicInteger()
        val coverBytes = "valid-webp-bytes".toByteArray()
        val library = LocalLibrary(booksDir)
        val coordinator = LibraryCoordinator(library)
        val cache = newCache(cacheDir, fetcher = { fetches.incrementAndGet(); CoverFetchResult.Bytes(coverBytes) })
        val manager = CoverManager(cache, coordinator)

        // Preview populates Layer 1 LRU cache
        val preview = assertNotNull(manager.fetchPreview(seEntry.metadata))
        assertEquals(1, fetches.get())
        assertEquals(preview, manager.resolveCoverFile(seEntry.metadata))

        // Install book (text + book.pb only)
        coordinator.addFirstAvailable(seEntry, fixtureImporter())
        val installed = library.books.value.single()
        val manifestFile = booksDir.resolve("${installed.id}/book.pb")
        val manifestBefore = manifestFile.readBytes()
        assertNull(installed.coverFile)
        assertFalse(installed.coverUnavailable)
        // resolveCoverFile falls back to LRU cache immediately to avoid transition flash
        assertEquals(preview, manager.resolveCoverFile(installed.metadata, installed))

        // Promote from cache -> zero additional network fetches
        val durable = assertNotNull(manager.ensureInstalledCover(installed))
        assertEquals(1, fetches.get())
        assertEquals(booksDir.resolve("${installed.id}/$COVER_IMAGE_FILENAME"), durable)
        assertContentEquals(coverBytes, durable.readBytes())
        assertContentEquals(manifestBefore, manifestFile.readBytes())

        // Updated live book flow and reopened LocalLibrary both expose durable coverFile
        val live = library.books.value.single()
        assertEquals(durable, live.coverFile)
        assertFalse(live.coverUnavailable)
        assertEquals(durable, manager.resolveCoverFile(live.metadata, live))

        val reopened = LocalLibrary(booksDir).books.value.single()
        assertEquals(durable, reopened.coverFile)
        assertFalse(reopened.coverUnavailable)
    }

    @Test fun installSucceedsEvenWhenCoverFetchBlocksOrFails() = runBlocking {
        val booksDir = temp.newFolder("books")
        val library = LocalLibrary(booksDir)
        val coordinator = LibraryCoordinator(library)
        // Install touches only chapter text + book.pb; cover fetcher is never invoked during install
        val result = coordinator.addFirstAvailable(pgEntry, GutenbergImporter { "Chapter I\n\nIt is a truth." })
        assertEquals(pgEntry.id, result.id)
        assertEquals(setOf("book.pb", "1.txt"), booksDir.resolve(pgEntry.id).list()!!.toSet())
    }

    @Test fun unavailableCoverWritesSentinelAndStopsFutureRetriesAcrossSessions() = runBlocking {
        val booksDir = temp.newFolder("books")
        val fetches = AtomicInteger()
        val library = LocalLibrary(booksDir)
        val coordinator = LibraryCoordinator(library)
        coordinator.addFirstAvailable(pgEntry, GutenbergImporter { "Chapter I\n\nHello." })
        val manifestBefore = booksDir.resolve("${pgEntry.id}/book.pb").readBytes()

        val manager1 = CoverManager(
            newCache(fetcher = { fetches.incrementAndGet(); CoverFetchResult.Unavailable }),
            coordinator,
        )
        assertNull(manager1.ensureInstalledCover(library.books.value.single()))
        assertEquals(1, fetches.get())

        val sentinel = booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME")
        assertTrue(sentinel.isFile)
        assertEquals(0L, sentinel.length())
        assertContentEquals(manifestBefore, booksDir.resolve("${pgEntry.id}/book.pb").readBytes())
        assertTrue(library.books.value.single().coverUnavailable)
        assertNull(library.books.value.single().coverFile)

        // Fresh LocalLibrary + fresh CoverCache session still honors .cover-unavailable and skips fetch
        val reopenedLibrary = LocalLibrary(booksDir)
        val reopenedBook = reopenedLibrary.books.value.single()
        assertTrue(reopenedBook.coverUnavailable)
        val manager2 = CoverManager(
            newCache(fetcher = { fetches.incrementAndGet(); error("Must not retry unavailable cover") }),
            LibraryCoordinator(reopenedLibrary),
        )
        assertNull(manager2.ensureInstalledCover(reopenedBook))
        assertNull(manager2.fetchPreview(reopenedBook.metadata))
        assertEquals(1, fetches.get())
    }

    @Test fun transientFailurePersistsNothingAndRetriesOnNextNavigationAfterCooldown() = runBlocking {
        val booksDir = temp.newFolder("books")
        val now = AtomicLong(1_000_000L)
        val fetches = AtomicInteger()
        val library = LocalLibrary(booksDir)
        val coordinator = LibraryCoordinator(library)
        coordinator.addFirstAvailable(pgEntry, GutenbergImporter { "Chapter I\n\nHello." })

        val cache = newCache(
            fetcher = {
                if (fetches.incrementAndGet() == 1) CoverFetchResult.Failed
                else CoverFetchResult.Bytes("retry-cover".toByteArray())
            },
            clock = now::get,
        )
        val manager = CoverManager(cache, coordinator)

        assertNull(manager.ensureInstalledCover(library.books.value.single()))
        assertEquals(1, fetches.get())
        assertFalse(booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME").exists())
        assertFalse(booksDir.resolve("${pgEntry.id}/$COVER_IMAGE_FILENAME").exists())
        assertFalse(library.books.value.single().coverUnavailable)

        // Advance past cooldown and retry
        now.addAndGet(DEFAULT_COVER_FAILURE_COOLDOWN_MILLIS)
        val durable = assertNotNull(manager.ensureInstalledCover(library.books.value.single()))
        assertEquals(2, fetches.get())
        assertEquals("retry-cover", durable.readText())
        assertEquals(durable, library.books.value.single().coverFile)
    }

    @Test fun missingEmptyCorruptCoverAndStrayTmpNeverQuarantineBook() {
        val booksDir = temp.newFolder("books")
        val initial = LocalLibrary(booksDir)
        initial.addGutenberg(pgEntry) { "Chapter I\n\nHello." }
        val folder = booksDir.resolve(pgEntry.id)

        // 0-byte cover.img + stray .cover.*.tmp
        folder.resolve(COVER_IMAGE_FILENAME).writeBytes(byteArrayOf())
        val stray = folder.resolve(".cover.abc.tmp").apply { writeText("junk") }
        val reopenedEmpty = LocalLibrary(booksDir)
        assertTrue(reopenedEmpty.unavailableTitles.value.isEmpty())
        val bookEmpty = reopenedEmpty.books.value.single()
        assertNull(bookEmpty.coverFile)
        assertFalse(bookEmpty.coverUnavailable)
        assertFalse(stray.exists())

        // Corrupt non-empty cover.img still loads book cleanly
        folder.resolve(COVER_IMAGE_FILENAME).writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
        val reopenedCorrupt = LocalLibrary(booksDir)
        assertTrue(reopenedCorrupt.unavailableTitles.value.isEmpty())
        assertEquals(folder.resolve(COVER_IMAGE_FILENAME), reopenedCorrupt.books.value.single().coverFile)

        // Directory at cover.img path never fails validation
        assertTrue(folder.resolve(COVER_IMAGE_FILENAME).delete())
        assertTrue(folder.resolve(COVER_IMAGE_FILENAME).mkdir())
        val reopenedDir = LocalLibrary(booksDir)
        assertTrue(reopenedDir.unavailableTitles.value.isEmpty())
        assertNull(reopenedDir.books.value.single().coverFile)
    }

    @Test fun concurrentDeleteDuringInFlightCoverFetchDiscardsCoverSafely() = runBlocking {
        val booksDir = temp.newFolder("books")
        val library = LocalLibrary(booksDir)
        val coordinator = LibraryCoordinator({ library }, { /* clear history */ }, null, null, {})
        coordinator.addFirstAvailable(pgEntry, GutenbergImporter { "Chapter I\n\nHello." })
        val book = library.books.value.single()

        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<CoverFetchResult>()
        val manager = CoverManager(
            newCache(fetcher = { fetchStarted.complete(Unit); releaseFetch.await() }),
            coordinator,
        )

        val coverJob = async(Dispatchers.IO) { manager.ensureInstalledCover(book) }
        fetchStarted.await()

        coordinator.deleteBook(book.id)
        assertFalse(booksDir.resolve(book.id).exists())

        releaseFetch.complete(CoverFetchResult.Bytes("late-cover".toByteArray()))
        assertNull(coverJob.await())
        assertFalse(booksDir.resolve(book.id).exists())
        assertTrue(library.books.value.isEmpty())
    }

    @Test fun coverMutationsDoNotReservePlayback() = runBlocking {
        val booksDir = temp.newFolder("books")
        val library = LocalLibrary(booksDir)
        library.addGutenberg(pgEntry) { "Chapter I\n\nHello." }
        val playback = object : LibraryPlayback {
            override suspend fun reserve(id: String) = error("Cover writes must not pause playback")
            override suspend fun release(id: String, removed: Boolean) = error("Cover writes must not reserve playback")
        }
        val coordinator = LibraryCoordinator({ library }, {}, playback, null, {})
        val source = temp.newFile("cover.webp").apply { writeBytes("img".toByteArray()) }

        assertTrue(coordinator.saveCover(pgEntry.id, source))
        assertEquals(booksDir.resolve("${pgEntry.id}/$COVER_IMAGE_FILENAME"), library.books.value.single().coverFile)

        // When cover already exists, markCoverUnavailable is a safe no-op returning false
        assertFalse(coordinator.markCoverUnavailable(pgEntry.id))
        assertFalse(booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME").exists())
    }

    @Test fun repairResetsCoverStateAndRepromotesFromCache() = runBlocking {
        val booksDir = temp.newFolder("books")
        val cacheDir = temp.newFolder("covers")
        val fetches = AtomicInteger()
        val initial = LocalLibrary(booksDir)
        initial.addGutenberg(pgEntry) { "Chapter I\n\nOld text." }
        initial.markCoverUnavailable(pgEntry.id)
        assertTrue(booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME").isFile)

        // Damage chapter so repair runs
        assertTrue(booksDir.resolve("${pgEntry.id}/1.txt").delete())

        val reopened = LocalLibrary(booksDir, repairHistory = { _, _, _ -> })
        val coordinator = LibraryCoordinator(reopened)
        val cache = newCache(cacheDir, fetcher = {
            fetches.incrementAndGet()
            CoverFetchResult.Bytes("fresh-cover".toByteArray())
        })
        val manager = CoverManager(cache, coordinator)

        coordinator.repair(pgEntry.preferred, GutenbergImporter { "Chapter I\n\nRepaired text." })
        val repaired = reopened.books.value.single()
        assertNull(repaired.coverFile)
        assertFalse(repaired.coverUnavailable)
        assertFalse(booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME").exists())

        val durable = assertNotNull(manager.ensureInstalledCover(repaired))
        assertEquals(1, fetches.get())
        assertEquals("fresh-cover", durable.readText())

        // A second repair re-promotes from Layer 1 cache with zero extra network calls
        assertTrue(booksDir.resolve("${pgEntry.id}/1.txt").delete())
        val reopenedAgain = LocalLibrary(booksDir, repairHistory = { _, _, _ -> })
        val coordinatorAgain = LibraryCoordinator(reopenedAgain)
        val managerAgain = CoverManager(cache, coordinatorAgain)
        coordinatorAgain.repair(pgEntry.preferred, GutenbergImporter { "Chapter I\n\nRepaired twice." })
        val durableAgain = assertNotNull(managerAgain.ensureInstalledCover(reopenedAgain.books.value.single()))
        assertEquals(1, fetches.get())
        assertEquals("fresh-cover", durableAgain.readText())
    }

    @Test fun fixtureApplicationDisablesCoverFetcherAndNeverWritesUnavailableSentinel() = runBlocking {
        val fixtureApp = FixtureApplication()
        assertNull(fixtureApp.createCoverFetcher())

        val booksDir = temp.newFolder("books")
        val library = LocalLibrary(booksDir)
        library.addGutenberg(pgEntry) { "Chapter I\n\nOffline." }
        val coordinator = LibraryCoordinator(library)
        val cache = CoverCache(temp.newFolder("covers"), fixtureApp.createCoverFetcher())
        val manager = CoverManager(cache, coordinator)

        assertNull(manager.ensureInstalledCover(library.books.value.single()))
        assertNull(manager.fetchPreview(pgEntry.metadata))
        assertFalse(booksDir.resolve("${pgEntry.id}/$COVER_UNAVAILABLE_FILENAME").exists())
        assertFalse(library.books.value.single().coverUnavailable)
    }

    @Test fun disabledFetcherStillPromotesExistingLocalCacheHitWithoutNetwork() = runBlocking {
        val booksDir = temp.newFolder("books")
        val cacheDir = temp.newFolder("covers")
        val now = AtomicLong(1_000_000L)
        val library = LocalLibrary(booksDir)
        library.addGutenberg(pgEntry) { "Chapter I\n\nCached." }
        val otherEntry = catalogBook(12, "Uncached Book", "Author", "")
        library.addGutenberg(otherEntry) { "Chapter I\n\nUncached." }
        val coordinator = LibraryCoordinator(library)

        // Pre-populate disk cache for pgEntry only
        val cachedUrl = assertNotNull(coverUrlFor(pgEntry.metadata))
        val cachedBytes = "pre-cached-webp".toByteArray()
        val cachedFile = cacheDir.resolve(coverCacheKey(cachedUrl)).apply { writeBytes(cachedBytes) }
        java.nio.file.Files.setLastModifiedTime(cachedFile.toPath(), java.nio.file.attribute.FileTime.fromMillis(now.get()))

        val disabledCache = CoverCache(cacheDir, fetcher = null, clock = now::get)
        val manager = CoverManager(disabledCache, coordinator)

        // Existing cache entry promotes cleanly via promoteInstalledCover even when fetching is disabled
        val promoteJob = assertNotNull(manager.promoteInstalledCover(pgEntry.id))
        promoteJob.join()
        val promoted = library.books.value.single { it.id == pgEntry.id }
        val durable = assertNotNull(promoted.coverFile)
        assertEquals(booksDir.resolve("${pgEntry.id}/$COVER_IMAGE_FILENAME"), durable)
        assertContentEquals(cachedBytes, durable.readBytes())

        // Uncached entry makes zero network calls and never writes .cover-unavailable
        val uncached = library.books.value.single { it.id == otherEntry.id }
        assertNull(manager.ensureInstalledCover(uncached))
        assertFalse(booksDir.resolve("${otherEntry.id}/$COVER_UNAVAILABLE_FILENAME").exists())
        assertFalse(library.books.value.single { it.id == otherEntry.id }.coverUnavailable)
    }
}
