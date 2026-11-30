package app.absentmotion.effects

import app.absentmotion.model.Keyframe
import app.absentmotion.model.XmlNode
import app.absentmotion.model.withKeyframes
import app.absentmotion.model.formatFloats
import app.absentmotion.model.valueAt
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class EffectParam(
    val id: String,
    val label: String,
    val kind: String,
    val default: String,
    val min: Float = -Float.MAX_VALUE,
    val max: Float = Float.MAX_VALUE,
    val step: Float = 0.01f,
    val percent: Boolean = false,
    val options: List<String> = emptyList(),
    val pixels: Boolean = false,
    val unit: String = "",
    val layerTime: Boolean = false,
    val after: String? = null,
    val legacyDefault: String? = null,
    val showWhen: Pair<String, Set<Int>>? = null,
    val palette: Boolean = false,
    val slow: Int = 1,
    val choiceValues: List<Float> = emptyList(),
) {
    val type: String get() = when (kind) { "point" -> "vec2"; "point3", "vector3", "hue" -> "vec3"; "color" -> "color"; "switch" -> "bool"; "text" -> "string"; else -> "float" }
    val missingDefault: String get() = legacyDefault ?: default

    fun format(value: Any?): String = format(id, kind, value)

    companion object {
        val Kinds = setOf("float", "angle", "point", "point3", "vector3", "hue", "color", "switch", "choice", "text")

        fun format(id: String, kind: String, d: Any?): String = when (kind) {
            "point" -> (d as JSONArray).let { formatFloats(floatArrayOf(it.getDouble(0).toFloat(), it.getDouble(1).toFloat())) }
            "point3", "vector3" -> (d as JSONArray).let { formatFloats(floatArrayOf(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat())) }
            "color" -> (d as String).lowercase(Locale.US).let { if (it.length == 7) "#ff" + it.drop(1) else it }
                .also { require(Regex("#[0-9a-f]{8}").matches(it)) { "$id: colour $d" } }
            "switch" -> (d == true || (d as? Number)?.toInt() == 1).toString()
            "text" -> d as String
            else -> formatFloats(floatArrayOf((d as Number).toFloat()))
        }

        fun parse(json: JSONObject): EffectParam {
            val sourceId = json.getString("id")
            // Alight/AMZ effects often name a property independently from the
            // uniform it drives. Binding by shaderId keeps the UI label and the
            // shader input in sync instead of silently feeding zero.
            val id = json.optString("shaderId").takeIf { it.isNotBlank() } ?: sourceId
            val rawKind = json.getString("type")
            require(rawKind in Kinds) { "$id: unknown type $rawKind" }
            val kind = if (rawKind == "vector3") "vector3" else rawKind
            val palette = json.optBoolean("palette")
            require(!palette || kind == "text") { "$id: palette needs type text" }
            val d = json.opt("default")
            val default = format(id, kind, d)
            val legacyDefault = if (json.has("legacyDefault")) format(id, kind, json.get("legacyDefault")) else null
            val showWhen = json.optJSONObject("when")?.let { o ->
                o.keys().asSequence().firstOrNull()?.let { key -> key to o.getJSONArray(key).let { a -> List(a.length()) { a.getInt(it) }.toSet() } }
            }
            if (kind == "choice") {
                val options = json.getJSONArray("options").let { a -> List(a.length()) { a.getString(it) } }
                // AMZ/Alight exports use optionValues for the real shader values;
                // older effects use values. Accept both and never drop a mapping.
                val values = (json.optJSONArray("optionValues") ?: json.optJSONArray("values"))
                    ?.let { a -> List(a.length()) { a.getDouble(it).toFloat() } }.orEmpty()
                require(options.isNotEmpty()) { "$id: choice without options" }
                val valuesOrDefault = values.ifEmpty { options.indices.map { it.toFloat() } }
                require(valuesOrDefault.size == options.size) { "$id: choice values" }
                return EffectParam(id, json.optString("label", sourceId), kind, default, valuesOrDefault.min(), valuesOrDefault.max(), 1f,
                    options = options, legacyDefault = legacyDefault, showWhen = showWhen, choiceValues = valuesOrDefault)
            }
            return EffectParam(id, json.optString("label", sourceId), kind, default,
                json.optDouble("min", -Float.MAX_VALUE.toDouble()).toFloat(), json.optDouble("max", Float.MAX_VALUE.toDouble()).toFloat(),
                json.optDouble("step", 0.01).toFloat(), percent = json.optBoolean("percent"), pixels = json.optBoolean("pixels"), unit = json.optString("unit"),
                layerTime = json.optBoolean("layerTime"), after = json.optString("after").takeIf { it.isNotEmpty() }, legacyDefault = legacyDefault,
                showWhen = showWhen, palette = palette, slow = json.optInt("slow", 1).coerceIn(1, 20))
        }
    }
}

data class EffectPass(val sksl: String, val target: String? = null)

data class EffectShortcut(val key: String, val name: String, val description: String, val since: String? = null, val also: List<String> = emptyList())

data class EffectPreset(
    val name: String, val values: Map<String, String>, val keys: Map<String, List<Keyframe>>,
    val slug: String = name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-'),
)

data class EffectDefinition(
    val id: String,
    val key: String,
    val name: String,
    val category: String,
    val description: String,
    val params: List<EffectParam>,
    val sksl: String? = null,
    val native: Boolean = false,
    val status: String = "ok",
    val since: String? = null,
    val presets: List<EffectPreset> = emptyList(),
    val page: String = key,
    val shortcuts: List<EffectShortcut> = emptyList(),
    val shortcut: String? = null,
    val alsoIn: List<String> = emptyList(),
    val passes: List<EffectPass> = emptyList(),
    val fallback: String? = null,
    val resourcePaths: Map<String, String> = emptyMap(),
    val images: Map<String, ByteArray> = emptyMap(),
    val applyToChildren: Boolean = false,
    /** The shipped English name, kept when the catalog is translated. */
    val englishName: String = name,
) {
    val available: Boolean get() = status == "ok"
    val origin: String get() = when {
        id.startsWith("com.alightcreative.") -> "Alight Motion"
        id.startsWith("absent.") -> "Schnitt"
        else -> "Imported"
    }
    val external: Boolean get() = id.startsWith("com.alightcreative.")
    val thumbnail: String get() = "thumb/${shortcut ?: key}.webp"
    val hero: String get() = "thumb/${shortcut ?: key}.hero.avif"

    fun shortcutTiles(): List<EffectDefinition> = shortcuts.map { s ->
        copy(name = s.name, englishName = s.name, description = s.description, since = s.since ?: since, shortcut = s.key, shortcuts = emptyList(), alsoIn = s.also)
    }

    fun thumbnail(preset: EffectPreset): String = "thumb/$key.${preset.slug}.webp"

    fun instance(preset: EffectPreset?, lengthMs: Int): XmlNode {
        val plain = instance()
        if (preset == null) return plain
        val seconds = lengthMs.coerceAtLeast(1) / 1000f
        return plain.copy(children = plain.children.map { node ->
            val keys = preset.keys[node["name"]]
            val value = preset.values[node["name"]]
            when {
                keys != null -> {
                    val fit = minOf(1f, seconds / keys.maxOf { it.t }.coerceAtLeast(1e-3f))
                    node.withKeyframes(keys.map { it.copy(t = (it.t * fit / seconds).coerceIn(0f, 1f)) })
                }
                value != null -> node.with("value", value)
                else -> node
            }
        })
    }

    fun instance(): XmlNode = XmlNode("effect", buildMap {
        put("id", id)
        put("hidden", "false")
        if (applyToChildren) put("applyToChildren", "true")
    }, params.map {
        XmlNode("property", mapOf("name" to it.id, "type" to it.type, "value" to it.default))
    })

    fun bounded(param: EffectParam, seconds: Float, value: (EffectParam) -> Float): EffectParam {
        if (!param.layerTime && param.after == null) return param
        val floor = params.firstOrNull { it.id == param.after }?.let { p -> bounded(p, seconds, value).let { b -> value(p).coerceIn(b.min, b.max) } }
        val lo = maxOf(param.min, floor ?: param.min)
        return param.copy(min = lo, max = maxOf(lo, if (param.layerTime) minOf(param.max, seconds) else param.max))
    }

    fun shown(param: EffectParam, instance: XmlNode, t: Float): Boolean {
        val (id, values) = param.showWhen ?: return true
        val raw = instance.children.firstOrNull { it.name == "property" && it["name"] == id }?.valueAt(t) ?: params.firstOrNull { it.id == id }?.missingDefault
        val number = when (raw) { "true" -> 1f; "false" -> 0f; else -> raw?.toFloatOrNull() }
        return number?.let { kotlin.math.round(it).toInt() } in values
    }

    fun runtimeXml(): String = XmlNode("effect", listOfNotNull("id" to id, sksl?.let { "sksl" to it }).toMap(),
        params.map { XmlNode("param", mapOf("name" to it.id, "value" to it.missingDefault)) } +
            passes.map { XmlNode("pass", listOfNotNull("sksl" to it.sksl, it.target?.let { t -> "target" to t }).toMap()) } +
            images.map { (name, bytes) ->
                XmlNode("image", mapOf("name" to name, "data" to android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
            } +
            listOfNotNull(fallback?.let { XmlNode("fallback", mapOf("sksl" to it)) })).toXml()

    companion object {
        fun parse(json: JSONObject): EffectDefinition {
            val key = json.getString("id")
            val category = json.getString("category")
            require(category in EffectCatalog.Categories) { "$key: unknown category $category" }
            val params = json.optJSONArray("params") ?: JSONArray()
            val native = json.optBoolean("native")
            val sksl = json.optString("sksl").takeIf { it.isNotBlank() }?.let(::stripVersion)
            require(native || sksl != null) { "$key: no shader" }
            val parsed = List(params.length()) { EffectParam.parse(params.getJSONObject(it)) }
            parsed.forEachIndexed { i, p -> require(p.after == null || parsed.take(i).any { it.id == p.after }) { "$key.${p.id}: after ${p.after} is not an earlier parameter" } }
            val presets = json.optJSONArray("presets") ?: JSONArray()
            val shortcuts = json.optJSONArray("shortcuts") ?: JSONArray()
            return EffectDefinition("absent.$key", key, json.optString("name", key), category, json.optString("description"),
                parsed, if (native) null else sksl, native, since = json.optString("since").takeIf { it.isNotBlank() },
                passes = passes(json, sksl),
                presets = List(presets.length()) { preset(key, parsed, presets.getJSONObject(it)) },
                page = json.optString("name", key).lowercase(Locale.US).replace(Regex("[^a-z0-9]"), ""),
                shortcuts = List(shortcuts.length()) { i ->
                    shortcuts.getJSONObject(i).let { s ->
                        val also = s.optJSONArray("also") ?: JSONArray()
                        EffectShortcut(s.getString("key"), s.getString("name"), s.optString("description"), s.optString("since").takeIf { it.isNotBlank() },
                            List(also.length()) { also.getString(it) }.onEach { require(it in EffectCatalog.Categories) { "$key shortcut: unknown category $it" } })
                    }
                })
        }

        private fun stripVersion(text: String): String =
            text.replaceFirst(Regex("""^\s*#version[^\n]*\n?"""), "")

        /**
         * Multi-pass effects are a graph of render targets. Alight uses
         * <pass target="...">, AMZ uses `stages` with a target buffer and a
         * final stage with an empty target. Normalise both into the same list
         * so the native chain can bind each produced buffer to its sampler.
         */
        private fun passes(json: JSONObject, main: String?): List<EffectPass> {
            val out = mutableListOf<EffectPass>()
            val explicit = json.optJSONArray("passes")
            if (explicit != null) {
                for (i in 0 until explicit.length()) {
                    val pass = explicit.getJSONObject(i)
                    val body = stripVersion(pass.optString("sksl"))
                    if (body.isBlank()) continue
                    out += EffectPass(body, pass.optString("target").takeIf { it.isNotBlank() })
                }
                if (out.isNotEmpty()) return out
            }
            val stages = json.optJSONArray("stages") ?: return emptyList()
            var final = false
            for (i in 0 until stages.length()) {
                val stage = stages.getJSONObject(i)
                val body = stripVersion(stage.optString("sksl"))
                if (body.isBlank()) continue
                val target = stage.optString("target").takeIf { it.isNotBlank() }
                if (target == null) final = true
                out += EffectPass(body, target?.let { if (it.startsWith("amzt_")) it else "amzt_$it" })
            }
            if (out.isNotEmpty() && !final && main != null) out += EffectPass(main)
            return out
        }

        private fun preset(key: String, params: List<EffectParam>, json: JSONObject): EffectPreset {
            val name = json.getString("name")
            val settings = json.getJSONObject("params")
            val values = linkedMapOf<String, String>()
            val keys = linkedMapOf<String, List<Keyframe>>()
            for (id in settings.keys()) {
                val param = params.firstOrNull { it.id == id } ?: error("$key preset $name: no parameter $id")
                val v = settings.get(id)
                val frames = (v as? JSONArray)?.takeIf { it.optJSONArray(0) != null }
                if (frames == null) values[id] = param.format(v)
                else keys[id] = List(frames.length()) { k ->
                    frames.getJSONArray(k).let { Keyframe(it.getDouble(0).toFloat(), param.format(it.get(1)), it.optString(2).takeIf(String::isNotBlank)) }
                }
            }
            return EffectPreset(name, values, keys)
        }
    }
}
