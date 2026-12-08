package app.absentmotion.ui.editor

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathData
import androidx.compose.ui.unit.dp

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
