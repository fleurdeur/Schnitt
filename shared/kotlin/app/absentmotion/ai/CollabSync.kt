package app.absentmotion.ai

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode

/**
 * Layer-level delta sync for realtime collab. A patch carries changed or new
 * top-level scene children (layers include their effects, keyframes and
 * easing inside their node), removed child keys, the full child order, and
 * the root(scene) attributes. Media children are keyed by content hash so a
 * file rewritten to a local URI on the receiving phone still matches.
 */
internal data class CollabPatch(
    val rootAttrs: Map<String, String>,
    val upserts: List<String>,
    val removes: List<String>,
    val order: List<String>,
)

internal object CollabSync {
    fun childKey(node: XmlNode, unnamedCounters: MutableMap<String, Int>): String {
        val stable = when (node.name) {
            "media" -> node["collabSha"] ?: node["uri"] ?: ""
            else -> node["id"] ?: ""
        }
        if (stable.isNotEmpty()) return node.name + "|" + stable
        val n = unnamedCounters.getOrPut(node.name) { 0 }
        unnamedCounters[node.name] = n + 1
        return node.name + "#" + n
    }

    fun keyedChildren(root: XmlNode): LinkedHashMap<String, XmlNode> {
        val counters = HashMap<String, Int>()
        val out = LinkedHashMap<String, XmlNode>()
        for (child in root.children) out[childKey(child, counters)] = child
        return out
    }

    fun diff(oldXml: String, newXml: String): CollabPatch {
        val oldRoot = XmlNode.parse(oldXml)
        val newRoot = XmlNode.parse(newXml)
        val oldKids = keyedChildren(oldRoot)
        val newKids = keyedChildren(newRoot)
        val upserts = newKids.entries.filter { (key, node) ->
            val old = oldKids[key]
            old == null || old.toXml() != node.toXml()
        }.map { it.value.toXml() }
        val removes = oldKids.keys.filter { it !in newKids }
        return CollabPatch(
            rootAttrs = LinkedHashMap(newRoot.attrs),
            upserts = upserts,
            removes = removes,
            order = newKids.keys.toList(),
        )
    }

    /** [rewrite] maps an incoming node to its local form (media URI rewrite)
     *  while pool keys stay in sender space, so order still resolves. */
    fun apply(xml: String, patch: CollabPatch, rewrite: (XmlNode) -> XmlNode = { it }): String {
        val root = XmlNode.parse(xml, XmlNode.PROJECT_NODES)
        val pool = keyedChildren(root).toMutableMap()
        for (key in patch.removes) pool.remove(key)
        for (upsert in patch.upserts) {
            val node = XmlNode.parse(upsert, 500_000)
            val key = childKey(node, HashMap())
            pool[key] = rewrite(node)
        }
        // Unnamed children in the sender's order list use sender counters;
        // named keys resolve from the pool directly.
        val children = patch.order.mapNotNull { key ->
            pool[key] ?: run {
                // Fall back to positional unnamed child of the same tag.
                val tag = key.substringBefore('#').substringBefore('|')
                val nth = key.substringAfter('#', "").toIntOrNull() ?: 0
                root.children.filter { it.name == tag }.getOrNull(nth)
            }
        }
        return XmlNode(root.name, LinkedHashMap(patch.rootAttrs), children, root.text).toXml()
    }

    /** Top-level media declarations of a scene XML. */
    fun mediaNodes(xml: String): List<XmlNode> = XmlNode.parse(xml).children.filter { it.name == "media" }

    /** Scene XML with every media node's URI replaced through [resolve]
     *  (null keeps the original). Used to stamp collabSha / local URIs. */
    fun withMediaUris(xml: String, resolve: (XmlNode) -> XmlNode?): String {
        val root = XmlNode.parse(xml)
        var changed = false
        val children = root.children.map { child ->
            if (child.name != "media") child else {
                val replaced = resolve(child)
                if (replaced == null || replaced == child) child else {
                    changed = true
                    replaced
                }
            }
        }
        if (!changed) return xml
        return root.copy(children = children).toXml()
    }

    fun sceneXml(scene: Scene): String = scene.node.toXml()
}
