package com.github.danieladams456.morsebook.app.data

import androidx.room.*
import com.github.danieladams456.morsebook.*
import com.github.danieladams456.morsebook.app.playback.*

/** Missing row = unread, a bookmark = partial, a row with no bookmark = read. */
@Entity(primaryKeys = ["book", "chapter"])
data class ChapterReading(val book: String, val chapter: String, val offset: Int?)

@Entity
data class LastPlayed(val book: String, val chapter: String, @PrimaryKey val singleton: Int = 1)

@Dao
abstract class ReadingDao : ReadingWriter {
    @Upsert abstract fun save(row: ChapterReading)
    @Upsert abstract fun save(row: LastPlayed)
    @Query("SELECT * FROM ChapterReading") abstract fun chapters(): List<ChapterReading>
    @Query("SELECT * FROM LastPlayed WHERE singleton = 1") abstract fun lastPlayed(): LastPlayed?
    @Query("DELETE FROM ChapterReading WHERE book = :book AND chapter = :chapter")
    abstract fun deleteChapter(book: String, chapter: String)

    @Query("DELETE FROM ChapterReading WHERE book = :book")
    abstract fun deleteBookChapters(book: String)
    @Query("DELETE FROM LastPlayed WHERE book = :book")
    abstract fun deleteLastPlayed(book: String)

    @Transaction
    open fun deleteBook(book: String) {
        deleteBookChapters(book)
        deleteLastPlayed(book)
    }

    fun repairBook(book: Book, reset: Boolean, text: (String) -> String) {
        if (reset) return deleteBook(book.id)
        // This edition stays unavailable until publication. Parse staged files outside the
        // write transaction so other books can still checkpoint during a large repair.
        val ids = book.chapters.mapTo(mutableSetOf()) { it.id }
        val updates = chapters().mapNotNull { row ->
            if (row.book != book.id || row.chapter !in ids) return@mapNotNull null
            val offset = row.offset ?: return@mapNotNull null
            val start = checkNotNull(resolveWord(text(row.chapter), offset))
            if (start == offset) null else row.copy(offset = start)
        }
        saveBookmarks(updates)
    }

    @Transaction
    open fun saveBookmarks(rows: List<ChapterReading>) {
        rows.forEach { save(it) }
    }

    override fun setRead(chapter: ChapterKey, read: Boolean) {
        if (read) save(ChapterReading(chapter.book, chapter.chapter, null))
        else deleteChapter(chapter.book, chapter.chapter)
    }

    @Transaction
    override fun started(chapter: ChapterKey, offset: Int) {
        checkpoint(chapter, offset)
        save(LastPlayed(chapter.book, chapter.chapter))
    }

    override fun checkpoint(chapter: ChapterKey, offset: Int) {
        save(ChapterReading(chapter.book, chapter.chapter, offset))
    }

    override fun resetBook(bookId: String) {
        deleteBook(bookId)
    }
}

@Database(entities = [ChapterReading::class, LastPlayed::class], version = 1, exportSchema = false)
abstract class ReadingDatabase : RoomDatabase() {
    abstract fun reading(): ReadingDao
}

internal fun loadReading(books: List<Book>, reading: ReadingDao, text: (ChapterKey) -> String): ReadingSnapshot {
    fun readHistory() = reading.chapters() to reading.lastPlayed()
    val (rows, lastPlayed) = try {
        readHistory()
    } catch (_: RuntimeException) {
        try {
            readHistory()
        } catch (failure: RuntimeException) {
            android.util.Log.w("ReadingDatabase", "Could not load reading history after retry", failure)
            return ReadingSnapshot(historyStatus = HistoryStatus.Unavailable)
        }
    }
    return restoreReading(books, rows, lastPlayed, text)
}

/** Reconcile history with the installed catalog before publishing the first route. */
internal fun restoreReading(
    books: List<Book>,
    rows: List<ChapterReading>,
    lastPlayed: LastPlayed?,
    text: (ChapterKey) -> String
): ReadingSnapshot {
    val chapters = books.flatMap { book -> book.chapters.map { ChapterKey(book.id, it.id) to it } }.toMap()
    val last = lastPlayed?.let { ChapterKey(it.book, it.chapter) }?.takeIf { it in chapters }
    val bookmarks = mutableMapOf<ChapterKey, Int>()
    val read = mutableSetOf<ChapterKey>()
    for (row in rows) {
        val key = ChapterKey(row.book, row.chapter)
        val chapter = chapters[key] ?: continue
        val offset = row.offset
        if (offset == null) read += key
        else bookmarks[key] = if (offset in 0 until chapter.textLengthUtf16) offset else {
            val chapterText = try {
                text(key)
            } catch (_: java.io.IOException) {
                continue
            }
            resolveWord(chapterText, offset) ?: continue
        }
    }
    return ReadingSnapshot(lastPlayed = last, bookmarks = bookmarks, readChapters = read)
}

private fun resolveWord(text: String, offset: Int): Int? =
    MorsePcmStream.open(StreamOptions(text, DEFAULT_SAMPLE_RATE_HZ))
        .seekToWord(offset.coerceAtLeast(0))?.start
