package com.github.danieladams456.morsebook.app

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.danieladams456.morsebook.app.playback.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun playingTwoThenOpeningFiveKeepsHistoryAndRestoresFiveOnRecreation() {
        val runtime = (ui.activity.application as MorseApplication).playback
        val book = "The Call of the Wild"
        val two = "Chapter II. The Law of Club and Fang"
        val five = "Chapter V. The Toil of Trace and Trail"
        val second = ChapterKey("pg-215", "02")
        fun tapBack() = ui.onNodeWithContentDescription("Back").performClick()
        fun marked(title: String) = ui.onNode(hasText(title) and hasContentDescription("Last played"))
        // Playback runs on its own worker. Don't pump Compose layout frames while waiting for it.
        fun awaitPlayback(predicate: (PlaybackState) -> Boolean) = runBlocking {
            withTimeout(10_000) { runtime.state.first(predicate) }
        }
        runBlocking {
            withTimeout(10_000) { runtime.recovery.first { it == Recovery.Ready } }
        }
        awaitPlayback { it.historyStatus == HistoryStatus.Loaded }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty() ||
                ui.onAllNodesWithText(book).fetchSemanticsNodes().isNotEmpty()
        }
        while (ui.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty()) {
            tapBack()
        }
        val fifth = ChapterKey(second.book, "05")
        val initialFifthBookmark = runtime.state.value.bookmarks[fifth]
        ui.onNodeWithTag("book-row-pg-215").performClick()
        ui.onNodeWithTag("chapter-row-02").performClick()
        ui.onNodeWithContentDescription("Play").performClick()
        awaitPlayback { it.phase == Phase.Playing }
        tapBack()
        marked(two).assertExists()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        tapBack()
        marked(book).assertExists()
        ui.onNodeWithTag(MINI_PLAYER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag("book-row-pg-215").performClick()
        ui.onNodeWithTag("chapter-row-02").performClick()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        assertEquals(Phase.Playing, runtime.state.value.phase)
        tapBack()
        ui.onNodeWithTag("chapter-row-05").performClick()
        val paused = awaitPlayback { it.phase == Phase.Paused && it.activeChapter == null }
        assertEquals(second, paused.lastPlayed)
        assertNull(paused.activeChapter)
        assertEquals(initialFifthBookmark, paused.bookmarks[fifth])
        val passage = ui.onNode(SemanticsMatcher("chapter passage") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { '\n' in it.text }
        })
        ui.waitUntil(10000) { passage.isDisplayed() }
        val opening = visiblePassage(passage)
        passage.performTouchInput {
            swipeWithVelocity(start = bottomCenter, end = topCenter, endVelocity = 0f)
        }
        val scrolled = visiblePassage(passage)
        val phrases = Regex("""\S+(?: \S+){5}""").findAll(scrolled)
            .map { it.value }.filter { it !in opening }.toList()
        val phrase = phrases[phrases.size / 2]
        ui.onNodeWithText("sync to audio").assertExists()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(five).assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        ui.waitUntil(10000) { passage.isDisplayed() }
        val restored = visiblePassage(passage)
        assertTrue("Expected '$phrase' after recreation. Before: $scrolled\nAfter: $restored", phrase in restored)
        ui.onNodeWithText("sync to audio").assertExists()
        assertSame(paused, runtime.state.value)
        tapBack()
        marked(two).assertExists()
        ui.onNode(hasText(five) and hasContentDescription("Last played")).assertDoesNotExist()
        tapBack()
        marked(book).assertExists()
    }

    private fun visiblePassage(pane: SemanticsNodeInteraction): String =
        pane.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
}
