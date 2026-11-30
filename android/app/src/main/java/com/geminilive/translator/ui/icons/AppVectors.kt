package com.geminilive.translator.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Pure Jetpack Compose vector icon set (stroke-based 24x24 viewport).
 * Zero emojis, zero external icon-extended bloat.
 */
object AppVectors {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.9f,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(block).build()

    private fun ImageVector.Builder.strokePath(
        strokeWidth: Float = 1.9f,
        fill: Boolean = false,
        pathBuilder: PathBuilder.() -> Unit
    ) {
        path(
            fill = if (fill) SolidColor(Color.White) else null,
            fillAlpha = 1f,
            stroke = SolidColor(Color.White),
            strokeAlpha = 1f,
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            strokeLineMiter = 4f,
            pathFillType = PathFillType.NonZero,
            pathBuilder = pathBuilder
        )
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx + r, cy)
        close()
    }

    private fun PathBuilder.roundRect(x: Float, y: Float, w: Float, h: Float, r: Float) {
        val right = x + w
        val bottom = y + h
        moveTo(x + r, y)
        lineTo(right - r, y)
        arcTo(r, r, 0f, false, true, right, y + r)
        lineTo(right, bottom - r)
        arcTo(r, r, 0f, false, true, right - r, bottom)
        lineTo(x + r, bottom)
        arcTo(r, r, 0f, false, true, x, bottom - r)
        lineTo(x, y + r)
        arcTo(r, r, 0f, false, true, x + r, y)
        close()
    }

    val Play: ImageVector by lazy {
        strokeIcon("Play") {
            strokePath {
                moveTo(6f, 4f)
                lineTo(19f, 12f)
                lineTo(6f, 20f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        strokeIcon("Pause") {
            strokePath {
                roundRect(6f, 4f, 4f, 16f, 1f)
            }
            strokePath {
                roundRect(14f, 4f, 4f, 16f, 1f)
            }
        }
    }

    val Stop: ImageVector by lazy {
        strokeIcon("Stop") {
            strokePath {
                roundRect(5f, 5f, 14f, 14f, 2f)
            }
        }
    }

    val ScreenAudio: ImageVector by lazy {
        strokeIcon("ScreenAudio") {
            strokePath {
                roundRect(2.5f, 4f, 19f, 13f, 2f)
            }
            strokePath {
                moveTo(8f, 20.5f)
                lineTo(16f, 20.5f)
                moveTo(12f, 17f)
                lineTo(12f, 20.5f)
            }
            strokePath(strokeWidth = 1.75f) {
                moveTo(8.5f, 9.5f)
                lineTo(8.5f, 11.5f)
                moveTo(12f, 7.5f)
                lineTo(12f, 13.5f)
                moveTo(15.5f, 9f)
                lineTo(15.5f, 12f)
            }
        }
    }

    val Mic: ImageVector by lazy {
        strokeIcon("Mic") {
            strokePath {
                roundRect(9f, 2.5f, 6f, 11f, 3f)
            }
            strokePath {
                moveTo(5.5f, 10.5f)
                arcTo(6.5f, 6.5f, 0f, false, false, 18.5f, 10.5f)
                moveTo(12f, 17f)
                lineTo(12f, 21f)
                moveTo(8.5f, 21f)
                lineTo(15.5f, 21f)
            }
        }
    }

    val FloatingPip: ImageVector by lazy {
        strokeIcon("FloatingPip") {
            strokePath {
                roundRect(2.5f, 4f, 19f, 16f, 2.2f)
            }
            strokePath(strokeWidth = 1.8f) {
                roundRect(11.5f, 11.5f, 7.5f, 5.5f, 1.2f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        strokeIcon("Lock") {
            strokePath {
                roundRect(4.5f, 11f, 15f, 10f, 2f)
            }
            strokePath {
                moveTo(7.5f, 11f)
                lineTo(7.5f, 7.5f)
                arcTo(4.5f, 4.5f, 0f, false, true, 16.5f, 7.5f)
                lineTo(16.5f, 11f)
            }
        }
    }

    val Unlock: ImageVector by lazy {
        strokeIcon("Unlock") {
            strokePath {
                roundRect(4.5f, 11f, 15f, 10f, 2f)
            }
            strokePath {
                moveTo(7.5f, 11f)
                lineTo(7.5f, 7.5f)
                arcTo(4.5f, 4.5f, 0f, false, true, 16.2f, 6f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            strokePath {
                roundRect(9f, 9f, 11.5f, 11.5f, 2f)
            }
            strokePath {
                moveTo(5.5f, 15f)
                horizontalLineTo(5f)
                arcTo(2f, 2f, 0f, false, true, 3f, 13f)
                verticalLineTo(5f)
                arcTo(2f, 2f, 0f, false, true, 5f, 3f)
                horizontalLineTo(13f)
                arcTo(2f, 2f, 0f, false, true, 15f, 5f)
                verticalLineTo(5.5f)
            }
        }
    }

    val Export: ImageVector by lazy {
        strokeIcon("Export") {
            strokePath {
                moveTo(21f, 15f)
                verticalLineTo(19f)
                arcTo(2f, 2f, 0f, false, true, 19f, 21f)
                horizontalLineTo(5f)
                arcTo(2f, 2f, 0f, false, true, 3f, 19f)
                verticalLineTo(15f)
            }
            strokePath {
                moveTo(7f, 10f)
                lineTo(12f, 15f)
                lineTo(17f, 10f)
                moveTo(12f, 15f)
                lineTo(12f, 3f)
            }
        }
    }

    val Import: ImageVector by lazy {
        strokeIcon("Import") {
            strokePath {
                moveTo(21f, 15f)
                verticalLineTo(19f)
                arcTo(2f, 2f, 0f, false, true, 19f, 21f)
                horizontalLineTo(5f)
                arcTo(2f, 2f, 0f, false, true, 3f, 19f)
                verticalLineTo(15f)
            }
            strokePath {
                moveTo(17f, 8f)
                lineTo(12f, 3f)
                lineTo(7f, 8f)
                moveTo(12f, 3f)
                lineTo(12f, 15f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            strokePath {
                moveTo(3.5f, 6f)
                lineTo(20.5f, 6f)
                moveTo(8.5f, 6f)
                verticalLineTo(4f)
                arcTo(1.5f, 1.5f, 0f, false, true, 10f, 2.5f)
                horizontalLineTo(14f)
                arcTo(1.5f, 1.5f, 0f, false, true, 15.5f, 4f)
                verticalLineTo(6f)
            }
            strokePath {
                moveTo(6f, 6f)
                lineTo(7f, 19.5f)
                arcTo(2f, 2f, 0f, false, false, 9f, 21.5f)
                horizontalLineTo(15f)
                arcTo(2f, 2f, 0f, false, false, 17f, 19.5f)
                lineTo(18f, 6f)
                moveTo(10f, 10.5f)
                lineTo(10f, 17f)
                moveTo(14f, 10.5f)
                lineTo(14f, 17f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("Settings") {
            strokePath {
                circle(12f, 12f, 3.2f)
            }
            strokePath {
                moveTo(19.4f, 15f)
                arcTo(1.65f, 1.65f, 0f, false, false, 19.73f, 16.82f)
                lineTo(19.79f, 16.88f)
                arcTo(2f, 2f, 0f, true, true, 16.96f, 19.71f)
                lineTo(16.9f, 19.65f)
                arcTo(1.65f, 1.65f, 0f, false, false, 15.08f, 19.32f)
                arcTo(1.65f, 1.65f, 0f, false, false, 14f, 20.83f)
                verticalLineTo(21f)
                arcTo(2f, 2f, 0f, true, true, 10f, 21f)
                verticalLineTo(20.91f)
                arcTo(1.65f, 1.65f, 0f, false, false, 9f, 19.4f)
                arcTo(1.65f, 1.65f, 0f, false, false, 7.18f, 19.73f)
                lineTo(7.12f, 19.79f)
                arcTo(2f, 2f, 0f, true, true, 4.29f, 16.96f)
                lineTo(4.35f, 16.9f)
                arcTo(1.65f, 1.65f, 0f, false, false, 4.68f, 15.08f)
                arcTo(1.65f, 1.65f, 0f, false, false, 3.17f, 14f)
                horizontalLineTo(3f)
                arcTo(2f, 2f, 0f, true, true, 3f, 10f)
                horizontalLineTo(3.09f)
                arcTo(1.65f, 1.65f, 0f, false, false, 4.6f, 9f)
                arcTo(1.65f, 1.65f, 0f, false, false, 4.27f, 7.18f)
                lineTo(4.21f, 7.12f)
                arcTo(2f, 2f, 0f, true, true, 7.04f, 4.29f)
                lineTo(7.1f, 4.35f)
                arcTo(1.65f, 1.65f, 0f, false, false, 8.92f, 4.68f)
                horizontalLineTo(9f)
                arcTo(1.65f, 1.65f, 0f, false, false, 10f, 3.17f)
                verticalLineTo(3f)
                arcTo(2f, 2f, 0f, true, true, 14f, 3f)
                verticalLineTo(3.09f)
                arcTo(1.65f, 1.65f, 0f, false, false, 15f, 4.6f)
                arcTo(1.65f, 1.65f, 0f, false, false, 16.82f, 4.27f)
                lineTo(16.88f, 4.21f)
                arcTo(2f, 2f, 0f, true, true, 19.71f, 7.04f)
                lineTo(19.65f, 7.1f)
                arcTo(1.65f, 1.65f, 0f, false, false, 19.32f, 8.92f)
                verticalLineTo(9f)
                arcTo(1.65f, 1.65f, 0f, false, false, 20.83f, 10f)
                horizontalLineTo(21f)
                arcTo(2f, 2f, 0f, true, true, 21f, 14f)
                horizontalLineTo(20.91f)
                arcTo(1.65f, 1.65f, 0f, false, false, 19.4f, 15f)
                close()
            }
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back") {
            strokePath {
                moveTo(19f, 12f)
                lineTo(5f, 12f)
                moveTo(12f, 19f)
                lineTo(5f, 12f)
                lineTo(12f, 5f)
            }
        }
    }

    val Reconnect: ImageVector by lazy {
        strokeIcon("Reconnect") {
            strokePath {
                moveTo(21f, 12f)
                arcTo(9f, 9f, 0f, true, true, 18.36f, 5.64f)
                lineTo(21f, 8f)
            }
            strokePath {
                moveTo(21f, 3.5f)
                lineTo(21f, 8f)
                lineTo(16.5f, 8f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("Check", strokeWidth = 2.1f) {
            strokePath(strokeWidth = 2.1f) {
                moveTo(20f, 6f)
                lineTo(9f, 17f)
                lineTo(4f, 12f)
            }
        }
    }

    val CheckCircle: ImageVector by lazy {
        strokeIcon("CheckCircle") {
            strokePath {
                circle(12f, 12f, 9f)
            }
            strokePath {
                moveTo(8.5f, 12.5f)
                lineTo(10.8f, 14.8f)
                lineTo(15.6f, 9.8f)
            }
        }
    }

    val Warning: ImageVector by lazy {
        strokeIcon("Warning") {
            strokePath {
                moveTo(10.3f, 3.9f)
                lineTo(2.2f, 17.9f)
                arcTo(2f, 2f, 0f, false, false, 3.9f, 20.9f)
                horizontalLineTo(20.1f)
                arcTo(2f, 2f, 0f, false, false, 21.8f, 17.9f)
                lineTo(13.7f, 3.9f)
                arcTo(2f, 2f, 0f, false, false, 10.3f, 3.9f)
                close()
            }
            strokePath {
                moveTo(12f, 9.5f)
                lineTo(12f, 13.5f)
                moveTo(12f, 17f)
                lineTo(12.01f, 17f)
            }
        }
    }

    val ErrorCircle: ImageVector by lazy {
        strokeIcon("ErrorCircle") {
            strokePath {
                circle(12f, 12f, 9f)
            }
            strokePath {
                moveTo(15f, 9f)
                lineTo(9f, 15f)
                moveTo(9f, 9f)
                lineTo(15f, 15f)
            }
        }
    }

    val Eye: ImageVector by lazy {
        strokeIcon("Eye") {
            strokePath {
                moveTo(2f, 12f)
                curveTo(5.6f, 5f, 18.4f, 5f, 22f, 12f)
                curveTo(18.4f, 19f, 5.6f, 19f, 2f, 12f)
                close()
            }
            strokePath {
                circle(12f, 12f, 3f)
            }
        }
    }

    val EyeOff: ImageVector by lazy {
        strokeIcon("EyeOff") {
            strokePath {
                moveTo(17.94f, 17.94f)
                arcTo(10.07f, 10.07f, 0f, false, true, 12f, 19f)
                curveTo(5.6f, 19f, 2f, 12f, 2f, 12f)
                arcTo(18.45f, 18.45f, 0f, false, true, 7.06f, 6.06f)
                moveTo(9.9f, 4.24f)
                arcTo(9.12f, 9.12f, 0f, false, true, 12f, 4f)
                curveTo(18.4f, 4f, 22f, 12f, 22f, 12f)
                arcTo(18.5f, 18.5f, 0f, false, true, 19.84f, 15.19f)
            }
            strokePath {
                moveTo(2f, 2f)
                lineTo(22f, 22f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        strokeIcon("ArrowDown") {
            strokePath {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(6f, 13f)
                lineTo(12f, 19f)
                lineTo(18f, 13f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown") {
            strokePath {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val Sparkle: ImageVector by lazy {
        strokeIcon("Sparkle") {
            strokePath {
                moveTo(12f, 3f)
                lineTo(13.9f, 8.1f)
                lineTo(19f, 10f)
                lineTo(13.9f, 11.9f)
                lineTo(12f, 17f)
                lineTo(10.1f, 11.9f)
                lineTo(5f, 10f)
                lineTo(10.1f, 8.1f)
                close()
            }
            strokePath(strokeWidth = 1.6f) {
                moveTo(19f, 16f)
                lineTo(19.9f, 18.1f)
                lineTo(22f, 19f)
                lineTo(19.9f, 19.9f)
                lineTo(19f, 22f)
                lineTo(18.1f, 19.9f)
                lineTo(16f, 19f)
                lineTo(18.1f, 18.1f)
                close()
            }
        }
    }

    val Tune: ImageVector by lazy {
        strokeIcon("Tune") {
            strokePath {
                moveTo(4f, 6f)
                lineTo(7f, 6f)
                moveTo(11f, 6f)
                lineTo(20f, 6f)
                moveTo(4f, 12f)
                lineTo(13f, 12f)
                moveTo(17f, 12f)
                lineTo(20f, 12f)
                moveTo(4f, 18f)
                lineTo(8f, 18f)
                moveTo(12f, 18f)
                lineTo(20f, 18f)
            }
            strokePath {
                circle(9f, 6f, 2f)
            }
            strokePath {
                circle(15f, 12f, 2f)
            }
            strokePath {
                circle(10f, 18f, 2f)
            }
        }
    }

    val Globe: ImageVector by lazy {
        strokeIcon("Globe") {
            strokePath {
                circle(12f, 12f, 9f)
            }
            strokePath {
                moveTo(3.6f, 9f)
                lineTo(20.4f, 9f)
                moveTo(3.6f, 15f)
                lineTo(20.4f, 15f)
                moveTo(12f, 3f)
                arcTo(14.5f, 14.5f, 0f, false, false, 12f, 21f)
                arcTo(14.5f, 14.5f, 0f, false, false, 12f, 3f)
            }
        }
    }

    val Bolt: ImageVector by lazy {
        strokeIcon("Bolt") {
            strokePath {
                moveTo(13f, 2f)
                lineTo(3f, 14f)
                lineTo(12f, 14f)
                lineTo(11f, 22f)
                lineTo(21f, 10f)
                lineTo(12f, 10f)
                close()
            }
        }
    }

    val Plug: ImageVector by lazy {
        strokeIcon("Plug") {
            strokePath {
                moveTo(12f, 22f)
                lineTo(12f, 17f)
                moveTo(9f, 8f)
                lineTo(9f, 2.5f)
                moveTo(15f, 8f)
                lineTo(15f, 2.5f)
                moveTo(18f, 8f)
                verticalLineTo(12.5f)
                arcTo(6f, 6f, 0f, false, true, 6f, 12.5f)
                verticalLineTo(8f)
                close()
            }
        }
    }

    val Info: ImageVector by lazy {
        strokeIcon("Info") {
            strokePath {
                circle(12f, 12f, 9f)
            }
            strokePath {
                moveTo(12f, 16f)
                lineTo(12f, 12f)
                moveTo(12f, 8f)
                lineTo(12.01f, 8f)
            }
        }
    }

    val ShieldAlert: ImageVector by lazy {
        strokeIcon("ShieldAlert") {
            strokePath {
                moveTo(12f, 2.5f)
                lineTo(4.5f, 5.8f)
                verticalLineTo(11.5f)
                curveTo(4.5f, 16.5f, 7.7f, 20.3f, 12f, 21.8f)
                curveTo(16.3f, 20.3f, 19.5f, 16.5f, 19.5f, 11.5f)
                verticalLineTo(5.8f)
                close()
            }
            strokePath {
                moveTo(12f, 8.5f)
                lineTo(12f, 13f)
                moveTo(12f, 16.5f)
                lineTo(12.01f, 16.5f)
            }
        }
    }

    val Subtitles: ImageVector by lazy {
        strokeIcon("Subtitles") {
            strokePath {
                roundRect(2.5f, 4.5f, 19f, 15f, 2.2f)
            }
            strokePath {
                moveTo(6.5f, 11f)
                lineTo(11f, 11f)
                moveTo(14f, 11f)
                lineTo(17.5f, 11f)
                moveTo(6.5f, 15f)
                lineTo(13.5f, 15f)
                moveTo(16f, 15f)
                lineTo(17.5f, 15f)
            }
        }
    }

    val Reset: ImageVector by lazy {
        strokeIcon("Reset") {
            strokePath {
                moveTo(3f, 12f)
                arcTo(9f, 9f, 0f, true, false, 5.64f, 5.64f)
                lineTo(3f, 8f)
            }
            strokePath {
                moveTo(3f, 3.5f)
                lineTo(3f, 8f)
                lineTo(7.5f, 8f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("Close") {
            strokePath {
                moveTo(18f, 6f)
                lineTo(6f, 18f)
                moveTo(6f, 6f)
                lineTo(18f, 18f)
            }
        }
    }

    val MediaNote: ImageVector by lazy {
        strokeIcon("MediaNote") {
            strokePath {
                moveTo(9f, 18f)
                verticalLineTo(6f)
                lineTo(20f, 4f)
                verticalLineTo(16f)
            }
            strokePath {
                circle(6.5f, 18f, 2.5f)
            }
            strokePath {
                circle(17.5f, 16f, 2.5f)
            }
        }
    }

    val Layers: ImageVector by lazy {
        strokeIcon("Layers") {
            strokePath {
                moveTo(12f, 3f)
                lineTo(2.5f, 8f)
                lineTo(12f, 13f)
                lineTo(21.5f, 8f)
                close()
            }
            strokePath {
                moveTo(2.5f, 12.5f)
                lineTo(12f, 17.5f)
                lineTo(21.5f, 12.5f)
                moveTo(2.5f, 16.5f)
                lineTo(12f, 21.5f)
                lineTo(21.5f, 16.5f)
            }
        }
    }

    val Share: ImageVector by lazy {
        strokeIcon("Share") {
            strokePath {
                circle(18f, 5f, 2.5f)
            }
            strokePath {
                circle(6f, 12f, 2.5f)
            }
            strokePath {
                circle(18f, 19f, 2.5f)
            }
            strokePath {
                moveTo(8.3f, 10.8f)
                lineTo(15.7f, 6.2f)
                moveTo(8.3f, 13.2f)
                lineTo(15.7f, 17.8f)
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            strokePath {
                circle(11f, 11f, 7f)
            }
            strokePath {
                moveTo(20.5f, 20.5f)
                lineTo(16.1f, 16.1f)
            }
        }
    }

    val Apps: ImageVector by lazy {
        strokeIcon("Apps") {
            strokePath {
                roundRect(3.5f, 3.5f, 7f, 7f, 1.6f)
            }
            strokePath {
                roundRect(13.5f, 3.5f, 7f, 7f, 1.6f)
            }
            strokePath {
                roundRect(3.5f, 13.5f, 7f, 7f, 1.6f)
            }
            strokePath {
                roundRect(13.5f, 13.5f, 7f, 7f, 1.6f)
            }
        }
    }
}
