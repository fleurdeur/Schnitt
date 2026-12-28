package app.absentmotion.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val BulbRed = Color(0xFFE5735F)
private val BulbGreen = Color(0xFF7ED9A0)
private val BulbGold = Color(0xFFE8C979)
private val BulbCream = Color(0xFFFFF3D6)
private val GarlandWire = Color(0xFF2E5B3A)
private val BaubleRed = Color(0xFFC94F38)
private val BaubleGreen = Color(0xFF3E9B57)
private val BaubleGold = Color(0xFFD9A94F)

/** Packed snow flakes: 5 floats each (x, y, speed, radius dp, sway phase), no per-frame allocation. */
private class Flakes(floats: FloatArray) {
    val data: FloatArray = floats
    val count: Int = floats.size / 5

    companion object {
        /** Deterministic snow, capped so the canvas never overdraws on big screens. */
        fun create(count: Int): Flakes {
            val random = java.util.Random(20251225L)
            val floats = FloatArray(count * 5)
            for (i in 0 until count * 5) {
                floats[i] = when (i % 5) {
                    0 -> random.nextFloat() // x fraction
                    1 -> random.nextFloat() // y fraction
                    2 -> 0.015f + random.nextFloat() * 0.045f // fall speed
                    3 -> 1.5f + random.nextFloat() * 3.5f // radius dp
                    else -> random.nextFloat() * 6.28f // sway phase
                }
            }
            return Flakes(floats)
        }
    }
}

/**
 * Christmas decorations for the whole app: a sagging garland with twinkling
 * bulbs and swaying ornaments along the top edge (every screen), plus falling
 * snow on the home screen.
 *
 * Everything is drawn in a single Canvas from a single clock, so there is no
 * per-view animation and no layout work. The whole wire is one path (one
 * drawPath per frame), the clock is read in the draw phase so a tick never
 * recomposes, and flakes are a preallocated primitive array. The clock runs
 * faster while the user plays or scrubs ("creating motion") and is fully static
 * when the system animator scale is off (reduced motion).
 */
@Composable
fun ChristmasOverlay(snow: Boolean, playing: () -> Boolean, timeMs: () -> Int, modifier: Modifier = Modifier) {
    if (!Am.palette.christmas) return
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduced = remember {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f) == 0f
    }
    val transition = rememberInfiniteTransition(label = "christmas")
    val tick by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(60_000, easing = LinearEasing)), label = "christmas-tick")
    val flakes = remember(snow) { Flakes.create(if (snow) 90 else 0) }
    // phase seconds, last tick, last editor time — mutated only inside draw.
    val clock = remember { FloatArray(3) }
    Canvas(modifier.fillMaxSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val tickNow = if (reduced) clock[1] else tick
        var dt = tickNow - clock[1]
        if (dt < 0f) dt += 1f
        clock[1] = tickNow
        val nowMs = timeMs()
        val boost = if (reduced) 0f else if (playing() || nowMs != clock[2].toInt()) 2.4f else 1f
        clock[2] = nowMs.toFloat()
        clock[0] += dt * 60f * boost
        val t = clock[0]
        val topInset = 24f
        drawGarland(t, topInset)
        if (snow) drawSnow(t, flakes, size)
    }
}

private fun DrawScope.drawGarland(t: Float, topY: Float) {
    val span = 170.dp.toPx()
    val sag = 26.dp.toPx()
    val wireWidth = 2.dp.toPx()
    val bulbR = 3.2.dp.toPx()
    val bulbOff = 2.5.dp.toPx()

    // One path for the whole wire, so a single drawPath per frame.
    val wire = Path()
    val bulbColors = arrayOf(BulbRed, BulbGreen, BulbGold, BulbCream)
    val baubles = arrayOf(BaubleRed, BaubleGold, BaubleGreen)
    var x0 = -span * 0.25f
    var spanIndex = 0
    while (x0 < size.width) {
        val x1 = x0 + span
        val cx = (x0 + x1) / 2f
        val cy = topY + sag * 2f
        wire.moveTo(x0, topY)
        wire.quadraticTo(cx, cy, x1, topY)
        for (k in 1..7) {
            val f = k / 8f
            val inv = 1f - f
            val px = inv * inv * x0 + 2f * inv * f * cx + f * f * x1
            val py = inv * inv * topY + 2f * inv * f * cy + f * f * topY + bulbOff
            val twinkle = 0.45f + 0.55f * (0.5f + 0.5f * sin(t * 2.4f + (spanIndex * 7 + k) * 1.7f))
            drawCircle(bulbColors[(spanIndex * 7 + k) % bulbColors.size].copy(alpha = twinkle), bulbR, Offset(px, py))
        }
        if (spanIndex % 2 == 0) {
            drawOrnament(Offset(cx, topY + sag), t + spanIndex * 1.3f, baubles[(spanIndex / 2) % baubles.size], spanIndex % 4 == 0)
        }
        x0 = x1
        spanIndex++
    }
    drawPath(wire, GarlandWire, style = Stroke(wireWidth))
}

private fun DrawScope.drawOrnament(hook: Offset, phase: Float, color: Color, star: Boolean) {
    val len = 20.dp.toPx()
    val radius = 7.dp.toPx()
    val angle = sin(phase * 1.5f) * 9f
    withTransform({ rotate(angle, hook) }) {
        drawLine(GarlandWire, hook, Offset(hook.x, hook.y + len), strokeWidth = 1.2.dp.toPx())
        val centre = Offset(hook.x, hook.y + len + radius)
        if (star) {
            drawStar(centre, radius * 1.25f, color)
        } else {
            drawCircle(color, radius, centre)
            drawCircle(Color.White.copy(alpha = 0.55f), radius * 0.32f, Offset(centre.x - radius * 0.35f, centre.y - radius * 0.35f))
        }
        drawRect(Color(0xFF8A6D3B), Offset(centre.x - 2.dp.toPx(), centre.y - radius - 2.5.dp.toPx()), Size(4.dp.toPx(), 3.dp.toPx()))
    }
}

private fun DrawScope.drawStar(centre: Offset, radius: Float, color: Color) {
    val path = Path()
    for (i in 0 until 8) {
        val ang = -PI / 2.0 + i * PI / 4.0
        val r = if (i % 2 == 0) radius else radius * 0.42f
        val px = centre.x + (cos(ang) * r).toFloat()
        val py = centre.y + (sin(ang) * r).toFloat()
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    path.close()
    drawPath(path, color)
}

private fun DrawScope.drawSnow(t: Float, flakes: Flakes, size: Size) {
    val sway = 14.dp.toPx()
    var idx = 0
    val data = flakes.data
    while (idx < flakes.count * 5) {
        val x0 = data[idx]
        val y0 = data[idx + 1]
        val speed = data[idx + 2]
        val radius = data[idx + 3].dp.toPx()
        val phase = data[idx + 4]
        val fall = (y0 + t * speed) % 1.15f - 0.07f
        val y = fall * size.height
        val drift = sin(t * 0.7f + phase) * sway + t * 3.dp.toPx() * 0.12f
        var x = (x0 * size.width + drift) % (size.width + 40f)
        if (x < 0f) x += size.width + 40f
        x -= 20f
        val alpha = (0.35f + radius / 14.dp.toPx() * 0.6f).coerceIn(0.3f, 0.95f)
        drawCircle(Color.White.copy(alpha = alpha), radius, Offset(x, y))
        idx += 5
    }
}