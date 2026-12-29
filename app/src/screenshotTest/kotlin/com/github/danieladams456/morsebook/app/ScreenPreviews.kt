package com.github.danieladams456.morsebook.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import com.github.danieladams456.morsebook.app.data.Book
import morsebook.v1.Chapter
import morsebook.v1.Book as Metadata
import com.github.danieladams456.morsebook.app.playback.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration

@Preview(widthDp = 400, heightDp = 400, locale = "en-US")
@Preview(widthDp = 400, heightDp = 500, locale = "en-US")
@Preview(widthDp = 400, heightDp = 1000, locale = "en-US")
@Preview(widthDp = 610, heightDp = 400, locale = "en-US")
@Preview(widthDp = 610, heightDp = 500, locale = "en-US")
@Preview(widthDp = 610, heightDp = 1000, locale = "en-US")
@Preview(widthDp = 900, heightDp = 400, locale = "en-US")
@Preview(widthDp = 900, heightDp = 500, locale = "en-US")
@Preview(widthDp = 900, heightDp = 1000, locale = "en-US")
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
    Screen(history)
}

@PreviewTest
@ScreenSizes
@Composable
fun Book() {
    // A selected book whose previous chapter no longer exists opens its chapter list.
    Screen(history.copy(selected = ChapterKey("call", "removed")))
}

@PreviewTest
@ScreenSizes
@Composable
fun NowPlaying() {
    Screen(history.copy(selected = second, phase = Phase.Playing))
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

@OptIn(ExperimentalLayoutApi::class)
@PreviewTest
@Preview(widthDp = 400, heightDp = 500, locale = "en-US")
@Composable
fun DesignSystem() {
    MorsebookTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Screen Title", style = MaterialTheme.typography.headlineMedium)
                Text("The Call of the Wild", style = MaterialTheme.typography.headlineLarge)
                Text("Jack London · 42% · 20 WPM · 500 Hz", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Muted chapter count · Book 27%", style = MaterialTheme.typography.bodySmall, color = MorsebookTheme.colors.mutedText)
                Text("Unable to load", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                MorsebookProgressIndicator(progress = { 0.42f }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerLow,
                        MaterialTheme.colorScheme.surfaceContainer,
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.secondary,
                        MaterialTheme.colorScheme.error,
                    ).forEach { swatch ->
                        Box(Modifier.size(32.dp).background(swatch, MaterialTheme.shapes.extraSmall))
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    listOf(
                        MorsebookIcons.Back to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.Add to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.Minus to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.MoreVert to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.Search to MaterialTheme.colorScheme.secondary,
                        MorsebookIcons.Check to MaterialTheme.colorScheme.secondary,
                        MorsebookIcons.Play to MaterialTheme.colorScheme.primary,
                        MorsebookIcons.Pause to MaterialTheme.colorScheme.primary,
                        MorsebookIcons.Replay15 to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.PlaybackSettings to MaterialTheme.colorScheme.onSurface,
                        MorsebookIcons.ActivePlayback to MaterialTheme.colorScheme.primary,
                        MorsebookIcons.Error to MaterialTheme.colorScheme.error,
                    ).forEach { (icon, tint) ->
                        Icon(icon, contentDescription = icon.name, tint = tint, modifier = Modifier.size(28.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Screen(playback: PlaybackState) {
    val controls = remember(playback) {
        object : PlaybackControls {
            override val state = MutableStateFlow(playback)
            override suspend fun preview(chapter: ChapterKey, offset: Int) = passage
            override fun select(chapter: ChapterKey) = Unit
            override fun requestPlay(chapter: ChapterKey) = Unit
            override fun pause() = Unit
            override fun next(source: ChapterKey) = Unit
            override fun seek(chapter: ChapterKey, sourceOffset: Int) = 0L
            override fun seekBy(offset: Duration) = Unit
            override fun restart() = Unit
            override fun adjustSettings(wpmDelta: Int, toneDelta: Int) = Unit
            override fun setTextMode(mode: PlaybackTextMode) = Unit
            override fun setRead(chapter: ChapterKey, read: Boolean) = Unit
        }
    }
    MorsebookTheme { LibraryBrowser(books, controls) }
}
