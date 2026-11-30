package app.absentmotion

import app.absentmotion.model.Easing
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.stretchAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class KeyframeSegmentTest {
    private val ref = PropRef.Location
    private val layer = Layer(shapeNode(children = listOf(
        XmlNode("transform", children = listOf(XmlNode("location", children = listOf(
            XmlNode("kf", mapOf("t" to "0.2", "v" to "0,0", "e" to "linear")),
            XmlNode("kf", mapOf("t" to "0.6", "v" to "10,10", "e" to "cubicBezier 0.42 0.0 0.58 1.0")),
        )))),
    )))

    private fun at(t: Float) = layer.copy(t = t, snap = (t - 0.01f)..(t + 0.01f))

    @Test fun beforeTheFirstKeyUsesTheFirstSegment() {
        assertEquals(1, at(0.1f).node.child("transform")!!.child("location")!!.stretchAt(at(0.1f).snap))
    }

    @Test fun afterTheLastKeyKeepsTheLastSegment() {
        val late = at(0.9f)
        assertEquals(1, late.node.child("transform")!!.child("location")!!.stretchAt(late.snap))
        assertEquals(1f, late.stretchProgress(ref)!!, 0f)
    }

    @Test fun easingRemainsAvailableAfterTheAnimationEnds() {
        val easing: Easing? = at(0.9f).easing(ref)
        assertNotNull(easing)
        assertEquals("cubicBezier", easing!!.type)
    }

    @Test fun easingStillUsesTheSegmentUnderThePlayhead() {
        assertEquals("cubicBezier", at(0.4f).easing(ref)!!.type)
    }
}
