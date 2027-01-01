package com.github.danieladams456.morsebook.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object MorsebookPalette {
    val Canvas = Color(0xFF0F131A)
    val SurfaceContainerLow = Color(0xFF151B25)
    val SurfaceContainer = Color(0xFF1A222F)
    val SurfaceContainerHigh = Color(0xFF222C3D)
    val SurfaceContainerHighest = Color(0xFF2C384C)
    val OutlineVariant = Color(0xFF263144)
    val Outline = Color(0xFF3C4B64)

    val Primary = Color(0xFFDDA85B)
    val OnPrimary = Color(0xFF221505)
    val PrimaryContainer = Color(0xFF3D2D16)
    val OnPrimaryContainer = Color(0xFFF9DFA8)

    val Secondary = Color(0xFF8CAEE8)
    val OnSecondary = Color(0xFF0F1B30)

    val OnSurface = Color(0xFFECEFF5)
    val OnSurfaceVariant = Color(0xFF9EACC0)
    val MutedText = Color(0xFF76859C)

    val Error = Color(0xFFCC8282)
    val OnError = Color(0xFF261111)
    val ErrorContainer = Color(0xFF2B1B1F)
    val OnErrorContainer = Color(0xFFE8B5B5)

    val Scrim = Color(0xFF080B10)
    val InversePrimary = Color(0xFF9A6B22)
}

@Immutable
internal data class MorsebookExtendedColors(
    val mutedText: Color = MorsebookPalette.MutedText,
    val progressTrack: Color = MorsebookPalette.SurfaceContainerHighest,
)

private val LocalMorsebookColors = staticCompositionLocalOf { MorsebookExtendedColors() }

internal val MorsebookColorScheme = darkColorScheme(
    primary = MorsebookPalette.Primary,
    onPrimary = MorsebookPalette.OnPrimary,
    primaryContainer = MorsebookPalette.PrimaryContainer,
    onPrimaryContainer = MorsebookPalette.OnPrimaryContainer,
    inversePrimary = MorsebookPalette.InversePrimary,
    secondary = MorsebookPalette.Secondary,
    onSecondary = MorsebookPalette.OnSecondary,
    secondaryContainer = MorsebookPalette.SurfaceContainerHighest,
    onSecondaryContainer = MorsebookPalette.OnSurface,
    tertiary = MorsebookPalette.Secondary,
    onTertiary = MorsebookPalette.OnSecondary,
    tertiaryContainer = MorsebookPalette.SurfaceContainer,
    onTertiaryContainer = MorsebookPalette.OnSurface,
    background = MorsebookPalette.Canvas,
    onBackground = MorsebookPalette.OnSurface,
    surface = MorsebookPalette.Canvas,
    onSurface = MorsebookPalette.OnSurface,
    surfaceVariant = MorsebookPalette.SurfaceContainer,
    onSurfaceVariant = MorsebookPalette.OnSurfaceVariant,
    surfaceTint = Color.Transparent,
    inverseSurface = MorsebookPalette.OnSurface,
    inverseOnSurface = MorsebookPalette.Canvas,
    error = MorsebookPalette.Error,
    onError = MorsebookPalette.OnError,
    errorContainer = MorsebookPalette.ErrorContainer,
    onErrorContainer = MorsebookPalette.OnErrorContainer,
    outline = MorsebookPalette.Outline,
    outlineVariant = MorsebookPalette.OutlineVariant,
    scrim = MorsebookPalette.Scrim,
    surfaceBright = MorsebookPalette.SurfaceContainerHighest,
    surfaceDim = MorsebookPalette.Canvas,
    surfaceContainerLowest = MorsebookPalette.Canvas,
    surfaceContainerLow = MorsebookPalette.SurfaceContainerLow,
    surfaceContainer = MorsebookPalette.SurfaceContainer,
    surfaceContainerHigh = MorsebookPalette.SurfaceContainerHigh,
    surfaceContainerHighest = MorsebookPalette.SurfaceContainerHighest,
)

private const val TabularNumerals = "tnum"

// Built-in Android system fonts only (zero bundled font assets):
// - Book Content (Serif): book titles, chapter titles, and reading prose.
// - App Chrome (Sans, tnum): screen titles, authors, metadata, readouts, controls, and status labels.
internal val MorsebookTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.25).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 40.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 36.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.15.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.3.sp,
        fontFeatureSettings = TabularNumerals,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
        fontFeatureSettings = TabularNumerals,
    ),
)

internal val MorsebookShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

internal object MorsebookTheme {
    val colors: MorsebookExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalMorsebookColors.current
}

@Composable
internal fun MorsebookTheme(
    reducedMotion: Boolean = rememberSystemReducedMotion(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = MorsebookColorScheme,
        typography = MorsebookTypography,
        shapes = MorsebookShapes,
    ) {
        CompositionLocalProvider(
            LocalMorsebookColors provides MorsebookExtendedColors(),
            LocalReducedMotion provides reducedMotion,
            // Keep unstyled chrome text in Sans + tnum while bodyLarge remains Serif for reading prose.
            LocalTextStyle provides MorsebookTypography.bodyMedium,
            content = content,
        )
    }
}

internal const val STARTED_MIN_VISUAL_PROGRESS = 0.02f
internal val MORSEBOOK_PILL_MIN_WIDTH = 188.dp
internal val MORSEBOOK_PILL_MAX_WIDTH = 340.dp
internal val MORSEBOOK_PILL_MIN_HEIGHT = 48.dp

/**
 * Shared medium gold pill CTA used across `Book`, `Book Details`, and `Library` empty state.
 * Portrait layouts enforce [MORSEBOOK_PILL_MIN_WIDTH] for a cohesive silhouette; compact layouts
 * hug content while keeping the 48dp touch height.
 */
@Composable
internal fun MorsebookPrimaryPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (compact) {
        Modifier.heightIn(min = MORSEBOOK_PILL_MIN_HEIGHT)
    } else {
        Modifier
            .widthIn(min = MORSEBOOK_PILL_MIN_WIDTH, max = MORSEBOOK_PILL_MAX_WIDTH)
            .heightIn(min = MORSEBOOK_PILL_MIN_HEIGHT)
    }
    val padding = if (compact) {
        PaddingValues(horizontal = 20.dp, vertical = 10.dp)
    } else {
        PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    }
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
        contentPadding = padding,
        modifier = modifier.then(sizeModifier),
        content = content,
    )
}

/**
 * Calm secondary outlined pill sharing the exact geometry of [MorsebookPrimaryPillButton] for
 * non-primary / destructive hero actions (such as `Reset progress` on a completed book).
 */
@Composable
internal fun MorsebookSecondaryPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val sizeModifier = if (compact) {
        Modifier.heightIn(min = MORSEBOOK_PILL_MIN_HEIGHT)
    } else {
        Modifier
            .widthIn(min = MORSEBOOK_PILL_MIN_WIDTH, max = MORSEBOOK_PILL_MAX_WIDTH)
            .heightIn(min = MORSEBOOK_PILL_MIN_HEIGHT)
    }
    val padding = if (compact) {
        PaddingValues(horizontal = 20.dp, vertical = 10.dp)
    } else {
        PaddingValues(horizontal = 24.dp, vertical = 12.dp)
    }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        contentPadding = padding,
        modifier = modifier.then(sizeModifier),
        content = content,
    )
}

/**
 * Uniform `#DDA85B` on `#2C384C` rounded progress bar that supports a visual-only [minVisualFill]
 * floor for started, unfinished items while preserving the exact uninflated [progress] value in
 * accessibility semantics (`ProgressBarRangeInfo`).
 */
@Composable
internal fun MorsebookLinearProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    minVisualFill: Float = 0f,
) {
    val clamped = progress.coerceIn(0f, 1f)
    val visualFraction = if (minVisualFill > 0f) clamped.coerceAtLeast(minVisualFill) else clamped
    val trackColor = MorsebookTheme.colors.progressTrack
    val fillColor = MaterialTheme.colorScheme.primary
    Canvas(
        modifier = modifier
            .height(4.dp)
            .progressSemantics(clamped),
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = radius,
        )
        val fillWidth = (size.width * visualFraction).coerceIn(0f, size.width)
        if (fillWidth > 0f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset.Zero,
                size = Size(maxOf(fillWidth, size.height).coerceAtMost(size.width), size.height),
                cornerRadius = radius,
            )
        }
    }
}

@Composable
internal fun MorsebookProgressIndicator(
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    LinearProgressIndicator(
        progress = progress,
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MorsebookTheme.colors.progressTrack,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
internal fun MorsebookProgressIndicator(modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MorsebookTheme.colors.progressTrack,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
    )
}
