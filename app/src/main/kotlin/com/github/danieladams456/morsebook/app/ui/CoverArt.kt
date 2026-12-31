package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.danieladams456.morsebook.app.data.Book
import java.io.File
import morsebook.v1.Book as Metadata

internal const val COVER_THUMBNAIL_TEST_TAG = "cover-thumbnail"
internal const val COVER_FALLBACK_TEST_TAG = "cover-fallback"

/** Whisper-thin 1px translucent edge highlight (`rgba(255, 255, 255, 0.09)`). */
internal val CoverEdgeHighlightColor = Color(0x17FFFFFF)
internal val CoverShadowColor = Color(0xCC000000)

internal typealias CoverFallbackSlot = @Composable (book: Metadata, size: CoverArtSize, modifier: Modifier) -> Unit

internal val LocalCoverBitmaps = staticCompositionLocalOf<CoverBitmapCache?> { null }
internal val LocalCoverFileResolver = staticCompositionLocalOf<CoverFileResolver?> { null }
internal val LocalCoverFallback = staticCompositionLocalOf<CoverFallbackSlot> {
    { book, size, modifier -> ProceduralCoverArt(book, size, modifier) }
}

@Immutable
internal data class CoverArtSize(
    val width: Dp,
    val cornerRadius: Dp = (width * 0.08f).coerceIn(4.dp, 12.dp),
    val shadowElevation: Dp = (width * 0.075f).coerceIn(2.dp, 12.dp),
) {
    init {
        require(width > 0.dp) { "Cover width must be positive" }
        require(cornerRadius >= 0.dp) { "Cover cornerRadius must be non-negative" }
        require(shadowElevation >= 0.dp) { "Cover shadowElevation must be non-negative" }
    }

    val height: Dp get() = width * 1.5f

    companion object {
        val Mini = CoverArtSize(width = 24.dp, cornerRadius = 4.dp, shadowElevation = 2.dp)
        val Thumbnail = CoverArtSize(width = 32.dp, cornerRadius = 4.dp, shadowElevation = 3.dp)
        val Compact = CoverArtSize(width = 48.dp, cornerRadius = 6.dp, shadowElevation = 4.dp)
        val Hero = CoverArtSize(width = 160.dp, cornerRadius = 10.dp, shadowElevation = 12.dp)
    }
}

@Composable
internal fun DefaultCoverFallback(modifier: Modifier = Modifier) {
    Box(
        modifier.background(
            Brush.verticalGradient(listOf(MorsebookPalette.SurfaceContainerHigh, MorsebookPalette.SurfaceContainer)),
        ),
    )
}

/** Cache-backed 2:3 cover component for an installed [Book]. */
@Composable
internal fun BookCoverArt(
    book: Book,
    modifier: Modifier = Modifier,
    size: CoverArtSize = CoverArtSize.Thumbnail,
    contentDescription: String? = null,
    fallback: CoverFallbackSlot? = null,
) = BookCoverArt(
    book = book.metadata,
    bitmap = rememberCoverArtBitmap(book.metadata, book.coverFile, book, size),
    modifier = modifier,
    size = size,
    contentDescription = contentDescription,
    fallback = fallback,
)

/** Cache-backed 2:3 cover component resolving installed, Layer 1 cached, and embedded artwork off-thread. */
@Composable
internal fun BookCoverArt(
    book: Metadata,
    modifier: Modifier = Modifier,
    coverFile: File? = null,
    installed: Book? = null,
    size: CoverArtSize = CoverArtSize.Thumbnail,
    contentDescription: String? = null,
    fallback: CoverFallbackSlot? = null,
) = BookCoverArt(
    book = book,
    bitmap = rememberCoverArtBitmap(book, coverFile, installed, size),
    modifier = modifier,
    size = size,
    contentDescription = contentDescription,
    fallback = fallback,
)

/**
 * Pure stateless 2:3 cover renderer: clean full-bleed real art (no overlay/sheen), subtle drop
 * shadow, 1px translucent edge highlight, and pluggable fallback slot when [bitmap] is `null`.
 */
@Composable
internal fun BookCoverArt(
    book: Metadata,
    bitmap: Bitmap?,
    modifier: Modifier = Modifier,
    size: CoverArtSize = CoverArtSize.Thumbnail,
    contentDescription: String? = null,
    fallback: CoverFallbackSlot? = null,
) {
    val displayBitmap = bitmap?.takeUnless { it.isRecycled || it.width <= 0 || it.height <= 0 }
    val shape = RoundedCornerShape(size.cornerRadius)
    Box(
        modifier = modifier
            .size(size.width, size.height)
            .shadow(size.shadowElevation, shape, clip = true, CoverShadowColor, CoverShadowColor)
            .drawWithContent {
                drawContent()
                val stroke = 1f
                val inset = stroke / 2f
                val w = this.size.width - stroke
                val h = this.size.height - stroke
                if (w > 0f && h > 0f) {
                    val corner = (size.cornerRadius.toPx() - inset).coerceAtLeast(0f)
                    drawRoundRect(
                        color = CoverEdgeHighlightColor,
                        topLeft = Offset(inset, inset),
                        size = Size(w, h),
                        cornerRadius = CornerRadius(corner, corner),
                        style = Stroke(width = stroke),
                    )
                }
            },
    ) {
        if (displayBitmap != null) {
            val imageBitmap = remember(displayBitmap) { displayBitmap.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize().testTag(COVER_THUMBNAIL_TEST_TAG),
            )
        } else {
            val fallbackSlot = fallback ?: LocalCoverFallback.current
            Box(Modifier.fillMaxSize().testTag(COVER_FALLBACK_TEST_TAG)) {
                fallbackSlot(book, size, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
internal fun rememberCoverArtBitmap(
    book: Metadata,
    coverFile: File? = null,
    installed: Book? = null,
    size: CoverArtSize = CoverArtSize.Thumbnail,
    reloadKey: Any = Unit,
): Bitmap? {
    val cache = LocalCoverBitmaps.current ?: remember { CoverBitmapCache() }
    val resolver = LocalCoverFileResolver.current
    val density = LocalDensity.current
    val targetW = with(density) { size.width.roundToPx() }.coerceAtLeast(1)
    val targetH = with(density) { size.height.roundToPx() }.coerceAtLeast(1)
    val effectiveFile = coverFile ?: installed?.coverFile
    val path = effectiveFile?.absolutePath
    val thumb = book.coverArt.thumbnailWebp

    var bitmap by remember(cache, book.id, path, thumb, targetW, targetH) {
        mutableStateOf(cache.peekBook(book, effectiveFile, targetW, targetH))
    }
    LaunchedEffect(cache, resolver, book.id, book.source, path, thumb, targetW, targetH, reloadKey) {
        bitmap = if (effectiveFile == null && resolver == null && thumb.isEmpty) {
            null
        } else {
            cache.loadCoverBitmap(book, installed, effectiveFile, targetW, targetH, resolver)
        }
    }
    return bitmap?.takeUnless { it.isRecycled || it.width <= 0 || it.height <= 0 }
}
