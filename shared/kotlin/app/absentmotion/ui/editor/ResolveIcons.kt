package app.absentmotion.ui.editor

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp

/** Cubic-approximation circle outline inside a [PathBuilder] (clockwise). */
private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    val k = r * 0.5523f
    moveTo(cx, cy - r)
    curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
    curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
    curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
    curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
    close()
}

/** Counter-clockwise circle (punches a hole under NonZero fill). */
private fun PathBuilder.circleReversed(cx: Float, cy: Float, r: Float) {
    val k = r * 0.5523f
    moveTo(cx, cy - r)
    curveTo(cx - k, cy - r, cx - r, cy - k, cx - r, cy)
    curveTo(cx - r, cy + k, cx - k, cy + r, cx, cy + r)
    curveTo(cx + k, cy + r, cx + r, cy + k, cx + r, cy)
    curveTo(cx + r, cy - k, cx + k, cy - r, cx, cy - r)
    close()
}

private fun PathBuilder.rect(x: Float, y: Float, w: Float, h: Float) {
    moveTo(x, y)
    lineTo(x + w, y)
    lineTo(x + w, y + h)
    lineTo(x, y + h)
    close()
}

/**
 * Page/tool glyphs for the landscape Resolve-style editor layout, drawn in
 * the Material icon language (filled, 24dp viewport) to match the bundled
 * Material icons. Play/Pause/Search/Settings come from material-icons-core;
 * these fill the gaps (pages, mixer, scopes, media bin).
 */
internal val IconLayers: ImageVector by lazy {
    ImageVector.Builder("Layers", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(11.99f, 18.54f)
            lineTo(4.62f, 12.81f)
            lineTo(3f, 14.07f)
            lineTo(12f, 21.07f)
            lineTo(21f, 14.07f)
            lineTo(19.37f, 12.8f)
            lineTo(11.99f, 18.54f)
            close()
            moveTo(12f, 16f)
            lineTo(19.36f, 10.27f)
            lineTo(21f, 9f)
            lineTo(12f, 2f)
            lineTo(3f, 9f)
            lineTo(4.63f, 10.27f)
            lineTo(12f, 16f)
            close()
        },
    ).build()
}

internal val IconColorDrop: ImageVector by lazy {
    ImageVector.Builder("ColorDrop", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(12f, 2f)
            curveTo(12f, 2f, 6f, 9.5f, 6f, 14f)
            curveTo(6f, 17.87f, 8.69f, 21f, 12f, 21f)
            curveTo(15.31f, 21f, 18f, 17.87f, 18f, 14f)
            curveTo(18f, 9.5f, 12f, 2f, 12f, 2f)
            close()
        },
    ).build()
}

internal val IconAudioWave: ImageVector by lazy {
    ImageVector.Builder("AudioWave", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 10f); lineTo(5f, 10f); lineTo(5f, 14f); lineTo(3f, 14f); close()
            moveTo(7f, 6f); lineTo(9f, 6f); lineTo(9f, 18f); lineTo(7f, 18f); close()
            moveTo(11f, 9f); lineTo(13f, 9f); lineTo(13f, 15f); lineTo(11f, 15f); close()
            moveTo(15f, 4f); lineTo(17f, 4f); lineTo(17f, 20f); lineTo(15f, 20f); close()
            moveTo(19f, 8f); lineTo(21f, 8f); lineTo(21f, 16f); lineTo(19f, 16f); close()
        },
    ).build()
}

internal val IconMediaGrid: ImageVector by lazy {
    ImageVector.Builder("MediaGrid", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            moveTo(3f, 3f); lineTo(10f, 3f); lineTo(10f, 10f); lineTo(3f, 10f); close()
            moveTo(14f, 3f); lineTo(21f, 3f); lineTo(21f, 10f); lineTo(14f, 10f); close()
            moveTo(3f, 14f); lineTo(10f, 14f); lineTo(10f, 21f); lineTo(3f, 21f); close()
            moveTo(14f, 14f); lineTo(21f, 14f); lineTo(21f, 21f); lineTo(14f, 21f); close()
        },
    ).build()
}

internal val IconMatch: ImageVector by lazy {
    ImageVector.Builder("Match", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(7f, 12f, 4f)
            circleReversed(7f, 12f, 1.8f)
            moveTo(12f, 10f); lineTo(19f, 10f); lineTo(19f, 14f); lineTo(12f, 14f); close()
            moveTo(17f, 7f); lineTo(20f, 11f); lineTo(14f, 11f); close()
            moveTo(17f, 17f); lineTo(20f, 13f); lineTo(14f, 13f); close()
        },
    ).build()
}

internal val IconMaskWindow: ImageVector by lazy {
    ImageVector.Builder("MaskWindow", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 6f, 2.4f); rect(3f, 4f, 2.4f, 6f)
            rect(15f, 4f, 6f, 2.4f); rect(18.6f, 4f, 2.4f, 6f)
            rect(3f, 17.6f, 6f, 2.4f); rect(3f, 14f, 2.4f, 6f)
            rect(15f, 17.6f, 6f, 2.4f); rect(18.6f, 14f, 2.4f, 6f)
            circle(12f, 12f, 3.2f)
        },
    ).build()
}

internal val IconDockRight: ImageVector by lazy {
    ImageVector.Builder("DockRight", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 11f, 16f)
            rect(16f, 4f, 5f, 16f)
        },
    ).build()
}

internal val IconDockBottom: ImageVector by lazy {
    ImageVector.Builder("DockBottom", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 11f)
            rect(3f, 17f, 18f, 4f)
        },
    ).build()
}

internal val IconMixer: ImageVector by lazy {
    ImageVector.Builder("Mixer", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // three fader rows, each split around its knob
            moveTo(3f, 6f); lineTo(10f, 6f); lineTo(10f, 8f); lineTo(3f, 8f); close()
            moveTo(14f, 6f); lineTo(21f, 6f); lineTo(21f, 8f); lineTo(14f, 8f); close()
            moveTo(10f, 4.5f); lineTo(14f, 4.5f); lineTo(14f, 9.5f); lineTo(10f, 9.5f); close()
            moveTo(3f, 11f); lineTo(16f, 11f); lineTo(16f, 13f); lineTo(3f, 13f); close()
            moveTo(20f, 11f); lineTo(21f, 11f); lineTo(21f, 13f); lineTo(20f, 13f); close()
            moveTo(16f, 9.5f); lineTo(20f, 9.5f); lineTo(20f, 14.5f); lineTo(16f, 14.5f); close()
            moveTo(3f, 16f); lineTo(6f, 16f); lineTo(6f, 18f); lineTo(3f, 18f); close()
            moveTo(10f, 16f); lineTo(21f, 16f); lineTo(21f, 18f); lineTo(10f, 18f); close()
            moveTo(6f, 14.5f); lineTo(10f, 14.5f); lineTo(10f, 19.5f); lineTo(6f, 19.5f); close()
        },
    ).build()
}

internal val IconScopes: ImageVector by lazy {
    ImageVector.Builder("Scopes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // Outer ring clockwise, inner ring counter-clockwise (donut),
            // plus a filled center dot. Circles are cubic approximations.
            moveTo(12f, 2.5f)
            curveTo(17.25f, 2.5f, 21.5f, 6.75f, 21.5f, 12f)
            curveTo(21.5f, 17.25f, 17.25f, 21.5f, 12f, 21.5f)
            curveTo(6.75f, 21.5f, 2.5f, 17.25f, 2.5f, 12f)
            curveTo(2.5f, 6.75f, 6.75f, 2.5f, 12f, 2.5f)
            close()
            moveTo(12f, 8f)
            curveTo(9.79f, 8f, 8f, 9.79f, 8f, 12f)
            curveTo(8f, 14.21f, 9.79f, 16f, 12f, 16f)
            curveTo(14.21f, 16f, 16f, 14.21f, 16f, 12f)
            curveTo(16f, 9.79f, 14.21f, 8f, 12f, 8f)
            close()
            moveTo(12f, 10.5f)
            curveTo(12.83f, 10.5f, 13.5f, 11.17f, 13.5f, 12f)
            curveTo(13.5f, 12.83f, 12.83f, 13.5f, 12f, 13.5f)
            curveTo(11.17f, 13.5f, 10.5f, 12.83f, 10.5f, 12f)
            curveTo(10.5f, 11.17f, 11.17f, 10.5f, 12f, 10.5f)
            close()
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconWheel: ImageVector by lazy {
    ImageVector.Builder("Wheel", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 9.5f)
            circleReversed(12f, 12f, 5.5f)
            circle(12f, 12f, 2f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconCurve: ImageVector by lazy {
    ImageVector.Builder("Curve", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            // bezier band
            moveTo(3f, 19f)
            curveTo(8f, 19f, 9f, 6f, 14f, 6f)
            curveTo(17f, 6f, 18f, 10f, 21f, 10f)
            lineTo(21f, 12.5f)
            curveTo(17.5f, 12.5f, 16.5f, 8.5f, 14f, 8.5f)
            curveTo(10f, 8.5f, 9.5f, 21f, 3f, 21f)
            close()
            circle(3.5f, 20f, 1.6f)
            circle(14f, 7f, 1.6f)
            circle(20.5f, 11f, 1.6f)
        },
    ).build()
}

internal val IconQualifier: ImageVector by lazy {
    ImageVector.Builder("Qualifier", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(12f, 12f, 8.5f)
            circleReversed(12f, 12f, 4.5f)
            circle(12f, 12f, 1.5f)
            // crosshair ticks
            rect(11.2f, 1f, 1.6f, 3f)
            rect(11.2f, 20f, 1.6f, 3f)
            rect(1f, 11.2f, 3f, 1.6f)
            rect(20f, 11.2f, 3f, 1.6f)
        },
        pathFillType = PathFillType.NonZero,
    ).build()
}

internal val IconWarp: ImageVector by lazy {
    ImageVector.Builder("Warp", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            circle(4.5f, 5f, 1.7f)
            circle(12f, 4f, 1.7f)
            circle(19.5f, 6f, 1.7f)
            circle(6f, 12f, 1.7f)
            circle(18f, 13f, 1.7f)
            circle(4.5f, 19f, 1.7f)
            circle(12f, 20f, 1.7f)
            circle(19.5f, 19f, 1.7f)
            circle(12f, 12f, 2.1f)
        },
    ).build()
}

internal val IconNodes: ImageVector by lazy {
    ImageVector.Builder("Nodes", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(2.5f, 8f, 7f, 8f)
            rect(14.5f, 8f, 7f, 8f)
            rect(9.5f, 11f, 5f, 2f)
        },
    ).build()
}

internal val IconLut: ImageVector by lazy {
    ImageVector.Builder("Lut", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 3f, 5.3f, 5.3f)
            rect(9.3f, 3f, 5.3f, 5.3f)
            rect(15.7f, 3f, 5.3f, 5.3f)
            rect(3f, 9.3f, 5.3f, 5.3f)
            rect(9.3f, 9.3f, 5.3f, 5.3f)
            rect(15.7f, 9.3f, 5.3f, 5.3f)
            rect(3f, 15.7f, 5.3f, 5.3f)
            rect(9.3f, 15.7f, 5.3f, 5.3f)
            rect(15.7f, 15.7f, 5.3f, 5.3f)
        },
    ).build()
}

internal val IconFilm: ImageVector by lazy {
    ImageVector.Builder("Film", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 4f, 18f, 16f)
            rect(8f, 4f, 1.8f, 16f)
            rect(14.2f, 4f, 1.8f, 16f)
        },
        pathFillType = PathFillType.EvenOdd,
    ).addPath(
        PathData {
            rect(9.8f, 4f, 4.4f, 16f)
        },
    ).build()
}

internal val IconLandscape: ImageVector by lazy {
    ImageVector.Builder("Landscape", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(2f, 6f, 20f, 12f)
            rect(4.5f, 8.5f, 15f, 7f)
            circle(12f, 12f, 1.7f)
        },
        pathFillType = PathFillType.EvenOdd,
    ).build()
}

internal val IconLevels: ImageVector by lazy {
    ImageVector.Builder("Levels", 24.dp, 24.dp, 24f, 24f).addPath(
        PathData {
            rect(3f, 17f, 7f, 2f)
            rect(12f, 17f, 9f, 2f)
            rect(3f, 11f, 12f, 2f)
            rect(17f, 11f, 4f, 2f)
            rect(3f, 5f, 18f, 2f)
        },
    ).build()
}
