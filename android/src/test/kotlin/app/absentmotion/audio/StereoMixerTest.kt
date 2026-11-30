package app.absentmotion.audio

import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class StereoMixerTest {
    private fun layer(vararg properties: XmlNode) = Layer(
        XmlNode("audio", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "9999", "src" to "a.m4a"), properties.toList()),
    )

    @Test fun defaultsPassStereoThrough() {
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), layer().stereoMix.gains(), 1e-6f)
    }

    @Test fun levelsAndPansFeedBothOutputs() {
        val mix = layer(
            XmlNode("property", linkedMapOf("name" to "stereoLeftLevel", "type" to "float", "value" to "2")),
            XmlNode("property", linkedMapOf("name" to "stereoLeftPan", "type" to "float", "value" to "0")),
            XmlNode("property", linkedMapOf("name" to "stereoRightLevel", "type" to "float", "value" to "0.5")),
            XmlNode("property", linkedMapOf("name" to "stereoRightPan", "type" to "float", "value" to "0")),
        ).stereoMix
        assertArrayEquals(floatArrayOf(2f, 2f, 0.5f, 0.5f), mix.gains(), 1e-6f)
    }

    @Test fun hardPansIsolateEachInput() {
        val mix = layer(
            XmlNode("property", linkedMapOf("name" to "stereoLeftLevel", "type" to "float", "value" to "3")),
            XmlNode("property", linkedMapOf("name" to "stereoRightLevel", "type" to "float", "value" to "4")),
        ).stereoMix
        assertArrayEquals(floatArrayOf(3f, 0f, 0f, 4f), mix.gains(), 1e-6f)
    }

    @Test fun invertPhaseFlipsTheRightOutput() {
        val mix = layer(
            XmlNode("property", linkedMapOf("name" to "stereoInvertPhase", "type" to "bool", "value" to "true")),
        ).stereoMix
        assertArrayEquals(floatArrayOf(1f, -0f, 0f, -1f), mix.gains(), 1e-6f)
    }

    @Test fun keyframesInterpolateBetweenPoses() {
        val node = XmlNode("property", linkedMapOf("name" to "stereoLeftLevel", "type" to "float"), listOf(
            XmlNode("kf", linkedMapOf("t" to "0", "v" to "0")),
            XmlNode("kf", linkedMapOf("t" to "1", "v" to "10")),
        ))
        val animated = layer(node).copy(t = 0.5f)
        assertEquals(5f, animated.stereoMix.leftLevel, 1e-5f)
        assertEquals(0f, animated.stereoMix.gains()[1], 1e-5f)
        assertEquals(5f, animated.stereoMix.gains()[0], 1e-5f)
    }
}
