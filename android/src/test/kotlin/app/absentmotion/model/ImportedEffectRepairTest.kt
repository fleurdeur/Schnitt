package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ImportedEffectRepairTest {
    private fun prop(name: String, value: String?, vararg keys: Pair<String, String>): XmlNode {
        val attrs = linkedMapOf("name" to name, "type" to "float")
        attrs.putAll(keys)
        if (value != null) attrs["value"] = value
        return XmlNode("property", attrs,
            if (value == null) listOf(XmlNode("kf", linkedMapOf("t" to "0.100000", "v" to "0.160000"))) else emptyList())
    }

    @Test fun oldLensBlurBecomesRadialBlur() {
        val lens = XmlNode("effect", linkedMapOf("id" to "absent.lensblur"), listOf(
            prop("center", "0.5,0.5"),
            prop("sweep", "10"),
            prop("radius", "0.150000"),
            prop("feather", "0.040000").copy(children = listOf(XmlNode("kf", linkedMapOf("t" to "0.1", "v" to "0.040000")))),
        ))
        val root = XmlNode("scene", linkedMapOf("am" to "app.absentmotion", "amver" to "1028425"), listOf(lens))
            .withRepairedImportedEffects()
        val fixed = root.child("effect")!!
        assertEquals("absent.radialblur", fixed["id"])
        assertEquals("0.020000", fixed.children.first { it["name"] == "amount" }["value"])
        assertEquals("0.020000", fixed.children.first { it["name"] == "amount" }.children.first()["v"])
        assertEquals("0.150000", fixed.children.first { it["name"] == "inner" }["value"])
        assertEquals("1.000000", fixed.children.first { it["name"] == "streak" }["value"])
        assertEquals("0.000000", fixed.children.first { it["name"] == "adaptive" }["value"])
        assertNotNull(root["alightEffectRepair"])
    }

    @Test fun oldZoomStrengthIsRescaled() {
        val blur = XmlNode("effect", linkedMapOf("id" to "absent.radialblur"), listOf(prop("amount", null)))
        val root = XmlNode("scene", linkedMapOf("am" to "app.absentmotion", "amver" to "1028425"), listOf(blur))
            .withRepairedImportedEffects()
        val fixed = root.child("effect")!!
        assertEquals("0.016000", fixed.children.first { it["name"] == "amount" }.children.first()["v"])
        assertEquals("1.000000", fixed.children.first { it["name"] == "adaptive" }["value"])
    }
}