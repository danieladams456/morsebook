package com.github.danieladams456.morsebook.app.catalog

import com.github.danieladams456.morsebook.app.data.BundledCatalog
import com.github.danieladams456.morsebook.catalog.CatalogBook
import kotlin.test.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LocalLibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private val bundled = BundledCatalog { path -> checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) }
    private val entry = CatalogBook(11, "Alice", "Carroll", "")

    @Test fun importSurvivesReopeningAndCanBeRetriedWithoutDuplicates() {
        val directory = temp.newFolder()
        val library = LocalLibrary(bundled, directory)
        assertFailsWith<IllegalArgumentException> { library.add(entry) { "..." } }
        assertEquals(bundled.loadBooks().toSet(), library.books.value.toSet())
        val book = library.add(entry) { "Chapter I\n\nHello.\n\nChapter II\n\nGoodbye." }
        val restored = LocalLibrary(bundled, directory)
        assertEquals(book, restored.add(entry) { error("duplicate download") })
        assertEquals(1, restored.books.value.count { it.id == book.id })
        val chapter = book.chapters.last()
        assertEquals("Goodbye.", restored.loadChapterText(book.id, chapter.id))
        assertEquals(8, chapter.textLength)
    }

    @Test fun removingStarterAndDownloadedBooksSurvivesRestartAndAllowsFreshDownloads() {
        val directory = temp.newFolder()
        val library = LocalLibrary(bundled, directory)
        val starter = CatalogBook(215, "The Call of the Wild", "Jack London", "")
        val imported = library.add(entry) { "Alice goes exploring." }
        val other = library.books.value.single { it.id != starter.libraryId() && it.id != imported.id }
        for (id in listOf(starter.libraryId(), imported.id)) {
            library.delete(id) {}
            assertFalse(directory.resolve(id).exists())
        }
        val reopened = LocalLibrary(bundled, directory)
        assertEquals(listOf(other), reopened.books.value)
        for (edition in listOf(starter, entry)) {
            val added = reopened.add(edition) { "Fresh chapter." }
            assertEquals("Fresh chapter.", reopened.loadChapterText(added.id, added.chapters.single().id))
        }
    }

    @Test fun interruptedDeletionClearsHistoryBeforeTheEditionCanBeAddedAgain() {
        val directory = temp.newFolder()
        val library = LocalLibrary(bundled, directory)
        val book = library.add(entry) { "First copy." }
        assertTrue(directory.resolve(book.id).renameTo(directory.resolve(".deleting/${book.id}")))
        val reopened = LocalLibrary(bundled, directory)
        assertFailsWith<IllegalStateException> { reopened.add(entry) { "Too soon." } }
        val cleared = mutableListOf<String>()
        reopened.finishPendingDeletes { cleared += it }
        assertEquals(listOf(book.id), cleared)
        val fresh = reopened.add(entry) { "New copy." }
        assertEquals("New copy.", reopened.loadChapterText(book.id, fresh.chapters.single().id))
    }
}
