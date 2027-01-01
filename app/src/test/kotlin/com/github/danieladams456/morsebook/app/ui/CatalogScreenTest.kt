package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_COMPACT_COVER_SIZE
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_COMPACT_HEADER_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_COVER_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_CTA_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG
import com.github.danieladams456.morsebook.app.BookDetailsScreen
import com.github.danieladams456.morsebook.app.FIND_BOOKS_CLEAR_BUTTON_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_IN_LIBRARY_TAG_PREFIX
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_FIELD_TEST_TAG
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SEARCH_PLACEHOLDER
import com.github.danieladams456.morsebook.app.FindBooksScreen
import com.github.danieladams456.morsebook.app.MINI_PLAYER_CLEARANCE
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.google.protobuf.ByteString
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import morsebook.v1.Book as Metadata
import morsebook.v1.CoverArt
import morsebook.v1.Source
import morsebook.v1.SourceType
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogScreenTest {
    @get:Rule val ui = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private class RecordingKeyboardController : SoftwareKeyboardController {
        var showCalls = 0
        var hideCalls = 0
        override fun show() { showCalls++ }
        override fun hide() { hideCalls++ }
    }

    private fun catalogEntry(
        id: String,
        title: String,
        subtitle: String = "",
        authors: List<String> = listOf("Jane Austen"),
        subjects: List<String> = listOf("England -- Fiction", "Romance -- Fiction"),
        sourceType: SourceType = SourceType.STANDARD_EBOOKS,
        externalId: String = "jane-austen/pride-and-prejudice",
        thumbnail: ByteString = ByteString.EMPTY,
    ): CatalogBook {
        val builder = Metadata.newBuilder()
            .setId(id)
            .setTitle(title)
            .setSubtitle(subtitle)
            .addAllAuthors(authors)
            .addAllSubjects(subjects)
            .setSource(Source.newBuilder().setType(sourceType).setExternalId(externalId))
        if (!thumbnail.isEmpty) {
            builder.setCoverArt(CoverArt.newBuilder().setThumbnailWebp(thumbnail))
        }
        return CatalogBook(builder.build())
    }

    @Test fun findBooksUsesProviderNeutralCopyAutoFocusesOnceAndSupportsClearButton() {
        val keyboard = RecordingKeyboardController()
        var query by mutableStateOf("")
        var initialFocusConsumed by mutableStateOf(false)
        var showDetails by mutableStateOf(false)

        ui.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                MorsebookTheme {
                    if (!showDetails) {
                        FindBooksScreen(
                            query = query,
                            results = emptyList(),
                            searching = false,
                            error = null,
                            installedById = emptyMap(),
                            shouldRequestInitialFocus = !initialFocusConsumed && query.isBlank(),
                            onInitialFocusConsumed = { initialFocusConsumed = true },
                            onQueryChange = { query = it },
                            onRetry = {},
                            onSelect = {},
                            onBack = {},
                        )
                    }
                }
            }
        }

        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Find Books").assertDoesNotExist()
        ui.onNodeWithText("Search classic books offline by title or author.").assertIsDisplayed()
        ui.onNodeWithText("Standard Ebooks", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Project Gutenberg", substring = true).assertDoesNotExist()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG)
            .assertIsFocused()
            .assert(hasContentDescription(FIND_BOOKS_SEARCH_PLACEHOLDER))
        assertTrue(initialFocusConsumed)
        assertEquals(1, keyboard.showCalls)
        ui.onNodeWithTag(FIND_BOOKS_CLEAR_BUTTON_TEST_TAG).assertDoesNotExist()

        // Clear button appears when query is non-empty and resets query to empty on click.
        ui.runOnIdle { query = "austen" }
        ui.onNodeWithTag(FIND_BOOKS_CLEAR_BUTTON_TEST_TAG).assertIsDisplayed().performClick()
        assertEquals("", query)
        ui.onNodeWithTag(FIND_BOOKS_CLEAR_BUTTON_TEST_TAG).assertDoesNotExist()

        // Returning from Book Details / Now Playing must NOT auto-focus again.
        ui.runOnIdle { showDetails = true }
        ui.waitForIdle()
        ui.runOnIdle { showDetails = false }
        ui.waitForIdle()
        assertEquals(1, keyboard.showCalls)
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsNotFocused()
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun findBooksDismissesKeyboardOnImeSearchResultTapAndUserDrag() {
        val keyboard = RecordingKeyboardController()
        val entries = (1..20).map { n ->
            catalogEntry(id = "pg-$n", title = "Classic Volume $n", authors = listOf("Author $n"))
        }
        val selected = mutableListOf<String>()
        var requestFocusFlag by mutableStateOf(true)

        ui.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                MorsebookTheme {
                    FindBooksScreen(
                        query = "classic",
                        results = entries,
                        searching = false,
                        error = null,
                        installedById = emptyMap(),
                        shouldRequestInitialFocus = requestFocusFlag,
                        onInitialFocusConsumed = { requestFocusFlag = false },
                        onQueryChange = {},
                        onRetry = {},
                        onSelect = { selected += it.id },
                        onBack = {},
                    )
                }
            }
        }

        // 1. ImeAction.Search hides keyboard and clears focus.
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsFocused()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).performImeAction()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsNotFocused()
        assertTrue(keyboard.hideCalls >= 1)
        val hidesAfterIme = keyboard.hideCalls

        // 2. User drag on results list hides keyboard and clears focus once (unfocused drags do not re-hide).
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).performClick()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsFocused()
        ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsNotFocused()
        assertTrue(keyboard.hideCalls > hidesAfterIme)
        val hidesAfterDrag = keyboard.hideCalls
        ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        assertEquals(hidesAfterDrag, keyboard.hideCalls)

        // 3. Result tap hides keyboard, clears focus, and selects book.
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).performClick()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsFocused()
        ui.onNodeWithText("Classic Volume 10").performClick()
        ui.onNodeWithTag(FIND_BOOKS_SEARCH_FIELD_TEST_TAG).assertIsNotFocused()
        assertTrue(keyboard.hideCalls > hidesAfterDrag)
        assertEquals(listOf("pg-10"), selected)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun findBooksShowsCompactCoversInLibraryCueForHealthyEditionsOnlyAndRefinementPrompt() {
        val thumb = ByteString.newOutput().apply {
            check(
                Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, this),
            )
        }.toByteString()
        val installedEntry = catalogEntry(id = "se-installed", title = "Pride and Prejudice", thumbnail = thumb)
        val proceduralEntry = catalogEntry(id = "pg-1404", title = "The Federalist Papers")
        val extras = (1..99).map { n -> catalogEntry(id = "pg-extra-$n", title = "Extra Book $n") }
        val allResults = listOf(installedEntry, proceduralEntry) + extras
        val installedById = mapOf(installedEntry.id to Book(installedEntry.metadata))

        ui.setContent {
            MorsebookTheme {
                FindBooksScreen(
                    query = "book",
                    results = allResults,
                    searching = false,
                    error = null,
                    installedById = installedById,
                    onQueryChange = {},
                    onRetry = {},
                    onSelect = {},
                    onBack = {},
                    bottomBarClearance = MINI_PLAYER_CLEARANCE,
                )
            }
        }

        // No results counter caption or provider badges.
        ui.onNodeWithText("Offline catalog", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Standard Ebooks", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Project Gutenberg", substring = true).assertDoesNotExist()

        // Healthy installed edition gets "In Library" cue; non-installed/unavailable gets none.
        ui.onNodeWithTag("$FIND_BOOKS_IN_LIBRARY_TAG_PREFIX${installedEntry.id}", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("$FIND_BOOKS_IN_LIBRARY_TAG_PREFIX${proceduralEntry.id}", useUnmergedTree = true).assertDoesNotExist()

        // Real and procedural covers share consistent 48x72 Compact 2:3 bounds.
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(
            hasTestTag(COVER_THUMBNAIL_TEST_TAG) and hasAnyAncestor(hasTestTag("catalog-row-${installedEntry.id}")),
            useUnmergedTree = true,
        ).assertWidthIsEqualTo(CoverArtSize.Compact.width).assertHeightIsEqualTo(CoverArtSize.Compact.height)
        ui.onNode(
            hasTestTag(COVER_FALLBACK_TEST_TAG) and hasAnyAncestor(hasTestTag("catalog-row-${proceduralEntry.id}")),
            useUnmergedTree = true,
        ).assertWidthIsEqualTo(CoverArtSize.Compact.width).assertHeightIsEqualTo(CoverArtSize.Compact.height)

        // 100-result cap displays refinement prompt at the bottom of the list.
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(100)
        ui.onNodeWithText("Refine your search to see more books.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun bookDetailsPortraitDropsProviderBadgeShowsHairlineSubjectsAndAllActionStates() {
        val entry = catalogEntry(
            id = "pg-1342",
            title = "Pride and Prejudice",
            subtitle = "A Novel of Manners",
            authors = listOf("Jane Austen", "Hugh Thomson"),
            subjects = listOf("England -- Fiction", "Courtship -- Fiction"),
            sourceType = SourceType.PROJECT_GUTENBERG,
            externalId = "1342",
        )
        var installedBook by mutableStateOf<Book?>(null)
        var unavailable by mutableStateOf(false)
        var pending by mutableStateOf(false)
        var adding by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
        var clicks = 0

        ui.setContent {
            MorsebookTheme {
                BookDetailsScreen(
                    entry = entry,
                    installedBook = installedBook,
                    isUnavailable = unavailable,
                    isPendingDeletion = pending,
                    adding = adding,
                    error = error,
                    onBack = {},
                    onPrimaryAction = { clicks++ },
                    bottomBarClearance = MINI_PLAYER_CLEARANCE,
                )
            }
        }

        ui.onNodeWithTag(BOOK_DETAILS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Book Details").assertDoesNotExist()
        ui.onNodeWithTag(BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_COMPACT_HEADER_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(BOOK_DETAILS_COVER_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(CoverArtSize.Hero.width)
            .assertHeightIsEqualTo(CoverArtSize.Hero.height)
        ui.onNodeWithText("Pride and Prejudice").assertIsDisplayed()
        ui.onNodeWithText("A Novel of Manners").assertIsDisplayed()
        ui.onNodeWithText("Jane Austen & Hugh Thomson").assertIsDisplayed()

        // No provider or eBook # badge on Book Details.
        ui.onNodeWithText("Standard Ebooks", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Project Gutenberg", substring = true).assertDoesNotExist()
        ui.onNodeWithText("eBook #", substring = true).assertDoesNotExist()

        // Single hairline rule above unboxed SUBJECTS.
        ui.onNodeWithTag(BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("SUBJECTS").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("England -- Fiction; Courtship -- Fiction").performScrollTo().assertIsDisplayed()

        // Add to Library state.
        ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG).performScrollTo().assertIsEnabled().performClick()
        ui.onNodeWithText("Add to Library").assertIsDisplayed()
        assertEquals(1, clicks)

        // Adding state disables CTA and Back.
        ui.runOnIdle { adding = true }
        ui.onNodeWithText("Adding…").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG).assertIsNotEnabled()
        ui.onNodeWithContentDescription("Back").assertIsNotEnabled()

        // Installed state shows cue + Open in Library.
        ui.runOnIdle {
            adding = false
            installedBook = Book(entry.metadata)
        }
        ui.onNodeWithText("This edition is in your Library.").assertIsDisplayed()
        ui.onNodeWithText("Open in Library").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG).assertIsEnabled()

        // Repair & Repairing states.
        ui.runOnIdle {
            installedBook = null
            unavailable = true
        }
        ui.onNodeWithText("Repair book").assertIsDisplayed()
        ui.runOnIdle { adding = true }
        ui.onNodeWithText("Repairing…").assertIsDisplayed()

        // Pending deletion hides CTA and displays error text.
        ui.runOnIdle {
            adding = false
            unavailable = false
            pending = true
            error = "Couldn’t add this edition."
        }
        ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithText("Deletion pending. Will retry at startup.").assertIsDisplayed()
        ui.onNodeWithText("Couldn’t add this edition.").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w600dp-h840dp-xxhdpi")
    fun bookDetailsPortraitUsesUnifiedMediumPillCtaOnWideScreens() {
        val entry = catalogEntry(id = "se-wide", title = "Wide Screen Edition")
        ui.setContent {
            MorsebookTheme {
                BookDetailsScreen(
                    entry = entry,
                    installedBook = null,
                    isUnavailable = false,
                    isPendingDeletion = false,
                    adding = false,
                    error = null,
                    onBack = {},
                    onPrimaryAction = {},
                )
            }
        }
        ui.onNodeWithTag(BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG).assertIsDisplayed()
        val cta = ui.onNodeWithTag(BOOK_DETAILS_CTA_TEST_TAG)
        cta.assertWidthIsAtLeast(MORSEBOOK_PILL_MIN_WIDTH)
            .assertHeightIsAtLeast(MORSEBOOK_PILL_MIN_HEIGHT)
        val widthDp = cta.fetchSemanticsNode().boundsInRoot.width / ui.density.density
        assertTrue(widthDp < 300f, "Expected unified medium pill width (< 300dp) on wide screen, got ${widthDp}dp")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-xxhdpi")
    fun bookDetailsUsesCompactSideBySideHeaderOnShortScreens() {
        val entry = catalogEntry(id = "se-compact", title = "Compact Height Edition")
        ui.setContent {
            MorsebookTheme {
                BookDetailsScreen(
                    entry = entry,
                    installedBook = null,
                    isUnavailable = false,
                    isPendingDeletion = false,
                    adding = false,
                    error = null,
                    onBack = {},
                    onPrimaryAction = {},
                    bottomBarClearance = MINI_PLAYER_CLEARANCE,
                )
            }
        }

        ui.onNodeWithTag(BOOK_DETAILS_COMPACT_HEADER_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG).assertDoesNotExist()
        ui.onNodeWithTag(BOOK_DETAILS_COVER_TEST_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(BOOK_DETAILS_COMPACT_COVER_SIZE.width)
            .assertHeightIsEqualTo(BOOK_DETAILS_COMPACT_COVER_SIZE.height)
        ui.onNodeWithText("Compact Height Edition").assertIsDisplayed()
        ui.onNodeWithText("Add to Library").assertIsDisplayed()
        ui.onNodeWithTag(BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("SUBJECTS").performScrollTo().assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w400dp-h840dp-xxhdpi")
    fun bookDetailsRefreshesCoverFromLayer1CacheWhenPreviewReloadKeyAdvances() {
        val entry = catalogEntry(id = "se-preview", title = "Preview Refresh Book")
        val cache = CoverBitmapCache()
        var cachedFile: File? = null
        var reloadKey by mutableIntStateOf(0)

        ui.setContent {
            CompositionLocalProvider(
                LocalCoverBitmaps provides cache,
                LocalCoverFileResolver provides CoverFileResolver { _, _ -> cachedFile },
            ) {
                MorsebookTheme {
                    BookDetailsScreen(
                        entry = entry,
                        installedBook = null,
                        isUnavailable = false,
                        isPendingDeletion = false,
                        adding = false,
                        error = null,
                        onBack = {},
                        onPrimaryAction = {},
                        coverReloadKey = reloadKey,
                    )
                }
            }
        }

        // Initially falls back to procedural cover art.
        ui.onNodeWithTag(COVER_FALLBACK_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertDoesNotExist()

        // Once Layer 1 preview finishes writing and reloadKey increments, full-res cover swaps in.
        val file = temp.newFile("preview.webp")
        file.outputStream().use { out ->
            check(Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, out))
        }
        ui.runOnIdle {
            cachedFile = file
            reloadKey++
        }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag(COVER_THUMBNAIL_TEST_TAG, useUnmergedTree = true).assertIsDisplayed()
    }
}
