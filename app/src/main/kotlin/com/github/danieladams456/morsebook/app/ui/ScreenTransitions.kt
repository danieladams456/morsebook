package com.github.danieladams456.morsebook.app.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import kotlin.math.roundToInt

internal const val SCREEN_PUSH_DURATION_MS = 260
internal const val SCREEN_POP_DURATION_MS = 220
internal const val SCREEN_PUSH_EXIT_FADE_MS = 180
internal const val SCREEN_POP_EXIT_FADE_MS = 160
internal const val SCREEN_CROSSFADE_ENTER_MS = 240
internal const val SCREEN_CROSSFADE_EXIT_MS = 200
internal const val MINI_PLAYER_ENTER_DURATION_MS = 220
internal const val MINI_PLAYER_ENTER_FADE_DELAY_MS = 40
internal const val MINI_PLAYER_EXIT_DURATION_MS = 180
internal const val MINI_PLAYER_EXIT_FADE_MS = 150
internal const val SHARED_AXIS_OFFSET_FRACTION = 0.15f

internal fun instantScreenTransform(): ContentTransform =
    EnterTransition.None togetherWith ExitTransition.None

/**
 * Shared-axis horizontal push transition (~15% offset + crossfade, 260ms, FastOutSlowInEasing)
 * shared across hierarchical `NavDisplay` pushes (`Library → Book → Now Playing`,
 * `Library → Find Books`) and `Find Books → Book Details` inside `CatalogBrowser`.
 * Snaps instantaneously when [reducedMotion] is enabled.
 */
internal fun hierarchicalPushTransform(
    rtl: Boolean = false,
    reducedMotion: Boolean = false,
): ContentTransform {
    if (reducedMotion) return instantScreenTransform()
    val sign = if (rtl) -1 else 1
    return ContentTransform(
        targetContentEnter = slideInHorizontally(
            initialOffsetX = { (it * SHARED_AXIS_OFFSET_FRACTION * sign).roundToInt() },
            animationSpec = tween(durationMillis = SCREEN_PUSH_DURATION_MS, easing = FastOutSlowInEasing),
        ) + fadeIn(
            animationSpec = tween(durationMillis = SCREEN_PUSH_DURATION_MS, easing = FastOutSlowInEasing),
        ),
        initialContentExit = slideOutHorizontally(
            targetOffsetX = { -(it * SHARED_AXIS_OFFSET_FRACTION * sign).roundToInt() },
            animationSpec = tween(durationMillis = SCREEN_PUSH_DURATION_MS, easing = FastOutSlowInEasing),
        ) + fadeOut(
            animationSpec = tween(durationMillis = SCREEN_PUSH_EXIT_FADE_MS, easing = FastOutSlowInEasing),
        ),
        targetContentZIndex = 1f,
    )
}

/**
 * Shared-axis horizontal pop transition (~15% offset + crossfade, 220ms, FastOutSlowInEasing)
 * for back navigation and predictive back across hierarchical routes and `Book Details → Find Books`.
 * Snaps instantaneously when [reducedMotion] is enabled.
 */
internal fun hierarchicalPopTransform(
    rtl: Boolean = false,
    reducedMotion: Boolean = false,
): ContentTransform {
    if (reducedMotion) return instantScreenTransform()
    val sign = if (rtl) -1 else 1
    return ContentTransform(
        targetContentEnter = slideInHorizontally(
            initialOffsetX = { -(it * SHARED_AXIS_OFFSET_FRACTION * sign).roundToInt() },
            animationSpec = tween(durationMillis = SCREEN_POP_DURATION_MS, easing = FastOutSlowInEasing),
        ) + fadeIn(
            animationSpec = tween(durationMillis = SCREEN_POP_DURATION_MS, easing = FastOutSlowInEasing),
        ),
        initialContentExit = slideOutHorizontally(
            targetOffsetX = { (it * SHARED_AXIS_OFFSET_FRACTION * sign).roundToInt() },
            animationSpec = tween(durationMillis = SCREEN_POP_DURATION_MS, easing = FastOutSlowInEasing),
        ) + fadeOut(
            animationSpec = tween(durationMillis = SCREEN_POP_EXIT_FADE_MS, easing = FastOutSlowInEasing),
        ),
        targetContentZIndex = 0f,
    )
}

/**
 * Calm non-directional crossfade for the post-install stack rewrite (`Book Details → Book`)
 * so landing in the local library feels settled rather than drilling deeper into catalog browsing.
 * Snaps instantaneously when [reducedMotion] is enabled.
 */
internal fun calmCrossfadeTransform(reducedMotion: Boolean = false): ContentTransform {
    if (reducedMotion) return instantScreenTransform()
    return ContentTransform(
        targetContentEnter = fadeIn(
            animationSpec = tween(durationMillis = SCREEN_CROSSFADE_ENTER_MS, easing = FastOutSlowInEasing),
        ),
        initialContentExit = fadeOut(
            animationSpec = tween(durationMillis = SCREEN_CROSSFADE_EXIT_MS, easing = FastOutSlowInEasing),
        ),
        targetContentZIndex = 1f,
    )
}

/** Vertical roll-up sheet transition when expanding Now Playing from the Mini Player. */
internal fun AnimatedContentTransitionScope<*>.expandedNowPlayingEnterTransform(
    reducedMotion: Boolean = false,
): ContentTransform {
    if (reducedMotion) return instantScreenTransform()
    return ContentTransform(
        targetContentEnter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = tween(durationMillis = SCREEN_PUSH_DURATION_MS, easing = FastOutSlowInEasing),
        ),
        initialContentExit = ExitTransition.KeepUntilTransitionsFinished,
        targetContentZIndex = 1f,
    )
}

/** Vertical slide-down sheet transition when collapsing Expanded Now Playing back to a browse screen. */
internal fun expandedNowPlayingPopTransform(reducedMotion: Boolean = false): ContentTransform {
    if (reducedMotion) return instantScreenTransform()
    return ContentTransform(
        targetContentEnter = EnterTransition.None,
        initialContentExit = slideOutVertically(
            targetOffsetY = { it },
            animationSpec = tween(durationMillis = SCREEN_POP_DURATION_MS, easing = FastOutSlowInEasing),
        ),
        targetContentZIndex = -1f,
    )
}

/** Smooth vertical glide + fade-in for the Mini Player synced with Now Playing exit transitions. */
internal fun miniPlayerEnterTransition(reducedMotion: Boolean = false): EnterTransition {
    if (reducedMotion) return EnterTransition.None
    return fadeIn(
        animationSpec = tween(
            durationMillis = MINI_PLAYER_ENTER_DURATION_MS - MINI_PLAYER_ENTER_FADE_DELAY_MS,
            delayMillis = MINI_PLAYER_ENTER_FADE_DELAY_MS,
            easing = FastOutSlowInEasing,
        ),
    ) + slideInVertically(
        initialOffsetY = { it / 3 },
        animationSpec = tween(durationMillis = MINI_PLAYER_ENTER_DURATION_MS, easing = FastOutSlowInEasing),
    )
}

/** Smooth vertical glide + fade-out for the Mini Player synced with Now Playing enter transitions. */
internal fun miniPlayerExitTransition(reducedMotion: Boolean = false): ExitTransition {
    if (reducedMotion) return ExitTransition.None
    return fadeOut(
        animationSpec = tween(durationMillis = MINI_PLAYER_EXIT_FADE_MS, easing = FastOutSlowInEasing),
    ) + slideOutVertically(
        targetOffsetY = { it / 3 },
        animationSpec = tween(durationMillis = MINI_PLAYER_EXIT_DURATION_MS, easing = FastOutSlowInEasing),
    )
}

/**
 * Returns true when transitioning from `Route.Catalog` (Find Books / Book Details / Repair)
 * directly to a local `Route.Book` via post-install/post-repair stack rewrite.
 */
internal fun isPostInstallBookTransition(fromContentKey: Any?, toContentKey: Any?): Boolean {
    val from = fromContentKey as? String ?: return false
    val to = toContentKey as? String ?: return false
    val fromCatalog = from == "catalog" || from.startsWith("repair:")
    val toBook = to.startsWith("book:")
    return fromCatalog && toBook
}
