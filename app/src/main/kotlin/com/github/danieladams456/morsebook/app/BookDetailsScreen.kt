package com.github.danieladams456.morsebook.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.danieladams456.morsebook.app.data.Book
import com.github.danieladams456.morsebook.app.ui.BookCoverArt
import com.github.danieladams456.morsebook.app.ui.CoverArtSize
import com.github.danieladams456.morsebook.app.ui.CoverBackdrop
import com.github.danieladams456.morsebook.app.ui.MorsebookIcons
import com.github.danieladams456.morsebook.app.ui.MorsebookProgressIndicator
import com.github.danieladams456.morsebook.app.ui.MorsebookTheme
import com.github.danieladams456.morsebook.app.ui.rememberCoverArtBitmap
import com.github.danieladams456.morsebook.app.ui.rememberCoverTint
import com.github.danieladams456.morsebook.catalog.CatalogSelection

internal const val BOOK_DETAILS_COVER_TEST_TAG = "book-details-cover"
internal const val BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG = "book-details-portrait-header"
internal const val BOOK_DETAILS_COMPACT_HEADER_TEST_TAG = "book-details-compact-header"
internal const val BOOK_DETAILS_CTA_TEST_TAG = "book-details-cta"
internal const val BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG = "book-details-subjects-divider"
internal val BOOK_DETAILS_COMPACT_COVER_SIZE = CoverArtSize(width = 96.dp, cornerRadius = 8.dp, shadowElevation = 8.dp)
internal val BOOK_DETAILS_COMPACT_HEIGHT_THRESHOLD = 460.dp

@Composable
internal fun BookDetailsScreen(
    entry: CatalogSelection,
    installedBook: Book?,
    isUnavailable: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    error: String?,
    onBack: () -> Unit,
    onPrimaryAction: () -> Unit,
    coverReloadKey: Any = Unit,
    bottomBarClearance: Dp = 0.dp,
    coverBitmapOverride: Bitmap? = null,
) {
    val coverBitmap = coverBitmapOverride ?: rememberCoverArtBitmap(
        book = entry.metadata,
        coverFile = installedBook?.coverFile,
        installed = installedBook,
        size = CoverArtSize.Hero,
        reloadKey = coverReloadKey,
    )
    val backdropTint = rememberCoverTint(entry.metadata, coverBitmap)
    val installed = installedBook != null
    val ctaLabel = when {
        adding && isUnavailable -> "Repairing…"
        adding -> "Adding…"
        isUnavailable -> "Repair book"
        installed -> "Open in Library"
        else -> "Add to Library"
    }

    CoverBackdrop(
        tint = backdropTint,
        modifier = Modifier.fillMaxSize(),
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CatalogTopBar(
                    title = "Book Details",
                    backEnabled = !adding,
                    onBack = onBack,
                )
            },
        ) { insets ->
            BoxWithConstraints(
                modifier = Modifier
                    .padding(insets)
                    .fillMaxSize(),
            ) {
                val compactHeight = maxHeight < BOOK_DETAILS_COMPACT_HEIGHT_THRESHOLD
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(top = 8.dp, bottom = 16.dp + bottomBarClearance),
                ) {
                    if (compactHeight) {
                        BookDetailsCompactHeader(
                            entry = entry,
                            coverBitmap = coverBitmap,
                            installed = installed,
                            isPendingDeletion = isPendingDeletion,
                            adding = adding,
                            ctaLabel = ctaLabel,
                            onPrimaryAction = onPrimaryAction,
                        )
                    } else {
                        BookDetailsPortraitHeader(
                            entry = entry,
                            coverBitmap = coverBitmap,
                            installed = installed,
                            isPendingDeletion = isPendingDeletion,
                            adding = adding,
                            ctaLabel = ctaLabel,
                            onPrimaryAction = onPrimaryAction,
                        )
                    }

                    if (adding) {
                        Spacer(Modifier.height(14.dp))
                        MorsebookProgressIndicator(Modifier.fillMaxWidth())
                    }

                    if (error != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = if (compactHeight) TextAlign.Start else TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (entry.subjects.isNotBlank()) {
                        Spacer(Modifier.height(22.dp))
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.testTag(BOOK_DETAILS_SUBJECTS_DIVIDER_TEST_TAG),
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "SUBJECTS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.2.sp,
                            ),
                            color = MorsebookTheme.colors.mutedText,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = entry.subjects,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookDetailsPortraitHeader(
    entry: CatalogSelection,
    coverBitmap: Bitmap?,
    installed: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    ctaLabel: String,
    onPrimaryAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(BOOK_DETAILS_PORTRAIT_HEADER_TEST_TAG),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BookCoverArt(
            book = entry.metadata,
            bitmap = coverBitmap,
            size = CoverArtSize.Hero,
            modifier = Modifier.testTag(BOOK_DETAILS_COVER_TEST_TAG),
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (entry.subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.subtitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.authors.ifBlank { "Unknown author" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (installed) {
            Spacer(Modifier.height(8.dp))
            InstalledEditionCue()
        }
        Spacer(Modifier.height(20.dp))
        if (isPendingDeletion) {
            Text(
                text = "Deletion pending. Will retry at startup.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        } else {
            BookDetailsPrimaryCta(
                label = ctaLabel,
                enabled = !adding,
                onClick = onPrimaryAction,
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun BookDetailsCompactHeader(
    entry: CatalogSelection,
    coverBitmap: Bitmap?,
    installed: Boolean,
    isPendingDeletion: Boolean,
    adding: Boolean,
    ctaLabel: String,
    onPrimaryAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(BOOK_DETAILS_COMPACT_HEADER_TEST_TAG),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BookCoverArt(
            book = entry.metadata,
            bitmap = coverBitmap,
            size = BOOK_DETAILS_COMPACT_COVER_SIZE,
            modifier = Modifier.testTag(BOOK_DETAILS_COVER_TEST_TAG),
        )
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            if (entry.subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.authors.ifBlank { "Unknown author" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (installed) {
                Spacer(Modifier.height(6.dp))
                InstalledEditionCue()
            }
            Spacer(Modifier.height(12.dp))
            if (isPendingDeletion) {
                Text(
                    text = "Deletion pending. Will retry at startup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                BookDetailsPrimaryCta(
                    label = ctaLabel,
                    enabled = !adding,
                    onClick = onPrimaryAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun InstalledEditionCue() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = MorsebookIcons.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = "This edition is in your Library.",
            style = MaterialTheme.typography.bodySmall,
            color = MorsebookTheme.colors.mutedText,
        )
    }
}

@Composable
private fun BookDetailsPrimaryCta(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
            disabledContentColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.75f),
        ),
        modifier = modifier.testTag(BOOK_DETAILS_CTA_TEST_TAG),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}
