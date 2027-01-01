package com.github.danieladams456.morsebook.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import android.util.TypedValue
import androidx.activity.compose.setContent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.github.danieladams456.morsebook.app.FIND_BOOKS_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.MainActivity
import com.github.danieladams456.morsebook.app.NOW_PLAYING_SCREEN_TEST_TAG
import com.github.danieladams456.morsebook.app.R
import com.github.danieladams456.morsebook.app.TestApplication
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApplication::class)
class DesignSystemTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun darkPaletteMatchesDesignTokens() {
        val scheme = MorsebookColorScheme
        assertEquals(Color(0xFF0F131A), scheme.background)
        assertEquals(Color(0xFF0F131A), scheme.surface)
        assertEquals(Color(0xFF151B25), scheme.surfaceContainerLow)
        assertEquals(Color(0xFF1A222F), scheme.surfaceContainer)
        assertEquals(Color(0xFF222C3D), scheme.surfaceContainerHigh)
        assertEquals(Color(0xFF2C384C), scheme.surfaceContainerHighest)
        assertEquals(Color(0xFF263144), scheme.outlineVariant)
        assertEquals(Color(0xFFDDA85B), scheme.primary)
        assertEquals(Color(0xFF221505), scheme.onPrimary)
        assertEquals(Color(0xFF3D2D16), scheme.primaryContainer)
        assertEquals(Color(0xFFF9DFA8), scheme.onPrimaryContainer)
        assertEquals(Color(0xFF8CAEE8), scheme.secondary)
        assertEquals(Color(0xFFECEFF5), scheme.onSurface)
        assertEquals(Color(0xFF9EACC0), scheme.onSurfaceVariant)
        assertEquals(Color(0xFFCC8282), scheme.error)
        assertEquals(Color.Transparent, scheme.surfaceTint)
        assertEquals(Color(0xFF76859C), MorsebookExtendedColors().mutedText)
    }

    @Test fun textTokensMeetMinimumContrastOnCanvasAndQuietCards() {
        fun contrastRatio(foreground: Color, background: Color): Double {
            val l1 = maxOf(foreground.luminance().toDouble(), background.luminance().toDouble())
            val l2 = minOf(foreground.luminance().toDouble(), background.luminance().toDouble())
            return (l1 + 0.05) / (l2 + 0.05)
        }

        val surfaces = listOf(MorsebookPalette.Canvas, MorsebookPalette.SurfaceContainerLow)
        val textColors = listOf(
            "onSurface" to MorsebookPalette.OnSurface,
            "onSurfaceVariant" to MorsebookPalette.OnSurfaceVariant,
            "mutedText" to MorsebookPalette.MutedText,
            "error" to MorsebookPalette.Error,
        )
        for (surface in surfaces) {
            for ((name, fg) in textColors) {
                val ratio = contrastRatio(fg, surface)
                assertTrue(ratio >= 4.5, "Expected $name contrast >= 4.5:1 on $surface, got $ratio")
            }
        }
    }

    @Test fun typographySplitsBookContentSerifAndAppChromeSansWithTabularNumerals() {
        val serifStyles = listOf(
            MorsebookTypography.displayLarge,
            MorsebookTypography.displayMedium,
            MorsebookTypography.displaySmall,
            MorsebookTypography.headlineLarge,
            MorsebookTypography.titleLarge,
            MorsebookTypography.titleMedium,
            MorsebookTypography.bodyLarge,
        )
        serifStyles.forEach { style ->
            assertEquals(FontFamily.Serif, style.fontFamily)
        }

        val sansStyles = listOf(
            MorsebookTypography.headlineMedium,
            MorsebookTypography.headlineSmall,
            MorsebookTypography.titleSmall,
            MorsebookTypography.bodyMedium,
            MorsebookTypography.bodySmall,
            MorsebookTypography.labelLarge,
            MorsebookTypography.labelMedium,
            MorsebookTypography.labelSmall,
        )
        sansStyles.forEach { style ->
            assertEquals(FontFamily.SansSerif, style.fontFamily)
            assertEquals("tnum", style.fontFeatureSettings)
        }
    }

    @Test fun allCustomIconsUse24DpViewportAndNonEmptyVectors() {
        val icons = listOf(
            MorsebookIcons.Back,
            MorsebookIcons.ArrowDown,
            MorsebookIcons.ChevronDown,
            MorsebookIcons.Add,
            MorsebookIcons.Close,
            MorsebookIcons.Minus,
            MorsebookIcons.MoreVert,
            MorsebookIcons.Search,
            MorsebookIcons.Check,
            MorsebookIcons.Play,
            MorsebookIcons.Pause,
            MorsebookIcons.Replay15,
            MorsebookIcons.PlaybackSettings,
            MorsebookIcons.ActivePlayback,
            MorsebookIcons.Error,
        )
        icons.forEach { icon ->
            assertEquals(24.dp, icon.defaultWidth, icon.name)
            assertEquals(24.dp, icon.defaultHeight, icon.name)
            assertEquals(24f, icon.viewportWidth, icon.name)
            assertEquals(24f, icon.viewportHeight, icon.name)
            assertTrue(icon.root.size > 0, "Expected vector paths for ${icon.name}")
        }
        assertTrue(MorsebookIcons.Back.autoMirror)
    }

    @Test fun launchThemeUsesDarkCanvasBackgroundAndDarkSystemBars() {
        val app = RuntimeEnvironment.getApplication()
        val theme = app.resources.newTheme().apply { applyStyle(R.style.Theme_Morsebook, true) }
        val expectedCanvas = MorsebookPalette.Canvas.toArgb()

        val windowBg = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.windowBackground, windowBg, true))
        val bgColor = if (windowBg.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
            windowBg.data
        } else {
            (app.getDrawable(windowBg.resourceId) as ColorDrawable).color
        }
        assertEquals(expectedCanvas, bgColor)

        val lightStatus = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.windowLightStatusBar, lightStatus, true))
        assertEquals(0, lightStatus.data)

        val lightNav = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.windowLightNavigationBar, lightNav, true))
        assertEquals(0, lightNav.data)

        val splashBg = TypedValue()
        assertTrue(theme.resolveAttribute(android.R.attr.windowSplashScreenBackground, splashBg, true))
        assertEquals(expectedCanvas, splashBg.data)
    }

    @Test fun mainActivityAppliesDarkThemeEdgeToEdgeBarsAndIconControls() {
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Library").fetchSemanticsNodes().isNotEmpty() }

        ui.runOnIdle {
            val window = ui.activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertFalse(controller.isAppearanceLightStatusBars)
            assertFalse(controller.isAppearanceLightNavigationBars)
        }

        ui.onNodeWithContentDescription("Find Books").assertIsDisplayed().performClick()
        ui.onNodeWithTag(FIND_BOOKS_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithText("Find Books").assertDoesNotExist()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()

        ui.onNodeWithText("The Call of the Wild").performClick()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed()
        ui.onNodeWithText("Chapter I. Into the Primitive").performClick()
        ui.onNodeWithTag(NOW_PLAYING_SCREEN_TEST_TAG).assertIsDisplayed()
        ui.onNodeWithContentDescription("Back 15 seconds").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
        ui.onNodeWithContentDescription("Playback settings").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Decrease CW speed").assertIsDisplayed()
        ui.onNodeWithContentDescription("Increase CW speed").assertIsDisplayed()
        ui.onNodeWithContentDescription("Decrease Sidetone").assertIsDisplayed()
        ui.onNodeWithContentDescription("Increase Sidetone").assertIsDisplayed()
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Library").assertIsDisplayed()
    }

    @Test fun themeProvidesExtendedColorsAndSansDefaultTextStyle() {
        var resolvedCanvas: Color? = null
        var resolvedMuted: Color? = null
        var resolvedProseFamily: FontFamily? = null
        var resolvedDefaultStyleFamily: FontFamily? = null
        var resolvedDefaultStyleFeatures: String? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MorsebookTheme {
                    resolvedCanvas = MaterialTheme.colorScheme.background
                    resolvedMuted = MorsebookTheme.colors.mutedText
                    resolvedProseFamily = MaterialTheme.typography.bodyLarge.fontFamily
                    resolvedDefaultStyleFamily = LocalTextStyle.current.fontFamily
                    resolvedDefaultStyleFeatures = LocalTextStyle.current.fontFeatureSettings
                }
            }
        }
        ui.waitForIdle()

        assertEquals(MorsebookPalette.Canvas, resolvedCanvas)
        assertEquals(MorsebookPalette.MutedText, resolvedMuted)
        assertEquals(FontFamily.Serif, resolvedProseFamily)
        assertEquals(FontFamily.SansSerif, resolvedDefaultStyleFamily)
        assertEquals("tnum", resolvedDefaultStyleFeatures)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun launcherIconUsesVectorAdaptiveLayersWithin66DpSafeCircle() {
        val app = RuntimeEnvironment.getApplication()
        val drawable = app.getDrawable(R.mipmap.ic_launcher)
        assertTrue(drawable is AdaptiveIconDrawable, "Expected AdaptiveIconDrawable, got $drawable")

        val background = drawable.background
        val foreground = drawable.foreground
        val monochrome = drawable.monochrome
        assertTrue(background is VectorDrawable, "Expected VectorDrawable background, got $background")
        assertTrue(foreground is VectorDrawable, "Expected VectorDrawable foreground, got $foreground")
        assertTrue(monochrome is VectorDrawable, "Expected VectorDrawable monochrome, got $monochrome")

        val expectedPx = (108f * app.resources.displayMetrics.density).roundToInt()
        listOf(background, foreground, monochrome).forEach { layer ->
            assertEquals(expectedPx, layer.intrinsicWidth)
            assertEquals(expectedPx, layer.intrinsicHeight)
        }

        fun render(layer: Drawable): Bitmap = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888).also { bitmap ->
            layer.setBounds(0, 0, 108, 108)
            layer.draw(Canvas(bitmap))
        }

        val bgBitmap = render(background)
        val fgBitmap = render(foreground)
        val monoBitmap = render(monochrome)
        val fullBitmap = render(drawable)

        assertEquals(108, bgBitmap.width)
        assertEquals(108, bgBitmap.height)
        assertEquals(255, AndroidColor.alpha(fullBitmap.getPixel(54, 54)))
        assertEquals(255, AndroidColor.alpha(bgBitmap.getPixel(0, 0)))
        assertEquals(255, AndroidColor.alpha(bgBitmap.getPixel(54, 45)))
        assertTrue(
            AndroidColor.blue(bgBitmap.getPixel(54, 45)) > AndroidColor.blue(bgBitmap.getPixel(0, 0)),
            "Expected radial background highlight near center",
        )

        for (y in 0 until 108) {
            for (x in 0 until 108) {
                if (hypot(x + 0.5 - 54.0, y + 0.5 - 54.0) > 33.0) {
                    assertEquals(0, AndroidColor.alpha(fgBitmap.getPixel(x, y)), "Foreground exceeded 66dp safe circle at ($x, $y)")
                    assertEquals(0, AndroidColor.alpha(monoBitmap.getPixel(x, y)), "Monochrome exceeded 66dp safe circle at ($x, $y)")
                }
            }
        }

        // Foreground renders opaque warm vellum pages, dark navy Morse ink, and burnished antique gilt cover.
        val vellumPixel = fgBitmap.getPixel(33, 45)
        val morseLeftPixel = fgBitmap.getPixel(36, 41)
        val morseRightPixel = fgBitmap.getPixel(67, 51)
        val giltCoverPixel = fgBitmap.getPixel(54, 73)
        assertEquals(255, AndroidColor.alpha(vellumPixel))
        assertTrue(AndroidColor.red(vellumPixel) > 220 && AndroidColor.green(vellumPixel) > 210)
        assertTrue(AndroidColor.red(morseLeftPixel) < 40 && AndroidColor.blue(morseLeftPixel) < 55)
        assertTrue(AndroidColor.red(morseRightPixel) < 40 && AndroidColor.blue(morseRightPixel) < 55)
        assertTrue(AndroidColor.red(giltCoverPixel) > AndroidColor.blue(giltCoverPixel) + 80)

        // Monochrome punches out Morse elements cleanly via evenOdd fill.
        assertEquals(255, AndroidColor.alpha(monoBitmap.getPixel(31, 45)))
        assertEquals(0, AndroidColor.alpha(monoBitmap.getPixel(35, 41)))
        assertEquals(0, AndroidColor.alpha(monoBitmap.getPixel(68, 51)))
    }
}
