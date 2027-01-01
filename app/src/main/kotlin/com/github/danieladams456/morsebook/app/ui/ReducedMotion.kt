package com.github.danieladams456.morsebook.app.ui

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Provides whether system reduced motion is enabled (`Settings.Global.ANIMATOR_DURATION_SCALE == 0`).
 * Overridable in tests via `CompositionLocalProvider(LocalReducedMotion provides true)` or
 * `MorsebookTheme(reducedMotion = true)`.
 */
internal val LocalReducedMotion = compositionLocalOf { false }

internal fun isSystemReducedMotion(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) <= 0f
} catch (_: Exception) {
    false
}

@Composable
internal fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember(context) { mutableStateOf(isSystemReducedMotion(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = isSystemReducedMotion(context)
            }
        }
        try {
            resolver.registerContentObserver(uri, false, observer)
        } catch (_: Exception) {
            // Preview or non-Android test environments without a ContentResolver provider.
        }
        reduced = isSystemReducedMotion(context)
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Exception) {
                // Ignore cleanup errors when registration was skipped.
            }
        }
    }
    return reduced
}
