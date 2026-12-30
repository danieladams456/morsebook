package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.catalog.CatalogBook
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import morsebook.v1.Book
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal fun catalogBook(number: Int, title: String, authors: String, subjects: String) =
    CatalogBook(Book.newBuilder().setId("pg-$number").setTitle(title)
        .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId(number.toString()))
        .addAuthors(authors).addSubjects(subjects).build())

class LocalLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val entry = catalogBook(11, "Alice", "Carroll", "")

    @Test fun htmlResponseWithBomAndIndentedCrLfTriggersFallback() = runTest {
        val group = CatalogBook(entry.metadata, listOf(entry.metadata, standardEntry().metadata))
        val importer = ProviderImporter(GutenbergImporter {
            "\uFEFF  \r\n  <!DOCTYPE html>\r\n<html><body>Unavailable</body></html>"
        }, fixtureImporter())
        val library = LocalLibrary(temp.newFolder())
        val result = LibraryCoordinator(library, StandardTestDispatcher(testScheduler)).addFirstAvailable(group, importer)
        assertEquals("se-alice", result.id)
        assertFalse(library.contains(entry.id))
    }

    @Test fun unknownDownloadRevisionClearsAnyCatalogRevision() {
        val stale = CatalogBook(entry.metadata.toBuilder().setRevision("stale").build())
        val library = LocalLibrary(temp.newFolder())
        library.addGutenberg(stale) { "Downloaded text." }
        assertFalse(library.books.value.single().metadata.hasRevision())
    }

    @Test fun fallbackWalksTheGivenOrderAcrossAndWithinProviders() = runTest {
        val first = catalogBook(21, "Alice", "Carroll", "").metadata
        val group = CatalogBook(first, listOf(first, entry.metadata, standardEntry().metadata))
        val attempts = mutableListOf<String>()
        val library = LocalLibrary(temp.newFolder())
        val result = LibraryCoordinator(library, StandardTestDispatcher(testScheduler)).addFirstAvailable(group, BookImporter { book ->
            attempts += book.id
            if (attempts.size == 1) throw java.io.IOException("Offline")
            if (attempts.size == 2) throw ConversionFailure("Invalid text")
            fixtureImporter().importBook(book)
        })
        assertEquals(listOf("pg-21", "pg-11", "se-alice"), attempts)
        assertEquals("se-alice", result.id)
        assertEquals(result.id, library.books.value.single().id)
    }

    @Test fun damagedFallbackCanFailWithoutPreventingNextEditionButExplicitRepairStaysExact() = runTest {
        val directory = temp.newFolder()
        LocalLibrary(directory).addGutenberg(entry) { "Old." }
        assertTrue(directory.resolve("${entry.id}/1.txt").delete())
        val library = LocalLibrary(directory)
        val coordinator = LibraryCoordinator(library, StandardTestDispatcher(testScheduler))
        val first = catalogBook(21, "Alice", "Carroll", "").metadata
        val last = standardEntry().metadata
        val group = CatalogBook(first, listOf(first, entry.metadata, last))
        val attempts = mutableListOf<String>()
        val importer = BookImporter { book ->
            attempts += book.id
            if (book.id != last.id) throw java.io.IOException("Offline")
            fixtureImporter().importBook(book)
        }
        assertEquals(last.id, coordinator.openOrAdd(group, importer).id)
        assertEquals(listOf(first.id, entry.id, last.id), attempts)
        assertTrue(entry.id in library.unavailableTitles.value)
        attempts.clear()
        assertFailsWith<java.io.IOException> { coordinator.openOrAdd(entry.preferred, importer) }
        assertEquals(listOf(entry.id), attempts)
    }

    @Test fun cancellationAndStorageFailuresStopFallback() = runTest {
        val folder = temp.newFolder()
        val library = LocalLibrary(folder)
        val coordinator = LibraryCoordinator(library, StandardTestDispatcher(testScheduler))
        val attempts = mutableListOf<String>()
        assertFailsWith<CancellationException> {
            coordinator.addFirstAvailable(standardEntry(), BookImporter {
                attempts += it.id
                throw CancellationException()
            })
        }
        assertEquals(listOf("se-alice"), attempts)
        attempts.clear()
        assertFailsWith<IllegalArgumentException> {
            coordinator.addFirstAvailable(standardEntry(), BookImporter {
                attempts += it.id
                throw IllegalArgumentException("Importer bug")
            })
        }
        assertEquals(listOf("se-alice"), attempts)
        attempts.clear()
        folder.resolve("pending").writeText("Block staging")
        assertFailsWith<IllegalStateException> {
            coordinator.addFirstAvailable(standardEntry(), BookImporter {
                attempts += it.id
                fixtureImporter().importBook(it)
            })
        }
        assertEquals(listOf("se-alice"), attempts)
        assertTrue(library.books.value.isEmpty())
    }

    @Test fun metadataAndFilesSurviveWithoutCatalogOrProviderBasedIdLookup() {
        val directory = temp.newFolder()
        val metadata = entry.metadata.toBuilder().setId("edition-42")
            .addAuthors("Another author").addSubjects("Children's books")
            .build()
        LocalLibrary(directory).addGutenberg(CatalogBook(metadata)) {
            assertEquals(11, it)
            "Chapter I\n\nHello 😀 World."
        }
        val folder = directory.resolve(metadata.id)
        assertEquals(setOf("book.pb", "1.txt"), folder.list()!!.toSet())
        val reopened = LocalLibrary(directory)
        val book = reopened.books.value.single()
        assertEquals(metadata, book.metadata.toBuilder().clearChapters().build())
        assertNull(book.coverFile)
        assertFalse(book.coverUnavailable)
        assertEquals("Hello 😀 World.", reopened.loadChapterText(book.id, "1"))
        assertEquals(15, book.chapters.single().textLengthUtf16)
    }

    @Test fun anInstalledEditionCanOpenFromAMinimalCatalogRecord() {
        val library = LocalLibrary(temp.newFolder())
        val installed = library.addGutenberg(entry) { "Text." }
        val minimal = CatalogBook(Book.newBuilder().setId(entry.id).setTitle("Updated title").build())
        assertEquals(installed, library.addGutenberg(minimal) { error("Already installed") })
    }

    @Test fun damagedCopiesStaySeparateUntilRemovedOrRecovered() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        val bad = library.addGutenberg(entry) { "Hello." }
        val good = library.addGutenberg(catalogBook(12, "Other", "", "")) { "Still playable." }
        val chapter = directory.resolve("${bad.id}/1.txt")
        assertTrue(chapter.delete())
        assertTrue(directory.resolve("pg-13").mkdir())
        assertTrue(directory.resolve("pg-14").mkdir())
        directory.resolve("pg-14/book.pb").writeBytes(byteArrayOf(10, 5, 65))

        val reopened = LocalLibrary(directory)
        assertEquals(listOf(good), reopened.books.value)
        assertEquals("Still playable.", reopened.loadChapterText(good.id, "1"))
        assertEquals(mapOf(bad.id to bad.title, "pg-13" to "pg-13", "pg-14" to "pg-14"),
            reopened.unavailableTitles.value)
        assertFailsWith<java.io.IOException> { reopened.addGutenberg(entry) { throw java.io.IOException("Offline") } }
        assertTrue(reopened.contains(bad.id))
        assertEquals(bad.metadata, Book.parseFrom(directory.resolve("pg-11/book.pb").readBytes()))
        assertFailsWith<IllegalStateException> { reopened.delete(bad.id) { error("Room") } }
        assertTrue(reopened.contains(bad.id))
        chapter.writeText("Hello.")
        assertTrue(bad in LocalLibrary(directory).books.value)
        var cleared = false
        reopened.delete("pg-14") { cleared = true }
        assertTrue(cleared)
        assertFalse(reopened.contains("pg-14"))
        assertFalse(directory.resolve("pg-14").exists())
    }

    @Test fun matchingTitlesKeepLegacyIdsAndReplaceDamagedFiles() {
        val directory = temp.newFolder()
        val old = LocalLibrary(directory).addGutenberg(entry) { "Hello." }
        val folder = directory.resolve(old.id)
        val legacy = old.metadata.toBuilder().clearChapters()
            .addChapters(old.chapters.single().toBuilder().setId("01")).build()
        folder.resolve("book.pb").writeBytes(legacy.toByteArray())
        val actions = mutableListOf<Boolean>()
        val library = LocalLibrary(directory, repairHistory = { _, reset, _ -> actions += reset })
        library.addGutenberg(entry) { "New." }
        assertEquals(listOf(false), actions)
        assertTrue(library.unavailableTitles.value.isEmpty())
        assertEquals("New.", LocalLibrary(directory).loadChapterText(entry.id, "01"))
    }

    @Test fun unreadableMetadataAndReorderedTitlesNeedExplicitReset() {
        val directory = temp.newFolder()
        LocalLibrary(directory).addGutenberg(entry) { "Chapter I\n\nHello.\n\nChapter II\n\nGoodbye." }
        val folder = directory.resolve(entry.id)
        assertTrue(folder.resolve("1.txt").delete())
        for (broken in listOf(false, true)) {
            if (broken) folder.resolve("book.pb").writeText("invalid")
            val library = LocalLibrary(directory, repairHistory = { _, _, _ -> fail("Unconfirmed reset") })
            assertFailsWith<ResetRequired> {
                library.addGutenberg(entry) { "Chapter II\n\nGoodbye.\n\nChapter I\n\nHello." }
            }
            assertTrue(library.books.value.isEmpty())
            assertTrue(folder.resolve("2.txt").exists())
        }
    }

    @Test fun interruptedRepairRetriesHistoryBeforePublishingAndDoesNotReplayAfterSuccess() {
        val directory = temp.newFolder()
        LocalLibrary(directory).addGutenberg(entry) { "Hello." }
        assertTrue(directory.resolve("pg-11/1.txt").delete())
        val library = LocalLibrary(directory, repairHistory = { _, _, _ -> error("Room unavailable") })
        val replacement = GutenbergImporter { "Chapter I\n\nNew." }
        assertFailsWith<RepairPending> { library.add(entry, importer = replacement, resetApproved = true) }
        assertTrue(library.books.value.isEmpty())
        val actions = mutableListOf<Boolean>()
        val recovered = LocalLibrary(directory, repairHistory = { _, reset, _ -> actions += reset })
        assertEquals(listOf(true), actions)
        assertEquals("New.", recovered.loadChapterText(entry.id, "1"))
        assertEquals(recovered.books.value, LocalLibrary(directory).books.value)
    }

    @Test fun startupPublishesAfterOldFolderWasMovedWithoutClearingHistoryAgain() {
        val directory = temp.newFolder()
        LocalLibrary(directory).addGutenberg(entry) { "New." }
        val replacement = directory.resolve(".repairs/${entry.id}")
        assertTrue(directory.resolve(entry.id).renameTo(replacement))
        assertTrue(replacement.resolve(".reset").createNewFile())
        val library = LocalLibrary(directory, repairHistory = { _, _, _ -> fail("Already committed") })
        assertEquals("New.", library.loadChapterText(entry.id, "1"))
        assertFalse(replacement.exists())
    }

    @Test fun removingAStalledRepairDoesNotReinstallOnStartup() {
        val directory = temp.newFolder()
        LocalLibrary(directory).addGutenberg(entry) { "Old." }
        assertTrue(directory.resolve("pg-11/1.txt").delete())
        val library = LocalLibrary(directory, repairHistory = { _, _, _ -> error("Unavailable") })
        assertFailsWith<RepairPending> { library.addGutenberg(entry) { "New." } }
        library.delete(entry.id) {}
        assertFalse(LocalLibrary(directory).contains(entry.id))
    }

    @Test fun invalidOrInterruptedInstallationIsNeverPublished() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        assertFailsWith<IllegalArgumentException> {
            library.add(entry, importer = BookImporter {
                ImportedBook(listOf(com.github.danieladams456.morsebook.catalog.NormalizedChapter("", "Hello.")))
            })
        }
        assertTrue(library.books.value.isEmpty())
        assertFalse(directory.resolve("pending").exists())
        val book = library.addGutenberg(entry) { "Hello." }
        val folder = directory.resolve(book.id)
        folder.copyRecursively(directory.resolve("pending"))
        val metadata = book.metadata.toBuilder().addChapters(book.chapters.single()).build()
        folder.resolve("book.pb").writeBytes(metadata.toByteArray())
        val restarted = LocalLibrary(directory)
        assertTrue(restarted.books.value.isEmpty())
        assertEquals(mapOf(book.id to book.title), restarted.unavailableTitles.value)
        assertFalse(directory.resolve("pending").exists())
    }

    @Test fun importSurvivesReopeningAndCanBeRetriedWithoutDuplicates() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        assertFailsWith<IllegalArgumentException> { library.addGutenberg(entry) { "..." } }
        assertTrue(library.books.value.isEmpty())
        val book = library.addGutenberg(entry) { "Chapter I\n\nHello.\n\nChapter II\n\nGoodbye." }
        val restored = LocalLibrary(directory)
        assertEquals(book, restored.addGutenberg(entry) { error("duplicate download") })
        assertEquals(1, restored.books.value.count { it.id == book.id })
        val chapter = book.chapters.last()
        assertEquals("Goodbye.", restored.loadChapterText(book.id, chapter.id))
        assertEquals(8, chapter.textLengthUtf16)
    }

    @Test fun removingDownloadedBooksSurvivesRestartAndAllowsFreshDownloads() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        val starter = catalogBook(215, "The Call of the Wild", "Jack London", "")
        val imported = library.addGutenberg(entry) { "Alice goes exploring." }
        library.addGutenberg(starter) { "The wild." }
        val other = library.addGutenberg(catalogBook(12, "Other", "", "")) { "Other book." }
        for (id in listOf(starter.id, imported.id)) {
            library.delete(id) {}
            assertFalse(directory.resolve(id).exists())
        }
        val reopened = LocalLibrary(directory)
        assertEquals(listOf(other), reopened.books.value)
        for (edition in listOf(starter, entry)) {
            val added = reopened.addGutenberg(edition) { "Fresh chapter." }
            assertEquals("Fresh chapter.", reopened.loadChapterText(added.id, added.chapters.single().id))
        }
    }

    @Test fun interruptedDeletionClearsHistoryBeforeTheEditionCanBeAddedAgain() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        val book = library.addGutenberg(entry) { "First copy." }
        assertTrue(directory.resolve(book.id).renameTo(directory.resolve(".deleting/${book.id}")))
        val reopened = LocalLibrary(directory)
        assertFailsWith<IllegalStateException> { reopened.addGutenberg(entry) { "Too soon." } }
        assertEquals(mapOf(book.id to book.title), reopened.pendingDeletionTitles.value)
        assertFailsWith<IllegalStateException> { reopened.finishPendingDeletes { error("Room") } }
        assertTrue(book.id in reopened.pendingDeletionTitles.value)
        val cleared = mutableListOf<String>()
        reopened.finishPendingDeletes { cleared += it }
        assertEquals(listOf(book.id), cleared)
        assertTrue(reopened.pendingDeletionTitles.value.isEmpty())
        val fresh = reopened.addGutenberg(entry) { "New copy." }
        assertEquals("New copy.", reopened.loadChapterText(book.id, fresh.chapters.single().id))
    }

    @Test fun failedCleanupDoesNotBlockReinstallOrClearNewHistory() {
        val directory = temp.newFolder()
        var attempts = 0
        val library = LocalLibrary(directory) { attempts++; false }
        val book = library.addGutenberg(entry) { "First copy." }
        var cleared = false
        library.delete(book.id) { cleared = true }
        assertTrue(cleared)
        assertFalse(library.books.value.contains(book))
        library.addGutenberg(entry) { "New copy." }
        assertEquals(2, attempts)
        val reopened = LocalLibrary(directory)
        reopened.finishPendingDeletes { error("New history must survive") }
        assertEquals("New copy.", reopened.loadChapterText(book.id, "1"))
        assertTrue(directory.resolve(".trash").listFiles()!!.isEmpty())
    }

    @Test fun recoveryContinuesAfterOneHistoryFailure() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        val pending = directory.resolve(".deleting")
        for (id in listOf("pg-1", "pg-2")) assertTrue(pending.resolve(id).mkdir())
        val attempted = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            library.finishPendingDeletes {
                attempted += it
                if (attempted.size == 1) error("Room unavailable")
            }
        }
        assertEquals(2, attempted.size)
        assertEquals(attempted.first(), pending.list()!!.single())
    }

    @Test fun failedHistoryClearRestoresBookUnlessRollbackAlsoFails() {
        val directory = temp.newFolder()
        val library = LocalLibrary(directory)
        val book = library.addGutenberg(entry) { "First copy." }
        assertFailsWith<IllegalStateException> { library.delete(book.id) { error("Room") } }
        assertTrue(library.pendingDeletionTitles.value.isEmpty())
        assertEquals("First copy.", library.loadChapterText(book.id, "1"))
        assertFailsWith<IllegalStateException> {
            library.delete(book.id) {
                directory.resolve(book.id).writeText("blocks rollback")
                error("Room")
            }
        }
        assertFalse(library.books.value.contains(book))
        assertEquals(mapOf(book.id to book.title), library.pendingDeletionTitles.value)
        assertFailsWith<IllegalStateException> { library.addGutenberg(entry) { "Too soon." } }
    }

    @Test fun coordinatorSerializesDeletesWhileDownloadWaitsOutsideMutationLock() = runTest {
        val library = LocalLibrary(temp.newFolder())
        val first = library.addGutenberg(catalogBook(21, "First", "", "")) { "First." }
        val second = library.addGutenberg(catalogBook(22, "Second", "", "")) { "Second." }
        val downloading = CompletableDeferred<Unit>()
        val releaseDownload = CompletableDeferred<Unit>()
        val clearing = CompletableDeferred<Unit>()
        val releaseClear = CountDownLatch(1)
        val coordinator = LibraryCoordinator({ library }, { id ->
            if (id == first.id) {
                clearing.complete(Unit)
                check(releaseClear.await(10, TimeUnit.SECONDS))
            }
        }, null, null) {}
        val addition = async(Dispatchers.IO) {
            coordinator.addFirstAvailable(entry, GutenbergImporter {
                downloading.complete(Unit)
                releaseDownload.await()
                "New."
            })
        }
        try {
            downloading.await()
            val deletion = async(Dispatchers.IO) { coordinator.deleteBook(first.id) }
            clearing.await()
            val queued = async(start = CoroutineStart.UNDISPATCHED) { coordinator.deleteBook(second.id) }
            assertFalse(queued.isCompleted)
            assertTrue(library.contains(second.id))
            releaseClear.countDown()
            deletion.await()
            queued.await()
            assertTrue(library.books.value.isEmpty())
        } finally {
            releaseClear.countDown()
            releaseDownload.complete(Unit)
        }
        assertEquals(entry.id, addition.await().id)
    }

    @Test fun cancellingCoordinatorAddCancelsInFlightImportAndLeavesLibraryClean() = runTest {
        val library = LocalLibrary(temp.newFolder())
        val coordinator = LibraryCoordinator(library, StandardTestDispatcher(testScheduler))
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        val addition = async {
            coordinator.addFirstAvailable(
                standardEntry(),
                BookImporter { book ->
                    attempts += book.id
                    started.complete(Unit)
                    try {
                        CompletableDeferred<ImportedBook>().await()
                    } catch (e: CancellationException) {
                        cancelled.complete(Unit)
                        throw e
                    }
                },
            )
        }
        started.await()
        addition.cancel()
        cancelled.await()
        assertFailsWith<CancellationException> { addition.await() }
        assertEquals(listOf("se-alice"), attempts)
        assertTrue(library.books.value.isEmpty())
    }

    @Test fun downloadAllowsConcurrentDeletionAndRechecksInstallation() {
        val library = LocalLibrary(temp.newFolder())
        val starter = library.addGutenberg(catalogBook(215, "Wild", "", "")) { "First." }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val book = library.addGutenberg(entry) {
                worker.submit {
                    library.delete(starter.id) {}
                    library.addGutenberg(entry) { "Other download." }
                }.get(5, TimeUnit.SECONDS)
                "Late download."
            }
            assertFalse(library.books.value.contains(starter))
            assertEquals("Other download.", library.loadChapterText(book.id, "1"))
        } finally {
            worker.shutdownNow()
        }
    }
}

internal fun LocalLibrary.addGutenberg(entry: CatalogBook, download: (Int) -> String) =
    add(entry, ProviderImporter(gutenberg = GutenbergImporter { download(it) }))

internal fun LocalLibrary.add(
    entry: CatalogBook,
    importer: BookImporter,
    resetApproved: Boolean = false
): com.github.danieladams456.morsebook.app.data.Book {
    val repairing = prepare(entry.preferred) ?: return books.value.single { it.id == entry.id }
    val imported = kotlinx.coroutines.runBlocking { importer.importBook(entry.metadata) }
    return commit(entry.preferred, imported, repairing, resetApproved)
}
