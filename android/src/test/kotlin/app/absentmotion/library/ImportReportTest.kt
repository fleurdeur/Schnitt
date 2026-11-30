package app.absentmotion.library

import app.absentmotion.R
import app.absentmotion.i18n.txt
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import app.absentmotion.compat.EffectApply
import app.absentmotion.effects.EffectDefinition
import app.absentmotion.effects.EffectParam
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effects
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportReportTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun settingsTheAppWritesItselfAreNotReportedAsUnknown() {
        val xml = """<scene width="100" height="100" fps="30" totalTime="1000" depthOrder="true">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect" scaleLinked="false" threeD="true" mixPieces="false" pathLayer="2"/>
            <shape id="2" startTime="0" endTime="1000" fillType="media" fillVideo="x://clip" loop="true" loopIn="0" noiseId="1" matteFrame="10,10" matteEdge="1"/>
            <embedScene id="3" startTime="0" endTime="1000" retimeLength="1000"><scene width="100" height="100" fps="30" totalTime="1000"/></embedScene>
            <model id="4" startTime="0" endTime="1000" src="x://phone" scaleLinked="false"/>
        </scene>"""
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for ((name, data) in listOf("project.xml" to xml, "manifest.json" to """{"project":"project.xml"}""")) { zip.putNextEntry(ZipEntry(name)); zip.write(data.toByteArray()); zip.closeEntry() }
            }
        }.toByteArray()
        val report = Importer(ProjectStore(tmp.newFolder())).import { bytes.inputStream() }.single()
        assertEquals(null, report.sections.firstOrNull { it.first == txt(R.string.library_report_unknown) }?.second)
    }

    @Test fun replacingAnImportedEffectKeepsItsKeyframesAndProperties() {
        val store = ProjectStore(tmp.newFolder())
        val xml = """<scene width="100" height="100" fps="30" totalTime="1000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <effect id="com.example.missing">
                    <property name="amount" type="float" value="0.5"><kf t="0" v="0.2"/><kf t="1" v="0.8" e="cubicBezier 0.42 0 0.58 1"/></property>
                </effect>
            </shape>
        </scene>"""
        store.save("p1", xml)
        val blur = EffectDefinition("blur", "blur", "Blur", "blur", "", listOf(EffectParam("strength", "Strength", "float", "10")))
        assertEquals(1, store.remapEffects("p1", mapOf("com.example.missing" to blur.id), mapOf(blur.id to blur)))
        val changed = store.text("p1")!!
        assertEquals(true, changed.contains("id=\"${blur.id}\""))
        assertEquals(true, changed.contains("name=\"strength\""))
        assertEquals(true, changed.contains("<kf t=\"1\" v=\"0.800000\" e=\"cubicBezier 0.42 0 0.58 1\""))
    }

    @Test fun replacingAMissingEffectCarriesEveryEasingCurve() {
        val store = ProjectStore(tmp.newFolder())
        val xml = """<scene width="100" height="100" fps="30" totalTime="1000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <effect id="com.example.missing" importedFrom="com.example.missing">
                    <property name="amount" type="float"><kf t="0" v="0.2"/><kf t="1" v="0.8" e="cubicBezier 0.42 0 0.58 1"/></property>
                </effect>
            </shape>
        </scene>"""
        store.save("p1", xml)
        val blur = EffectDefinition("blur", "blur", "Blur", "blur", "", listOf(EffectParam("strength", "Strength", "float", "10")))
        assertEquals(1, store.remapEffects("p1", mapOf("com.example.missing" to blur.id), mapOf(blur.id to blur)))
        val changed = store.text("p1")!!
        assertEquals(true, changed.contains("id=\"${blur.id}\""))
        assertEquals(true, changed.contains("e=\"cubicBezier 0.42 0 0.58 1\""))
        assertEquals(false, changed.contains("importedFrom"))
        // Reload through the same parser the editor uses: the curve has to
        // survive serialization, not just the in-memory remap.
        val reloaded = Scene.parse(changed)
        val effect = reloaded.layers.single().effects.single()
        assertEquals("cubicBezier 0.42 0 0.58 1", effect.children.single { it["name"] == "strength" }.keyframes.last().e)
    }

    @Test fun replacingAnEffectReportedUnderItsCanonicalShortIdStillWorks() {
        val store = ProjectStore(tmp.newFolder())
        val xml = """<scene width="100" height="100" fps="30" totalTime="1000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <effect id="absent.com.example.missing" importedFrom="com.example.missing">
                    <property name="amount" type="float"><kf t="0" v="0.2"/><kf t="1" v="0.8" e="ease-in-out"/></property>
                </effect>
            </shape>
        </scene>"""
        store.save("p1", xml)
        val blur = EffectDefinition("blur", "blur", "Blur", "blur", "", listOf(EffectParam("strength", "Strength", "float", "10")))
        assertEquals(1, store.remapEffects("p1", mapOf("absent.com.example.missing" to blur.id), mapOf(blur.id to blur)))
        val changed = store.text("p1")!!
        assertEquals(true, changed.contains("id=\"${blur.id}\""))
        assertEquals(true, changed.contains("e=\"ease-in-out\""))
        assertEquals(false, changed.contains("importedFrom"))
    }

    @Test fun carryEasingKeepsEachPropertysOwnCurve() {
        val source = XmlNode("effect", linkedMapOf("id" to "com.example.unknown"), listOf(
            XmlNode("property", linkedMapOf("name" to "alpha", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "0")),
                XmlNode("kf", linkedMapOf("t" to "1", "v" to "1", "e" to "cubicBezier 0.42 0 0.58 1")),
            )),
            XmlNode("property", linkedMapOf("name" to "size", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "10")),
                XmlNode("kf", linkedMapOf("t" to "1", "v" to "20", "e" to "elastic 0.3 0.7 0.2 0.5")),
            )),
        ))
        val output = XmlNode("effect", linkedMapOf("id" to "blur"), listOf(
            XmlNode("property", linkedMapOf("name" to "alpha", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "0")),
                XmlNode("kf", linkedMapOf("t" to "1", "v" to "1")),
            )),
            XmlNode("property", linkedMapOf("name" to "size", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "10")),
                XmlNode("kf", linkedMapOf("t" to "1", "v" to "20")),
            )),
        ))
        val carried = EffectApply.carryEasing(source, output)
        assertEquals(
            "cubicBezier 0.42 0 0.58 1",
            carried.children.first { it["name"] == "alpha" }.children.last()["e"],
        )
        assertEquals(
            "elastic 0.3 0.7 0.2 0.5",
            carried.children.first { it["name"] == "size" }.children.last()["e"],
        )
    }

    @Test fun pointComponentsWithDifferentTimeSpellingsKeepTheirEasing() {
        val source = XmlNode("effect", linkedMapOf("id" to "com.example.unknown"), listOf(
            XmlNode("property", linkedMapOf("name" to "cx", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "10", "e" to "cubicBezier 0.42 0 0.58 1")),
                XmlNode("kf", linkedMapOf("t" to "1", "v" to "30")),
            )),
            XmlNode("property", linkedMapOf("name" to "cy", "type" to "float"), listOf(
                XmlNode("kf", linkedMapOf("t" to "0.000000", "v" to "20", "e" to "ease-out")),
                XmlNode("kf", linkedMapOf("t" to "1.000000", "v" to "40", "e" to "ease-out")),
            )),
        ))
        val target = EffectDefinition("center", "center", "Center", "move", "", listOf(EffectParam("position", "Position", "point", "0,0")))
        val out = EffectApply.remap(source, target)
        val keys = out.children.single { it["name"] == "position" }.children
        assertEquals(2, keys.size)
        assertEquals("cubicBezier 0.42 0 0.58 1", keys[0]["e"])
        assertEquals("ease-out", keys[1]["e"])
    }
}
