package com.github.danieladams456.morsebook.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// Zero-dependency local vector icons for core navigation, playback, and status affordances.
internal object MorsebookIcons {
    val Back: ImageVector by lazy {
        vector("Back", autoMirror = true) {
            strokePath {
                moveTo(19f, 12f)
                lineTo(5f, 12f)
                moveTo(11f, 6f)
                lineTo(5f, 12f)
                lineTo(11f, 18f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        vector("ArrowDown") {
            strokePath {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(6.5f, 13.5f)
                lineTo(12f, 19f)
                lineTo(17.5f, 13.5f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        vector("ChevronDown") {
            strokePath {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val Add: ImageVector by lazy {
        vector("Add") {
            strokePath {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val Close: ImageVector by lazy {
        vector("Close") {
            strokePath {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Minus: ImageVector by lazy {
        vector("Minus") {
            strokePath {
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        vector("MoreVert") {
            fillPath {
                circle(12f, 6f, 1.6f)
                circle(12f, 12f, 1.6f)
                circle(12f, 18f, 1.6f)
            }
        }
    }

    val Search: ImageVector by lazy {
        vector("Search") {
            strokePath {
                circle(10.5f, 10.5f, 6.25f)
                moveTo(15.2f, 15.2f)
                lineTo(19.75f, 19.75f)
            }
        }
    }

    val Check: ImageVector by lazy {
        vector("Check") {
            strokePath(strokeWidth = 2.2f) {
                moveTo(5f, 12.5f)
                lineTo(9.5f, 17f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val Play: ImageVector by lazy {
        vector("Play") {
            fillPath {
                moveTo(8f, 5.5f)
                lineTo(18.5f, 12f)
                lineTo(8f, 18.5f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        vector("Pause") {
            fillPath {
                roundedRect(7f, 5.5f, 10.5f, 18.5f, 1f)
                roundedRect(13.5f, 5.5f, 17f, 18.5f, 1f)
            }
        }
    }

    val Replay15: ImageVector by lazy {
        vector("Replay15") {
            strokePath(strokeWidth = 1.8f) {
                moveTo(10.5f, 5.5f)
                lineTo(12f, 5.5f)
                arcTo(7.5f, 7.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4.5f, 13f)
                moveTo(12.8f, 3.1f)
                lineTo(10.3f, 5.5f)
                lineTo(12.8f, 7.9f)
            }
            strokePath(strokeWidth = 1.5f) {
                // "1"
                moveTo(8.9f, 11.8f)
                lineTo(10.1f, 10.8f)
                lineTo(10.1f, 16.5f)
                // "5"
                moveTo(15.4f, 10.8f)
                lineTo(12.8f, 10.8f)
                lineTo(12.5f, 13.4f)
                curveTo(13.1f, 12.9f, 14.3f, 12.9f, 15.0f, 13.5f)
                curveTo(15.7f, 14.1f, 15.7f, 15.4f, 14.9f, 16.1f)
                curveTo(14.2f, 16.7f, 13.1f, 16.6f, 12.4f, 16.0f)
            }
        }
    }

    val PlaybackSettings: ImageVector by lazy {
        vector("PlaybackSettings") {
            strokePath(strokeWidth = 1.9f) {
                // Top track + hollow knob
                moveTo(4f, 8.5f)
                lineTo(7f, 8.5f)
                moveTo(11.5f, 8.5f)
                lineTo(20f, 8.5f)
                circle(9.25f, 8.5f, 2.25f)
                // Bottom track + hollow knob
                moveTo(4f, 15.5f)
                lineTo(12.5f, 15.5f)
                moveTo(17f, 15.5f)
                lineTo(20f, 15.5f)
                circle(14.75f, 15.5f, 2.25f)
            }
        }
    }

    val ActivePlayback: ImageVector by lazy {
        vector("ActivePlayback") {
            strokePath(strokeWidth = 2.2f) {
                moveTo(7f, 10f)
                lineTo(7f, 18f)
                moveTo(12f, 6f)
                lineTo(12f, 18f)
                moveTo(17f, 12f)
                lineTo(17f, 18f)
            }
        }
    }

    val Error: ImageVector by lazy {
        vector("Error") {
            strokePath(strokeWidth = 1.8f) {
                circle(12f, 12f, 8.5f)
                moveTo(12f, 8f)
                lineTo(12f, 12.5f)
            }
            fillPath {
                circle(12f, 16f, 1.1f)
            }
        }
    }

    private fun vector(
        name: String,
        autoMirror: Boolean = false,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            autoMirror = autoMirror,
        ).apply(block).build()

    private fun ImageVector.Builder.strokePath(
        strokeWidth: Float = 2f,
        block: PathBuilder.() -> Unit,
    ) {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }

    private fun ImageVector.Builder.fillPath(block: PathBuilder.() -> Unit) {
        path(
            fill = SolidColor(Color.Black),
            pathBuilder = block,
        )
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, radius: Float) {
        moveTo(cx + radius, cy)
        arcTo(radius, radius, 0f, isMoreThanHalf = false, isPositiveArc = true, cx - radius, cy)
        arcTo(radius, radius, 0f, isMoreThanHalf = false, isPositiveArc = true, cx + radius, cy)
        close()
    }

    private fun PathBuilder.roundedRect(left: Float, top: Float, right: Float, bottom: Float, r: Float) {
        moveTo(left + r, top)
        lineTo(right - r, top)
        quadTo(right, top, right, top + r)
        lineTo(right, bottom - r)
        quadTo(right, bottom, right - r, bottom)
        lineTo(left + r, bottom)
        quadTo(left, bottom, left, bottom - r)
        lineTo(left, top + r)
        quadTo(left, top, left + r, top)
        close()
    }
}
