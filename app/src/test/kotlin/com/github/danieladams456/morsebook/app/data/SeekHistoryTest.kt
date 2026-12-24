package com.github.danieladams456.morsebook.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.danieladams456.morsebook.app.playback.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SeekHistoryTest {
    @Test fun pausedAndPlayingSeeksPersistResolvedOffsetsWithoutUpdatingLastPlayedEarly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "seek-history.db"
        val previous = ChapterKey("book", "previous")
        val chapter = ChapterKey("book", "chapter")
        val source = "😀 E, Alpha — T"
        val book = Book(chapter.book, "Book", listOf(
            Chapter(previous.chapter, "Previous", 1), Chapter(chapter.chapter, "Chapter", source.length)
        ))
        fun <T> withReading(block: (ReadingDao) -> T): T {
            val db = Room.databaseBuilder(context, ReadingDatabase::class.java, name).allowMainThreadQueries().build()
            try {
                return block(db.reading())
            } finally {
                db.close()
            }
        }
        val track = object : PcmOutput {
            override val bufferSizeFrames = 24000
            override fun start() = Unit
            override fun write(samples: ShortArray, offset: Int, length: Int) = length
            override fun playedFrames() = 0L
            override fun pause() = Unit
            override fun flush() = Unit
            override fun close() = Unit
        }
        var opens = 0
        val audio = object : AudioDevice {
            override fun acquireFocus() = true
            override fun abandonFocus() = Unit
            override fun open() = track.also { opens++ }
        }
        fun reload() = withReading { loadReading(listOf(book), it) { source } }
        try {
            withReading { dao ->
                dao.started(chapter, 3)
                val failing = object : ReadingWriter by dao {
                    override fun checkpoint(chapter: ChapterKey, offset: Int) = error("Disk full")
                }
                val player = PlaybackController({ source }, audio, failing)
                player.restore(reload())
                player.seek(chapter, source.indexOf("Alpha"))
                assertEquals(source.indexOf("Alpha"), player.state.bookmarks[chapter])
                assertEquals(setOf(chapter), player.state.unsavedChapters)
            }
            val cold = reload().playbackState()
            assertEquals(3, cold.bookmarks[chapter])
            assertTrue(cold.unsavedChapters.isEmpty())

            for (completed in listOf(false, true)) {
                val destination = if (completed) source.indexOf('T') else source.indexOf("Alpha")
                withReading { dao ->
                    dao.started(previous, 0)
                    dao.setRead(chapter, completed)
                    val player = PlaybackController({ source }, audio, dao)
                    player.restore(loadReading(listOf(book), dao) { source })
                    player.select(chapter)
                    val preview = player.preview(chapter, destination + 1)
                    val opensBeforeSeek = opens
                    player.seek(chapter, destination + 1)
                    assertEquals(Phase.Paused, player.state.phase)
                    assertEquals(preview, player.state.passage)
                    assertEquals(destination, player.state.bookmarks[chapter])
                    assertFalse(chapter in player.state.readChapters)
                    assertEquals(previous, player.state.lastPlayed)
                    assertEquals(opensBeforeSeek, opens)
                    val restored = reload()
                    assertEquals(destination, restored.bookmarks[chapter])
                    assertFalse(chapter in restored.readChapters)
                    assertEquals(previous, restored.lastPlayed)
                }
            }

            withReading { dao ->
                val player = PlaybackController({ source }, audio, dao)
                player.restore(reload())
                player.select(chapter)
                val session = player.play()
                player.tick(session)
                assertEquals(source.indexOf('T'), player.state.audibleWord)
                val seek = player.seek(chapter, 0)
                player.tick(seek)
                player.seek(chapter, source.indexOf('T'))
                val alpha = source.indexOf("Alpha")
                val lastSeek = player.seek(chapter, alpha + 3)
                player.tick(lastSeek)
                player.pause()
                player.tick(seek)
                assertEquals(Phase.Paused, player.state.phase)
                assertEquals(alpha, player.state.audibleWord)
                assertEquals(alpha, player.state.bookmarks[chapter])
            }
            val restored = reload()
            assertEquals(source.indexOf("Alpha"), restored.bookmarks[chapter])
            assertEquals(previous, restored.lastPlayed)
            assertFalse(chapter in restored.readChapters)
        } finally {
            context.deleteDatabase(name)
        }
    }
}
