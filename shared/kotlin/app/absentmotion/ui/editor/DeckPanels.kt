package app.absentmotion.ui.editor

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.absentmotion.R
import app.absentmotion.audio.AudioFx
import app.absentmotion.audio.FxKind
import app.absentmotion.audio.MAX_GAIN
import app.absentmotion.audio.audioEffects
import app.absentmotion.audio.fits
import app.absentmotion.audio.gain
import app.absentmotion.audio.withAudioEffects
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.setGain
import app.absentmotion.library.openableUri
import app.absentmotion.media.openGrabber
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.model.formatFloats
import app.absentmotion.model.moveEffect
import app.absentmotion.model.removeEffect
import app.absentmotion.model.valueAt
import app.absentmotion.model.withEffect
import app.absentmotion.model.withEffectProperty
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Bottom timeline deck switcher: Layers (the timeline) / Color / Audio.
 * Only the active deck is composed, so switching decks never builds the
 * other panels. The bar floats at the deck's top-right, below the preview,
 * and follows timeline resizes because it lives inside the deck box.
 * Disable it in Settings (timelineDeckSwitch) to get the classic timeline.
 */
@Composable
internal fun TimelineDeckContent(state: EditorState, modifier: Modifier = Modifier, showBar: Boolean = true, layers: @Composable () -> Unit) {
    if (!state.settings.timelineDeckSwitch) {
        layers()
        return
    }
    Box(modifier.background(Am.TimelineBg)) {
        when (state.timelineDeck) {
            1 -> ColorDeck(state, Modifier.fillMaxSize())
            2 -> AudioDeck(state, Modifier.fillMaxSize())
            else -> layers()
        }
        if (showBar) TimelineDeckBar(state, Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 8.dp))
    }
}

@Composable
private fun TimelineDeckBar(state: EditorState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val labels = listOf(R.string.deck_layers, R.string.deck_color, R.string.deck_audio)
    Box(modifier) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                .border(1.dp, Am.FieldHi.copy(alpha = 0.35f), RoundedCornerShape(50))
                .clickable { open = true }.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(labels[state.timelineDeck.coerceIn(0, 2)]), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("  ▾", color = Am.HomeMid, fontSize = 11.sp)
        }
        DropdownMenu(open, { open = false }, containerColor = Am.Card) {
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Am.HomeInk) {
                labels.forEachIndexed { index, res ->
                    DropdownMenuItem(
                        text = { Text(stringResource(res) + if (state.timelineDeck == index) "  ✓" else "", color = Am.HomeInk) },
                        onClick = { state.timelineDeck = index; open = false },
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Color

private val ColorNodePanels = mapOf(
    "absent.colorwheels" to (0 to "WHEELS"),
    "absent.levels" to (1 to "LEVELS"),
    "absent.channelmixer" to (2 to "MIXER"),
    "absent.exposure" to (3 to "HDR"),
    "absent.qualifier" to (4 to "KEY"),
    "absent.chromakey" to (4 to "KEY"),
    "absent.curves" to (5 to "CURVES"),
    "absent.colorwarper" to (6 to "WARP"),
    "absent.colormanage" to (7 to "SPACE"),
    "absent.cameralog" to (7 to "SPACE"),
    "absent.filmlook" to (8 to "FILM"),
    "absent.motionfx" to (8 to "FILM"),
    "absent.lutapply" to (11 to "LUT"),
    "absent.masterwheels" to (12 to "MASTER"),
    "absent.creativelooks" to (12 to "LOOKS"),
)

@Composable
private fun ColorDeck(state: EditorState, modifier: Modifier = Modifier) {
    var panel by remember { mutableStateOf(0) }
    val layer = state.selectedLayer
    Column(modifier.padding(horizontal = 10.dp, vertical = 8.dp).verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(end = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val names = listOf("WHEELS", "LEVELS", "MIXER", "HDR", "KEY", "CURVES", "WARP", "SPACE", "FILM", "SCOPES", "NODES", "LUT", "LOOKS")
            names.forEachIndexed { index, name ->
                val on = panel == index
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                        .clickable { panel = index }.padding(horizontal = 14.dp, vertical = 8.dp),
                    Alignment.Center,
                ) { Text(name, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
        }
        // Filmstrip: every layer in the project; tap one to grade it.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, end = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            state.scene.layers.forEachIndexed { layerIndex, item ->
                val on = item.id == layer?.id
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Am.Accent else Am.Card)
                        .clickable { state.selectedId = item.id }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    Alignment.Center,
                ) {
                    Text(
                        "V${layerIndex + 1} " + item.label.ifBlank { item.kind },
                        color = if (on) Am.OnAccent else Am.HomeInk,
                        fontSize = 10.sp, fontWeight = FontWeight.SemiBold, softWrap = false, maxLines = 1,
                    )
                }
            }
        }
        if (layer == null) {
            Text(stringResource(R.string.deck_select_layer), color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
            return@Column
        }
        // Serial node strip: the layer's color effects in chain order.
        val nodes = layer.effects.mapIndexedNotNull { effectIndex, effect ->
            ColorNodePanels[effect["id"]]?.let { (panelIndex, label) -> Triple(effectIndex, panelIndex, label) }
        }
        if (nodes.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, end = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("NODES", color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                nodes.forEach { (effectIndex, panelIndex, label) ->
                    val on = panel == panelIndex
                    Row(
                        Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Am.Accent else Am.Card),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.clickable { panel = panelIndex }.padding(start = 10.dp, top = 5.dp, bottom = 5.dp),
                            Alignment.Center,
                        ) {
                            Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                        }
                        Box(
                            Modifier.clickable {
                                state.editSelected { current ->
                                    if (current.id == layer.id) current.removeEffect(effectIndex) else current
                                }
                            }.padding(horizontal = 7.dp, vertical = 5.dp),
                            Alignment.Center,
                        ) { Text("×", color = if (on) Am.OnAccent else Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
            Text("Tap a node to edit it; × removes it from the chain.", color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.height(8.dp))
        when (panel) {
            0 -> WheelsPanel(state, layer)
            1 -> LevelsPanel(state, layer)
            2 -> MixerPanel(state, layer)
            3 -> HdrPanel(state, layer)
            4 -> QualifierPanel(state, layer)
            5 -> CurvesPanel(state, layer)
            6 -> WarperPanel(state, layer)
            7 -> SpacePanel(state, layer)
            8 -> FilmPanel(state, layer)
            9 -> ScopesPanel(state, layer)
            10 -> NodeGraphPanel(state, layer, onJump = { panel = it })
            11 -> LutPanel(state, layer)
            12 -> CreatorPanel(state, layer)
            else -> LutPanel(state, layer)
        }
    }
}

@Composable
private fun HdrPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "exposure")
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var analysis by remember(layer.id) { mutableStateOf("") }
    var analyzing by remember(layer.id) { mutableStateOf(false) }
    if (!EnsureEffectRow(state, layer, index, definition, "Exposure / Gamma (HDR)")) return
    Column(Modifier.fillMaxWidth().padding(end = 8.dp)) {
        DeckSliderRow("Stops", deckValue(layer, index, "stops", 0.7f), -3f..3f) { deckSet(state, layer, index, "stops", "float", it) }
        DeckSliderRow("Offset", deckValue(layer, index, "offset", 0f), -1f..1f) { deckSet(state, layer, index, "offset", "float", it) }
        DeckSliderRow("Gamma", deckValue(layer, index, "gamma", 1f), 0.1f..3f) { deckSet(state, layer, index, "gamma", "float", it) }
        val soft = layer.effects.getOrNull(index)?.effectProperty("soft")?.valueAt(layer.t) == "true"
        Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Soft clip", color = Am.HomeInk, fontSize = 12.sp, modifier = Modifier.width(92.dp))
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (soft) Am.Accent else Am.Card)
                    .clickable {
                        state.editSelected { current ->
                            if (current.id != layer.id) current
                            else current.withEffect(index) { it.withEffectProperty("soft", "bool", (!soft).toString(), current.t, current.snap) }
                        }
                    }.padding(horizontal = 12.dp, vertical = 5.dp),
                Alignment.Center,
            ) { Text(if (soft) "ON" else "OFF", color = if (soft) Am.OnAccent else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
        val fill = layer.mediaFill
        if (fill != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                        .clickable(enabled = !analyzing) {
                            analyzing = true
                            scope.launch(Dispatchers.IO) {
                                val result = analyzeHdr(context, fill.uri, state.scene.media(fill.uri)?.duration ?: 0L)
                                withContext(Dispatchers.Main) {
                                    analyzing = false
                                    analysis = result
                                }
                            }
                        }.padding(horizontal = 14.dp, vertical = 8.dp),
                    Alignment.Center,
                ) { Text(if (analyzing) "Analysing…" else "Analyse HDR metadata", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                if (analysis.isNotBlank()) {
                    Text(analysis, color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(start = 10.dp), maxLines = 2)
                }
            }
        }
    }
}

/** Samples 24 frames across the clip and reports luma stats mapped to nits
 *  on a 1000-nit SDR reference (the same numbers a mastering display sees). */
private suspend fun analyzeHdr(context: android.content.Context, uri: String, durationMs: Long): String =
    withContext(Dispatchers.IO) {
        runCatching {
            val grabber = openGrabber(context, Uri.parse(openableUri(uri)))
            try {
                val total = if (durationMs > 0) durationMs else 10_000L
                var minL = 1f; var maxL = 0f; var sum = 0.0; var n = 0L
                for (i in 0 until 24) {
                    val at = total * i / 23
                    val frame = grabber.scaledFrame(at * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 128, 72) ?: continue
                    try {
                        val px = IntArray(frame.width * frame.height)
                        frame.getPixels(px, 0, frame.width, 0, 0, frame.width, frame.height)
                        for (c in px) {
                            val l = (0.2126f * (c shr 16 and 0xFF) + 0.7152f * (c shr 8 and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
                            if (l < minL) minL = l
                            if (l > maxL) maxL = l
                            sum += l; n++
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                if (n == 0L) "No frames decoded" else {
                    val avg = sum / n
                    "Min %.0f · Avg %.0f · Max %.0f nits".format(minL * 1000, avg * 1000, maxL * 1000)
                }
            } finally {
                grabber.release()
            }
        }.getOrDefault("Analysis failed")
    }

@Composable
private fun QualifierPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "qualifier")
    val context = LocalContext.current
    val fill = layer.mediaFill
    var picked by remember(layer.id, index) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth()) {
        if (fill != null && index >= 0) {
            val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
            val frame by produceState<Bitmap?>(null, fill.uri, mediaTime / 1000, layer.id) {
                value = withContext(Dispatchers.IO) { grabFrameBitmap(context, fill.uri, mediaTime) }
            }
            val bmp = frame
            if (bmp != null) {
                Text("Tap the frame to pick hue / saturation / luma", color = Am.HomeMid, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)) {
                    androidx.compose.foundation.Image(
                        bmp.asImageBitmap(), null,
                        Modifier.fillMaxSize().pointerInput(bmp, index) {
                            detectTapGestures { at ->
                                val x = (at.x / size.width * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                                val y = (at.y / size.height * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                                val c = bmp.getPixel(x, y)
                                val r = android.graphics.Color.red(c) / 255f
                                val g = android.graphics.Color.green(c) / 255f
                                val b = android.graphics.Color.blue(c) / 255f
                                val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                                val l = (mx + mn) / 2f
                                val d = mx - mn
                                val s = if (d == 0f) 0f else if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
                                var h = when {
                                    d == 0f -> 0f
                                    mx == r -> (g - b) / d + if (g < b) 6f else 0f
                                    mx == g -> (b - r) / d + 2f
                                    else -> (r - g) / d + 4f
                                }
                                h *= 60f
                                picked = "HSL %.0f° %.0f%% %.0f%%".format(h, s * 100, l * 100)
                                state.editSelected { current ->
                                    if (current.id != layer.id) current else current.withEffect(index) { node ->
                                        node.withEffectProperty("hueC", "angle", formatFloats(floatArrayOf(h)), current.t, current.snap)
                                            .withEffectProperty("satLo", "float", formatFloats(floatArrayOf((s - 0.25f).coerceAtLeast(0f))), current.t, current.snap)
                                            .withEffectProperty("satHi", "float", formatFloats(floatArrayOf((s + 0.3f).coerceAtMost(1f))), current.t, current.snap)
                                            .withEffectProperty("lumLo", "float", formatFloats(floatArrayOf((l - 0.3f).coerceAtLeast(0f))), current.t, current.snap)
                                            .withEffectProperty("lumHi", "float", formatFloats(floatArrayOf((l + 0.3f).coerceAtMost(1f))), current.t, current.snap)
                                    }
                                }
                            }
                        },
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }
                if (picked != null) Text(picked ?: "", color = Am.Accent, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
            }
        }
        if (!EnsureEffectRow(state, layer, index, definition, "HSL Qualifier")) return
        val viewV = deckValue(layer, index, "view", 0f).roundToInt()
        Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Grade", "Matte", "Grey").forEachIndexed { i, label ->
                val on = viewV == i
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                        .clickable { deckSet(state, layer, index, "view", "float", i.toFloat()) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    Alignment.Center,
                ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
            val inv = layer.effects.getOrNull(index)?.effectProperty("invert")?.valueAt(layer.t) == "true"
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (inv) Am.Accent else Am.Card)
                    .clickable {
                        state.editSelected { current ->
                            if (current.id != layer.id) current
                            else current.withEffect(index) { it.withEffectProperty("invert", "bool", (!inv).toString(), current.t, current.snap) }
                        }
                    }.padding(horizontal = 11.dp, vertical = 6.dp),
                Alignment.Center,
            ) { Text("Invert", color = if (inv) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
        }
        DeckSliderRow("Hue Centre", deckValue(layer, index, "hueC", 210f), 0f..360f) { deckSet(state, layer, index, "hueC", "angle", it) }
        DeckSliderRow("Hue Width", deckValue(layer, index, "hueW", 40f), 0f..180f) { deckSet(state, layer, index, "hueW", "float", it) }
        DeckSliderRow("Hue Soft", deckValue(layer, index, "hueSoft", 20f), 0f..90f) { deckSet(state, layer, index, "hueSoft", "float", it) }
        DeckSliderRow("Sat Low", deckValue(layer, index, "satLo", 0.1f), 0f..1f) { deckSet(state, layer, index, "satLo", "float", it) }
        DeckSliderRow("Sat High", deckValue(layer, index, "satHi", 0.9f), 0f..1f) { deckSet(state, layer, index, "satHi", "float", it) }
        DeckSliderRow("Luma Low", deckValue(layer, index, "lumLo", 0.05f), 0f..1f) { deckSet(state, layer, index, "lumLo", "float", it) }
        DeckSliderRow("Luma High", deckValue(layer, index, "lumHi", 0.95f), 0f..1f) { deckSet(state, layer, index, "lumHi", "float", it) }
        DeckSliderRow("Matte Blur", deckValue(layer, index, "softness", 0f), 0f..12f) { deckSet(state, layer, index, "softness", "float", it) }
        DeckSliderRow("Grade Stops", deckValue(layer, index, "gradeStops", 0f), -3f..3f) { deckSet(state, layer, index, "gradeStops", "float", it) }
    }
}

private suspend fun grabFrameBitmap(context: android.content.Context, uri: String, timeMs: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        runCatching {
            val grabber = openGrabber(context, Uri.parse(openableUri(uri)))
            try {
                grabber.scaledFrame(timeMs.toLong() * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144)
            } finally {
                grabber.release()
            }
        }.getOrNull()
    }

/** Finds (or offers to add) the deck's effect on [layer]; returns its index. */
@Composable
private fun deckEffectIndex(state: EditorState, layer: Layer, key: String): Pair<Int, app.absentmotion.effects.EffectDefinition?> {
    val catalog by state.engine.effects.collectAsState()
    val definition = remember(catalog, key) { catalog.definitions.firstOrNull { it.key == key } }
    val index = layer.effects.indexOfFirst { it["id"] == definition?.id }
    return index to definition
}

private fun deckSet(state: EditorState, layer: Layer, index: Int, name: String, type: String, value: Float) {
    state.editSelected { current ->
        if (current.id != layer.id) current
        else current.withEffect(index) { it.withEffectProperty(name, type, formatFloats(floatArrayOf(value)), current.t, current.snap) }
    }
}

private fun deckValue(layer: Layer, index: Int, name: String, fallback: Float): Float =
    layer.effects.getOrNull(index)?.effectProperty(name)?.valueAt(layer.t)?.toFloatOrNull() ?: fallback

@Composable
private fun EnsureEffectRow(state: EditorState, layer: Layer, index: Int, definition: app.absentmotion.effects.EffectDefinition?, label: String): Boolean {
    if (index >= 0) return true
    if (definition == null) return false
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable {
                state.editSelected { if (it.id == layer.id) it.addEffect(definition.instance()) else it }
            }.padding(horizontal = 16.dp, vertical = 9.dp),
            Alignment.Center,
        ) { Text("ADD", color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
    }
    return false
}

@Composable
private fun CreatorPanel(state: EditorState, layer: Layer) {
    val (masterIndex, masterDef) = deckEffectIndex(state, layer, "masterwheels")
    val (lookIndex, lookDef) = deckEffectIndex(state, layer, "creativelooks")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text("MASTER WHEELS", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, masterIndex, masterDef, "Master Wheels")) {
            val wheels = listOf(
                Triple("shadows", "Shadows", 210f),
                Triple("midtones", "Midtones", 120f),
                Triple("highlights", "Highlights", 35f),
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                for ((prefix, label, defaultHue) in wheels) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ColorWheel(
                            hue = deckValue(layer, masterIndex, prefix + "Hue", defaultHue),
                            amount = deckValue(layer, masterIndex, prefix + "Amount", 0f),
                            onChange = { hue, amount ->
                                deckSet(state, layer, masterIndex, prefix + "Hue", "angle", hue)
                                deckSet(state, layer, masterIndex, prefix + "Amount", "float", amount)
                            },
                        )
                        Text(label, color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                        DeckSlider(
                            value = deckValue(layer, masterIndex, prefix + "Level", 0f),
                            range = -1f..1f,
                            onChange = { deckSet(state, layer, masterIndex, prefix + "Level", "float", it) },
                            modifier = Modifier.width(84.dp).height(22.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("CREATIVE LOOKS", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, lookIndex, lookDef, "Creative Looks")) {
            DeckSliderRow("Look", deckValue(layer, lookIndex, "look", 1f), 0f..8f) {
                deckSet(state, layer, lookIndex, "look", "float", it.roundToInt().toFloat())
            }
            Text("0 None · 1 Teal & Orange · 2 Warm Fade · 3 Cool · 4 Mono Contrast · 5 Faded · 6 Mono · 7 Golden Hour · 8 Blue", color = Am.Caption, fontSize = 10.sp)
            DeckSliderRow("Intensity", deckValue(layer, lookIndex, "intensity", 1f), 0f..1f) {
                deckSet(state, layer, lookIndex, "intensity", "float", it)
            }
        }
    }
}

@Composable
private fun WheelsPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "colorwheels")
    if (!EnsureEffectRow(state, layer, index, definition, "Color Tune")) return
    val wheels = listOf(
        Triple("lift", "Lift", Color(0xFF8FA3C7)),
        Triple("gamma", "Gamma", Color(0xFF9FBF9A)),
        Triple("gain", "Gain", Color(0xFFE8D29A)),
        Triple("offset", "Offset", Color(0xFFD8D8D8)),
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        for ((prefix, label, _) in wheels) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ColorWheel(
                    hue = deckValue(layer, index, prefix + "Hue", if (prefix == "lift") 210f else if (prefix == "gain") 35f else 0f),
                    amount = deckValue(layer, index, prefix + "Amount", if (prefix == "lift" || prefix == "gain") 0.3f else 0f),
                    onChange = { hue, amount ->
                        deckSet(state, layer, index, prefix + "Hue", "angle", hue)
                        deckSet(state, layer, index, prefix + "Amount", "float", amount)
                    },
                )
                Text(label, color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                DeckSlider(
                    value = deckValue(layer, index, prefix + "Level", 0f),
                    range = -1f..1f,
                    onChange = { deckSet(state, layer, index, prefix + "Level", "float", it) },
                    modifier = Modifier.width(84.dp).height(22.dp),
                )
            }
        }
    }
}

@Composable
private fun ColorWheel(hue: Float, amount: Float, onChange: (Float, Float) -> Unit) {
    val latest by androidx.compose.runtime.rememberUpdatedState(onChange)
    Box(Modifier.size(84.dp)) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    val d = change.position - centre
                    val radius = minOf(size.width, size.height) / 2f
                    var angle = Math.toDegrees(atan2(d.y.toDouble(), d.x.toDouble())).toFloat()
                    if (angle < 0) angle += 360f
                    val sat = (sqrt((d.x * d.x + d.y * d.y).toDouble()) / radius).toFloat().coerceIn(0f, 1f)
                    latest((angle + 90f) % 360f, sat)
                }
            },
        ) {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension / 2f
            for (i in 0 until 36) {
                drawArc(
                    color = Color.hsv(i * 10f, 1f, 1f),
                    startAngle = i * 10f - 90f,
                    sweepAngle = 9f,
                    useCenter = false,
                    topLeft = Offset(centre.x - radius, centre.y - radius),
                    size = Size(radius * 2, radius * 2),
                    style = Stroke(width = radius * 0.34f),
                )
            }
            drawCircle(Color(0x33000000), radius * 0.62f, centre)
            val rad = Math.toRadians((hue - 90).toDouble())
            val dotR = (amount.coerceIn(0f, 1f) * radius * 0.62f)
            val dot = Offset(centre.x + cos(rad).toFloat() * dotR, centre.y + sin(rad).toFloat() * dotR)
            drawCircle(Color.White, radius * 0.09f, dot)
            drawCircle(Am.Card, radius * 0.05f, dot)
        }
    }
}

@Composable
private fun LevelsPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "levels")
    if (!EnsureEffectRow(state, layer, index, definition, "Levels")) return
    Column(Modifier.fillMaxWidth().padding(end = 8.dp)) {
        DeckSliderRow("In Black", deckValue(layer, index, "inBlack", 0.1f), 0f..0.5f) { deckSet(state, layer, index, "inBlack", "float", it) }
        DeckSliderRow("In White", deckValue(layer, index, "inWhite", 0.85f), 0.5f..1f) { deckSet(state, layer, index, "inWhite", "float", it) }
        DeckSliderRow("Gamma", deckValue(layer, index, "gamma", 1f), 0.1f..3f) { deckSet(state, layer, index, "gamma", "float", it) }
        DeckSliderRow("Out Black", deckValue(layer, index, "outBlack", 0f), 0f..0.5f) { deckSet(state, layer, index, "outBlack", "float", it) }
        DeckSliderRow("Out White", deckValue(layer, index, "outWhite", 1f), 0.5f..1f) { deckSet(state, layer, index, "outWhite", "float", it) }
    }
}

@Composable
private fun MixerPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "channelmixer")
    if (!EnsureEffectRow(state, layer, index, definition, "Channel Mixer")) return
    Column(Modifier.fillMaxWidth().padding(end = 8.dp)) {
        DeckSliderRow("Gamma R", deckValue(layer, index, "gammaRed", 1f), 0.1f..3f) { deckSet(state, layer, index, "gammaRed", "float", it) }
        DeckSliderRow("Gamma G", deckValue(layer, index, "gammaGreen", 1f), 0.1f..3f) { deckSet(state, layer, index, "gammaGreen", "float", it) }
        DeckSliderRow("Gamma B", deckValue(layer, index, "gammaBlue", 1f), 0.1f..3f) { deckSet(state, layer, index, "gammaBlue", "float", it) }
        DeckSliderRow("Offset", deckValue(layer, index, "offset", 0f), -0.5f..0.5f) { deckSet(state, layer, index, "offset", "float", it) }
    }
}

@Composable
private fun DeckSliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Am.HomeInk, fontSize = 12.sp, modifier = Modifier.width(92.dp))
        DeckSlider(value, range, onChange, Modifier.weight(1f).fillMaxHeight())
        Text(
            "%.2f".format(value),
            color = Am.HomeMid, fontSize = 11.sp,
            modifier = Modifier.width(44.dp).wrapContentWidth(Alignment.End),
        )
    }
}

@Composable
private fun DeckSlider(value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val fraction = ((value - range.start) / (range.endInclusive - range.start).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
    Canvas(
        modifier.pointerInput(range) {
            detectTapGestures { at -> onChange(range.start + (at.x / size.width).coerceIn(0f, 1f) * (range.endInclusive - range.start)) }
        }.pointerInput(range) {
            detectDragGestures { change, _ -> onChange(range.start + (change.position.x / size.width).coerceIn(0f, 1f) * (range.endInclusive - range.start)) }
        },
    ) {
        val y = size.height / 2
        drawRoundRect(Am.FieldHi, Offset(0f, y - 3.dp.toPx()), Size(size.width, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
        val x = fraction * size.width
        drawRoundRect(Am.Accent, Offset(0f, y - 3.dp.toPx()), Size(x.coerceAtLeast(6.dp.toPx()), 6.dp.toPx()), CornerRadius(3.dp.toPx()))
        drawCircle(Color.White, 7.dp.toPx(), Offset(x, y))
    }
}

private data class ScopeData(
    val histR: FloatArray, val histG: FloatArray, val histB: FloatArray,
    val lumaMin: FloatArray, val lumaMax: FloatArray,
    val xy: FloatArray = FloatArray(0),
)

@Composable
internal fun ScopesPanel(state: EditorState, layer: Layer) {
    val context = LocalContext.current
    val fill = layer.mediaFill
    if (fill == null) {
        Text(stringResource(R.string.deck_select_layer), color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
        return
    }
    val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
    val scopes by produceState<ScopeData?>(null, fill.uri, mediaTime / 1000) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val grabber = openGrabber(context, Uri.parse(openableUri(fill.uri)))
                try {
                    val frame = grabber.scaledFrame(mediaTime.toLong() * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144) ?: return@runCatching null
                    computeScopes(frame).also { frame.recycle() }
                } finally {
                    grabber.release()
                }
            }.getOrNull()
        }
    }
    val data = scopes
    if (data == null) {
        Text("…", color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
        return
    }
    Row(Modifier.fillMaxWidth().height(230.dp).padding(end = 110.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.weight(1f).fillMaxHeight()) {
            drawRoundRect(Am.Card, Offset.Zero, size, CornerRadius(8.dp.toPx()))
            val bins = data.histR.size
            val maxY = (data.histR + data.histG + data.histB).maxOrNull() ?: 1f
            val drawHist = { hist: FloatArray, color: Color ->
                val path = Path()
                path.moveTo(6.dp.toPx(), size.height - 6.dp.toPx())
                for (i in 0 until bins) {
                    val x = 6.dp.toPx() + i * (size.width - 12.dp.toPx()) / bins
                    val y = size.height - 6.dp.toPx() - (hist[i] / maxY) * (size.height - 16.dp.toPx())
                    path.lineTo(x, y)
                }
                path.lineTo(size.width - 6.dp.toPx(), size.height - 6.dp.toPx())
                path.close()
                drawPath(path, color.copy(alpha = 0.55f))
            }
            drawHist(data.histR, Color(0xE6E5484D))
            drawHist(data.histG, Color(0xE650C878))
            drawHist(data.histB, Color(0xE64E9BE6))
        }
        Canvas(Modifier.weight(1f).fillMaxHeight()) {
            drawRoundRect(Am.Card, Offset.Zero, size, CornerRadius(8.dp.toPx()))
            val cols = data.lumaMin.size
            for (i in 0 until cols) {
                val x = 6.dp.toPx() + i * (size.width - 12.dp.toPx()) / cols
                val top = size.height - 6.dp.toPx() - data.lumaMax[i] * (size.height - 16.dp.toPx())
                val bottom = size.height - 6.dp.toPx() - data.lumaMin[i] * (size.height - 16.dp.toPx())
                drawLine(Color(0xFFBFE3C8), Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
            }
        }
        Canvas(Modifier.weight(1f).fillMaxHeight()) {
            drawRoundRect(Am.Card, Offset.Zero, size, CornerRadius(8.dp.toPx()))
            fun px(x: Float) = 6.dp.toPx() + x / 0.85f * (size.width - 12.dp.toPx())
            fun py(y: Float) = size.height - 6.dp.toPx() - y / 0.95f * (size.height - 12.dp.toPx())
            val locus = listOf(
                0.1741f to 0.0050f, 0.1714f to 0.0051f, 0.1644f to 0.0130f, 0.1566f to 0.0177f,
                0.0913f to 0.1327f, 0.0082f to 0.5384f, 0.0743f to 0.8338f, 0.2296f to 0.7543f,
                0.3731f to 0.6368f, 0.5122f to 0.4866f, 0.6915f to 0.3083f, 0.7260f to 0.2747f,
                0.7190f to 0.2809f, 0.7350f to 0.2650f,
            )
            val locusPath = Path()
            locus.forEachIndexed { i, (lx, ly) ->
                val point = Offset(px(lx), py(ly))
                if (i == 0) locusPath.moveTo(point.x, point.y) else locusPath.lineTo(point.x, point.y)
            }
            locusPath.close()
            drawPath(locusPath, Color.White.copy(alpha = 0.45f), style = Stroke(1.dp.toPx()))
            fun triangle(r: Offset, g: Offset, b: Offset, color: Color) {
                val path = Path().apply {
                    moveTo(px(r.x), py(r.y)); lineTo(px(g.x), py(g.y)); lineTo(px(b.x), py(b.y)); close()
                }
                drawPath(path, color, style = Stroke(1.dp.toPx()))
            }
            triangle(Offset(0.64f, 0.33f), Offset(0.30f, 0.60f), Offset(0.15f, 0.06f), Am.Accent)
            triangle(Offset(0.680f, 0.320f), Offset(0.265f, 0.690f), Offset(0.150f, 0.060f), Color.White.copy(alpha = 0.4f))
            val white = Offset(px(0.3127f), py(0.3290f))
            drawLine(Color.White, Offset(white.x - 4.dp.toPx(), white.y), Offset(white.x + 4.dp.toPx(), white.y), 1.dp.toPx())
            drawLine(Color.White, Offset(white.x, white.y - 4.dp.toPx()), Offset(white.x, white.y + 4.dp.toPx()), 1.dp.toPx())
            var i = 0
            while (i + 1 < data.xy.size) {
                drawCircle(Color(0xFFBFE3C8).copy(alpha = 0.55f), 1.6.dp.toPx(), Offset(px(data.xy[i]), py(data.xy[i + 1])))
                i += 2
            }
        }
    }
}

private fun computeScopes(bitmap: Bitmap): ScopeData {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    val bins = 64
    val histR = FloatArray(bins); val histG = FloatArray(bins); val histB = FloatArray(bins)
    val cols = 96
    val lumaMin = FloatArray(cols) { 1f }
    val lumaMax = FloatArray(cols)
    val xy = ArrayList<Float>()
    for (y in 0 until h) {
        for (x in 0 until w) {
            val c = pixels[y * w + x]
            val r = (c shr 16 and 0xFF) / 255f
            val g = (c shr 8 and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            histR[(r * (bins - 1)).roundToInt()]++
            histG[(g * (bins - 1)).roundToInt()]++
            histB[(b * (bins - 1)).roundToInt()]++
            val ci = (x * cols / w).coerceIn(0, cols - 1)
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            if (luma < lumaMin[ci]) lumaMin[ci] = luma
            if (luma > lumaMax[ci]) lumaMax[ci] = luma
            if ((y * w + x) % 13 == 0) {
                val lr = r.pow(2.2f); val lg = g.pow(2.2f); val lb = b.pow(2.2f)
                val xx = lr * 0.4124f + lg * 0.3576f + lb * 0.1805f
                val yy = lr * 0.2126f + lg * 0.7152f + lb * 0.0722f
                val zz = lr * 0.0193f + lg * 0.1192f + lb * 0.9505f
                val sum = xx + yy + zz
                if (sum > 0.0001f) { xy += xx / sum; xy += yy / sum }
            }
        }
    }
    return ScopeData(histR, histG, histB, lumaMin, lumaMax, xy.toFloatArray())
}

// ------------------------------------------------------------------ Audio

@Composable
private fun AudioDeck(state: EditorState, modifier: Modifier = Modifier) {
    // Every layer is listed (like Resolve's track headers); only audio/video
    // layers carry a gain fader, the rest are shown disabled.
    val tracks = state.scene.layers
    var previousGain by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    Column(modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = 110.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("FAIRLIGHT", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.deck_audio), color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        if (tracks.isEmpty()) {
            Text(stringResource(R.string.deck_no_audio), color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
            return@Column
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tracks.forEachIndexed { index, track ->
                val selected = state.selectedId == track.id
                val capable = track.kind == "audio" || track.mediaFill?.video == true
                val gain = track.gain
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Am.Card else Am.Card.copy(alpha = 0.65f))
                        .border(if (selected) 1.dp else 0.dp, if (selected) Am.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { state.selectedId = track.id }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(width = 22.dp, height = 18.dp).clip(RoundedCornerShape(4.dp)).background(Am.AudioBar), Alignment.Center) {
                        Text("A${index + 1}", color = Am.OnAudioBar, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        track.label.ifBlank { "A${index + 1}" },
                        color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        modifier = Modifier.width(130.dp),
                    )
                    if (capable) {
                        DeckSlider(
                            value = gain,
                            range = 0f..MAX_GAIN,
                            onChange = { if (state.selectedId == track.id) state.setGain(it) },
                            modifier = Modifier.weight(1f).height(26.dp),
                        )
                    } else {
                        Box(Modifier.weight(1f).height(26.dp), Alignment.Center) {
                            Text("—", color = Am.HomeMid, fontSize = 12.sp)
                        }
                    }
                    Text(
                        "${(gain * 100).roundToInt()}%",
                        color = Am.HomeMid, fontSize = 11.sp,
                        modifier = Modifier.width(46.dp).wrapContentWidth(Alignment.End),
                    )
                    val muted = gain <= 0f
                    if (capable) Box(
                        Modifier.clip(RoundedCornerShape(4.dp)).background(if (muted) Color(0xFFE5484D) else Am.HomeBg)
                            .clickable {
                                state.selectedId = track.id
                                if (muted) state.setGain(previousGain[track.id] ?: 1f)
                                else {
                                    previousGain = previousGain + (track.id to gain)
                                    state.setGain(0f)
                                }
                            }.padding(horizontal = 8.dp, vertical = 4.dp),
                        Alignment.Center,
                    ) { Text("M", color = if (muted) Color.White else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
            }
            FairlightExtras(state)
        }
    }
}

// ---------------------------------------------------------------- Curves / Warper / Space / Film

@Composable
private fun CurvesPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "curves")
    Column(Modifier.fillMaxWidth()) {
        Text("CURVES", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (!EnsureEffectRow(state, layer, index, definition, "Curves")) return
        val modes = listOf("Custom", "Hue→Hue", "Hue→Sat", "Hue→Luma", "Luma→Sat", "Sat→Sat")
        val channels = listOf("Luma", "Red", "Green", "Blue")
        val modeV = deckValue(layer, index, "mode", 0f).roundToInt()
        val channelV = deckValue(layer, index, "channel", 0f).roundToInt()
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            modes.forEachIndexed { i, label ->
                val on = modeV == i
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                        .clickable { deckSet(state, layer, index, "mode", "float", i.toFloat()) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    Alignment.Center,
                ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
        }
        if ((modeV == 0)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                channels.forEachIndexed { i, label ->
                    val on = channelV == i
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                            .clickable { deckSet(state, layer, index, "channel", "float", i.toFloat()) }
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        Alignment.Center,
                    ) { Text(label, color = if (on) Am.OnAccent else Am.HomeInk, fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false) }
                }
            }
        }
        val ys = FloatArray(5) { deckValue(layer, index, "y$it", it / 4f) }
        Canvas(
            Modifier.fillMaxWidth().height(150.dp).padding(end = 120.dp)
                .pointerInput(index) {
                    detectDragGestures { change, _ ->
                        val fx = (change.position.x / size.width).coerceIn(0f, 1f)
                        val fy = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                        val nearest = (0..4).minByOrNull { kotlin.math.abs(it / 4f - fx) } ?: 2
                        deckSet(state, layer, index, "y$nearest", "float", fy.coerceIn(0f, 1f))
                    }
                },
        ) {
            drawRoundRect(Am.Card, Offset.Zero, size, CornerRadius(8.dp.toPx()))
            val stepX = size.width / 4f
            for (i in 0..4) {
                drawLine(Am.FieldHi.copy(alpha = 0.5f), Offset(stepX * i, 6.dp.toPx()), Offset(stepX * i, size.height - 6.dp.toPx()), 1.dp.toPx())
                drawLine(Am.FieldHi.copy(alpha = 0.5f), Offset(6.dp.toPx(), size.height * i / 4f), Offset(size.width - 6.dp.toPx(), size.height * i / 4f), 1.dp.toPx())
            }
            val path = Path()
            for (i in 0..40) {
                val x = i / 40f
                val seg = minOf((x * 4).toInt(), 3)
                val f = x * 4 - seg
                val y = ys[seg] * (1 - f) + ys[seg + 1] * f
                val px = 6.dp.toPx() + x * (size.width - 12.dp.toPx())
                val py = size.height - 6.dp.toPx() - y * (size.height - 12.dp.toPx())
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, Am.Accent, style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
            for (i in 0..4) {
                val px = 6.dp.toPx() + (i / 4f) * (size.width - 12.dp.toPx())
                val py = size.height - 6.dp.toPx() - ys[i] * (size.height - 12.dp.toPx())
                drawCircle(Color.White, 6.dp.toPx(), Offset(px, py))
                drawCircle(Am.Accent, 3.5.dp.toPx(), Offset(px, py))
            }
        }
        Text("Drag points to reshape the curve.", color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun WarperPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "colorwarper")
    Column(Modifier.fillMaxWidth()) {
        Text("COLOR WARP", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (!EnsureEffectRow(state, layer, index, definition, "Color Warper")) return
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ColorWheel(
                    hue = deckValue(layer, index, "hueC", 150f),
                    amount = deckValue(layer, index, "amount", 0.7f),
                    onChange = { hue, amount ->
                        deckSet(state, layer, index, "hueC", "angle", hue)
                        deckSet(state, layer, index, "amount", "float", amount)
                    },
                )
                Text("Centre", color = Am.HomeInk, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ColorWheel(
                    hue = deckValue(layer, index, "pinHue", 25f),
                    amount = 0.3f,
                    onChange = { hue, _ -> deckSet(state, layer, index, "pinHue", "angle", hue) },
                )
                Text("Pin (protected)", color = Am.HomeInk, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        DeckSliderRow("Hue Shift", deckValue(layer, index, "hueShift", 20f), -180f..180f) { deckSet(state, layer, index, "hueShift", "angle", it) }
        DeckSliderRow("Sat Shift", deckValue(layer, index, "satShift", 0.1f), -1f..1f) { deckSet(state, layer, index, "satShift", "float", it) }
        DeckSliderRow("Pin Width", deckValue(layer, index, "pinWidth", 18f), 0f..90f) { deckSet(state, layer, index, "pinWidth", "float", it) }
    }
}

@Composable
private fun SpacePanel(state: EditorState, layer: Layer) {
    val (manageIndex, manageDef) = deckEffectIndex(state, layer, "colormanage")
    val (logIndex, logDef) = deckEffectIndex(state, layer, "cameralog")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text("COLOR SPACE", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, manageIndex, manageDef, "Color Manage")) {
            DeckSliderRow("From", deckValue(layer, manageIndex, "fromSpace", 0f), 0f..2f) { deckSet(state, layer, manageIndex, "fromSpace", "float", it.roundToInt().toFloat()) }
            DeckSliderRow("To", deckValue(layer, manageIndex, "toSpace", 1f), 0f..2f) { deckSet(state, layer, manageIndex, "toSpace", "float", it.roundToInt().toFloat()) }
            Text("0 Rec.709 · 1 Display P3 · 2 Rec.2020", color = Am.Caption, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text("CAMERA LOG DECODE", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, logIndex, logDef, "Camera Log Decode")) {
            DeckSliderRow("Source", deckValue(layer, logIndex, "source", 0f), 0f..5f) { deckSet(state, layer, logIndex, "source", "float", it.roundToInt().toFloat()) }
            DeckSliderRow("Exposure", deckValue(layer, logIndex, "exposure", 0f), -3f..3f) { deckSet(state, layer, logIndex, "exposure", "float", it) }
            Text("0 S-Log3 · 1 LogC3 · 2 RED Log3G10 · 3 V-Log · 4 DJI D-Log · 5 Apple Log", color = Am.Caption, fontSize = 10.sp)
        }
    }
}

@Composable
private fun FilmPanel(state: EditorState, layer: Layer) {
    val (filmIndex, filmDef) = deckEffectIndex(state, layer, "filmlook")
    val (motionIndex, motionDef) = deckEffectIndex(state, layer, "motionfx")
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text("FILM LOOK", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, filmIndex, filmDef, "Film Look")) {
            DeckSliderRow("Grain", deckValue(layer, filmIndex, "grain", 0.12f), 0f..1f) { deckSet(state, layer, filmIndex, "grain", "float", it) }
            DeckSliderRow("Grain Size", deckValue(layer, filmIndex, "grainSize", 1.4f), 0.5f..5f) { deckSet(state, layer, filmIndex, "grainSize", "float", it) }
            DeckSliderRow("Halation", deckValue(layer, filmIndex, "halation", 0.4f), 0f..1f) { deckSet(state, layer, filmIndex, "halation", "float", it) }
            DeckSliderRow("Bleach", deckValue(layer, filmIndex, "bleach", 0.3f), 0f..1f) { deckSet(state, layer, filmIndex, "bleach", "float", it) }
            DeckSliderRow("Vignette", deckValue(layer, filmIndex, "vignette", 0.25f), 0f..1f) { deckSet(state, layer, filmIndex, "vignette", "float", it) }
        }
        Spacer(Modifier.height(10.dp))
        Text("MOTION FX", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        if (EnsureEffectRow(state, layer, motionIndex, motionDef, "Motion FX")) {
            DeckSliderRow("NR Strength", deckValue(layer, motionIndex, "nrStrength", 0.4f), 0f..1f) { deckSet(state, layer, motionIndex, "nrStrength", "float", it) }
            DeckSliderRow("Motion Blur", deckValue(layer, motionIndex, "blurAmount", 0f), 0f..1f) { deckSet(state, layer, motionIndex, "blurAmount", "float", it) }
            DeckSliderRow("Blur Angle", deckValue(layer, motionIndex, "blurAngle", 0f), 0f..360f) { deckSet(state, layer, motionIndex, "blurAngle", "angle", it) }
        }
    }
}

// ---------------------------------------------------------------- Mixer strips (landscape)

/** Vertical channel strips for the landscape Audio page: one fader + mute
 *  per capable track, wired to the same gain state as the Audio deck. */
@Composable
internal fun MixerStrips(state: EditorState) {
    val tracks = state.scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }
    var previousGain by remember { mutableStateOf<Map<Long, Float>>(emptyMap()) }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IconMixer, null, Modifier.size(18.dp), tint = Am.Accent)
            Spacer(Modifier.width(6.dp))
            Text("Mixer", color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        if (tracks.isEmpty()) {
            Text(stringResource(R.string.deck_no_audio), color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            tracks.forEachIndexed { index, track ->
                val selected = state.selectedId == track.id
                val gain = track.gain
                Column(
                    Modifier.width(66.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Am.Card else Am.Card.copy(alpha = 0.65f))
                        .border(if (selected) 1.dp else 0.dp, if (selected) Am.Accent else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { state.selectedId = track.id }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("A${index + 1}", color = Am.HomeMid, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(
                        track.label.ifBlank { "A${index + 1}" },
                        color = Am.HomeInk, fontSize = 10.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Box(Modifier.height(168.dp).width(40.dp), Alignment.Center) {
                        androidx.compose.material3.Slider(
                            value = gain.coerceIn(0f, MAX_GAIN),
                            onValueChange = { if (state.selectedId == track.id) state.setGain(it) },
                            valueRange = 0f..MAX_GAIN,
                            modifier = Modifier.rotate(-90f).width(160.dp),
                        )
                    }
                    Text("${(gain * 100).roundToInt()}%", color = Am.HomeMid, fontSize = 10.sp)
                    val muted = gain <= 0f
                    Box(
                        Modifier.padding(top = 4.dp).clip(RoundedCornerShape(4.dp))
                            .background(if (muted) Color(0xFFE5484D) else Am.HomeBg)
                            .clickable {
                                state.selectedId = track.id
                                if (muted) state.setGain(previousGain[track.id] ?: 1f)
                                else {
                                    previousGain = previousGain + (track.id to gain)
                                    state.setGain(0f)
                                }
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                        Alignment.Center,
                    ) { Text("M", color = if (muted) Color.White else Am.HomeInk, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.width(6.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- Fairlight extras

@Composable
private fun FairlightExtras(state: EditorState) {
    val track = state.selectedLayer?.takeIf { it.kind == "audio" || it.mediaFill?.video == true }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text("FAIRLIGHT FX — selected track", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        if (track == null) {
            Text("Select an audio or video track above", color = Am.HomeMid, fontSize = 12.sp)
        } else {
            val current = track.audioEffects
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (kind in listOf(FxKind.Eq, FxKind.HighPass, FxKind.Compressor, FxKind.Gate, FxKind.Reverb, FxKind.Echo, FxKind.DeHum)) {
                    val on = current.any { it.kind == kind }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(if (on) Am.Accent else Am.Card)
                            .clickable {
                                state.editSelected { layer ->
                                    val fx = layer.audioEffects
                                    if (fx.any { it.kind == kind }) layer.withAudioEffects(fx.filterNot { it.kind == kind })
                                    else if (fx.fits(kind)) layer.withAudioEffects(fx + AudioFx.of(kind))
                                    else layer
                                }
                            }.padding(horizontal = 12.dp, vertical = 7.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            stringResource(kind.label),
                            color = if (on) Am.OnAccent else Am.HomeInk,
                            fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, kinds) in listOf(
                    "Dialogue Leveler" to listOf(FxKind.Compressor),
                    "Vocal Chain" to listOf(FxKind.HighPass, FxKind.Compressor, FxKind.Eq),
                )) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                            .clickable {
                                state.editSelected { layer ->
                                    var fx = layer.audioEffects
                                    for (kind in kinds) if (fx.none { it.kind == kind } && fx.fits(kind)) fx = fx + AudioFx.of(kind)
                                    layer.withAudioEffects(fx)
                                }
                            }.padding(horizontal = 12.dp, vertical = 7.dp),
                        Alignment.Center,
                    ) { Text(label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
                }
            }
            Spacer(Modifier.height(6.dp))
            var loudnessText by remember(track.id) { mutableStateOf("") }
            var analysing by remember(track.id) { mutableStateOf(false) }
            val loudScope = androidx.compose.runtime.rememberCoroutineScope()
            val loudContext = LocalContext.current
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                        .clickable(enabled = !analysing) {
                            val fill = track.mediaFill
                            if (fill != null) {
                                analysing = true
                                loudScope.launch(Dispatchers.IO) {
                                    val text = runCatching {
                                        app.absentmotion.audio.Loudness.analyseText(
                                            loudContext,
                                            Uri.parse(openableUri(fill.uri)),
                                        )
                                    }.getOrDefault("Loudness unavailable for this file")
                                    withContext(Dispatchers.Main) {
                                        analysing = false
                                        loudnessText = text
                                    }
                                }
                            }
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) { Text(if (analysing) "Analysing…" else "Analyse loudness", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
                if (loudnessText.isNotBlank()) {
                    Text(loudnessText, color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(start = 10.dp), maxLines = 2)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BusSection(state)
        Spacer(Modifier.height(12.dp))
        MidiSection(state)
    }
}

@Composable
private fun BusSection(state: EditorState) {
    val buses = listOf("Main", "Dialogue", "Music", "M&E")
    val encoded = state.scene.node["fairlightBuses"] ?: ""
    fun busGain(name: String): Float =
        encoded.split(',').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.toFloatOrNull() ?: 1f
    fun setBus(name: String, value: Float) {
        val next = buses.joinToString(",") { b -> "$b=${if (b == name) value else busGain(b)}" }
        state.edit { Scene(it.node.with("fairlightBuses", next)) }
    }
    Text("BUSES / VCA", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    for (bus in buses) {
        DeckSliderRow(bus, busGain(bus), 0f..2f) { setBus(bus, it) }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                .clickable {
                    state.edit { scene ->
                        var next = scene
                        for (track in scene.layers.filter { it.kind == "audio" || it.mediaFill?.video == true }) {
                            val label = track.label.lowercase()
                            val bus = when {
                                "dialog" in label || "voice" in label || "vocal" in label -> "Dialogue"
                                "music" in label -> "Music"
                                "sfx" in label || "effect" in label || "m&e" in label -> "M&E"
                                else -> "Main"
                            }
                            val g = (track.gain * busGain(bus)).coerceIn(0f, MAX_GAIN)
                            next = next.update(track.id) { it.withValue(app.absentmotion.audio.GainRef, formatFloats(floatArrayOf(g))) }
                        }
                        next
                    }
                }.padding(horizontal = 14.dp, vertical = 8.dp),
            Alignment.Center,
        ) { Text("Apply bus gains to tracks", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
    }
    Text(
        "Bus gains multiply their tracks when applied (dialogue/voice, music and sfx/effect names route automatically).",
        color = Am.Caption, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 4.dp),
    )
}

@Suppress("DEPRECATION")
@Composable
private fun MidiSection(state: EditorState) {
    val context = LocalContext.current
    var devices by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var device by remember { mutableStateOf<android.media.midi.MidiDevice?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { runCatching { device?.close() } }
    }
    Text("MIDI / MCU", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                .clickable {
                    val manager = context.getSystemService(android.media.midi.MidiManager::class.java)
                    val infos = manager?.devices?.toList().orEmpty()
                    devices = infos.map { it.properties.getString(android.media.midi.MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device" }
                    status = if (devices.isEmpty()) "No MIDI devices found" else "${devices.size} device(s) found"
                    val first = infos.firstOrNull()
                    if (first != null && manager != null) {
                        val receiver = object : android.media.midi.MidiReceiver() {
                            override fun onSend(bytes: ByteArray, offset: Int, count: Int, timestamp: Long) {
                                if (count < 3) return
                                val statusByte = bytes[offset].toInt() and 0xFF
                                val cmd = statusByte and 0xF0
                                val data1 = bytes[offset + 1].toInt() and 0x7F
                                val data2 = bytes[offset + 2].toInt() and 0x7F
                                scope.launch(Dispatchers.Main) {
                                    when (cmd) {
                                        0xB0 -> if (data1 == 1 || data1 == 7 || data1 == 11) {
                                            state.setGain(data2 / 127f * MAX_GAIN)
                                        }
                                        0x90 -> if (data1 == 60 && data2 > 0) state.playing = !state.playing
                                    }
                                }
                            }
                        }
                        manager.openDevice(first, { opened ->
                            device = opened
                            if (opened != null) {
                                runCatching { opened.openOutputPort(0)?.connect(receiver) }
                                status = "Connected — faders/transport mapped"
                            } else {
                                status = "Could not open device"
                            }
                        }, null)
                    }
                }.padding(horizontal = 14.dp, vertical = 8.dp),
            Alignment.Center,
        ) { Text(if (device == null) "Connect MIDI" else "Reconnect", color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        if (status.isNotBlank()) Text(status, color = Am.Caption, fontSize = 11.sp, maxLines = 1)
    }
    if (devices.isNotEmpty()) {
        Text(devices.joinToString(" · "), color = Am.Caption, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
    Text(
        "CC 1/7/11 drive the selected track gain; note C4 toggles play.",
        color = Am.Caption, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp),
    )
}

// ---------------------------------------------------------------- Node graph

private data class GraphNode(val effectIndex: Int, val id: String, val label: String, val col: Int, val row: Int, val panel: Int?)

private fun graphLayout(layer: Layer): List<GraphNode> {
    val out = ArrayList<GraphNode>()
    var col = 0
    var row = 0
    for ((index, effect) in layer.effects.withIndex()) {
        val id = effect["id"] ?: continue
        when (id) {
            "absent.nodeparallelstart" -> {
                out += GraphNode(index, id, "PARALLEL", col, row, null)
                row++
            }
            "absent.nodelayer" -> {
                val endCol = (out.maxOfOrNull { it.col } ?: col) + 1
                out += GraphNode(index, id, "LAYER MIX", endCol, 0, null)
                col = endCol + 1
                row = 0
            }
            "absent.nodeoutside" -> {
                out += GraphNode(index, id, "OUTSIDE", col, row, null)
                col++
            }
            else -> {
                val panel = ColorNodePanels[id]?.first
                val label = ColorNodePanels[id]?.second ?: id.removePrefix("absent.").replaceFirstChar { it.uppercase() }
                out += GraphNode(index, id, label, col, row, panel)
                col++
            }
        }
    }
    return out
}

private fun insertEffectNode(state: EditorState, layer: Layer, afterIndex: Int, node: app.absentmotion.model.XmlNode) {
    state.editSelected { current ->
        if (current.id != layer.id) current else {
            val children = current.node.children.toMutableList()
            val effectPositions = children.indices.filter { children[it].name == "effect" }
            val at = if (afterIndex < 0 || afterIndex >= effectPositions.size) children.size else effectPositions[afterIndex] + 1
            children.add(at.coerceIn(0, children.size), node)
            current.copy(node = current.node.copy(children = children))
        }
    }
}

@Composable
private fun NodeGraphPanel(state: EditorState, layer: Layer, onJump: (Int) -> Unit) {
    val catalog by state.engine.effects.collectAsState()
    var selected by remember(layer.id) { mutableStateOf(-1) }
    val nodes = remember(layer.effects) { graphLayout(layer) }
    Column(Modifier.fillMaxWidth()) {
        Text("NODE GRAPH — serial chain, parallel branches, layer mixer", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(168.dp).padding(end = 110.dp)) {
            Canvas(
                Modifier.fillMaxSize().pointerInput(nodes) {
                    detectTapGestures { at ->
                        val cellW = 92.dp.toPx(); val cellH = 36.dp.toPx(); val gapX = 12.dp.toPx(); val gapY = 10.dp.toPx()
                        val hit = nodes.firstOrNull { node ->
                            val x = node.col * (cellW + gapX); val y = node.row * (cellH + gapY)
                            at.x in x..x + cellW && at.y in y..y + cellH
                        }
                        if (hit != null) {
                            selected = hit.effectIndex
                            state.effectIndex = hit.effectIndex
                            hit.panel?.let(onJump)
                        }
                    }
                },
            ) {
                val cellW = 92.dp.toPx(); val cellH = 36.dp.toPx(); val gapX = 12.dp.toPx(); val gapY = 10.dp.toPx()
                // wires: horizontal links along each row + convergence to layer nodes
                for (node in nodes) {
                    val x = node.col * (cellW + gapX); val y = node.row * (cellH + gapY)
                    val isMarker = node.id == "absent.nodeparallelstart" || node.id == "absent.nodelayer" || node.id == "absent.nodeoutside"
                    drawRoundRect(
                        if (node.effectIndex == selected) Am.Accent else if (isMarker) Am.FieldHi else Am.Card,
                        Offset(x, y), Size(cellW, cellH), CornerRadius(8.dp.toPx()),
                    )
                    drawContext.canvas.nativeCanvas.apply {
                        val paint = android.graphics.Paint().apply {
                            color = if (node.effectIndex == selected) android.graphics.Color.WHITE else android.graphics.Color.LTGRAY
                            textSize = 10.dp.toPx()
                            isAntiAlias = true
                            textAlign = android.graphics.Paint.Align.CENTER
                        }
                        drawText(node.label.take(12), x + cellW / 2, y + cellH / 2 + 4.dp.toPx(), paint)
                    }
                }
                for (node in nodes) {
                    val next = nodes.firstOrNull { it.col == node.col + 1 && it.row == node.row }
                    if (next != null) {
                        val y1 = node.row * (cellH + gapY) + cellH / 2
                        drawLine(
                            Am.HomeMid,
                            Offset(node.col * (cellW + gapX) + cellW, y1),
                            Offset(next.col * (cellW + gapX), y1),
                            1.5.dp.toPx(),
                        )
                    }
                }
                for (node in nodes.filter { it.id == "absent.nodelayer" }) {
                    for (branch in nodes.filter { it.row > 0 && it.col < node.col }) {
                        val x1 = branch.col * (cellW + gapX) + cellW
                        val y1 = branch.row * (cellH + gapY) + cellH / 2
                        val x2 = node.col * (cellW + gapX)
                        val y2 = node.row * (cellH + gapY) + cellH / 2
                        drawLine(Am.HomeMid.copy(alpha = 0.6f), Offset(x1, y1), Offset(x2, y2), 1.dp.toPx())
                    }
                }
            }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val canMove = selected >= 0
            for ((label, delta) in listOf("◀" to -1, "▶" to 1)) {
                Box(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(if (canMove) Am.Card else Am.Card.copy(alpha = 0.5f))
                        .clickable(enabled = canMove) {
                            state.editSelected { current ->
                                if (current.id != layer.id) current
                                else current.moveEffect(selected, (selected + delta).coerceIn(0, current.effects.lastIndex))
                            }
                        }.padding(horizontal = 14.dp, vertical = 7.dp),
                    Alignment.Center,
                ) { Text(label, color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(if (canMove) Color(0xFFE5484D) else Am.Card.copy(alpha = 0.5f))
                    .clickable(enabled = canMove) {
                        state.editSelected { current ->
                            if (current.id != layer.id) current else current.removeEffect(selected)
                        }
                        selected = -1
                    }.padding(horizontal = 14.dp, vertical = 7.dp),
                Alignment.Center,
            ) { Text("Delete node", color = if (canMove) Color.White else Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(8.dp))
        Text("ADD NODE", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val catalogDef = { key: String -> catalog.definitions.firstOrNull { it.key == key } }
            val adds = listOf(
                "Wheels" to "colorwheels", "Levels" to "levels", "Mixer" to "channelmixer",
                "HDR" to "exposure", "Key" to "qualifier", "Curves" to "curves", "Warp" to "colorwarper",
                "Space" to "colormanage", "Log" to "cameralog", "Film" to "filmlook", "Motion" to "motionfx",
                "Master" to "masterwheels", "Looks" to "creativelooks", "LUT" to "lutapply",
            )
            for ((label, key) in adds) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                        .clickable {
                            val def = catalogDef(key) ?: return@clickable
                            insertEffectNode(state, layer, selected, def.instance())
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) { Text("+" + label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
            for ((label, channel) in listOf("Split R" to 0f, "Split G" to 1f, "Split B" to 2f)) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                        .clickable {
                            val def = catalogDef("nodesplit") ?: return@clickable
                            state.editSelected { current ->
                                if (current.id != layer.id) current else {
                                    val added = current.addEffect(def.instance())
                                    val at = added.effects.indexOfLast { it["id"] == def.id }
                                    if (at < 0) added else added.withEffect(at) {
                                        it.withEffectProperty("channel", "float", formatFloats(floatArrayOf(channel)), added.t, added.snap)
                                    }
                                }
                            }
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) { Text("+" + label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
            for ((label, markerId) in listOf("+Parallel" to "absent.nodeparallelstart", "+Layer Mix" to "absent.nodelayer", "+Outside" to "absent.nodeoutside")) {
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Am.Card)
                        .clickable {
                            val node = app.absentmotion.model.XmlNode(
                                "effect",
                                linkedMapOf("id" to markerId, "hidden" to "false"),
                                listOf(
                                    app.absentmotion.model.XmlNode("property", mapOf("name" to "mode", "type" to "float", "value" to "0")),
                                    app.absentmotion.model.XmlNode("property", mapOf("name" to "opacity", "type" to "float", "value" to "1")),
                                ),
                            )
                            insertEffectNode(state, layer, selected, node)
                        }.padding(horizontal = 12.dp, vertical = 7.dp),
                    Alignment.Center,
                ) { Text(label, color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, softWrap = false) }
            }
        }
        if (nodes.isEmpty()) {
            Text("No color nodes yet — add one above.", color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

// ---------------------------------------------------------------- LUT browser

private fun parseCube(text: String): Pair<Int, FloatArray>? {
    var size = 0
    val values = ArrayList<Float>()
    for (line in text.lineSequence()) {
        val trimmed = line.trim()
        when {
            trimmed.startsWith("LUT_3D_SIZE") -> size = trimmed.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
            trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("TITLE") ||
                trimmed.startsWith("DOMAIN_") || trimmed.startsWith("LUT_1D") -> Unit
            else -> {
                val parts = trimmed.split(Regex("\\s+"))
                if (parts.size == 3) {
                    val rgb = parts.mapNotNull { it.toFloatOrNull() }
                    if (rgb.size == 3) values.addAll(rgb)
                }
            }
        }
    }
    if (size <= 0) {
        val n = kotlin.math.cbrt((values.size / 3).toDouble()).roundToInt()
        if (n * n * n * 3 != values.size) return null
        size = n
    }
    if (values.size != size * size * size * 3) return null
    return size to values.toFloatArray()
}

private fun applyCube(data: FloatArray, size: Int, bitmap: Bitmap): Bitmap {
    val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    fun lut(r: Float, g: Float, b: Float): FloatArray {
        fun axis(v: Float) = (v.coerceIn(0f, 1f) * (size - 1)).let { it to (it - kotlin.math.floor(it)) }
        val (rf, rt) = axis(r); val (gf, gt) = axis(g); val (bf, bt) = axis(b)
        val r0 = kotlin.math.floor(rf).toInt(); val g0 = kotlin.math.floor(gf).toInt(); val b0 = kotlin.math.floor(bf).toInt()
        val r1 = minOf(r0 + 1, size - 1); val g1 = minOf(g0 + 1, size - 1); val b1 = minOf(b0 + 1, size - 1)
        fun sample(rr: Int, gg: Int, bb: Int, channel: Int) =
            data[((bb * size + gg) * size + rr) * 3 + channel]
        val result = FloatArray(3)
        for (channel in 0..2) {
            val c00 = sample(r0, g0, b0, channel) * (1 - rt) + sample(r1, g0, b0, channel) * rt
            val c10 = sample(r0, g1, b0, channel) * (1 - rt) + sample(r1, g1, b0, channel) * rt
            val c01 = sample(r0, g0, b1, channel) * (1 - rt) + sample(r1, g0, b1, channel) * rt
            val c11 = sample(r0, g1, b1, channel) * (1 - rt) + sample(r1, g1, b1, channel) * rt
            val c0 = c00 * (1 - gt) + c10 * gt
            val c1 = c01 * (1 - gt) + c11 * gt
            result[channel] = c0 * (1 - bt) + c1 * bt
        }
        return result
    }
    for (i in pixels.indices) {
        val c = pixels[i]
        val graded = lut(
            (c shr 16 and 0xFF) / 255f, (c shr 8 and 0xFF) / 255f, (c and 0xFF) / 255f,
        )
        pixels[i] = (c and 0xFF000000.toInt()) or
            ((graded[0].coerceIn(0f, 1f) * 255).roundToInt() shl 16) or
            ((graded[1].coerceIn(0f, 1f) * 255).roundToInt() shl 8) or
            (graded[2].coerceIn(0f, 1f) * 255).roundToInt()
    }
    out.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return out
}

@Composable
private fun LutPanel(state: EditorState, layer: Layer) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var lut by remember(layer.id) { mutableStateOf<Pair<Int, FloatArray>?>(null) }
    var lutName by remember(layer.id) { mutableStateOf("") }
    var preview by remember(layer.id) { mutableStateOf<Pair<Bitmap, Bitmap>?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val text = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()
                val parsed = text?.let(::parseCube)
                withContext(Dispatchers.Main) {
                    if (parsed != null) {
                        lut = parsed
                        lutName = uri.lastPathSegment?.substringAfterLast('/') ?: "LUT"
                        // preview on the current frame
                        val fill = layer.mediaFill
                        if (fill != null) {
                            scope.launch(Dispatchers.IO) {
                                val mediaTime = (fill.inTime + (state.timeMs - layer.startTime)).coerceAtLeast(0)
                                val frame = grabFrameBitmap(context, fill.uri, mediaTime)
                                if (frame != null) {
                                    val small = Bitmap.createScaledBitmap(frame, 96, 96, true)
                                    val graded = applyCube(parsed.second, parsed.first, small)
                                    withContext(Dispatchers.Main) { preview = small to graded }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Text("3D LUT BROWSER", color = Am.HomeMid, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                    .clickable { picker.launch("*/*") }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) { Text("Pick .cube", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            if (lutName.isNotBlank()) Text(lutName, color = Am.HomeInk, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
        }
        preview?.let { (before, after) ->
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.Image(before.asImageBitmap(), null, Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                androidx.compose.foundation.Image(after.asImageBitmap(), null, Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
        }
        val parsed = lut
        if (parsed != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                    .clickable {
                        scope.launch(Dispatchers.IO) {
                            val (size, data) = parsed
                            val atlas = Bitmap.createBitmap(size * size, size, Bitmap.Config.ARGB_8888)
                            val pixels = IntArray(size * size * size)
                            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                                val base = ((b * size + g) * size + r) * 3
                                pixels[g * (size * size) + b * size + r] = (0xFF shl 24) or
                                    ((data[base].coerceIn(0f, 1f) * 255).roundToInt() shl 16) or
                                    ((data[base + 1].coerceIn(0f, 1f) * 255).roundToInt() shl 8) or
                                    (data[base + 2].coerceIn(0f, 1f) * 255).roundToInt()
                            }
                            atlas.setPixels(pixels, 0, size * size, 0, 0, size * size, size)
                            val dir = java.io.File(context.filesDir, "am-effects/textures").apply { mkdirs() }
                            java.io.File(dir, "lut-current.png").outputStream().use { atlas.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            withContext(Dispatchers.Main) {
                                state.engine.relabelEffects(context)
                                val definition = state.engine.effects.value.definitions.firstOrNull { it.id == "absent.lutapply" }
                                if (definition != null) {
                                    state.editSelected { current ->
                                        if (current.id != layer.id) current else {
                                            val existing = current.effects.indexOfFirst { it["id"] == definition.id }
                                            val withFx = if (existing >= 0) current else current.addEffect(definition.instance())
                                            val at = withFx.effects.indexOfLast { it["id"] == definition.id }
                                            if (at < 0) withFx else withFx.withEffect(at) {
                                                it.withEffectProperty("lutsize", "float", formatFloats(floatArrayOf(size.toFloat())), withFx.t, withFx.snap)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                Alignment.Center,
            ) { Text("Apply LUT (${parsed.first}³)", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
        Text(
            "Preview is a true trilinear evaluation of your .cube on the current frame; Apply writes a 33-style atlas (any size) the lutapply effect samples.",
            color = Am.Caption, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

