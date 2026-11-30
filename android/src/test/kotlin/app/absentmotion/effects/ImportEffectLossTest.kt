package app.absentmotion.effects

import app.absentmotion.compat.EffectApply
import app.absentmotion.compat.EffectMigration
import app.absentmotion.model.XmlNode
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ImportEffectLossTest {
    private val pack = File("../shared/assets/effects")
    private val catalog = EffectCatalog.parse { File(pack, it).inputStream() }
    private val migration = EffectMigration.parse(File(pack, "foreign.json").readText(), catalog)

    private fun run(vararg effects: String): Scene {
        val xml = "<scene width=\"1080\" height=\"1920\" fps=\"30\" totalTime=\"3000\"><shape id=\"1\" startTime=\"0\" endTime=\"3000\" s=\".rect\">" +
            effects.joinToString("") + "</shape></scene>"
        val result = migration.migrate(Scene.parse(xml))
        assertEquals("unexpected dropped settings: " + result.dropped, 0, result.dropped.size)
        return result.scene
    }

    @Test fun replaceColorCarriesBothColorsAndKeys() {
        val scene = run("""<effect id="com.alightcreative.replacecolor" locallyApplied="true">
            <property name="oldcolor" type="color" value="#ffff0000"/>
            <property name="newcolor" type="color" value="#ff00ff00"/>
            <property name="threshold" type="float"><kf t="0" v="0.2"/><kf t="1" v="0.8" e="ease-out"/></property>
            <property name="feather" type="float" value="0.3"/>
            <property name="alpha" type="float" value="0.9"/>
            <property name="lockluminance" type="bool" value="true"/>
        </effect>""")
        val effect = scene.node.children.single().children.single()
        val values = effect.children.associateBy { it["name"] }
        assertEquals("#ffff0000", values.getValue("source")["value"])
        assertEquals("#ff00ff00", values.getValue("target")["value"])
        assertEquals(listOf("0.200000", "0.800000"), values.getValue("threshold").children.map { it["v"] })
        assertEquals("ease-out", values.getValue("threshold").children.last()["e"])
        assertEquals("true", values.getValue("lockLuminance")["value"])
    }

    @Test fun lensBlurCarriesCenterAndKeys() {
        val scene = run("""<effect id="com.alightcreative.effects.lensblur" locallyApplied="true">
            <property name="strength" type="float" value="0.2"/>
            <property name="radius" type="float" value="0.3"/>
            <property name="cx" type="float"><kf t="0" v="0.25"/><kf t="1" v="0.75"/></property>
            <property name="cy" type="float" value="0.6"/>
        </effect>""")
        val effect = scene.node.children.single().children.single()
        val center = effect.children.single { it["name"] == "center" }
        assertEquals(listOf("0.250000,0.400000", "0.750000,0.400000"), center.children.map { it["v"] })
        assertEquals(listOf("0.000000", "1.000000"), center.children.map { it["t"] })
        assertEquals("0.600000", effect.children.single { it["name"] == "radius" }["value"])
    }

    @Test fun waveWarpCarriesAllSettings() {
        val scene = run("""<effect id="com.alightcreative.effects.wavewarp" locallyApplied="true">
            <property name="xamp" type="float" value="10"/>
            <property name="yamp" type="float" value="20"/>
            <property name="xspace" type="float" value="100"/>
            <property name="yspace" type="float" value="200"/>
            <property name="phase" type="float"><kf t="0" v="0"/><kf t="1" v="100"/></property>
        </effect>""")
        val effect = scene.node.children.single().children.single()
        val values = effect.children.associateBy { it["name"] }
        assertEquals(0.925926f, values.getValue("magnitude")["value"]!!.toFloat(), 1e-5f)
        assertEquals(1.851852f, values.getValue("magnitude2")["value"]!!.toFloat(), 1e-5f)
        assertEquals(10.8f, values.getValue("spacing")["value"]!!.toFloat(), 1e-4f)
        assertEquals(5.4f, values.getValue("spacing2")["value"]!!.toFloat(), 1e-4f)
        assertEquals(listOf("0", "1"), values.getValue("phase").children.map { it["t"] })
    }
    @Test fun missingEffectKeepsEverythingAndAsksForATarget() {
        val scene = Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="3000"><shape id="1" startTime="0" endTime="3000" s=".rect">
            <effect id="com.vendor.magicshape" locallyApplied="true">
                <property name="cx" type="float"><kf t="0" v="0.2" e="ease-in"/><kf t="1" v="0.8"/></property>
                <property name="cy" type="float" value="0.4"/>
                <property name="tint" type="color" value="#ff12ab34"/>
                <property name="amount" type="float" value="0.7"/>
            </effect></shape></scene>""")
        val result = migration.migrate(scene)
        val gap = result.gaps.single { it.id == "com.vendor.magicshape" }
        assertEquals(true, gap.missing)
        assertEquals(setOf("cx", "cy", "tint", "amount"), gap.properties.toSet())
        val preserved = result.scene.node.children.single().children.single()
        assertEquals("com.vendor.magicshape", preserved["importedFrom"])
        assertEquals(4, preserved.children.size)
    }

    @Test fun remapKeepsValuesKeysAndMergesPointAxes() {
        val source = XmlNode("effect", mapOf("id" to "com.vendor.missing", "importedFrom" to "com.vendor.missing"), listOf(
            XmlNode("property", mapOf("name" to "cx", "type" to "float", "value" to "0.25")),
            XmlNode("property", mapOf("name" to "cy", "type" to "float", "value" to "0.75")),
        ))
        val lens = EffectApply.remap(source, catalog.find("absent.lensblur")!!)
        assertEquals("absent.lensblur", lens["id"])
        assertEquals("0.250000,0.750000", lens.children.single { it["name"] == "center" }["value"])
        assertEquals(null, lens["importedFrom"])

        val colors = XmlNode("effect", mapOf("id" to "com.vendor.colour", "importedFrom" to "com.vendor.colour"), listOf(
            XmlNode("property", mapOf("name" to "oldcolor", "type" to "color", "value" to "#ff112233")),
            XmlNode("property", mapOf("name" to "newcolor", "type" to "color"), listOf(
                XmlNode("kf", mapOf("t" to "0", "v" to "#ff445566", "e" to "ease-in-out")),
                XmlNode("kf", mapOf("t" to "1", "v" to "#ff778899")),
            )),
        ))
        val replace = EffectApply.remap(colors, catalog.find("absent.replacecolor")!!)
        assertEquals("#ff112233", replace.children.single { it["name"] == "source" }["value"])
        val target = replace.children.single { it["name"] == "target" }
        assertEquals(listOf("#ff445566", "#ff778899"), target.children.map { it["v"] })
        assertEquals("ease-in-out", target.children.first()["e"])
    }
}
