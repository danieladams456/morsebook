package com.github.danieladams456.morsebook.app.ui

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Looper
import android.provider.Settings
import org.xmlpull.v1.XmlPullParser
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.SynthesisOptions
import com.github.danieladams456.morsebook.app.BACK_15_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_COMPACT_HEADER_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_CTA_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_HERO_ACTION_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_OVERFLOW_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_PROGRESS_PERCENT_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.BookDetailsScreen
import com.github.danieladams456.morsebook.app.BookScreen
import com.github.danieladams456.morsebook.app.CHAPTER_PASSAGE_TEST_TAG
import com.github.danieladams456.morsebook.app.CHAPTER_PROGRESS_PERCENT_TEST_TAG
import com.github.danieladams456.morsebook.app.COMPLETED_EMPTY_CARET_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_CLEAR_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_FIELD_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_PLACEHOLDER
import com.github.danieladams456.morsebook.app.FindBooksScreen
import com.github.danieladams456.morsebook.app.LIBRARY_EMPTY_CTA_TEST_TAG
import com.github.danieladams456.morsebook.app.LibraryBrowser
import com.github.danieladams456.morsebook.app.LibraryScreen
import com.github.danieladams456.morsebook.app.MINI_PLAYER_BACK_15_TEST_TAG
import com.github.danieladams456.morsebook.app.MINI_PLAYER_BODY_TEST_TAG
import com.github.danieladams456.morsebook.app.MINI_PLAYER_PLAY_PAUSE_TEST_TAG
import com.github.danieladams456.morsebook.app.MINI_PLAYER_PROGRESS_TEST_TAG
import com.github.danieladams456.morsebook.app.MINI_PLAYER_TEST_TAG
import com.github.danieladams456.morsebook.app.MainActivity
import com.github.danieladams456.morsebook.app.MiniPlayer
import com.github.danieladams456.morsebook.app.NOW_PLAYING_COVER_TEST_TAG
import com.github.danieladams456.morsebook.app.NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.NOW_PLAYING_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.NowPlayingScreen
import com.github.danieladams456.morsebook.app.PLAYBACK_SETTINGS_TRIGGER_TEST_TAG
import com.github.danieladams456.morsebook.app.PassageWindow
import com.github.danieladams456.morsebook.app.PlaybackSettingsSheetContent
import com.github.danieladams456.morsebook.app.catalog.BookImporter
import com.github.danieladams456.morsebook.app.catalog.CatalogBrowserModel
import com.github.danieladams456.morsebook.app.catalog.standardEntry
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.data.Chapter
import com.github.danieladams456.morsebook.app.playback.ChapterKey
import com.github.danieladams456.morsebook.app.playback.ChapterPassage
import com.github.danieladams456.morsebook.app.playback.MorseApplication
import com.github.danieladams456.morsebook.app.playback.Phase
import com.github.danieladams456.morsebook.app.playback.PlaybackControls
import com.github.danieladams456.morsebook.app.playback.PlaybackState
import com.github.danieladams456.morsebook.app.playback.PlaybackTextMode
import com.github.danieladams456.morsebook.app.playback.WordRange
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.github.danieladams456.morsebook.catalog.ContentSearch
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import morsebook.v1.Book as Metadata
import morsebook.v1.CatalogEntry
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityResponsiveMotionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    @After fun resetAnimatorScale() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    private fun sampleBook(): Book {
        val text = (1..40).joinToString("\n") { "Line $it. The snow brightened along the trail." }
        return Book(
            Metadata.newBuilder()
                .setId("pg-215")
                .setTitle("The Call of the Wild")
                .setSubtitle("A Tale of the Klondike")
                .addAuthors("Jack London")
                .addChapters(
                    morsebook.v1.Chapter.newBuilder().setId("01").setTitle("Chapter I. Into the Primitive").setTextLengthUtf16(text.length),
                )
                .addChapters(
                    morsebook.v1.Chapter.newBuilder().setId("02").setTitle("Chapter II. The Law of Club and Fang").setTextLengthUtf16(text.length),
                )
                .build(),
        )
    }

    private fun sampleCatalogBook(): CatalogBook = CatalogBook(
        Metadata.newBuilder()
            .setId("se-pride")
            .setTitle("Pride and Prejudice")
            .setSubtitle("A Novel of Manners")
            .addAuthors("Jane Austen")
            .addSubjects("England -- Social life and customs -- Fiction")
            .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS).setExternalId("jane-austen/pride-and-prejudice"))
            .build(),
    )

    private fun fakeControls(state: MutableStateFlow<PlaybackState>, text: String = "Line 100") = object : PlaybackControls {
        override val state = state
        override suspend fun preview(chapter: ChapterKey, offset: Int) =
            ChapterPassage(chapter, text, WordRange(0, minOf(4, text.length)))
        override fun requestPlay(chapter: ChapterKey) = Unit
        override fun pause() = Unit
        override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
        override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
        override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
        override fun setTextMode(mode: PlaybackTextMode) = Unit
        override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
    }

    private fun assertMinTouchTarget(node: SemanticsNodeInteraction, label: String, minDp: Float = 48f) {
        val density = ui.density.density
        val bounds = node.fetchSemanticsNode().touchBoundsInRoot
        val widthDp = bounds.width / density
        val heightDp = bounds.height / density
        assertTrue(
            widthDp >= minDp - 0.5f && heightDp >= minDp - 0.5f,
            "Expected $label touch target >= ${minDp}dp, got ${widthDp}dp × ${heightDp}dp ($bounds)",
        )
    }

    private fun assertNoOverlap(first: Rect, second: Rect, description: String) {
        val overlaps = first.left < second.right - 0.5f &&
            first.right > second.left + 0.5f &&
            first.top < second.bottom - 0.5f &&
            first.bottom > second.top + 0.5f
        assertFalse(overlaps, "Expected no overlap for $description: $first vs $second")
    }

    private fun assertWithinWidth(bounds: Rect, maxWidthDp: Float, label: String) {
        val maxPx = maxWidthDp * ui.density.density
        assertTrue(
            bounds.left >= -1f && bounds.right <= maxPx + 1f,
            "Expected $label within [0, $maxPx]px, got $bounds",
        )
    }

    @Suppress("DEPRECATION")
    @Test fun mainActivityLocksPortraitOrientationWhileRemainingResizeable() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getActivityInfo(
            ComponentName(app, MainActivity::class.java),
            0,
        )
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, info.screenOrientation)
        // Verify merged AndroidManifest.xml does not disable resizeableActivity so split-screen
        // and Android 16 compact-height windows keep working.
        val androidNs = "http://schemas.android.com/apk/res/android"
        var foundMainActivity = false
        var resizeableAttr: String? = null
        app.assets.openXmlResourceParser("AndroidManifest.xml").use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "activity") {
                    val name = parser.getAttributeValue(androidNs, "name")
                    if (name == MainActivity::class.java.name || name == ".MainActivity") {
                        foundMainActivity = true
                        resizeableAttr = parser.getAttributeValue(androidNs, "resizeableActivity")
                        break
                    }
                }
                event = parser.next()
            }
        }
        assertTrue(foundMainActivity, "Expected MainActivity entry in merged AndroidManifest.xml")
        assertTrue(
            resizeableAttr == null || resizeableAttr == "true",
            "Expected MainActivity resizeableActivity enabled (unset or true), got $resizeableAttr",
        )
    }

    @Test fun systemAnimatorDurationScaleZeroEnablesReducedMotionThroughThemeAndUpdatesLive() {
        val app = RuntimeEnvironment.getApplication()
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        assertFalse(isSystemReducedMotion(app))

        var observed = true
        ui.setContent {
            MorsebookTheme {
                observed = LocalReducedMotion.current
            }
        }
        ui.waitForIdle()
        assertFalse(observed, "Expected reduced motion off when ANIMATOR_DURATION_SCALE == 1")

        // Live toggle 1 -> 0 updates LocalReducedMotion via ContentObserver without Activity recreation
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        app.contentResolver.notifyChange(uri, null)
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
        assertTrue(isSystemReducedMotion(app))
        assertTrue(observed, "Expected live toggle to ANIMATOR_DURATION_SCALE == 0 to update LocalReducedMotion")

        // Live toggle 0 -> 1 turns reduced motion back off
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        app.contentResolver.notifyChange(uri, null)
        shadowOf(Looper.getMainLooper()).idle()
        ui.waitForIdle()
        assertFalse(observed, "Expected live toggle back to ANIMATOR_DURATION_SCALE == 1 to restore normal motion")
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun reducedMotionSnapsScreenTransitionsAndMiniPlayerWithoutLag() {
        val app = RuntimeEnvironment.getApplication() as MorseApplication
        val entry = standardEntry()
        val index = temp.newFile().also { file ->
            GZIPOutputStream(file.outputStream()).use { out ->
                CatalogEntry.newBuilder().addAllEditions(entry.editions).build().writeDelimitedTo(out)
            }
        }
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val state = MutableStateFlow(PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 20)))
        val controls = fakeControls(state)

        ui.setContent {
            MorsebookTheme(reducedMotion = true) {
                LibraryBrowser(
                    books = listOf(book),
                    playback = controls,
                    catalogFactory = {
                        CatalogBrowserModel(
                            app.coordinator,
                            { ContentSearch.open(index.inputStream()) },
                            BookImporter { error("Unused") },
                        )
                    },
                )
            }
        }

        // Navigate back to Library
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // Under reduced motion, expanding Now Playing snaps immediately (no 180-260ms linger)
        ui.mainClock.autoAdvance = false
        ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).performClick()
        repeat(3) { ui.mainClock.advanceTimeByFrame() }
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertDoesNotExist()

        // Collapsing Now Playing snaps immediately (within 4 frames / 64ms vs 220ms normal exit)
        ui.onNodeWithContentDescription("Collapse Now Playing").performClick()
        repeat(4) { ui.mainClock.advanceTimeByFrame() }
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()

        // Find Books -> Book Details also snaps immediately
        ui.mainClock.autoAdvance = true
        ui.onNodeWithContentDescription("Find Books").performClick()
        ui.onNodeWithText(FIND_BOOKS_SEARCH_PLACEHOLDER).performTextInput("alice")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }

        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("Alice").performClick()
        repeat(3) { ui.mainClock.advanceTimeByFrame() }
        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertDoesNotExist()
        ui.mainClock.autoAdvance = true
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reducedMotionSwapsCoverBackdropTintImmediatelyWithoutCrossfade() {
        val warm = calibrateCoverTint(Color(0xFFB5542D))
        val cool = calibrateCoverTint(Color(0xFF1F5866))
        var currentTint by mutableStateOf(warm)

        ui.setContent {
            MorsebookTheme(reducedMotion = true) {
                CoverBackdrop(tint = currentTint, modifier = Modifier.fillMaxSize()) {}
            }
        }
        ui.waitForIdle()

        ui.mainClock.autoAdvance = false
        Snapshot.withMutableSnapshot {
            currentTint = cool
        }
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        val pixel = ui.onNodeWithTag(COVER_BACKDROP_TEST_TAG).captureToImage().asAndroidBitmap().getPixel(4, 4)
        val expected = cool.toArgb()
        assertTrue(
            abs(AndroidColor.red(expected) - AndroidColor.red(pixel)) <= 4 &&
                abs(AndroidColor.green(expected) - AndroidColor.green(pixel)) <= 4 &&
                abs(AndroidColor.blue(expected) - AndroidColor.blue(pixel)) <= 4,
            "Expected immediate swap to #${Integer.toHexString(expected)}, got #${Integer.toHexString(pixel)}",
        )
        ui.mainClock.autoAdvance = true
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reducedMotionKeepsNowPlayingCoverAtFullScaleAndStaticCaretAndDirectScrollJump() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val longText = (100..160).joinToString("\n") { "Line $it. The snow brightened." }
        val initialState = PlaybackState(
            activeChapter = null,
            lastPlayed = ch1,
            phase = Phase.Paused,
            passage = ChapterPassage(ch1, longText, WordRange(0, 4)),
        )
        val state = MutableStateFlow(initialState)
        val controls = fakeControls(state, longText)
        val brightCover = Bitmap.createBitmap(120, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(220, 40, 40))
        }
        var reduced by mutableStateOf(true)

        ui.setContent {
            MorsebookTheme(reducedMotion = reduced) {
                NowPlayingScreen(
                    book = book,
                    chapter = book.chapters.first(),
                    playbackState = initialState,
                    playback = controls,
                    anchor = null,
                    onBack = {},
                    coverBitmapOverride = brightCover,
                )
            }
        }
        ui.waitForIdle()

        fun renderedCoverRedPixels(): Int {
            val map = ui.onNodeWithTag(NOW_PLAYING_COVER_TEST_TAG).captureToImage().toPixelMap()
            val midY = map.height / 2
            return (0 until map.width).count { x -> map[x, midY].red > 0.6f }
        }

        // Compare rendered cover pixel width while paused under reduced motion (1.0x) vs normal motion (0.94x)
        val reducedPausedRedPx = renderedCoverRedPixels()
        Snapshot.withMutableSnapshot { reduced = false }
        ui.waitForIdle()
        val normalPausedRedPx = renderedCoverRedPixels()
        assertTrue(
            reducedPausedRedPx > normalPausedRedPx,
            "Expected reduced-motion paused cover ($reducedPausedRedPx px) to stay 1.0x vs normal 0.94x ($normalPausedRedPx px)",
        )

        // Direct scroll jump on 'sync to audio' under reduced motion (no 240ms tween)
        Snapshot.withMutableSnapshot { reduced = true }
        ui.waitForIdle()
        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        pane.performTouchInput { swipeUp() }
        ui.onNodeWithText("sync to audio").assertIsDisplayed()

        ui.mainClock.autoAdvance = false
        ui.onNodeWithText("sync to audio").performClick()
        repeat(2) { ui.mainClock.advanceTimeByFrame() }
        val firstVisibleLine = pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
            .lineSequence().first()
        assertEquals("Line 100. The snow brightened.", firstVisibleLine)
        ui.mainClock.autoAdvance = true
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reducedMotionKeepsCompletedListeningCaretStaticWithoutPulsing() {
        val ch1 = ChapterKey("pg-215", "01")
        val emptyPassage = ChapterPassage(ch1, "Hello world.", WordRange(0, 5), completedWord = null)

        ui.setContent {
            MorsebookTheme(reducedMotion = true) {
                val anchor = androidx.compose.runtime.remember { mutableStateOf<Int?>(null) }
                PassageWindow(
                    passage = emptyPassage,
                    completedSeekId = 0L,
                    viewportAnchor = anchor,
                    textMode = PlaybackTextMode.CompletedWords,
                    phase = Phase.Playing,
                ) { 0L }
            }
        }

        ui.mainClock.autoAdvance = false
        ui.mainClock.advanceTimeBy(16L)
        val t0Bitmap = ui.onNodeWithTag(COMPLETED_EMPTY_CARET_TEST_TAG).captureToImage().asAndroidBitmap()
        val sampleX = 1
        val sampleY = t0Bitmap.height / 2
        val colorAtT0 = t0Bitmap.getPixel(sampleX, sampleY)

        ui.mainClock.advanceTimeBy(425L)
        val colorAtHalfCycle = ui.onNodeWithTag(COMPLETED_EMPTY_CARET_TEST_TAG).captureToImage()
            .asAndroidBitmap().getPixel(sampleX, sampleY)
        assertEquals(colorAtT0, colorAtHalfCycle, "Expected static non-pulsing caret under reduced motion")
        ui.mainClock.autoAdvance = true
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun nowPlayingAndPlaybackSettingsAtLargeFontScalesKeepControlsVisibleWithNoOverlapAnd48DpTargets() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val text = (1..30).joinToString("\n") { "Line $it. The trail ran north." }
        val initialState = PlaybackState(
            activeChapter = ch1,
            lastPlayed = ch1,
            phase = Phase.Playing,
            bookmarks = mapOf(ch1 to 60),
            passage = ChapterPassage(ch1, text, WordRange(0, 4)),
            settings = SynthesisOptions(wpm = 25, toneHz = 1000),
        )
        val state = MutableStateFlow(initialState)
        val controls = fakeControls(state, text)
        var screen by mutableStateOf("now_playing")
        var scale by mutableStateOf(2.0f)

        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(400.dp, 840.dp)) then
                    DeviceConfigurationOverride.FontScale(scale),
            ) {
                MorsebookTheme(reducedMotion = true) {
                    if (screen == "now_playing") {
                        NowPlayingScreen(
                            book = book,
                            chapter = book.chapters.first(),
                            playbackState = initialState,
                            playback = controls,
                            anchor = null,
                            onBack = {},
                        )
                    } else {
                        PlaybackSettingsSheetContent(
                            settings = initialState.settings,
                            textMode = initialState.textMode,
                            onAdjustSettings = { _, _ -> },
                            onSelectTextMode = {},
                        )
                    }
                }
            }
        }

        for (fontScale in listOf(1.5f, 2.0f)) {
            scale = fontScale
            screen = "now_playing"
            ui.waitForIdle()

            val backBtn = ui.onNodeWithContentDescription("Back").assertIsDisplayed()
            val overflowBtn = ui.onNodeWithTag(NOW_PLAYING_OVERFLOW_BUTTON_TEST_TAG).assertIsDisplayed()
            val back15 = ui.onNodeWithTag(BACK_15_BUTTON_TEST_TAG).assertIsDisplayed()
            val playPause = ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
            val settingsTrigger = ui.onNodeWithTag(PLAYBACK_SETTINGS_TRIGGER_TEST_TAG).assertIsDisplayed()
            ui.onNodeWithText("25 WPM").assertIsDisplayed()
            ui.onNodeWithText("1000 Hz").assertIsDisplayed()
            ui.onNodeWithTag(CHAPTER_PROGRESS_PERCENT_TEST_TAG).assertIsDisplayed()
            ui.onNodeWithTag(BOOK_PROGRESS_PERCENT_TEST_TAG).assertIsDisplayed()
            ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG).assertIsDisplayed()

            assertMinTouchTarget(backBtn, "Now Playing Back @ ${fontScale}x")
            assertMinTouchTarget(overflowBtn, "Now Playing overflow @ ${fontScale}x")
            assertWithinWidth(overflowBtn.fetchSemanticsNode().boundsInRoot, 400f, "Now Playing overflow @ ${fontScale}x")
            assertMinTouchTarget(back15, "Now Playing Back 15s @ ${fontScale}x")
            assertMinTouchTarget(playPause, "Now Playing Play/Pause @ ${fontScale}x")
            assertMinTouchTarget(settingsTrigger, "Playback settings trigger @ ${fontScale}x")

            val b15Bounds = back15.fetchSemanticsNode().boundsInRoot
            val ppBounds = playPause.fetchSemanticsNode().boundsInRoot
            val setBounds = settingsTrigger.fetchSemanticsNode().boundsInRoot
            assertNoOverlap(b15Bounds, ppBounds, "Back 15s vs Play/Pause @ ${fontScale}x")
            assertNoOverlap(ppBounds, setBounds, "Play/Pause vs Settings trigger @ ${fontScale}x")
            assertWithinWidth(setBounds, 400f, "Playback settings trigger @ ${fontScale}x")

            // Audit Playback Settings drawer at same fontScale
            screen = "settings"
            ui.waitForIdle()

            val decWpm = ui.onNodeWithContentDescription("Decrease CW speed").assertIsDisplayed()
            val incWpm = ui.onNodeWithContentDescription("Increase CW speed").assertIsDisplayed()
            val decTone = ui.onNodeWithContentDescription("Decrease Sidetone").assertIsDisplayed()
            val incTone = ui.onNodeWithContentDescription("Increase Sidetone").assertIsDisplayed()
            val fullOption = ui.onNodeWithText("Full").assertIsDisplayed()
            val completedOption = ui.onNodeWithText("Completed").assertIsDisplayed()
            val hiddenOption = ui.onNodeWithText("Hidden").assertIsDisplayed()

            assertMinTouchTarget(decWpm, "Decrease CW speed @ ${fontScale}x")
            assertMinTouchTarget(incWpm, "Increase CW speed @ ${fontScale}x")
            assertMinTouchTarget(decTone, "Decrease Sidetone @ ${fontScale}x")
            assertMinTouchTarget(incTone, "Increase Sidetone @ ${fontScale}x")
            assertMinTouchTarget(fullOption, "Reading text Full @ ${fontScale}x")
            assertMinTouchTarget(completedOption, "Reading text Completed @ ${fontScale}x")
            assertMinTouchTarget(hiddenOption, "Reading text Hidden @ ${fontScale}x")

            assertNoOverlap(
                decWpm.fetchSemanticsNode().boundsInRoot,
                incWpm.fetchSemanticsNode().boundsInRoot,
                "WPM steppers @ ${fontScale}x",
            )
            assertNoOverlap(
                fullOption.fetchSemanticsNode().boundsInRoot,
                completedOption.fetchSemanticsNode().boundsInRoot,
                "Full vs Completed @ ${fontScale}x",
            )
            assertNoOverlap(
                completedOption.fetchSemanticsNode().boundsInRoot,
                hiddenOption.fetchSemanticsNode().boundsInRoot,
                "Completed vs Hidden @ ${fontScale}x",
            )
            assertWithinWidth(incWpm.fetchSemanticsNode().boundsInRoot, 400f, "Increase CW speed @ ${fontScale}x")
            assertWithinWidth(incTone.fetchSemanticsNode().boundsInRoot, 400f, "Increase Sidetone @ ${fontScale}x")
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun compact360dpWidthAt2xFontScaleKeepsNowPlayingSettingsAndSyncPillUnclipped() {
        val book = sampleBook()
        val ch1 = ChapterKey(book.id, "01")
        val text = (1..40).joinToString("\n") { "Line $it. The trail ran north." }
        val initialState = PlaybackState(
            activeChapter = ch1,
            lastPlayed = ch1,
            phase = Phase.Playing,
            bookmarks = mapOf(ch1 to 60),
            passage = ChapterPassage(ch1, text, WordRange(0, 4)),
            settings = SynthesisOptions(wpm = 40, toneHz = 1000),
        )
        val state = MutableStateFlow(initialState)
        val controls = fakeControls(state, text)
        var screen by mutableStateOf("now_playing")

        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(2.0f),
            ) {
                MorsebookTheme(reducedMotion = true) {
                    if (screen == "now_playing") {
                        NowPlayingScreen(
                            book = book,
                            chapter = book.chapters.first(),
                            playbackState = initialState,
                            playback = controls,
                            anchor = null,
                            onBack = {},
                        )
                    } else {
                        PlaybackSettingsSheetContent(
                            settings = initialState.settings,
                            textMode = initialState.textMode,
                            onAdjustSettings = { _, _ -> },
                            onSelectTextMode = {},
                        )
                    }
                }
            }
        }

        // Now Playing on compact 360dp width @ 2.0x with widest WPM/Hz readouts
        val back15 = ui.onNodeWithTag(BACK_15_BUTTON_TEST_TAG).assertIsDisplayed()
        val playPause = ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        val settingsTrigger = ui.onNodeWithTag(PLAYBACK_SETTINGS_TRIGGER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("40 WPM").assertIsDisplayed()
        ui.onNodeWithText("1000 Hz").assertIsDisplayed()
        assertMinTouchTarget(back15, "360dp 2x Back 15s")
        assertMinTouchTarget(playPause, "360dp 2x Play/Pause")
        assertMinTouchTarget(settingsTrigger, "360dp 2x Settings trigger")
        assertNoOverlap(
            back15.fetchSemanticsNode().boundsInRoot,
            playPause.fetchSemanticsNode().boundsInRoot,
            "360dp 2x Back 15s vs Play/Pause",
        )
        assertNoOverlap(
            playPause.fetchSemanticsNode().boundsInRoot,
            settingsTrigger.fetchSemanticsNode().boundsInRoot,
            "360dp 2x Play/Pause vs Settings trigger",
        )
        assertWithinWidth(settingsTrigger.fetchSemanticsNode().boundsInRoot, 360f, "360dp 2x Settings trigger")

        // Verify 'sync to audio' pill meets 48dp touch target when passage is manually scrolled
        val pane = ui.onNodeWithTag(CHAPTER_PASSAGE_TEST_TAG)
        pane.performTouchInput { swipeUp() }
        val syncPill = ui.onNodeWithText("sync to audio").assertIsDisplayed()
        assertMinTouchTarget(syncPill, "360dp 2x sync to audio pill")

        // Playback Settings sheet on compact 360dp width @ 2.0x
        screen = "settings"
        ui.waitForIdle()
        val decWpm = ui.onNodeWithContentDescription("Decrease CW speed").assertIsDisplayed()
        val incWpm = ui.onNodeWithContentDescription("Increase CW speed").assertIsDisplayed()
        val incTone = ui.onNodeWithContentDescription("Increase Sidetone").assertIsDisplayed()
        assertMinTouchTarget(decWpm, "360dp 2x Decrease CW speed")
        assertMinTouchTarget(incWpm, "360dp 2x Increase CW speed")
        assertWithinWidth(incWpm.fetchSemanticsNode().boundsInRoot, 360f, "360dp 2x Increase CW speed")
        assertWithinWidth(incTone.fetchSemanticsNode().boundsInRoot, 360f, "360dp 2x Increase Sidetone")
    }

    @Test
    @Config(qualifiers = "w360dp-h440dp-xxhdpi")
    fun compactHeightAnd2xFontScaleKeepAllScreensReachableWith48DpTouchTargets() {
        val book = sampleBook()
        val entry = sampleCatalogBook()
        val ch1 = ChapterKey(book.id, "01")
        val state = PlaybackState(lastPlayed = ch1, bookmarks = mapOf(ch1 to 40))
        var activeView by mutableStateOf("library_empty")

        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 440.dp)) then
                    DeviceConfigurationOverride.FontScale(2.0f),
            ) {
                MorsebookTheme(reducedMotion = true) {
                    when (activeView) {
                        "library_empty" -> LibraryScreen(
                            books = emptyList(),
                            unavailable = emptyMap(),
                            pending = emptyMap(),
                            playbackState = PlaybackState(),
                            onOpenBook = {},
                            onOpenCatalog = {},
                            onRepairBook = {},
                            onDeleteBook = {},
                        )
                        "book" -> BookScreen(
                            book = book,
                            playbackState = state,
                            onBack = {},
                            onOpenChapter = {},
                            onHeroNowPlaying = {},
                            onHeroPlay = {},
                            onSetChapterRead = { _, _ -> },
                            onResetProgress = {},
                            onDeleteBook = {},
                        )
                        "find_books" -> FindBooksScreen(
                            query = "pride",
                            results = listOf(entry),
                            searching = false,
                            error = null,
                            installedById = emptyMap(),
                            onQueryChange = {},
                            onRetry = {},
                            onSelect = {},
                            onBack = {},
                        )
                        "book_details" -> BookDetailsScreen(
                            entry = entry,
                            installedBook = null,
                            isUnavailable = false,
                            isPendingDeletion = false,
                            adding = false,
                            error = null,
                            onBack = {},
                            onPrimaryAction = {},
                        )
                        "mini_player" -> MiniPlayer(
                            book = book,
                            chapter = book.chapters.first(),
                            playbackState = state,
                            onOpenNowPlaying = {},
                            onBack15 = {},
                            onPlayPause = {},
                        )
                    }
                }
            }
        }

        // 1. Library empty state at 360x440 @ 2.0x: CTA scrolls cleanly into view and meets 48dp
        val emptyCta = ui.onNodeWithTag(LIBRARY_EMPTY_CTA_TEST_TAG).performScrollTo().assertIsDisplayed()
        assertMinTouchTarget(emptyCta, "Library empty CTA")
        assertMinTouchTarget(ui.onNodeWithContentDescription("Find Books"), "Library top-bar +")

        // 2. Book screen at 360x440 @ 2.0x: Back, overflow, hero action, and chapter row >= 48dp
        activeView = "book"
        ui.waitForIdle()
        assertMinTouchTarget(ui.onNodeWithContentDescription("Back"), "Book Back")
        assertMinTouchTarget(ui.onNodeWithTag(BOOK_OVERFLOW_BUTTON_TEST_TAG), "Book overflow")
        assertMinTouchTarget(ui.onNodeWithTag(BOOK_HERO_ACTION_TEST_TAG), "Book hero action")
        assertMinTouchTarget(ui.onNodeWithTag("chapter-row-01"), "Book chapter row")

        // 3. Find Books at 360x440 @ 2.0x: Back, search field, clear button, result card >= 48dp
        activeView = "find_books"
        ui.waitForIdle()
        assertMinTouchTarget(ui.onNodeWithContentDescription("Back"), "Find Books Back")
        assertMinTouchTarget(ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG), "Find Books search")
        assertMinTouchTarget(ui.onNodeWithTag(FIND_BOOKS_CLEAR_BUTTON_TEST_TAG), "Find Books clear")
        assertMinTouchTarget(ui.onNodeWithTag("catalog-row-se-pride"), "Find Books result card")

        // 4. Book Details compact height at 360x440 @ 2.0x: compact header + CTA >= 48dp
        activeView = "book_details"
        ui.waitForIdle()
        ui.onNodeWithTag(BOOK_DETAILS_COMPACT_HEADER_TEST_TAG).assertIsDisplayed()
        val detailsCta = ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG).performScrollTo().assertIsDisplayed()
        assertMinTouchTarget(detailsCta, "Book Details compact CTA")

        // 5. Mini Player at 360dp @ 2.0x: body, Back 15s, Play/Pause >= 48dp with no overlap & progress semantics
        activeView = "mini_player"
        ui.waitForIdle()
        val miniBody = ui.onNodeWithTag(MINI_PLAYER_BODY_TEST_TAG).assertIsDisplayed()
        val miniBack15 = ui.onNodeWithTag(MINI_PLAYER_BACK_15_TEST_TAG).assertIsDisplayed()
        val miniPlay = ui.onNodeWithTag(MINI_PLAYER_PLAY_PAUSE_TEST_TAG).assertIsDisplayed()
        assertMinTouchTarget(miniBody, "Mini Player body")
        assertMinTouchTarget(miniBack15, "Mini Player Back 15s")
        assertMinTouchTarget(miniPlay, "Mini Player Play/Pause")
        assertNoOverlap(
            miniBody.fetchSemanticsNode().boundsInRoot,
            miniBack15.fetchSemanticsNode().boundsInRoot,
            "Mini Player body vs Back 15s @ 2.0x",
        )
        assertNoOverlap(
            miniBack15.fetchSemanticsNode().boundsInRoot,
            miniPlay.fetchSemanticsNode().boundsInRoot,
            "Mini Player Back 15s vs Play/Pause @ 2.0x",
        )
        ui.onNodeWithTag(MINI_PLAYER_PROGRESS_TEST_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Chapter progress")))
            .assert(hasProgressBarRangeInfo(ProgressBarRangeInfo(40f / book.chapters.first().textLengthUtf16, 0f..1f)))
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun libraryAndBookScrollClearanceAdaptsTo2xFontScaleMiniPlayer() {
        val books = (1..15).map { i ->
            Book(
                "b$i",
                "Book Number %02d".format(i),
                (1..15).map { c -> Chapter("c$c", "Chapter $c", 100) },
            )
        }
        val lastPlayed = ChapterKey("b1", "c1")
        val state = MutableStateFlow(PlaybackState(lastPlayed = lastPlayed, bookmarks = mapOf(lastPlayed to 25)))
        val controls = fakeControls(state)

        ui.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(400.dp, 840.dp)) then
                    DeviceConfigurationOverride.FontScale(2.0f),
            ) {
                MorsebookTheme(reducedMotion = true) {
                    LibraryBrowser(books, controls)
                }
            }
        }

        // Pop cold-start Now Playing -> Book -> verify last chapter clears 2.0x Mini Player
        ui.onNodeWithContentDescription("Back").performClick()
        val bookList = ui.onNode(hasScrollToIndexAction())
        bookList.performScrollToIndex(15)
        repeat(3) { bookList.performTouchInput { swipeUp() } }
        ui.waitForIdle()
        val lastChapterBounds = ui.onNodeWithTag("chapter-row-c15").fetchSemanticsNode().boundsInRoot
        val miniOnBook = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(
            lastChapterBounds.bottom <= miniOnBook.top + 1f,
            "Last chapter ($lastChapterBounds) overlapped 2.0x Mini Player ($miniOnBook)",
        )

        // Back to Library -> verify last book clears 2.0x Mini Player
        ui.onNodeWithContentDescription("Back").performClick()
        val libList = ui.onNode(hasScrollToIndexAction())
        libList.performScrollToIndex(14)
        repeat(3) { libList.performTouchInput { swipeUp() } }
        ui.waitForIdle()
        val lastBookBounds = ui.onNodeWithTag("book-row-b15").fetchSemanticsNode().boundsInRoot
        val miniOnLib = ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(
            lastBookBounds.bottom <= miniOnLib.top + 1f,
            "Last book ($lastBookBounds) overlapped 2.0x Mini Player ($miniOnLib)",
        )
    }

    @Test fun allActiveForegroundTokensMeetWcagContrastAcrossDarkAndCoverTintedSurfaces() {
        fun contrastRatio(fg: Color, bg: Color): Double {
            val l1 = maxOf(fg.luminance().toDouble(), bg.luminance().toDouble())
            val l2 = minOf(fg.luminance().toDouble(), bg.luminance().toDouble())
            return (l1 + 0.05) / (l2 + 0.05)
        }

        val pairs = listOf(
            "onSurface on Canvas" to (MorsebookPalette.OnSurface to MorsebookPalette.Canvas),
            "onSurfaceVariant on Canvas" to (MorsebookPalette.OnSurfaceVariant to MorsebookPalette.Canvas),
            "mutedText on Canvas" to (MorsebookPalette.MutedText to MorsebookPalette.Canvas),
            "mutedText on SurfaceContainerLow" to (MorsebookPalette.MutedText to MorsebookPalette.SurfaceContainerLow),
            "onSurface on SurfaceContainer" to (MorsebookPalette.OnSurface to MorsebookPalette.SurfaceContainer),
            "onSurfaceVariant on SurfaceContainer" to (MorsebookPalette.OnSurfaceVariant to MorsebookPalette.SurfaceContainer),
            "onSurface on SurfaceContainerHigh" to (MorsebookPalette.OnSurface to MorsebookPalette.SurfaceContainerHigh),
            "onSurfaceVariant on SurfaceContainerHigh" to (MorsebookPalette.OnSurfaceVariant to MorsebookPalette.SurfaceContainerHigh),
            "primary on SurfaceContainerHigh" to (MorsebookPalette.Primary to MorsebookPalette.SurfaceContainerHigh),
            "onPrimary on Primary" to (MorsebookPalette.OnPrimary to MorsebookPalette.Primary),
            "onPrimaryContainer on PrimaryContainer" to (MorsebookPalette.OnPrimaryContainer to MorsebookPalette.PrimaryContainer),
            "secondary on Canvas" to (MorsebookPalette.Secondary to MorsebookPalette.Canvas),
            "secondary on SurfaceContainerLow" to (MorsebookPalette.Secondary to MorsebookPalette.SurfaceContainerLow),
            "primary on Canvas" to (MorsebookPalette.Primary to MorsebookPalette.Canvas),
            "error on Canvas" to (MorsebookPalette.Error to MorsebookPalette.Canvas),
            "error on SurfaceContainerLow" to (MorsebookPalette.Error to MorsebookPalette.SurfaceContainerLow),
            "error on SurfaceContainer" to (MorsebookPalette.Error to MorsebookPalette.SurfaceContainer),
            "error on SurfaceContainerHigh" to (MorsebookPalette.Error to MorsebookPalette.SurfaceContainerHigh),
        )
        for ((name, colors) in pairs) {
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue(ratio >= 4.5, "Expected $name contrast >= 4.5:1, got $ratio")
        }

        // Cover-tinted backdrops calibrated from bright/saturated seeds still keep >= 4.5:1 against MutedText
        val seeds = listOf(
            Color.White,
            Color.Yellow,
            Color.Cyan,
            Color(0xFFFF6B35),
            Color(0xFF4CAF50),
            Color(0xFF1F4270),
        ) + BookclothPalette.map { it.seedColor }
        for (seed in seeds) {
            val calibrated = calibrateCoverTint(seed)
            for ((fgName, fg) in listOf(
                "onSurface" to MorsebookPalette.OnSurface,
                "onSurfaceVariant" to MorsebookPalette.OnSurfaceVariant,
                "mutedText" to MorsebookPalette.MutedText,
                "primary" to MorsebookPalette.Primary,
            )) {
                val ratio = contrastRatio(fg, calibrated)
                assertTrue(ratio >= 4.5, "Expected $fgName contrast >= 4.5:1 on calibrated $seed ($calibrated), got $ratio")
            }
        }
    }
}
