package com.github.danieladams456.morsebook.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import com.github.danieladams456.morsebook.app.catalog.LocalLibrary
import com.github.danieladams456.morsebook.DEFAULT_TONE_HZ
import com.github.danieladams456.morsebook.DEFAULT_WPM
import com.github.danieladams456.morsebook.SynthesisOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.danieladams456.morsebook.app.playback.AudioDevice
import com.github.danieladams456.morsebook.app.playback.DEFAULT_TEXT_MODE
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.PcmOutput
import com.github.danieladams456.morsebook.app.playback.PlaybackController
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.*
import org.xmlpull.v1.XmlPullParser
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingDatabaseTest {
    @Test fun pausedSeekRestoresTheExactWordFromRoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "seek-${java.util.UUID.randomUUID()}.db"
        val chapter = ChapterKey("pg-215", "02")
        val catalog = (context.applicationContext as MorseApplication).library
        val text = catalog.loadChapterText(chapter.book, chapter.chapter)
        val offset = 1302
        assertEquals("huskies", text.substring(offset, offset + 7))
        val silent = object : AudioDevice {
            override fun acquireFocus() = error("paused seek requested focus")
            override fun abandonFocus() = Unit
            override fun open(): PcmOutput = error("paused seek opened audio")
        }
        fun open() = Room.databaseBuilder(context, ReadingDatabase::class.java, name).build()
        try {
            val writer = open()
            try {
                val reading = writer.reading()
                reading.started(chapter, 0)
                val controller = PlaybackController({ text }, silent, reading)
                controller.seek(chapter, offset + 2)
            } finally { writer.close() }
            val reader = open()
            try {
                val reading = reader.reading()
                val reopened = LocalLibrary(context.filesDir.resolve("books"))
                val restored = loadReading(reopened.books.value, reading) { reopened.loadChapterText(it.book, it.chapter) }
                assertEquals(chapter, restored.lastPlayed)
                assertEquals(chapter, restored.playbackState().lastPlayed)
                assertEquals(offset, restored.bookmarks[chapter])
                val preview = PlaybackController({ reopened.loadChapterText(it.book, it.chapter) }, silent)
                    .preview(chapter, restored.bookmarks.getValue(chapter))
                assertEquals(offset, preview.word?.start)
            } finally { reader.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun restartWhilePausedRestoresTheRewoundPartialBookmarkFromDisk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "restart-${java.util.UUID.randomUUID()}.db"
        val chapter = ChapterKey("book", "02")
        val previous = ChapterKey("book", "01")
        fun open() = Room.databaseBuilder(context, ReadingDatabase::class.java, name).build()
        try {
            val writer = open()
            try {
                val reading = writer.reading()
                reading.started(chapter, 5)
                reading.started(previous, 0)
                val controller = PlaybackController({ "😀 E T" }, object : AudioDevice {
                    override fun acquireFocus(): Boolean = throw AssertionError("Paused restart requested focus")
                    override fun abandonFocus() = Unit
                    override fun open(): PcmOutput = throw AssertionError("Paused restart opened audio")
                }, reading)
                controller.restore(PlaybackState(lastPlayed = previous, bookmarks = mapOf(chapter to 5)))
                controller.seekBy(chapter, (-60).seconds)
            } finally { writer.close() }
            val reader = open()
            try {
                assertEquals(setOf(ChapterReading("book", "01", 0), ChapterReading("book", "02", 3)),
                    reader.reading().chapters().toSet())
                assertEquals(LastPlayed("book", "01"), reader.reading().lastPlayed())
            } finally { reader.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun reopeningPersistsManualReadEditsWithoutChangingLastPlayed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "read-edits-${java.util.UUID.randomUUID()}.db"
        fun withReading(check: (ReadingDao) -> Unit) {
            val db = Room.databaseBuilder(context, ReadingDatabase::class.java, name).build()
            try {
                check(db.reading())
            } finally {
                db.close()
            }
        }
        val partial = ChapterKey("book", "01")
        val unread = ChapterKey("book", "02")
        val otherPartial = ChapterKey("book", "03")
        try {
            withReading { dao ->
                dao.started(partial, 17)
                dao.checkpoint(otherPartial, 23)
                dao.setRead(partial, true)
                dao.setRead(unread, true)
            }
            withReading { dao ->
                assertEquals(setOf(ChapterReading("book", "01", null), ChapterReading("book", "02", null),
                    ChapterReading("book", "03", 23)), dao.chapters().toSet())
                assertEquals(LastPlayed("book", "01"), dao.lastPlayed())
                dao.setRead(partial, false)
            }
            withReading { dao ->
                assertEquals(setOf(ChapterReading("book", "02", null), ChapterReading("book", "03", 23)),
                    dao.chapters().toSet())
                assertEquals(LastPlayed("book", "01"), dao.lastPlayed())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun reopeningFileRestoresPartialReadAndUnreadWithLastPlayed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "reopen-${java.util.UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, ReadingDatabase::class.java, name).build()
        try {
            val writer = open()
            try {
                writer.reading().save(ChapterReading("book", "01", null))
                writer.reading().started(ChapterKey("book", "02"), 0)
                writer.reading().checkpoint(ChapterKey("book", "02"), 17)
            } finally { writer.close() }
            val reader = open()
            try {
                assertEquals(setOf(ChapterReading("book", "01", null), ChapterReading("book", "02", 17)),
                    reader.reading().chapters().toSet())
                assertEquals(LastPlayed("book", "02"), reader.reading().lastPlayed())
            } finally { reader.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun settingsUseCoreDefaultsAndReopenWithBothEdits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(context.cacheDir, "${java.util.UUID.randomUUID()}.preferences_pb")
        suspend fun withStore(check: suspend (PlaybackSettings) -> Unit) {
            val lifetime = Job()
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(lifetime + Dispatchers.IO)) { file }
            try {
                check(PlaybackSettings(store))
            } finally { lifetime.cancelAndJoin() }
        }
        try {
            withStore { settings ->
                assertEquals(PlaybackPreferences(SynthesisOptions(DEFAULT_WPM, DEFAULT_TONE_HZ), DEFAULT_TEXT_MODE), settings.load())
                settings.save(PlaybackPreferences(SynthesisOptions(27, DEFAULT_TONE_HZ), DEFAULT_TEXT_MODE))
            }
            withStore { settings ->
                assertEquals(PlaybackPreferences(SynthesisOptions(27, DEFAULT_TONE_HZ), DEFAULT_TEXT_MODE), settings.load())
                settings.save(PlaybackPreferences(SynthesisOptions(27, 750), PlaybackTextMode.CompletedWords))
            }
            withStore { assertEquals(PlaybackPreferences(SynthesisOptions(27, 750), PlaybackTextMode.CompletedWords), it.load()) }
        } finally { file.delete() }
    }

    @Test fun packagedBackupRulesExcludeHistoryAndSettingsForLegacyBackupCloudAndTransfer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val android = "http://schemas.android.com/apk/res/android"
        val (legacy, modern) = context.assets.openXmlResourceParser("AndroidManifest.xml").use { manifest ->
            while (manifest.next() != XmlPullParser.END_DOCUMENT) {
                if (manifest.eventType == XmlPullParser.START_TAG && manifest.name == "application") break
            }
            manifest.getAttributeResourceValue(android, "fullBackupContent", 0) to
                manifest.getAttributeResourceValue(android, "dataExtractionRules", 0)
        }
        fun exclusions(resource: Int, domain: String, location: String): Set<String> {
            val result = mutableSetOf<String>()
            val path = mutableListOf<String>()
            context.resources.getXml(resource).use { rules ->
                while (rules.next() != XmlPullParser.END_DOCUMENT) {
                    when (rules.eventType) {
                        XmlPullParser.START_TAG -> {
                            path += rules.name
                            if (rules.name == "exclude" && rules.getAttributeValue(null, "domain") == domain
                                && rules.getAttributeValue(null, "path") == location) {
                                result += path.joinToString("/")
                            }
                        }
                        XmlPullParser.END_TAG -> path.removeAt(path.lastIndex)
                    }
                }
            }
            return result
        }
        for ((domain, location) in listOf("database" to ".", "file" to "datastore")) {
            assertEquals(setOf("full-backup-content/exclude"), exclusions(legacy, domain, location))
            assertEquals(setOf("data-extraction-rules/cloud-backup/exclude",
                "data-extraction-rules/device-transfer/exclude"), exclusions(modern, domain, location))
        }
    }

    @Test fun failedLastPlayedUpdateRollsBackChapterStart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReadingDatabase::class.java).build()
        try {
            val dao = db.reading()
            dao.started(ChapterKey("book", "02"), 5)
            assertEquals(listOf(ChapterReading("book", "02", 5)), dao.chapters())
            assertEquals(LastPlayed("book", "02"), dao.lastPlayed())
            db.openHelper.writableDatabase.execSQL("""
                CREATE TRIGGER reject_start BEFORE INSERT ON LastPlayed
                BEGIN SELECT RAISE(ABORT, 'injected start failure'); END
            """.trimIndent())
            db.openHelper.writableDatabase.execSQL("""
                CREATE TRIGGER reject_update BEFORE UPDATE ON LastPlayed
                BEGIN SELECT RAISE(ABORT, 'injected start failure'); END
            """.trimIndent())
            assertTrue(runCatching { dao.started(ChapterKey("book", "05"), 0) }.isFailure)
            assertEquals(listOf(ChapterReading("book", "02", 5)), dao.chapters())
            assertEquals(LastPlayed("book", "02"), dao.lastPlayed())
        } finally {
            db.close()
        }
    }

    @Test fun resetBookClearsOnlyTargetBookChaptersAndLastPlayedTransactionally() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReadingDatabase::class.java).build()
        try {
            val dao = db.reading()
            dao.save(ChapterReading("bookA", "01", null))
            dao.started(ChapterKey("bookA", "02"), 12)
            dao.save(ChapterReading("bookB", "01", 7))

            // Resetting bookA clears bookA's chapters and LastPlayed while leaving bookB intact.
            dao.resetBook("bookA")
            assertEquals(listOf(ChapterReading("bookB", "01", 7)), dao.chapters())
            assertNull(dao.lastPlayed())

            // Resetting bookA when LastPlayed belongs to bookB leaves bookB's LastPlayed intact.
            dao.started(ChapterKey("bookB", "01"), 9)
            dao.save(ChapterReading("bookA", "01", 3))
            dao.resetBook("bookA")
            assertEquals(listOf(ChapterReading("bookB", "01", 9)), dao.chapters())
            assertEquals(LastPlayed("bookB", "01"), dao.lastPlayed())
        } finally {
            db.close()
        }
    }
}
