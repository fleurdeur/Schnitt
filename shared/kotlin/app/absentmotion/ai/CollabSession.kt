package app.absentmotion.ai

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.model.XmlNode
import app.absentmotion.model.mapMediaUris
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class CollabRole { Editor, Viewer }

internal enum class CollabMode { Off, Hosting, Guest }

internal data class CollabPeer(
    val id: String,
    val name: String,
    val role: CollabRole,
    val frame: Int = 0,
    val selectedId: Long? = null,
    val isHost: Boolean = false,
    val selectedLabel: String = "",
) {
    val color: Int get() = CollabColors[((id.hashCode() and 0x7FFFFFFF) % CollabColors.size)]
}

internal val CollabColors = listOf(0xFF7C6CF0.toInt(), 0xFF3FA7A3.toInt(), 0xFFE2703A.toInt(), 0xFFD6498B.toInt(), 0xFF5E9B47.toInt(), 0xFF3A86C8.toInt(), 0xFFC8A13A.toInt(), 0xFF8B5CF6.toInt())

/**
 * Realtime collab session. The host phone is the authority: it owns the
 * revision counter, enforces Editor/Viewer roles, and re-broadcasts accepted
 * patches. Guests apply only host-accepted patches, so concurrent edits
 * converge on the host order instead of diverging. Everything (layers,
 * effects, keyframes, easing, order) rides inside scene-XML patches; media
 * files transfer by content hash ahead of the patch that references them.
 *
 * Transports are pluggable: the built-in LAN WebSocket server, or any
 * dumb room relay (see server/collab-relay) for internet sessions.
 */
internal object CollabSession {
    var mode by mutableStateOf(CollabMode.Off)
        private set
    var status by mutableStateOf("")
    var roomUrl by mutableStateOf("")
    var selfName by mutableStateOf("")
    var selfRole by mutableStateOf(CollabRole.Editor)
    var peers by mutableStateOf<List<CollabPeer>>(emptyList())
    var rev by mutableStateOf(0L)
        private set

    /** Host project facts from scene.info (title/size/fps/duration). */
    var projectInfo by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private val selfId = UUID.randomUUID().toString()
    @Volatile private var hostId: String? = null
    @Volatile private var uplink: ((String?, String) -> Unit)? = null
    @Volatile private var lastSyncedXml: String? = null
    @Volatile private var stopped = true

    /** Set by the panel: applies a remote scene XML to the editor. */
    @Volatile var onApplyRemote: ((String) -> Unit)? = null

    private val peerRoles = ConcurrentHashMap<String, CollabRole>()
    private val peerNames = ConcurrentHashMap<String, String>()
    private val uriToSha = ConcurrentHashMap<String, String>()
    private val ackLatches = ConcurrentHashMap<String, CountDownLatch>()
    private val receiving = ConcurrentHashMap<String, Pair<FileOutputStream, MessageDigest>>()
    private val mediaSizes = ConcurrentHashMap<String, Long>()
    private val mediaExts = ConcurrentHashMap<String, String>()

    /** Serializes revision/base-map mutations: local-edit flushes (IO
     *  threads), patch acceptance and op application (transport threads)
     *  all move [rev] and [lastSyncedXml] together, and must not interleave. */
    private val syncLock = Any()

    /** Media shas already offered to the room this session. Without this,
     *  the host re-sent every project file on every edit (its editor XML
     *  never carries collabSha), truncating in-flight transfers. */
    private val offeredShas = ConcurrentHashMap.newKeySet<String>()

    /** "from@rev" of guest patches the host has accepted, so a duplicate
     *  delivery is dropped instead of being re-applied over newer state. */
    private val seenGuestPatches = ConcurrentHashMap.newKeySet<String>()

    /** Patches/ops buffered until their media arrives, in arrival order.
     *  A single slot lost every patch but the latest while waiting, and
     *  applying only the latest against an older base lost layers that
     *  were added in the dropped intermediate patch. */
    private val pendingPatches = mutableListOf<JSONObject>()
    private val pendingOps = mutableListOf<JSONObject>()

    // --- message authentication (HMAC-SHA256 over the room key) ---
    // Every outbound frame is signed; inbound frames with a bad signature or
    // a replayed nonce are dropped before any dispatch. This holds even on
    // plaintext LAN layouts and through the dumb relay: knowing the room
    // code is required to forge a patch, presence or media chunk.
    @Volatile private var hmacKey: ByteArray? = null
    private val seenNonces = Collections.synchronizedSet(LinkedHashSet<String>())

    private fun deriveKey(material: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(("schnitt-collab-v1:" + material).toByteArray(Charsets.UTF_8))
    }

    private fun sign(text: String): String {
        val key = hmacKey ?: return text
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return text
        val nonce = UUID.randomUUID().toString()
        json.put("nonce", nonce)
        val body = json.toString()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val sig = mac.doFinal(body.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        json.put("sig", sig)
        return json.toString()
    }

    private fun verify(text: String): Boolean {
        val key = hmacKey ?: return true
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return false
        val sig = json.optString("sig")
        val nonce = json.optString("nonce")
        if (sig.isEmpty() || nonce.isEmpty()) return false
        val body = JSONObject()
        for (field in json.keys()) {
            if (field != "sig") body.put(field, json.get(field))
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val expected = mac.doFinal(body.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val ok = MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), sig.toByteArray(Charsets.US_ASCII))
        if (!ok) return false
        synchronized(seenNonces) {
            if (!seenNonces.add(nonce)) return false
            if (seenNonces.size > 4096) {
                val iter = seenNonces.iterator()
                repeat(1024) { if (iter.hasNext()) { iter.next(); iter.remove() } }
            }
        }
        return true
    }

    /** Signed uplink used by every send path. */
    private fun emit(target: String?, text: String) {
        uplink?.invoke(target, sign(text))
    }

    private val isHost: Boolean get() = mode == CollabMode.Hosting

    // ---------- lifecycle ----------

    fun startHosting(url: String, name: String, initialXml: String, send: (String?, String) -> Unit, keyMaterial: String = "") {
        reset()
        mode = CollabMode.Hosting
        stopped = false
        selfName = name
        selfRole = CollabRole.Editor
        hostId = selfId
        roomUrl = url
        uplink = send
        hmacKey = deriveKey(keyMaterial.ifBlank { roomOf(url) })
        lastSyncedXml = initialXml
        rev = 0
        projectInfo = runCatching { CollabSync.sceneInfo(initialXml) }.getOrDefault(emptyMap())
        peers = listOf(CollabPeer(selfId, name, CollabRole.Editor, isHost = true))
        status = "Hosting — share the room link"
        emit(null, helloJson(host = true))
    }

    fun startGuest(url: String, name: String, send: (String?, String) -> Unit, keyMaterial: String = "") {
        reset()
        mode = CollabMode.Guest
        stopped = false
        selfName = name
        selfRole = CollabRole.Editor
        roomUrl = url
        uplink = send
        hmacKey = deriveKey(keyMaterial.ifBlank { roomOf(url) })
        status = "Joining…"
        emit(null, helloJson(host = false))
    }

    fun stop() {
        stopped = true
        mode = CollabMode.Off
        uplink = null
        peers = emptyList()
        status = ""
        roomUrl = ""
        rev = 0
        lastSyncedXml = null
        synchronized(pendingPatches) { pendingPatches.clear() }
        synchronized(pendingOps) { pendingOps.clear() }
        offeredShas.clear()
        seenGuestPatches.clear()
        peerRoles.clear()
        peerNames.clear()
    }

    private fun roomOf(url: String): String =
        url.substringAfter("room=", "").substringBefore('&').substringBefore('#').substringBefore(' ')

    private fun reset() {
        synchronized(seenNonces) { seenNonces.clear() }
        hmacKey = null
        peerRoles.clear()
        peerNames.clear()
        ackLatches.clear()
        receiving.values.forEach { runCatching { it.first.close() } }
        receiving.clear()
        mediaExts.clear()
        mediaSizes.clear()
        synchronized(pendingPatches) { pendingPatches.clear() }
        synchronized(pendingOps) { pendingOps.clear() }
        offeredShas.clear()
        seenGuestPatches.clear()
    }

    /** Called by the transports when the socket dies. */
    fun transportClosed(message: String) {
        if (stopped) return
        status = message
    }

    /** The panel reports the scene XML it just applied remotely, so the next
     *  local-change check does not echo it back as a new edit. */
    fun noteApplied(xml: String) {
        synchronized(syncLock) { lastSyncedXml = xml }
    }

    private fun projectInfoFromAttrs(attrs: Map<String, String>): Map<String, String> =
        LinkedHashMap(attrs.filterKeys { it in CollabSync.PROJECT_SETTING_KEYS })

    // ---------- local edits ----------

    /** Debounced by the panel. Sends media first (hash-addressed), then the
     *  layer patch. No-op when the scene matches what we last synced. */
    fun onLocalXml(context: Context, xml: String) {
        if (stopped || mode == CollabMode.Off) return
        if (selfRole == CollabRole.Viewer && !isHost) {
            status = "Viewer — ask the host to make you an editor"
            return
        }
        synchronized(syncLock) {
            val base = lastSyncedXml ?: return
            if (xml == base) return
        }
        try {
            // Media stamping/offering does file IO (and, for a guest, waits
            // for the host ack), so it stays outside syncLock; the
            // revision/base update below re-reads the base under the lock
            // in case a remote patch landed meanwhile.
            val stamped = stampMedia(context, xml)
            synchronized(syncLock) {
                val base = lastSyncedXml ?: return
                if (stamped == base) {
                    lastSyncedXml = stamped
                    return
                }
                val patch = CollabSync.diff(base, stamped)
                val nextRev = ++rev
                lastSyncedXml = stamped
                projectInfo = projectInfoFromAttrs(patch.rootAttrs)
                val msg = JSONObject()
                    .put("t", "patch")
                    .put("from", selfId)
                    .put("rev", nextRev)
                    .put("via", isHost)
                    .put("patch", patchJson(patch))
                if (isHost) {
                    emit(null, msg.toString())
                } else {
                    emit(hostId, msg.toString())
                }
            }
        } catch (e: Exception) {
            status = "Collab sync failed: ${e.message}"
        }
    }

    /** Ensures every media node (top-level or nested in a group) has a
     *  collabSha and its file has been offered to the room. Each sha is
     *  offered once per session — [forceOffer] (a guest just joined)
     *  re-offers so the newcomer receives pre-existing media too. Newly
     *  added media is therefore pushed to already-joined guests from the
     *  ordinary local-edit flush, before the patch that references it. */
    private fun stampMedia(context: Context, xml: String, forceOffer: Boolean = false): String {
        var stamped = xml
        for (media in CollabSync.allMediaNodes(xml)) {
            val uri = media["uri"] ?: continue
            val existing = media["collabSha"] ?: uriToSha[uri]
            val sha = existing ?: run {
                val staged = stageFromUri(context, uri) ?: continue
                val digest = sha256File(staged)
                uriToSha[uri] = digest
                digest
            }
            val file = findStored(context, sha) ?: stageFromUri(context, uri)?.also { renameStored(context, it, sha, media) }
            if (file != null && uriToSha[sha] == null) uriToSha[sha] = sha
            if (media["collabSha"] == null) {
                stamped = CollabSync.withMediaUris(stamped) { node ->
                    if (node["uri"] == uri && node["collabSha"] == null) node.with("collabSha", sha) else null
                }
            }
            if (file != null && (media["collabSha"] == null || forceOffer)) {
                val firstOffer = offeredShas.add(sha)
                if (forceOffer || firstOffer) sendMedia(context, file, sha, media)
            }
        }
        return stamped
    }

    private fun sendMedia(context: Context, file: File, sha: String, media: XmlNode) {
        val latch = CountDownLatch(1)
        ackLatches[sha] = latch
        val mime = media["type"] ?: "application/octet-stream"
        val name = media["filename"] ?: file.name
        emit(null, JSONObject().put("t", "mediaBegin").put("from", selfId).put("sha", sha)
            .put("size", file.length()).put("mime", mime).put("name", name).toString())
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                emit(null, JSONObject().put("t", "mediaChunk").put("from", selfId).put("sha", sha)
                    .put("data", Base64.encodeToString(buffer.copyOf(n), Base64.NO_WRAP)).toString())
            }
        }
        emit(null, JSONObject().put("t", "mediaEnd").put("from", selfId).put("sha", sha).toString())
        if (!isHost) latch.await(10, TimeUnit.SECONDS)
        ackLatches.remove(sha)
    }

    fun sendPresence(frame: Int, selectedId: Long?, selectedLabel: String = "") {
        if (stopped || mode == CollabMode.Off) return
        emit(null, JSONObject().put("t", "presence").put("from", selfId)
            .put("name", selfName).put("role", selfRole.name)
            .put("frame", frame).put("sel", selectedId ?: -1).put("sellabel", selectedLabel).toString())
    }

    /** Guest -> host explicit edit operation. The host applies it to its own
     *  scene (role-checked) and rebroadcasts the resulting patch, so guests
     *  always converge on host state. Ops: layer.add / layer.set /
     *  layer.delete / layer.select / scene.change. */
    fun sendOp(op: String, id: Long = 0, aboveId: Long = -1, xml: String = "", mediaXmls: List<String> = emptyList()) {
        if (stopped || mode == CollabMode.Off) return
        val media = JSONArray()
        mediaXmls.forEach { media.put(it) }
        emit(hostId, JSONObject().put("t", "op").put("from", selfId).put("op", op)
            .put("id", id).put("above", aboveId).put("xml", xml).put("media", media).toString())
    }

    /** Asks the host for the current full scene (guest resync). */
    fun requestResync() {
        if (!isHost) emit(hostId, JSONObject().put("t", "info").put("from", selfId).toString())
    }

    private fun onOp(msg: JSONObject, from: String) {
        if (!isHost || from == hostId) return
        synchronized(syncLock) {
            val role = peerRoles[from] ?: CollabRole.Editor
            val base = lastSyncedXml ?: return
            if (role == CollabRole.Viewer) {
                sendFullTo(from)
                return
            }
            val op = msg.optString("op")
            val xml = msg.optString("xml")
            val ctx = contextOrNull()
            if (op == "layer.select") {
                val sel = msg.optLong("id", -1).takeIf { it >= 0 }
                peers = peers.map { if (it.id == from) it.copy(selectedId = sel) else it }
                return
            }
            if (ctx != null) {
                val missing = Regex("collabSha=\"([0-9a-f]{64})\"").findAll(xml).map { it.groupValues[1] }.toList()
                    .firstOrNull { findStored(ctx, it) == null }
                if (missing != null) {
                    bufferPendingOp(msg)
                    emit(from, JSONObject().put("t", "need").put("from", selfId).put("to", from).put("sha", missing).toString())
                    return
                }
            }
            val media = ArrayList<String>()
            msg.optJSONArray("media")?.let { arr -> for (i in 0 until arr.length()) media += arr.optString(i) }
            val applied = runCatching {
                when (op) {
                    "layer.add" -> CollabSync.addLayer(base, xml, msg.optLong("above", -1).takeIf { it >= 0 }, media)
                    "layer.set" -> CollabSync.setLayer(base, xml, media)
                    "layer.delete" -> CollabSync.deleteLayer(base, msg.optLong("id", 0))
                    "scene.change" -> CollabSync.replaceScene(xml)
                    else -> return
                }
            }.getOrNull() ?: return
            val local = applyOpMedia(ctx, applied)
            val patch = CollabSync.diff(base, local)
            rev++
            lastSyncedXml = local
            projectInfo = projectInfoFromAttrs(patch.rootAttrs)
            onApplyRemote?.invoke(local)
            emit(null, JSONObject().put("t", "patch").put("from", selfId)
                .put("rev", rev).put("via", true).put("patch", patchJson(patch)).toString())
        }
    }

    private fun bufferPendingOp(msg: JSONObject) {
        val text = msg.toString()
        synchronized(pendingOps) {
            if (pendingOps.none { it.toString() == text }) pendingOps.add(msg)
        }
    }

    private fun bufferPendingPatch(msg: JSONObject) {
        val text = msg.toString()
        synchronized(pendingPatches) {
            if (pendingPatches.none { it.toString() == text }) pendingPatches.add(msg)
        }
    }

    /** Rewrites foreign media URIs in an applied op scene to local files. */
    private fun applyOpMedia(context: Context?, xml: String): String = remapMedia(context, xml)

    fun setPeerRole(peerId: String, role: CollabRole) {
        if (!isHost) return
        peerRoles[peerId] = role
        broadcastPeers()
        emit(peerId, JSONObject().put("t", "role").put("from", selfId).put("id", peerId).put("role", role.name).toString())
    }

    // ---------- inbound ----------

    fun onText(text: String) {
        if (stopped) return
        if (text.length > 16 * 1024 * 1024) return
        if (!verify(text)) return
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        dispatch(msg)
    }

    /** Handles an already-authenticated message. Buffered patches re-enter
     *  here directly after their media arrives (their nonce was consumed on
     *  first delivery, so they must not go through verify again). */
    private fun dispatch(msg: JSONObject) {
        val from = msg.optString("from")
        if (from == selfId) return
        val to = msg.optString("to", "")
        if (to.isNotEmpty() && to != selfId && msg.optString("t") in setOf("welcome", "need", "mediaBegin", "mediaChunk", "mediaEnd", "ack", "full")) return
        when (msg.optString("t")) {
            "hello" -> if (isHost) onHello(from, msg)
            "welcome" -> onWelcome(msg)
            "peers" -> onPeers(msg)
            "patch" -> onPatch(msg, from)
            "op" -> onOp(msg, from)
            "info" -> if (isHost) sendFullTo(from)
            "full" -> onFull(msg)
            "presence" -> onPresence(msg, from)
            "role" -> {
                if (msg.optString("id") == selfId) {
                    selfRole = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(CollabRole.Viewer)
                    status = if (selfRole == CollabRole.Viewer) "Viewer — view only" else "Editor"
                }
            }
            // Any peer holding the file serves it: the host asks guests for
            // media they added mid-session exactly like guests ask the host.
            // (Previously only the host answered, so a host/guest waiting on
            // guest-held media deadlocked with its patch buffered forever.)
            "need" -> onNeedMedia(from, msg.optString("sha"))
            "mediaBegin" -> onMediaBegin(msg)
            "mediaChunk" -> onMediaChunk(msg)
            "mediaEnd" -> onMediaEnd(msg, from)
            "ack" -> ackLatches[msg.optString("sha")]?.countDown()
        }
    }

    private fun onHello(from: String, msg: JSONObject) {
        val name = msg.optString("name", "Guest")
        peerNames[from] = name
        peerRoles.putIfAbsent(from, CollabRole.Editor)
        if (msg.optBoolean("host") && from != selfId) return // another host on a relay: ignore
        val base = lastSyncedXml ?: return
        // Stamp (and offer) media already in the project so a joining guest
        // actually receives the files, not just foreign content URIs.
        val ctx = contextOrNull()
        val xml = if (ctx != null) {
            // forceOffer: media already offered to earlier guests must be
            // offered again so this joiner receives the files.
            runCatching { stampMedia(ctx, base, forceOffer = true) }.getOrDefault(base)
        } else {
            base
        }
        synchronized(syncLock) { if (xml != base) lastSyncedXml = xml }
        val info = JSONObject()
        for ((k, v) in CollabSync.sceneInfo(xml)) info.put(k, v)
        emit(from, JSONObject().put("t", "welcome").put("from", selfId).put("to", from)
            .put("peerId", from).put("role", peerRoles[from]?.name ?: "Editor")
            .put("rev", rev).put("xml", xml).put("info", info).toString())
        broadcastPeers()
        status = "Hosting — $name joined"
    }

    private fun onWelcome(msg: JSONObject) {
        if (isHost) return
        hostId = msg.optString("from").ifEmpty { hostId }
        selfRole = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(CollabRole.Editor)
        rev = msg.optLong("rev", 0)
        msg.optJSONObject("info")?.let { info ->
            val map = LinkedHashMap<String, String>()
            info.keys().forEach { map[it] = info.optString(it) }
            projectInfo = map
        }
        val xml = msg.optString("xml")
        if (xml.isNotEmpty()) {
            adoptRemoteScene(xml)
        }
        status = "Connected as $selfRole"
    }

    private fun onFull(msg: JSONObject) {
        if (isHost) return
        val xml = msg.optString("xml")
        synchronized(syncLock) { rev = msg.optLong("rev", rev) }
        if (xml.isNotEmpty()) {
            // A resync carries the whole host scene, settings included:
            // refresh the displayed project facts from it, not only on hello.
            projectInfo = runCatching { CollabSync.sceneInfo(xml) }.getOrDefault(projectInfo)
            adoptRemoteScene(xml)
        }
    }

    /** Applies a host scene (welcome/resync): remaps media already on this
     *  device to local files, applies, then asks the host for any media
     *  that is still missing (arrivals re-remap the scene in onMediaEnd). */
    private fun adoptRemoteScene(xml: String) {
        val ctx = contextOrNull()
        val remapped = remapMedia(ctx, xml)
        synchronized(syncLock) {
            lastSyncedXml = remapped
            onApplyRemote?.invoke(remapped)
        }
        val hid = hostId
        if (ctx != null && !hid.isNullOrEmpty()) {
            for (sha in missingShasInXml(ctx, xml)) {
                emit(hid, JSONObject().put("t", "need").put("from", selfId).put("sha", sha).toString())
            }
        }
    }

    private fun onPeers(msg: JSONObject) {
        val list = msg.optJSONArray("list") ?: return
        val out = ArrayList<CollabPeer>()
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val id = p.optString("id")
            val role = runCatching { CollabRole.valueOf(p.optString("role")) }.getOrDefault(CollabRole.Editor)
            peerRoles[id] = role
            peerNames[id] = p.optString("name")
            if (id == selfId) selfRole = role
            out += CollabPeer(id, p.optString("name").ifEmpty { "Guest" }, role, isHost = p.optBoolean("host"))
        }
        // Keep our own entry (host) first when peers arrived from a guest relay.
        val mine = peers.firstOrNull { it.id == selfId }
        peers = (if (mine != null && out.none { it.id == selfId }) listOf(mine) else emptyList()) + out
    }

    private fun onPresence(msg: JSONObject, from: String) {
        val name = msg.optString("name", peerNames[from] ?: "Guest")
        peerNames[from] = name
        val role = runCatching { CollabRole.valueOf(msg.optString("role")) }.getOrDefault(peerRoles[from] ?: CollabRole.Editor)
        val frame = msg.optInt("frame", 0)
        val sel = msg.optLong("sel", -1).takeIf { it >= 0 }
        val selLabel = msg.optString("sellabel", "")
        peers = peers.map { if (it.id == from) it.copy(name = name, role = role, frame = frame, selectedId = sel, selectedLabel = selLabel) else it }
            .let { if (it.any { p -> p.id == from }) it else it + CollabPeer(from, name, role, frame, sel, selectedLabel = selLabel) }
        if (isHost) {
            // Relay presence to the room (LAN guests only hear the host).
            emit(null, msg.toString())
        }
    }

    private fun onPatch(msg: JSONObject, from: String) {
        val patchRev = msg.optLong("rev", 0)
        val patch = parsePatch(msg.optJSONObject("patch") ?: return) ?: return
        synchronized(syncLock) {
            if (isHost) {
                if (from == hostId) return
                val role = peerRoles[from] ?: CollabRole.Editor
                val xml = lastSyncedXml ?: return
                if (role == CollabRole.Viewer) {
                    sendFullTo(from)
                    return
                }
                val dedupeKey = "$from@$patchRev"
                if (dedupeKey in seenGuestPatches) return
                if (patchRev < rev) {
                    // Based on a scene older than the host's current one
                    // (the guest missed patches): its order list would
                    // delete layers the host gained since. Resync instead.
                    sendFullTo(from)
                    return
                }
                if (!mediaReady(contextOrNull(), patch)) {
                    bufferPendingPatch(msg)
                    emit(from, JSONObject().put("t", "need").put("from", selfId).put("to", from).put("sha", firstMissingSha(contextOrNull(), patch) ?: "").toString())
                    return
                }
                // Host and guest count revisions from the same welcome rev,
                // so a guest edit made while the host also edited arrives
                // at exactly the host's revision. That is a concurrent
                // edit, not a stale one: accept it under the next host
                // revision and relay it with that revision, instead of
                // rejecting it and erasing the guest's change with a full
                // resync. (patchRev < rev is handled above as stale.)
                val newRev = if (patchRev > rev) patchRev else rev + 1
                rev = newRev
                if (seenGuestPatches.size > 8192) seenGuestPatches.clear()
                seenGuestPatches.add(dedupeKey)
                val applied = applyPatchLocal(contextOrNull(), xml, patch)
                lastSyncedXml = applied
                projectInfo = projectInfoFromAttrs(patch.rootAttrs)
                onApplyRemote?.invoke(applied)
                val relayed = JSONObject(msg.toString()).put("via", true).put("rev", newRev)
                emit(null, relayed.toString())
            } else {
                if (!msg.optBoolean("via")) return
                if (patchRev <= rev) return
                val ctx = contextOrNull()
                if (!mediaReady(ctx, patch)) {
                    bufferPendingPatch(msg)
                    emit(hostId, JSONObject().put("t", "need").put("from", selfId).put("sha", firstMissingSha(ctx, patch) ?: "").toString())
                    return
                }
                val xml = lastSyncedXml ?: return
                rev = patchRev
                val applied = applyPatchLocal(ctx, xml, patch)
                lastSyncedXml = applied
                projectInfo = projectInfoFromAttrs(patch.rootAttrs)
                onApplyRemote?.invoke(applied)
            }
        }
    }

    private fun sendFullTo(peerId: String) {
        val xml = lastSyncedXml ?: return
        emit(peerId, JSONObject().put("t", "full").put("from", selfId).put("to", peerId)
            .put("rev", rev).put("xml", xml).toString())
    }

    private fun onNeedMedia(from: String, sha: String) {
        val ctx = contextOrNull() ?: return
        if (sha.isEmpty()) return
        val file = findStored(ctx, sha) ?: return
        emit(from, JSONObject().put("t", "mediaBegin").put("from", selfId).put("to", from).put("sha", sha)
            .put("size", file.length()).put("mime", "application/octet-stream").put("name", file.name).toString())
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                emit(from, JSONObject().put("t", "mediaChunk").put("from", selfId).put("to", from).put("sha", sha)
                    .put("data", Base64.encodeToString(buffer.copyOf(n), Base64.NO_WRAP)).toString())
            }
        }
        emit(from, JSONObject().put("t", "mediaEnd").put("from", selfId).put("to", from).put("sha", sha).toString())
    }

    // ---------- media store ----------

    @Volatile private var appCtx: Context? = null

    fun attachContext(context: Context) {
        appCtx = context.applicationContext
    }

    private fun contextOrNull(): Context? = appCtx

    private fun mediaDir(context: Context): File =
        File(checkNotNull(context.getExternalFilesDir(null)), "ai").apply { if (!exists()) mkdirs() }

    private fun findStored(context: Context, sha: String): File? {
        val dir = mediaDir(context)
        // A "$sha.part" file is an in-flight placeholder, not stored media:
        // counting it made mediaReady/remapMedia point layers at a partial
        // file (blank first render, then a glitch when the real file landed).
        return dir.listFiles()?.firstOrNull {
            it.isFile && it.name.startsWith("$sha.") && !it.name.endsWith(".part")
        }
    }

    private fun renameStored(context: Context, staged: File, sha: String, media: XmlNode): File {
        val ext = media["filename"]?.substringAfterLast('.', "")?.takeIf { it.length in 1..5 } ?: "bin"
        val target = File(staged.parentFile, "$sha.$ext")
        if (target.exists()) {
            staged.delete()
            return target
        }
        staged.renameTo(target)
        return target
    }

    private fun stageFromUri(context: Context, uri: String): File? {
        // Content URIs resolve through the provider; plain paths and file://
        // URIs (common for imported media) go through File directly. The old
        // provider-only path silently failed for those, so their media never
        // reached the other phone.
        val tmp = File(mediaDir(context), "collab-stage-${UUID.randomUUID()}.tmp")
        fun copyFrom(input: java.io.InputStream): Boolean = runCatching {
            input.use { tmp.outputStream().use { out -> it.copyTo(out) } }
            tmp.length() > 0
        }.getOrDefault(false)
        val opened = runCatching { context.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull()
        if (opened != null && copyFrom(opened)) return tmp
        val path = runCatching { Uri.parse(uri).path }.getOrNull() ?: uri
        val file = File(path)
        if (file.isFile && runCatching { copyFrom(file.inputStream()) }.getOrDefault(false)) return tmp
        tmp.delete()
        return null
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun onMediaBegin(msg: JSONObject) {
        val ctx = contextOrNull() ?: return
        val sha = msg.optString("sha")
        if (!sha.matches(Regex("[0-9a-f]{64}"))) return
        val declared = msg.optLong("size", 0)
        if (declared < 0 || declared > 4_000_000_000L) return
        mediaSizes[sha] = declared
        if (findStored(ctx, sha) != null) return
        // A duplicate mediaBegin (re-offer) while a transfer is in flight
        // must not truncate the stream the first offer is writing.
        if (receiving.containsKey(sha)) return
        val name = msg.optString("name", "bin")
        val ext = name.substringAfterLast('.', "bin").takeIf { it.length in 1..5 } ?: "bin"
        mediaExts[sha] = ext
        val tmp = File(mediaDir(ctx), "$sha.part")
        val out = FileOutputStream(tmp)
        receiving[sha] = out to MessageDigest.getInstance("SHA-256")
        tmp.deleteOnExit()
    }

    private fun onMediaChunk(msg: JSONObject) {
        val sha = msg.optString("sha")
        val (out, digest) = receiving[sha] ?: return
        val bytes = Base64.decode(msg.optString("data"), Base64.NO_WRAP)
        synchronized(out) {
            out.write(bytes)
            digest.update(bytes)
        }
    }

    private fun onMediaEnd(msg: JSONObject, from: String) {
        val ctx = contextOrNull() ?: return
        val sha = msg.optString("sha")
        val (out, digest) = receiving.remove(sha) ?: run {
            emit(from, JSONObject().put("t", "ack").put("from", selfId).put("to", from).put("sha", sha).toString())
            return
        }
        synchronized(out) { out.close() }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        // Extension announced at mediaBegin. (Recomputing it from existing
        // files, as before, always missed and stored every transfer as
        // ".bin", breaking decoders/playback that key off the suffix.)
        val ext = mediaExts.remove(sha) ?: findPartExt(ctx, sha)
        val part = File(mediaDir(ctx), "$sha.part")
        val expectedSize = mediaSizes.remove(sha) ?: 0L
        if (actual == sha && part.exists() && (expectedSize <= 0L || part.length() == expectedSize)) {
            val target = File(mediaDir(ctx), "$sha.$ext")
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                runCatching { part.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } } }
                part.delete()
            }
        } else {
            part.delete()
        }
        uriToSha[sha] = sha
        emit(from, JSONObject().put("t", "ack").put("from", selfId).put("to", from).put("sha", sha).toString())
        // Buffered patches/ops may now have their media. Drain in revision
        // order; any still missing media re-buffers itself in its handler.
        synchronized(syncLock) {
            val patches = synchronized(pendingPatches) {
                pendingPatches.sortedBy { it.optLong("rev", 0) }.also { pendingPatches.clear() }
            }
            patches.forEach { runCatching { dispatch(JSONObject(it.toString())) } }
            val ops = synchronized(pendingOps) {
                pendingOps.toList().also { pendingOps.clear() }
            }
            ops.forEach { runCatching { dispatch(JSONObject(it.toString())) } }
        }
        // Point any already-applied layers at the file that just arrived.
        synchronized(syncLock) {
            val current = lastSyncedXml
            if (current != null) {
                val remapped = remapMedia(contextOrNull(), current)
                if (remapped != current) {
                    lastSyncedXml = remapped
                    onApplyRemote?.invoke(remapped)
                }
            }
        }
    }

    private fun findPartExt(context: Context, sha: String): String =
        mediaDir(context).listFiles()?.firstOrNull { it.name.startsWith("$sha.") && !it.name.endsWith(".part") }
            ?.name?.substringAfterLast('.', "bin") ?: "bin"

    private fun missingShas(context: Context?, patch: CollabPatch): List<String> {
        if (context == null) return emptyList()
        val out = ArrayList<String>()
        fun walk(node: XmlNode) {
            if (node.name == "media") {
                val sha = node["collabSha"]
                if (sha != null && findStored(context, sha) == null) out += sha
            }
            node.children.forEach(::walk)
        }
        for (upsert in patch.upserts) {
            val node = runCatching { XmlNode.parse(upsert) }.getOrNull() ?: continue
            walk(node)
        }
        return out
    }

    private fun mediaReady(context: Context?, patch: CollabPatch): Boolean = missingShas(context, patch).isEmpty()

    private fun firstMissingSha(context: Context?, patch: CollabPatch): String? = missingShas(context, patch).firstOrNull()

    private fun applyPatchLocal(context: Context?, xml: String, patch: CollabPatch): String =
        remapMedia(context, CollabSync.apply(xml, patch) { it })

    /** Rewrites every media URI backed by a locally stored collab file to
     *  that local file, so previews/thumbnails resolve on this device.
     *
     *  Both halves matter: the <media> declarations AND every layer
     *  reference to them (fillImage/fillVideo/src, facepath uri, ai
     *  original/result). The media library and engine decode straight
     *  from the layer reference URI, so rewriting only the declaration
     *  left received layers pointing at the sender's foreign content URI
     *  — present on the timeline but blank in the preview. */
    private fun remapMedia(context: Context?, xml: String): String {
        if (context == null) return xml
        val localBySha = HashMap<String, String>()
        val oldToLocal = HashMap<String, String>()
        for (node in CollabSync.allMediaNodes(xml)) {
            val sha = node["collabSha"] ?: continue
            val file = findStored(context, sha) ?: continue
            val localUri = localBySha.getOrPut(sha) {
                aiMedia(context, file, node["type"] ?: "application/octet-stream", mapOf(
                    "width" to (node["width"] ?: ""), "height" to (node["height"] ?: ""),
                    "orientation" to (node["orientation"] ?: "0"),
                    "duration" to (node["duration"] ?: ""), "fps" to (node["fps"] ?: ""),
                )).declaration.uri
            }
            node["uri"]?.let { oldToLocal[it] = localUri }
        }
        if (oldToLocal.isEmpty()) return xml
        val stamped = CollabSync.withMediaUris(xml) { node ->
            val sha = node["collabSha"] ?: return@withMediaUris null
            val file = findStored(context, sha) ?: return@withMediaUris null
            val localUri = localBySha[sha] ?: return@withMediaUris null
            node.copy(attrs = LinkedHashMap(node.attrs).apply {
                this["uri"] = localUri
                this["filename"] = file.name
                this["size"] = "${file.length()}"
            })
        }
        val root = runCatching { XmlNode.parse(stamped, XmlNode.PROJECT_NODES) }.getOrNull() ?: return stamped
        return root.mapMediaUris { oldToLocal[it] ?: it }.toXml()
    }

    private fun missingShasInXml(context: Context?, xml: String): List<String> {
        if (context == null) return emptyList()
        return CollabSync.allMediaNodes(xml).mapNotNull { it["collabSha"] }
            .filter { findStored(context, it) == null }.distinct()
    }

    // ---------- json helpers ----------

    private fun helloJson(host: Boolean) = JSONObject()
        .put("t", "hello").put("from", selfId).put("name", selfName).put("host", host).toString()

    private fun broadcastPeers() {
        val list = JSONArray()
        for (peer in peers) {
            list.put(JSONObject().put("id", peer.id).put("name", peer.name).put("role", peer.role.name).put("host", peer.isHost))
        }
        emit(null, JSONObject().put("t", "peers").put("from", selfId).put("list", list).toString())
    }

    private fun patchJson(patch: CollabPatch): JSONObject {
        val up = JSONArray(); patch.upserts.forEach { up.put(it) }
        val rm = JSONArray(); patch.removes.forEach { rm.put(it) }
        val order = JSONArray(); patch.order.forEach { order.put(it) }
        val keys = JSONArray(); patch.keys.forEach { keys.put(it) }
        val attrs = JSONObject(); for ((k, v) in patch.rootAttrs) attrs.put(k, v)
        return JSONObject().put("attrs", attrs).put("up", up).put("rm", rm).put("order", order).put("keys", keys)
    }

    private fun parsePatch(json: JSONObject): CollabPatch? {
        val attrs = LinkedHashMap<String, String>()
        val attrsJson = json.optJSONObject("attrs")
        attrsJson?.keys()?.forEach { attrs[it] = attrsJson.optString(it) }
        if (attrs.size > 256) return null
        fun strings(key: String): List<String>? {
            val arr = json.optJSONArray(key) ?: return emptyList()
            if (arr.length() > 20_000) return null
            return List(arr.length()) { arr.optString(it) }
        }
        val upserts = strings("up") ?: return null
        // Bound untrusted patch sizes before any XML parsing happens.
        if (upserts.size > 2_000 || upserts.any { it.length > 8 * 1024 * 1024 }) return null
        // "keys" is absent on patches from older clients: CollabSync.apply
        // then recomputes upsert keys (with its legacy unnamed matching).
        val keys = strings("keys") ?: return null
        if (keys.size > 2_000) return null
        return CollabPatch(
            attrs, upserts, strings("rm") ?: return null, strings("order") ?: return null,
            if (keys.size == upserts.size) keys else emptyList(),
        )
    }
}
