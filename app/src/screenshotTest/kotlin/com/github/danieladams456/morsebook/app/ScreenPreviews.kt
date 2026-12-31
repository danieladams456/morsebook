package com.github.danieladams456.morsebook.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.github.danieladams456.morsebook.app.catalog.BookDetailsScreen
import com.github.danieladams456.morsebook.app.catalog.FindBooksScreen
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.playback.*
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.catalog.CatalogBook
import com.google.protobuf.ByteString
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import morsebook.v1.Book as Metadata
import morsebook.v1.Chapter
import morsebook.v1.CoverArt
import morsebook.v1.Source
import morsebook.v1.SourceType

@Preview(widthDp = 400, heightDp = 400, locale = "en-US")
@Preview(widthDp = 400, heightDp = 500, locale = "en-US")
@Preview(widthDp = 400, heightDp = 1000, locale = "en-US")
@Preview(widthDp = 610, heightDp = 1000, locale = "en-US")
@Preview(widthDp = 400, heightDp = 500, fontScale = 1.5f, locale = "en-US")
private annotation class ScreenSizes

private const val WrappedWord = "pneumonoultramicroscopicsilicovolcanoconiosis"
private val excerpt = "$WrappedWord\nA long word can occupy more than one line.\n\n" +
    (1..30).joinToString("\n") { "Line $it. The snow brightened in the morning." }
private val first = ChapterKey("call", "01")
private val second = ChapterKey("call", "02")
private val third = ChapterKey("call", "03")
private fun chapter(key: ChapterKey, title: String, length: Int) =
    Chapter.newBuilder().setId(key.chapter).setTitle(title).setTextLengthUtf16(length)

private val books = listOf(
    Book(Metadata.newBuilder().setId("call").setTitle("The Call of the Wild")
        .addChapters(chapter(first, "Chapter I. Into the Primitive", 1200))
        .addChapters(chapter(second, "Chapter II. The Law of Club and Fang", excerpt.length))
        .addChapters(chapter(third, "Chapter III. The Dominant Primordial Beast", 1800)).build()),
    Book(Metadata.newBuilder().setId("riders").setTitle("Riders of the Purple Sage").build())
)
private val passage = ChapterPassage(second, excerpt, WordRange(0, WrappedWord.length))
private val history = PlaybackState(lastPlayed = second, readChapters = setOf(first),
    bookmarks = mapOf(second to 25), passage = passage)

@PreviewTest
@ScreenSizes
@Composable
fun Library() {
    Screen(history.copy(lastPlayed = null))
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun LibraryPopulatedStates() {
    val gatsby = Book(
        Metadata.newBuilder().setId("se-gatsby").setTitle("The Great Gatsby")
            .addAuthors("F. Scott Fitzgerald")
            .addChapters(chapter(ChapterKey("se-gatsby", "01"), "Chapter I", 1000))
            .addChapters(chapter(ChapterKey("se-gatsby", "02"), "Chapter II", 1000))
            .build(),
    )
    val riders = Book(
        Metadata.newBuilder().setId("pg-1300").setTitle("Riders of the Purple Sage")
            .addAuthors("Zane Grey")
            .addChapters(chapter(ChapterKey("pg-1300", "01"), "Chapter I", 1000))
            .build(),
    )
    val state = PlaybackState(
        lastPlayed = second,
        readChapters = setOf(first, ChapterKey("pg-1300", "01")),
        bookmarks = mapOf(second to 400),
    )
    MorsebookTheme {
        LibraryScreen(
            books = listOf(books.first(), gatsby, riders),
            unavailable = mapOf("pg-84" to "Frankenstein"),
            pending = mapOf("pg-11" to "Alice’s Adventures in Wonderland"),
            playbackState = state,
            onOpenBook = {},
            onOpenCatalog = {},
            onRepairBook = {},
            onDeleteBook = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun LibraryEmpty() {
    MorsebookTheme {
        LibraryScreen(
            books = emptyList(),
            unavailable = emptyMap(),
            pending = emptyMap(),
            playbackState = PlaybackState(),
            onOpenBook = {},
            onOpenCatalog = {},
            onRepairBook = {},
            onDeleteBook = {},
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=120dp,dpi=240", locale = "en-US")
@Composable
fun MiniPlayerBar() {
    val book = books.first()
    val chapter = book.chapters[1]
    val state = history.copy(activeChapter = second, phase = Phase.Playing)
    MorsebookTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                MiniPlayer(
                    book = book,
                    chapter = chapter,
                    playbackState = state,
                    onOpenNowPlaying = {},
                    onBack15 = {},
                    onPlayPause = {},
                )
            }
        }
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookInProgress() {
    MorsebookTheme {
        BookScreen(
            book = books.first(),
            playbackState = history,
            onBack = {},
            onOpenChapter = {},
            onHeroNowPlaying = {},
            onHeroPlay = {},
            onSetChapterRead = { _, _ -> },
            onResetProgress = {},
            onDeleteBook = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
            coverBitmapOverride = warmCoverArt(),
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookUnread() {
    MorsebookTheme {
        BookScreen(
            book = books.first(),
            playbackState = PlaybackState(),
            onBack = {},
            onOpenChapter = {},
            onHeroNowPlaying = {},
            onHeroPlay = {},
            onSetChapterRead = { _, _ -> },
            onResetProgress = {},
            onDeleteBook = {},
            coverBitmapOverride = null,
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookCompleted() {
    MorsebookTheme {
        BookScreen(
            book = books.first(),
            playbackState = PlaybackState(readChapters = setOf(first, second, third)),
            onBack = {},
            onOpenChapter = {},
            onHeroNowPlaying = {},
            onHeroPlay = {},
            onSetChapterRead = { _, _ -> },
            onResetProgress = {},
            onDeleteBook = {},
            coverBitmapOverride = coolCoverArt(),
        )
    }
}

@PreviewTest
@ScreenSizes
@Composable
fun NowPlaying() {
    Screen(history.copy(activeChapter = second, phase = Phase.Playing))
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingWarmCoverPaused() {
    NowPlayingBackdropPreview(phase = Phase.Paused, bitmap = warmCoverArt())
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingCoolCoverStarting() {
    NowPlayingBackdropPreview(phase = Phase.Starting, bitmap = coolCoverArt())
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingCoverlessPlaying() {
    NowPlayingBackdropPreview(phase = Phase.Playing, bitmap = null)
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingCompletedMode() {
    val completedText = "No unusual circumstance it was for Oldring and some of his men to visit Cottonwoods in the broad light of day. Moreover, to Venters the presence of the masked rider was unmistakable."
    val maskedStart = completedText.indexOf("masked")
    val completedPassage = ChapterPassage(
        chapter = second,
        text = completedText,
        word = WordRange(completedText.indexOf("rider"), completedText.indexOf("rider") + 5),
        completedWord = WordRange(maskedStart, maskedStart + 6),
    )
    NowPlayingModePreview(
        phase = Phase.Playing,
        textMode = PlaybackTextMode.CompletedWords,
        bitmap = warmCoverArt(),
        overridePassage = completedPassage,
    )
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingCompletedModeEmptyPaused() {
    NowPlayingModePreview(
        phase = Phase.Paused,
        textMode = PlaybackTextMode.CompletedWords,
        bitmap = warmCoverArt(),
        overridePassage = ChapterPassage(second, excerpt, WordRange(0, WrappedWord.length), completedWord = null),
    )
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingHiddenModeRealCover() {
    NowPlayingModePreview(
        phase = Phase.Playing,
        textMode = PlaybackTextMode.Hidden,
        bitmap = coolCoverArt(),
    )
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun NowPlayingHiddenModeProceduralCover() {
    NowPlayingModePreview(
        phase = Phase.Paused,
        textMode = PlaybackTextMode.Hidden,
        bitmap = null,
    )
}

@Composable
private fun NowPlayingModePreview(
    phase: Phase,
    textMode: PlaybackTextMode,
    bitmap: Bitmap?,
    overridePassage: ChapterPassage = passage,
) {
    val book = books.first()
    val chapter = book.chapters[1]
    val state = history.copy(
        activeChapter = if (phase != Phase.Paused) second else null,
        phase = phase,
        textMode = textMode,
        passage = overridePassage,
    )
    val controls = remember(state) { previewControls(state) }
    MorsebookTheme {
        NowPlayingScreen(
            book = book,
            chapter = chapter,
            playbackState = state,
            playback = controls,
            anchor = null,
            onBack = {},
            coverBitmapOverride = bitmap,
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=320dp,dpi=240", locale = "en-US")
@Composable
fun PlaybackSettingsDrawer() {
    MorsebookTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(Modifier.padding(top = 16.dp)) {
                PlaybackSettingsSheetContent(
                    settings = history.settings,
                    textMode = history.textMode,
                    onAdjustSettings = { _, _ -> },
                    onSelectTextMode = {},
                )
            }
        }
    }
}

@Composable
private fun NowPlayingBackdropPreview(phase: Phase, bitmap: Bitmap?) {
    val book = books.first()
    val chapter = book.chapters[1]
    val state = history.copy(
        activeChapter = if (phase != Phase.Paused) second else null,
        phase = phase,
    )
    val controls = remember(state) { previewControls(state) }
    MorsebookTheme {
        NowPlayingScreen(
            book = book,
            chapter = chapter,
            playbackState = state,
            playback = controls,
            anchor = null,
            onBack = {},
            coverBitmapOverride = bitmap,
        )
    }
}

private fun warmCoverArt(): Bitmap = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).also { bmp ->
    val canvas = Canvas(bmp)
    val paint = Paint()
    paint.color = AndroidColor.rgb(122, 74, 42); canvas.drawRect(0f, 0f, 160f, 140f, paint)
    paint.color = AndroidColor.rgb(66, 44, 30); canvas.drawRect(0f, 140f, 160f, 240f, paint)
}

private fun coolCoverArt(): Bitmap = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).also { bmp ->
    val canvas = Canvas(bmp)
    val paint = Paint()
    paint.color = AndroidColor.rgb(20, 74, 118); canvas.drawRect(0f, 0f, 160f, 150f, paint)
    paint.color = AndroidColor.rgb(16, 40, 68); canvas.drawRect(0f, 150f, 160f, 240f, paint)
}

@PreviewTest
@Preview(widthDp = 400, heightDp = 500, locale = "en-US")
@Composable
fun ManuallyScrolledPassage() {
    MorsebookTheme {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.padding(horizontal = 20.dp)) {
                val anchor = remember { mutableStateOf<Int?>(excerpt.indexOf("Line 7.")) }
                PassageWindow(passage, completedSeekId = 0, viewportAnchor = anchor) { 0 }
            }
        }
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=480dp,dpi=240", locale = "en-US")
@Composable
fun CoverArtThumbnails() {
    val samples = remember { previewCoverSamples() }
    MorsebookTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Canvas (#0F131A) · Thumbnail 32×48", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CoverSampleRow(samples, CoverArtSize.Thumbnail)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text("Card (#151B25) · Thumbnail 32×48", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CoverSampleRow(samples, CoverArtSize.Thumbnail)
                    Text("Card (#151B25) · Compact 48×72", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CoverSampleRow(samples, CoverArtSize.Compact)
                }
            }
        }
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=680dp,dpi=240", locale = "en-US")
@Composable
fun CoverArtHeroes() {
    val samples = remember { previewCoverSamples() }
    MorsebookTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Hero 160×240 · Canvas (#0F131A)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CoverSampleRow(samples.take(2), CoverArtSize.Hero)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Hero 160×240 · Card (#151B25)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    CoverSampleRow(samples.drop(2), CoverArtSize.Hero)
                }
            }
        }
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=720dp,dpi=240", locale = "en-US")
@Composable
fun ProceduralCovers() {
    val proceduralSamples = remember {
        listOf(
            PreviewCoverSample("The Federalist", Metadata.newBuilder().setId("pg-1404").setTitle("The Federalist Papers").build(), null),
            PreviewCoverSample("A Tale", Metadata.newBuilder().setId("pg-98").setTitle("A Tale of Two Cities").build(), null),
            PreviewCoverSample("1984", Metadata.newBuilder().setId("pg-1984").setTitle("1984").build(), null),
            PreviewCoverSample("Émile", Metadata.newBuilder().setId("pg-5427").setTitle("Émile").build(), null),
        )
    }
    MorsebookTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Procedural · Thumbnail 32×48", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CoverSampleRow(proceduralSamples, CoverArtSize.Thumbnail)
                Text("Procedural · Compact 48×72", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CoverSampleRow(proceduralSamples, CoverArtSize.Compact)
                Text("Procedural · Hero 160×240", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                CoverSampleRow(proceduralSamples.take(2), CoverArtSize.Hero)
            }
        }
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun FindBooksEmpty() {
    MorsebookTheme {
        FindBooksScreen(
            query = "",
            results = emptyList(),
            searching = false,
            error = null,
            installedById = emptyMap(),
            onQueryChange = {},
            onRetry = {},
            onSelect = {},
            onBack = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun FindBooksResults() {
    val thumbBytes = remember {
        ByteString.newOutput().apply {
            warmCoverArt().compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, this)
        }.toByteString()
    }
    val withCover = CatalogBook(
        Metadata.newBuilder()
            .setId("se-pride")
            .setTitle("Pride and Prejudice")
            .addAuthors("Jane Austen")
            .addSubjects("England -- Fiction")
            .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS).setExternalId("jane-austen/pride-and-prejudice"))
            .setCoverArt(CoverArt.newBuilder().setThumbnailWebp(thumbBytes))
            .build(),
    )
    val installedMatch = CatalogBook(
        Metadata.newBuilder()
            .setId("call")
            .setTitle("The Call of the Wild")
            .addAuthors("Jack London")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("215"))
            .build(),
    )
    val proceduralOnly = CatalogBook(
        Metadata.newBuilder()
            .setId("pg-1404")
            .setTitle("The Federalist Papers")
            .addAuthors("Alexander Hamilton")
            .addAuthors("James Madison")
            .addAuthors("John Jay")
            .setSource(Source.newBuilder().setType(SourceType.PROJECT_GUTENBERG).setExternalId("1404"))
            .build(),
    )
    MorsebookTheme {
        FindBooksScreen(
            query = "classic",
            results = listOf(withCover, installedMatch, proceduralOnly),
            searching = false,
            error = null,
            installedById = mapOf(books.first().id to books.first()),
            onQueryChange = {},
            onRetry = {},
            onSelect = {},
            onBack = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
        )
    }
}

private fun previewCatalogEntry() = CatalogBook(
    Metadata.newBuilder()
        .setId("se-pride")
        .setTitle("Pride and Prejudice")
        .setSubtitle("A Novel of Manners")
        .addAuthors("Jane Austen")
        .addSubjects("Courtship -- Fiction")
        .addSubjects("England -- Social life and customs -- 19th century -- Fiction")
        .setSource(Source.newBuilder().setType(SourceType.STANDARD_EBOOKS).setExternalId("jane-austen/pride-and-prejudice"))
        .build(),
)

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookDetailsAdd() {
    MorsebookTheme {
        BookDetailsScreen(
            entry = previewCatalogEntry(),
            installedBook = null,
            isUnavailable = false,
            isPendingDeletion = false,
            adding = false,
            error = null,
            onBack = {},
            onPrimaryAction = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
            coverBitmapOverride = warmCoverArt(),
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookDetailsInstalled() {
    val entry = previewCatalogEntry()
    MorsebookTheme {
        BookDetailsScreen(
            entry = entry,
            installedBook = Book(entry.metadata),
            isUnavailable = false,
            isPendingDeletion = false,
            adding = false,
            error = null,
            onBack = {},
            onPrimaryAction = {},
            bottomBarClearance = MINI_PLAYER_CLEARANCE,
            coverBitmapOverride = coolCoverArt(),
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=400dp,height=840dp,dpi=240", locale = "en-US")
@Composable
fun BookDetailsRepairAdding() {
    MorsebookTheme {
        BookDetailsScreen(
            entry = previewCatalogEntry(),
            installedBook = null,
            isUnavailable = true,
            isPendingDeletion = false,
            adding = true,
            error = null,
            onBack = {},
            onPrimaryAction = {},
            coverBitmapOverride = null,
        )
    }
}

@PreviewTest
@Preview(device = "spec:width=640dp,height=360dp,dpi=240", locale = "en-US")
@Composable
fun BookDetailsCompactHeight() {
    MorsebookTheme {
        BookDetailsScreen(
            entry = previewCatalogEntry(),
            installedBook = null,
            isUnavailable = false,
            isPendingDeletion = false,
            adding = false,
            error = null,
            onBack = {},
            onPrimaryAction = {},
            coverBitmapOverride = warmCoverArt(),
        )
    }
}

private data class PreviewCoverSample(val label: String, val book: Metadata, val bitmap: Bitmap?)

@Composable
private fun CoverSampleRow(samples: List<PreviewCoverSample>, size: CoverArtSize) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        samples.forEach { sample ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BookCoverArt(book = sample.book, bitmap = sample.bitmap, size = size)
                Text(sample.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// Clean, low-entropy flat-band synthetic covers for #104 screenshot baselines.
private fun previewCoverSamples(): List<PreviewCoverSample> {
    fun meta(id: String, type: SourceType, ext: String) = Metadata.newBuilder()
        .setId(id).setTitle(id).setSource(Source.newBuilder().setType(type).setExternalId(ext)).build()
    fun art(top: Int, bottom: Int, accent: Int): Bitmap = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888).also { bmp ->
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = top; canvas.drawRect(0f, 0f, 160f, 144f, paint)
        paint.color = bottom; canvas.drawRect(0f, 144f, 160f, 240f, paint)
        paint.color = accent; canvas.drawRect(56f, 64f, 104f, 112f, paint)
    }
    return listOf(
        PreviewCoverSample("SE Painting", meta("se-1", SourceType.STANDARD_EBOOKS, "a/b"), art(AndroidColor.rgb(24, 42, 68), AndroidColor.rgb(92, 68, 46), AndroidColor.rgb(238, 210, 154))),
        PreviewCoverSample("Near-Black", meta("se-2", SourceType.STANDARD_EBOOKS, "a/c"), art(AndroidColor.rgb(10, 13, 18), AndroidColor.rgb(8, 10, 14), AndroidColor.rgb(20, 26, 36))),
        PreviewCoverSample("PG Jacket", meta("pg-1", SourceType.PROJECT_GUTENBERG, "1342"), art(AndroidColor.rgb(238, 228, 207), AndroidColor.rgb(228, 216, 194), AndroidColor.rgb(138, 56, 48))),
        PreviewCoverSample("Fallback", meta("pg-2", SourceType.PROJECT_GUTENBERG, "1300"), null),
    )
}

@Composable
private fun Screen(playback: PlaybackState) {
    val controls = remember(playback) { previewControls(playback) }
    MorsebookTheme { LibraryBrowser(books, controls) }
}

private fun previewControls(playback: PlaybackState) = object : PlaybackControls {
    override val state = MutableStateFlow(playback)
    override suspend fun preview(chapter: ChapterKey, offset: Int) = passage
    override fun requestPlay(chapter: ChapterKey) = Unit
    override fun pause() = Unit
    override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
    override fun seekBy(chapter: ChapterKey, offset: Duration) = Unit
    override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
    override fun setTextMode(mode: PlaybackTextMode) = Unit
    override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
}
