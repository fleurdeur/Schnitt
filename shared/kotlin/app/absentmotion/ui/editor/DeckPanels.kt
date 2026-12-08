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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.audio.MAX_GAIN
import app.absentmotion.audio.gain
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.setGain
import app.absentmotion.library.openableUri
import app.absentmotion.media.openGrabber
import app.absentmotion.model.Layer
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.model.formatFloats
import app.absentmotion.model.removeEffect
import app.absentmotion.model.valueAt
import app.absentmotion.model.withEffect
import app.absentmotion.model.withEffectProperty
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.cos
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
internal fun TimelineDeckContent(state: EditorState, modifier: Modifier = Modifier, layers: @Composable () -> Unit) {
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
        TimelineDeckBar(state, Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 8.dp))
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
    "absent.chromakey" to (4 to "KEY"),
)

@Composable
private fun ColorDeck(state: EditorState, modifier: Modifier = Modifier) {
    var panel by remember { mutableStateOf(0) }
    val layer = state.selectedLayer
    Column(modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(end = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val names = listOf("WHEELS", "LEVELS", "MIXER", "HDR", "KEY", "SCOPES")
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
            else -> ScopesPanel(state, layer)
        }
    }
}

@Composable
private fun HdrPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "exposure")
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
    }
}

@Composable
private fun QualifierPanel(state: EditorState, layer: Layer) {
    val (index, definition) = deckEffectIndex(state, layer, "chromakey")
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
                Text("Tap the frame to pick the key color", color = Am.HomeMid, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(8.dp)).background(Am.Card)) {
                    androidx.compose.foundation.Image(
                        bmp.asImageBitmap(), null,
                        Modifier.fillMaxSize().pointerInput(bmp, index) {
                            detectTapGestures { at ->
                                val x = (at.x / size.width * bmp.width).toInt().coerceIn(0, bmp.width - 1)
                                val y = (at.y / size.height * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                                val c = bmp.getPixel(x, y)
                                val hex = "#%02x%02x%02x%02x".format(
                                    android.graphics.Color.alpha(c), android.graphics.Color.red(c),
                                    android.graphics.Color.green(c), android.graphics.Color.blue(c),
                                )
                                picked = hex
                                state.editSelected { current ->
                                    if (current.id != layer.id) current
                                    else current.withEffect(index) { it.withEffectProperty("key", "color", hex, current.t, current.snap) }
                                }
                            }
                        },
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }
                if (picked != null) Text("Key $picked", color = Am.Accent, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
            }
        }
        if (!EnsureEffectRow(state, layer, index, definition, "Chroma Key")) return
        DeckSliderRow("Tolerance", deckValue(layer, index, "tolerance", 0.25f), 0f..1f) { deckSet(state, layer, index, "tolerance", "float", it) }
        DeckSliderRow("Softness", deckValue(layer, index, "softness", 0.1f), 0f..1f) { deckSet(state, layer, index, "softness", "float", it) }
        DeckSliderRow("Luma", deckValue(layer, index, "luma", 0.25f), 0f..1f) { deckSet(state, layer, index, "luma", "float", it) }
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

private data class ScopeData(val histR: FloatArray, val histG: FloatArray, val histB: FloatArray, val lumaMin: FloatArray, val lumaMax: FloatArray)

@Composable
private fun ScopesPanel(state: EditorState, layer: Layer) {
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
    Row(Modifier.fillMaxSize().padding(end = 110.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
        }
    }
    return ScopeData(histR, histG, histB, lumaMin, lumaMax)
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
        }
    }
}

