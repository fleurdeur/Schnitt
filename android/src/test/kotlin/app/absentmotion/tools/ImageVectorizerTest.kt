package app.absentmotion.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageVectorizerTest {
    @Test fun splitsFlatArtIntoColourGroups() {
        val w = 16; val h = 16
        val pixels = IntArray(w * h) { i -> if ((i % w) < 8) 0xffff0000.toInt() else 0xff0000ff.toInt() }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4))
        assertTrue(result.svg.startsWith("<?xml"))
        assertTrue(result.svg.contains("<rect x=\"0\" y=\"0\" width=\"16\" height=\"16\""))
        assertTrue(result.svg.contains("#ff0000"))
        assertTrue(result.svg.contains("#0000ff"))
        assertTrue(result.shapes >= 1)
        assertEquals(2, result.palette)
    }

    @Test fun rectanglesBecomeShapesNotPaths() {
        val w = 16; val h = 16
        val pixels = IntArray(w * h) { i -> if ((i % w) < 8) 0xffff0000.toInt() else 0xff0000ff.toInt() }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4))
        assertTrue(result.svg, Regex("<rect ").findAll(result.svg).count() >= 2)
        assertFalse(result.svg, result.svg.contains("<path"))
    }

    @Test fun tinyIslandsShareOneLayer() {
        val w = 64; val h = 64
        val pixels = IntArray(w * h) { 0xffffffff.toInt() }
        for (y in 4 until h step 12) for (x in 4 until w step 12) {
            for (dy in 0..2) for (dx in 0..2) pixels[(y + dy) * w + x + dx] = 0xffff0000.toInt()
        }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4))
        val groups = Regex("<g ").findAll(result.svg).count()
        assertTrue("tiny specks should not create a layer each (got $groups)", groups <= 2)
    }

    @Test fun transparentImageProducesEmptySvg() {
        val result = ImageVectorizer.convert(IntArray(64), 8, 8)
        assertEquals(0, result.shapes)
        assertEquals("", result.svg)
    }

    @Test fun keepsHoleInRing() {
        val w = 48; val h = 48; val cx = 23.5f; val cy = 23.5f
        val pixels = IntArray(w * h) { i ->
            val dx = (i % w) - cx; val dy = (i / w) - cy
            val d = dx * dx + dy * dy
            if (d in 100f..400f) 0xffff0000.toInt() else 0xff0000ff.toInt()
        }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4, tolerance = 0.55f))
        val ring = result.svg.substringAfter("<g fill=\"#ff0000\"").substringBefore("</g>")
        assertTrue(ring.contains("fill-rule=\"evenodd\""))
        assertTrue("ring needs an outer and an inner contour", Regex("M").findAll(ring).count() >= 2)
    }

    @Test fun removesSinglePixelNoise() {
        val w = 32; val h = 32
        val pixels = IntArray(w * h) { 0xffff0000.toInt() }
        pixels[16 * w + 16] = 0xff0000ff.toInt()
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4))
        assertEquals(1, result.palette)
        assertFalse(result.svg.contains("#0000ff"))
    }

    @Test fun transparentHoleIsNotFilledByBackground() {
        val w = 16; val h = 16
        val pixels = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 6..9 && y in 6..9) 0 else 0xffff0000.toInt()
        }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4))
        assertFalse(result.svg.contains("<rect"))
        assertEquals(1, result.palette)
        assertTrue(result.shapes >= 1)
    }

    @Test fun respectsShapeLimit() {
        val w = 64; val h = 64
        val pixels = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if ((x / 8 + y / 8) % 2 == 0) 0xffff0000.toInt() else 0xff0000ff.toInt()
        }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4, maxShapes = 1))
        assertTrue(result.shapes <= 1)
    }

    @Test fun smoothDiscUsesCurves() {
        val w = 64; val h = 64
        val pixels = IntArray(w * h) { i ->
            val dx = (i % w) - 31.5f; val dy = (i / w) - 31.5f
            if (dx * dx + dy * dy <= 20f * 20f) 0xffff0000.toInt() else 0xff0000ff.toInt()
        }
        val result = ImageVectorizer.convert(pixels, w, h, ImageVectorizer.Options(colors = 4, tolerance = 0.55f))
        val disc = result.svg.substringAfter("<g fill=\"#ff0000\"").substringBefore("</g>")
        assertTrue("smooth discs should become ellipse shapes or curves", disc.contains("<ellipse") || disc.contains("C"))
    }
}