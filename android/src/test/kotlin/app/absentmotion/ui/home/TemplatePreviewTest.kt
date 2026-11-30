package app.absentmotion.ui.home

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplatePreviewTest {
    private fun scene(width: Int, height: Int) = Scene(XmlNode("scene", linkedMapOf(
        "width" to "$width", "height" to "$height", "fps" to "30", "totalTime" to "1000",
    )))

    @Test fun frameKeepsTheProjectAspectInsideEveryViewport() {
        val scene = scene(1080, 1920)
        for ((boxW, boxH) in listOf(1080 to 1080, 1920 to 1080, 720 to 1600, 400 to 2000)) {
            for (d in 1..6) {
                val frame = templatePreviewFrame(scene, boxW, boxH, d)!!
                val shownW = 1080f * frame.scale * d
                val shownH = 1920f * frame.scale * d
                val expected = minOf(boxW / 1080f, boxH / 1920f)
                assertEquals("$boxW x $boxH divisor $d", 1080f * expected, shownW, 0.01f)
                assertEquals("$boxW x $boxH divisor $d", 1920f * expected, shownH, 0.01f)
                assertEquals("x $boxW x $boxH divisor $d", (boxW - shownW) / 2f, frame.dx * d, 0.01f)
                assertEquals("y $boxW x $boxH divisor $d", (boxH - shownH) / 2f, frame.dy * d, 0.01f)
            }
        }
        assertNull(templatePreviewFrame(scene, 0, 100, 2))
    }

    @Test fun playbackUsesAFixedSmallerBufferAndPausedStaysSharp() {
        val scene = scene(1080, 1920)
        assertEquals(2, templatePreviewDivisor(scene, androidx.compose.ui.unit.IntSize(1080, 1920)))
        assertEquals(1, templatePreviewDivisor(scene, androidx.compose.ui.unit.IntSize(1080, 1080)))
        assertTrue(templatePreviewDivisor(scene, androidx.compose.ui.unit.IntSize(320, 640)) in 1..2)
        assertTrue(templatePreviewDivisor(scene, androidx.compose.ui.unit.IntSize(4000, 6000)) <= 8)
    }
}
