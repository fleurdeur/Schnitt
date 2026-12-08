package app.absentmotion.ai

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Discord Rich Presence over the Gateway WebSocket (the transport Android
 * RPC apps use: the phone Discord app exposes no local IPC endpoint to
 * other apps, so presence on a phone goes through the gateway with the
 * OAuth access token from Discord sign-in ([DiscordOAuth]), encrypted
 * on-device by [AgentSecrets], never logged or sent anywhere except
 * Discord. There is deliberately no manual account-token field).
 *
 * Independent implementation of Discord's public gateway protocol:
 * hello (op 10) -> identify (op 2) -> ready -> presence update (op 3),
 * with sequence-tracked heartbeats (op 1) and reconnect backoff.
 * Every failure is a silent no-op: presence is best-effort by design.
 */
internal object DiscordGateway {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "discord-gateway").apply { isDaemon = true }
    }

    @Volatile private var socket: WebSocket? = null
    @Volatile private var tokenUsed = ""
    @Volatile private var ready = false
    @Volatile private var stopped = true
    @Volatile private var sequence: Long? = null
    @Volatile private var heartbeat: ScheduledFuture<*>? = null
    @Volatile private var reconnect: ScheduledFuture<*>? = null
    @Volatile private var backoffSec = 2L
    @Volatile private var lastSentAt = 0L
    @Volatile private var lastText = ""
    @Volatile private var pending: JSONObject? = null
    @Volatile private var legacyManualTokenCleared = false

    /**
     * Shows [details]/[state] through the gateway when the user is signed
     * in with Discord. De-duplicated and throttled like the IPC path;
     * [force] (settings Apply/toggle) bypasses both. Does nothing without
     * an OAuth sign-in — there is no manual account-token path.
     */
    fun update(context: Context, details: String, state: String?, startSec: Long, force: Boolean = false, clientId: String = "") {
        val appCtx = context.applicationContext
        if (!legacyManualTokenCleared) {
            legacyManualTokenCleared = true
            runCatching { DiscordOAuth.clearLegacyManualToken(appCtx) }
        }
        val oauthAccess = runCatching { AgentSecrets.readSlot(appCtx, DiscordOAuth.ACCESS_SLOT) }
            .getOrDefault("")
        if (oauthAccess.isBlank()) {
            stop()
            return
        }
        // Automatic scope check: never identify with a token Discord did
        // not grant the presence scope to (Settings offers Reconnect).
        if (!DiscordOAuth.hasRequiredScopes(appCtx)) {
            stop()
            return
        }
        val text = details + "\n" + (state ?: "")
        val now = System.currentTimeMillis()
        if (!force && text == lastText && now - lastSentAt < 60_000) return
        if (!force && now - lastSentAt < 15_000 && text != lastText) {
            // Rate limited: drop this update; the next refresh re-sends.
            return
        }
        lastText = text
        lastSentAt = now
        val activity = JSONObject()
            .put("name", "Schnitt")
            .put("type", 0)
            .put("details", details.take(128))
        // The application id ties the activity to the user's Discord app so
        // Discord renders its icon/name (the social-layer presence model).
        clientId.trim().toLongOrNull()?.takeIf { it > 0 }?.let { activity.put("application_id", it) }
        if (!state.isNullOrBlank()) activity.put("state", state.take(128))
        if (startSec > 0) activity.put("timestamps", JSONObject().put("start", startSec))
        pending = activity
        val expiresAt = runCatching {
            AgentSecrets.readSlot(appCtx, DiscordOAuth.EXPIRES_SLOT).toLongOrNull()
        }.getOrNull() ?: 0L
        val fresh = expiresAt == 0L || System.currentTimeMillis() + 60_000 < expiresAt
        if (fresh) {
            val wire = "Bearer $oauthAccess"
            if (wire != tokenUsed || socket == null) connect(wire) else if (ready) sendPresence()
        } else {
            // Expired: refresh on the gateway thread, then connect. If the
            // refresh fails there is no fallback credential — stay silent.
            scheduler.execute {
                val refreshed = runCatching {
                    DiscordOAuth.validAccessTokenBlocking(appCtx, clientId)
                }.getOrNull()
                if (!refreshed.isNullOrBlank()) {
                    val wire = "Bearer $refreshed"
                    if (wire != tokenUsed || socket == null) connect(wire)
                }
            }
        }
    }

    /** Forgets the activity and closes the gateway connection. */
    fun clear() {
        lastText = ""
        pending = null
        stop(clearPresence = true)
    }

    fun stop() = stop(clearPresence = false)

    private fun stop(clearPresence: Boolean) {
        stopped = true
        ready = false
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        runCatching { reconnect?.cancel(false) }
        reconnect = null
        val ws = socket
        socket = null
        tokenUsed = ""
        if (ws != null) {
            if (clearPresence) {
                runCatching { ws.send(presencePayload(null)) }
            }
            runCatching { ws.close(1000, "schnitt") }
        }
    }

    private fun connect(token: String) {
        stopped = false
        tokenUsed = token
        ready = false
        sequence = null
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        runCatching { socket?.close(1000, "schnitt reconnect") }
        val request = Request.Builder()
            .url("wss://gateway.discord.gg/?v=9&encoding=json")
            .build()
        socket = runCatching {
            client.newWebSocket(request, object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    handle(webSocket, text, token)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onSocketDead(token)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onSocketDead(token)
                }
            })
        }.getOrNull()
        if (socket == null) scheduleReconnect(token)
    }

    private fun scheduleReconnect(token: String) {
        if (stopped || tokenUsed != token) return
        ready = false
        runCatching { heartbeat?.cancel(false) }
        heartbeat = null
        val delay = backoffSec
        backoffSec = (backoffSec * 2).coerceAtMost(60L)
        runCatching {
            reconnect?.cancel(false)
            reconnect = scheduler.schedule({
                if (!stopped && tokenUsed == token) connect(token)
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun onSocketDead(token: String) {
        if (socket != null && tokenUsed == token) socket = null
        scheduleReconnect(token)
    }

    private fun handle(webSocket: WebSocket, text: String, token: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val op = msg.optInt("op", -1)
        val s = msg.optLong("s", -1L)
        if (s >= 0) sequence = s
        when (op) {
            10 -> { // Hello: heartbeat interval, then identify.
                val interval = msg.optJSONObject("d")?.optLong("heartbeat_interval", 41_250L) ?: 41_250L
                startHeartbeat(webSocket, interval)
                identify(webSocket, token)
            }
            0 -> if (msg.optString("t") == "READY" || msg.optString("t") == "RESUMED") {
                ready = true
                backoffSec = 2L
                sendPresence()
            }
            7, 9 -> scheduleReconnect(token) // Reconnect / Invalid session.
        }
    }

    private fun startHeartbeat(webSocket: WebSocket, intervalMs: Long) {
        runCatching { heartbeat?.cancel(false) }
        val period = (intervalMs * 0.9).toLong().coerceAtLeast(5_000L)
        heartbeat = scheduler.scheduleWithFixedDelay({
            runCatching {
                val payload = JSONObject().put("op", 1)
                val seq = sequence
                if (seq != null) payload.put("d", seq) else payload.put("d", JSONObject.NULL)
                webSocket.send(payload.toString())
            }
        }, 400, period, TimeUnit.MILLISECONDS)
    }

    private fun identify(webSocket: WebSocket, token: String) {
        // Shape proven by Android social-layer clients: capabilities +
        // intents bitfields and the expanded client properties block.
        val payload = JSONObject()
            .put("op", 2)
            .put(
                "d", JSONObject()
                    .put("token", token)
                    .put("capabilities", 69680)
                    .put("intents", 952897536)
                    .put(
                        "properties", JSONObject()
                            .put("os", "Android")
                            .put("browser", "Schnitt")
                            .put("device", "Android")
                            .put("browser_user_agent", "Schnitt")
                            .put("browser_version", "1.0")
                            .put("client_version", "1.0")
                            .put("client_build_number", 1)
                            .put("native_build_number", 1)
                            .put("release_channel", "unknown"),
                    )
                    .put(
                        "presence", JSONObject()
                            .put("status", "online")
                            .put("since", 0)
                            .put("activities", org.json.JSONArray())
                            .put("afk", false),
                    )
                    .put("compress", false),
            )
        runCatching { webSocket.send(payload.toString()) }
    }

    private fun presencePayload(activity: JSONObject?): String {
        val activities = org.json.JSONArray()
        if (activity != null) activities.put(activity)
        return JSONObject()
            .put("op", 3)
            .put(
                "d", JSONObject()
                    .put("since", JSONObject.NULL)
                    .put("activities", activities)
                    .put("status", "online")
                    .put("afk", false),
            )
            .toString()
    }

    private fun sendPresence() {
        val ws = socket ?: return
        if (!ready) return
        runCatching { ws.send(presencePayload(pending)) }
    }
}
