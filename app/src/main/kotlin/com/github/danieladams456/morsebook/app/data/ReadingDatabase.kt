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

    @Transaction
    open fun repairBook(book: Book, reset: Boolean) {
        if (reset) return deleteBook(book.id)
        val lengths = book.chapters.associate { it.id to it.textLengthUtf16 }
        for (row in chapters()) {
            if (row.book != book.id) continue
            val length = lengths[row.chapter] ?: continue
            val offset = row.offset ?: continue
            val clamped = offset.coerceIn(0, length - 1)
            if (clamped != offset) save(row.copy(offset = clamped))
        }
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
}

@Database(entities = [ChapterReading::class, LastPlayed::class], version = 1, exportSchema = false)
abstract class ReadingDatabase : RoomDatabase() {
    abstract fun reading(): ReadingDao
}

internal fun loadReading(books: List<Book>, reading: ReadingDao, text: (ChapterKey) -> String): PlaybackState {
    fun readHistory() = reading.chapters() to reading.lastPlayed()
    val (rows, lastPlayed) = try {
        readHistory()
    } catch (_: RuntimeException) {
        try {
            readHistory()
        } catch (failure: RuntimeException) {
            android.util.Log.w("ReadingDatabase", "Could not load reading history after retry", failure)
            return PlaybackState(historyStatus = HistoryStatus.Unavailable)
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
): PlaybackState {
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
            MorsePcmStream.open(StreamOptions(chapterText, DEFAULT_SAMPLE_RATE_HZ))
                .seekToWord(offset.coerceAtLeast(0))?.start ?: continue
        }
    }
    return PlaybackState(selected = last, lastPlayed = last, bookmarks = bookmarks, readChapters = read)
}
