package app.absentmotion.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context as AndroidContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.ai.CollabLan
import app.absentmotion.ai.CollabMode
import app.absentmotion.ai.CollabRole
import app.absentmotion.ai.CollabSession
import app.absentmotion.ai.CollabWsClient
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import java.security.SecureRandom

/**
 * Owns collab transports + sync watchers for as long as a session is live.
 * Lives outside the panel composition so closing the panel (to go edit)
 * never drops the room.
 */
internal object CollabRuntime {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lanServer: CollabLan.Server? = null
    private var relayClient: CollabWsClient? = null
    private var guestClient: CollabWsClient? = null
    private var editJob: Job? = null
    private var presenceJob: Job? = null
    private var activeState: EditorState? = null

    fun attach(state: EditorState, context: android.content.Context) {
        activeState = state
        CollabSession.attachContext(context.applicationContext)
        CollabSession.onApplyRemote = { xml ->
            scope.launch {
                val current = activeState ?: return@launch
                val parsed = runCatching { XmlNode.parse(xml, XmlNode.PROJECT_NODES) }.getOrNull() ?: return@launch
                if (current.groupPath.isNotEmpty()) current.leaveGroups()
                current.edit { Scene(parsed) }
                CollabSession.noteApplied(current.project.node.toXml())
            }
        }
    }

    private fun startWatchers(state: EditorState, context: android.content.Context) {
        editJob?.cancel()
        presenceJob?.cancel()
        editJob = scope.launch {
            snapshotFlow { state.project.node }
                .distinctUntilChanged()
                .collectLatest { node ->
                    delay(150) // collectLatest cancellation debounces rapid edits
                    val xml = node.toXml()
                    withContext(Dispatchers.IO) { CollabSession.onLocalXml(context.applicationContext, xml) }
                }
        }
        presenceJob = scope.launch {
            var lastSentAt = 0L
            snapshotFlow { Triple(state.playheadFrame, state.selectedId, state.selectedLayer?.label.orEmpty()) }
                .distinctUntilChanged()
                .collect { (frame, selected, label) ->
                    val now = System.currentTimeMillis()
                    if (now - lastSentAt >= 500) {
                        lastSentAt = now
                        CollabSession.sendPresence(frame, selected, label)
                    }
                }
        }
    }

    /** Hosts on LAN (pinned TLS) and, when [relayUrl] is set, on the relay too. */
    fun host(state: EditorState, context: android.content.Context, name: String, relayUrl: String): String {
        attach(state, context)
        stopTransports()
        val token = generateToken()
        val server = CollabLan.startServer(context, token)
        lanServer = server
        val url = CollabLan.roomUrl(context, token)
        val relay = relayUrl.trim().takeIf { it.isNotBlank() }
        if (relay != null) {
            val client = CollabWsClient(
                onText = { CollabSession.onText(it) },
                onClosed = { msg -> if (CollabSession.mode == CollabMode.Hosting) CollabSession.transportClosed("Relay: $msg") },
            )
            relayClient = client
            client.connect(relay)
        }
        server.start(
            onText = { CollabSession.onText(it) },
            onGone = { CollabSession.transportClosed("A guest left") },
        )
        CollabSession.startHosting(
            url = if (relay != null) "$url\n$relay" else url,
            name = name,
            initialXml = state.project.node.toXml(),
            send = { target, text ->
                runCatching { server.sendTo(target, text) }
                relayClient?.send(text)
            },
            keyMaterial = token,
        )
        startWatchers(state, context)
        state.settings.collabName = name
        return url
    }

    fun join(state: EditorState, context: android.content.Context, name: String, url: String) {
        attach(state, context)
        stopTransports()
        val client = CollabWsClient(
            onText = { CollabSession.onText(it) },
            onClosed = { msg -> CollabSession.transportClosed("Disconnected: $msg") },
        )
        guestClient = client
        client.connect(url.trim())
        CollabSession.startGuest(
            url = url.trim(),
            name = name,
            send = { _, text -> client.send(text) },
        )
        startWatchers(state, context)
        state.settings.collabName = name
    }

    fun stop() {
        CollabSession.stop()
        stopTransports()
        editJob?.cancel()
        presenceJob?.cancel()
        editJob = null
        presenceJob = null
    }

    private fun stopTransports() {
        runCatching { lanServer?.close() }
        runCatching { relayClient?.close() }
        runCatching { guestClient?.close() }
        lanServer = null
        relayClient = null
        guestClient = null
    }

    private fun generateToken(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return ByteArray(24).let { bytes ->
            random.nextBytes(bytes)
            bytes.joinToString("") { alphabet[(it.toInt() and 0xFF) % alphabet.length].toString() }
        }
    }
}

private fun copyCollabLink(context: AndroidContext, text: String) {
    if (text.isBlank()) return
    runCatching {
        val manager = context.getSystemService(AndroidContext.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Schnitt Collab", text))
    }
}

@Composable
internal fun CollabPanel(state: EditorState) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(state.settings.collabName.ifBlank { "Editor" }) }
    var joinUrl by remember { mutableStateOf("") }
    var relayUrl by remember { mutableStateOf("") }
    var lanUrl by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val mode = CollabSession.mode
    val live = mode != CollabMode.Off

    Dialog({ state.collabOpen = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xB3000000)).clickable { state.collabOpen = false }, Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(0.92f).clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                    .background(Am.Panel).navigationBarsPadding().imePadding().clickable { }
                    .verticalScroll(rememberScrollState()).padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(Am.Accent.copy(alpha = 0.14f)), Alignment.Center) {
                        Icon(PanelIcons.Link, null, Modifier.size(20.dp), tint = Am.Accent)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.collab_title), color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(
                            when {
                                mode == CollabMode.Hosting -> stringResource(R.string.collab_on)
                                mode == CollabMode.Guest -> CollabSession.status.ifBlank { stringResource(R.string.collab_on) }
                                else -> stringResource(R.string.collab_off)
                            },
                            color = Am.OnDarkDim, fontSize = 10.sp,
                        )
                    }
                    Box(Modifier.size(32.dp).clip(CircleShape).background(Am.Button).clickable { state.collabOpen = false }, Alignment.Center) {
                        Icon(ChromeIcons.CloseThick, null, Modifier.size(16.dp), tint = Am.OnDark)
                    }
                }
                Spacer(Modifier.height(14.dp))
                if (CollabSession.status.isNotBlank() && live) {
                    Text(CollabSession.status, color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(10.dp))
                }
                if (live && CollabSession.projectInfo.isNotEmpty()) {
                    val info = CollabSession.projectInfo
                    Text(
                        listOfNotNull(
                            info["title"]?.takeIf { it.isNotBlank() },
                            listOfNotNull(info["width"]?.takeIf { it.isNotBlank() }, info["height"]?.takeIf { it.isNotBlank() }).takeIf { it.isNotEmpty() }?.joinToString("x"),
                            info["fps"]?.takeIf { it.isNotBlank() }?.let { "$it fps" },
                        ).joinToString(" · "),
                        color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Text(stringResource(R.string.collab_name), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                CollabField(name, enabled = !live) { name = it }
                Spacer(Modifier.height(14.dp))

                if (!live) {
                    Text("HOST — SAME WI-FI (PINNED TLS)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.collab_link_hint), color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("RELAY LINK (OPTIONAL, FREE INTERNET ROOM)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    CollabField(relayUrl, hint = "wss://your-relay.workers.dev/collab?room=CODE") { relayUrl = it }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DialogPill(stringResource(R.string.collab_host), Modifier.weight(1f)) {
                            lanUrl = CollabRuntime.host(state, context, name.ifBlank { "Editor" }, relayUrl)
                            copied = false
                        }
                    }
                    if (lanUrl.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(lanUrl, color = Am.Accent, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(stringResource(R.string.collab_join), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    CollabField(joinUrl, hint = stringResource(R.string.collab_join_url)) { joinUrl = it }
                    Spacer(Modifier.height(10.dp))
                    DialogPill(stringResource(R.string.collab_join), Modifier.fillMaxWidth(), enabled = joinUrl.isNotBlank()) {
                        CollabRuntime.join(state, context, name.ifBlank { "Editor" }, joinUrl)
                    }
                } else {
                    val shownUrl = CollabSession.roomUrl.substringAfter('\n', CollabSession.roomUrl)
                    val joinedLinks = listOf(lanUrl, CollabSession.roomUrl).filter { it.isNotBlank() }.distinct()
                    for (link in joinedLinks) {
                        Text(link.substringAfter('\n', link), color = Am.Accent, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    if (joinedLinks.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        DialogPill(if (copied) "Copied" else "Copy link", Modifier.fillMaxWidth()) {
                            copyCollabLink(context, joinedLinks.joinToString("\n"))
                            copied = true
                        }
                        Text(shownUrl.ifEmpty { "" }, fontSize = 1.sp, color = Color.Transparent)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.collab_peers), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    for (peer in CollabSession.peers) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                                .background(Am.PanelInset).padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(peer.color)))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(peer.name + if (peer.isHost) " (host)" else "", color = Am.OnDark, fontSize = 13.sp, maxLines = 1)
                                Text(
                                    buildString {
                                        append("${peer.role.name} · frame ${peer.frame}")
                                        if (peer.selectedLabel.isNotBlank()) append(" · ${peer.selectedLabel}")
                                    },
                                    color = Am.Caption, fontSize = 11.sp, maxLines = 1,
                                )
                            }
                            if (mode == CollabMode.Hosting && !peer.isHost) {
                                Text(
                                    if (peer.role == CollabRole.Editor) "VIEWER" else "EDITOR",
                                    color = Am.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        CollabSession.setPeerRole(
                                            peer.id,
                                            if (peer.role == CollabRole.Editor) CollabRole.Viewer else CollabRole.Editor,
                                        )
                                    }.padding(6.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (mode == CollabMode.Guest) {
                        DialogPill("Sync project now", Modifier.fillMaxWidth()) {
                            CollabSession.requestResync()
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    DialogPill(stringResource(R.string.collab_stop), Modifier.fillMaxWidth(), primary = false, editor = true) {
                        CollabRuntime.stop()
                        lanUrl = ""
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Media, effects, keyframes and easing sync live. The host enforces Editor/Viewer roles; viewers' edits are rejected and re-synced.",
                    color = Am.Caption, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }
        }
    }
}

@Composable
private fun CollabField(value: String, hint: String = "", enabled: Boolean = true, onValue: (String) -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
            .background(Am.PanelInset).padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (value.isEmpty() && hint.isNotEmpty()) {
            Text(hint, color = Am.Caption, fontSize = 13.sp, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValue,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Am.OnDark, fontSize = 13.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            cursorBrush = SolidColor(Am.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
