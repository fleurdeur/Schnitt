package app.absentmotion.ui.home

import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.absentmotion.R
import app.absentmotion.tools.SaveMode
import app.absentmotion.tools.VideoDownloader
import app.absentmotion.ui.editor.SearchField
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.theme.Am
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class TikTokItem(
    val id: String,
    val url: String,
    val title: String,
    val author: String,
    val cover: String? = null,
    /** Declared (search page / video page) or probed values; null until known.
     *  Cards render instantly without them and update in place when filled. */
    val durationSec: Int? = null,
    val fps: Float? = null,
    val bitrateKbps: Int? = null,
)

/** Merges a later copy of the same video (new source batch / probe result)
 *  into the displayed one: richer title/cover win, known meta is kept. */
private fun mergeTikTokItem(old: TikTokItem, new: TikTokItem): TikTokItem {
    fun realTitle(t: String) = t.isNotBlank() && !t.startsWith("TikTok ·")
    val title = when {
        old.title == new.title -> old.title
        !realTitle(old.title) && realTitle(new.title) -> new.title
        !realTitle(new.title) -> old.title
        else -> if (new.title.length > old.title.length) new.title else old.title
    }
    return old.copy(
        title = title,
        cover = new.cover ?: old.cover,
        durationSec = new.durationSec ?: old.durationSec,
        fps = new.fps ?: old.fps,
        bitrateKbps = new.bitrateKbps ?: old.bitrateKbps,
    )
}

internal fun formatClockSec(sec: Int): String =
    if (sec < 0) "--:--" else "%d:%02d".format(sec / 60, sec % 60)

/** One-line card chip, e.g. "60 fps · 0:32 · 2.4 Mb/s". Null when the video
 *  carries no known meta yet (the card itself never waits for this). */
internal fun cardMetaLabel(item: TikTokItem): String? {
    val parts = mutableListOf<String>()
    item.fps?.takeIf { it > 0f }?.let { parts += "%.0f fps".format(it) }
    item.durationSec?.takeIf { it > 0 }?.let { parts += formatClockSec(it) }
    item.bitrateKbps?.takeIf { it > 0 }?.let { kbps ->
        parts += if (kbps >= 1000) "%.1f Mb/s".format(kbps / 1000.0) else "$kbps kb/s"
    }
    return parts.joinToString(" · ").takeIf { it.isNotBlank() }
}

/** Bounded parallelism for per-card probing (fps/frame) across the whole
 *  screen: at most two probes touch the network/decoders at once, however
 *  fast the user scrolls. Waiters are cancelled with their card. */
private val cardProbeGate = Semaphore(2)

/** Creator + engagement counts shown in the preview overlay. */
private data class TikTokInfo(
    val author: String,
    val avatar: String? = null,
    val likes: Long = 0,
    val comments: Long = 0,
    val shares: Long = 0,
    val plays: Long = 0,
)

internal fun compactCount(value: Long): String = when {
    value <= 0L -> "0"
    value < 1_000L -> value.toString()
    value < 10_000L -> "%.1fK".format(value / 1_000.0).trimEnd('0').trimEnd('.')
    value < 1_000_000L -> "${value / 1_000}K"
    value < 10_000_000L -> "%.1fM".format(value / 1_000_000.0).trimEnd('0').trimEnd('.')
    else -> "${value / 1_000_000}M"
}

private fun parseSearchSummary(raw: String?): Pair<List<TikTokItem>, Boolean>? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return null
    if (text.isBlank()) return null
    val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
    val arr = root.optJSONArray("items") ?: return null
    val out = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val url = o.optString("url").substringBefore("?")
        val id = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1) ?: return@mapNotNull null
        val author = url.substringAfter("@", "").substringBefore("/")
        val title = o.optString("text").lines().firstOrNull { it.isNotBlank() }?.trim()?.take(140)
            ?: "TikTok · @$author"
        TikTokItem(
            id, url, title, "@$author",
            o.optString("cover").takeIf { it.startsWith("http") },
            durationSec = o.optInt("dur").takeIf { it > 0 },
        )
    }.distinctBy { it.id }
    return out to root.optBoolean("verify")
}

private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"

// Time budgets (ms). First paint targets <10s: no source may hold the
// empty screen hostage past FIRST_PAINT_BUDGET_MS (except a visible
// TikTok verification, which needs the user).
private const val FIRST_PAINT_BUDGET_MS = 9_000L
private const val SEARCH_SETTLE_BUDGET_MS = 14_000L
private const val WEB_SEARCH_BUDGET_MS = 12_000L
private const val HARVEST_ITEM_BUDGET_MS = 9_000L
private const val HARVEST_CAP_PER_PAGE = 24
private const val HARVEST_PARALLEL = 2

@Composable
private fun LinkPill(label: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(color).clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TikTokCard(
    item: TikTokItem,
    harvestedLinks: List<String> = emptyList(),
    knownPlayUrl: String? = null,
    onMeta: (TikTokItem) -> Unit = {},
    onOpen: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    // Lazy, bounded, strictly budgeted probe: the card paints immediately
    // with whatever meta it already declares, then a background probe (max
    // 2 at a time screen-wide, 8s per card, cancelled when the card leaves
    // the grid) fills in real fps/duration/bitrate — and a grabbed frame
    // for cover-less results — updating this card in place via onMeta.
    var thumbFile by remember(item.id, item.cover) { mutableStateOf<File?>(null) }
    LaunchedEffect(item.id, knownPlayUrl) {
        if (item.fps != null && item.durationSec != null && item.bitrateKbps != null &&
            (item.cover != null || thumbFile != null)
        ) return@LaunchedEffect
        // The background link harvest often supplies a play URL for free;
        // give it a brief head start so the card probe doesn't re-fetch
        // the same video page the harvest just read.
        if (knownPlayUrl == null) delay(2_000)
        val probe = withTimeoutOrNull(8_000) {
            TikTokWeb.probeCard(item, knownPlayUrl, context.cacheDir)
        } ?: return@LaunchedEffect
        if (probe.thumb != null) thumbFile = probe.thumb
        if (probe.fps != null || probe.durationSec != null || probe.bitrateKbps != null) {
            onMeta(
                item.copy(
                    fps = probe.fps ?: item.fps,
                    durationSec = probe.durationSec ?: item.durationSec,
                    bitrateKbps = probe.bitrateKbps ?: item.bitrateKbps,
                ),
            )
        }
    }
    // Title links are instant; harvested caption/comment links are merged
    // in by the parent as the background scan completes (badges appear
    // in place, never blocking the list).
    val links = remember(item.id, item.title, harvestedLinks) {
        (scanLinks(item.title) + harvestedLinks).distinct()
    }
    val drive = remember(item.id, links) { driveLinksOf(links).firstOrNull() }
    val alight = remember(item.id, links) { alightLinksOf(links).firstOrNull() }
    val metaLabel = remember(item.id, item.fps, item.durationSec, item.bitrateKbps) { cardMetaLabel(item) }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(14.dp))
                .background(Am.HomeBg).clickable { onOpen() },
        ) {
            // Placeholder layer: visible until (and unless) the cover
            // image or a probed frame actually arrives, so cards never
            // sit blank or pop layout while thumbnails load.
            Box(Modifier.fillMaxSize().background(Am.HomeBg), Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(30.dp), tint = Am.HomeAccent)
            }
            when {
                item.cover != null -> coil3.compose.AsyncImage(item.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                thumbFile != null -> coil3.compose.AsyncImage(thumbFile, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (metaLabel != null) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp)
                        .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Text(metaLabel, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(96.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f)))),
            )
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp)) {
                Text(item.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(item.author, color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            }
        }
        if (drive != null || alight != null) {
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (drive != null) LinkPill("Drive", Color(0xFF2E9E63)) { uriHandler.openUri(drive) }
                if (alight != null) LinkPill("Alight", Am.Accent) { uriHandler.openUri(alight) }
            }
        }
    }
}

/** Links mentioned in a description or comment, de-duplicated in order.
 *  Creators often type bare domains without a scheme ("drive.google.com/…",
 *  "www.alight.link/…"), so those are picked up and normalized too. */
internal fun scanLinks(text: String): List<String> {
    fun clean(value: String) = value.trim().trimEnd('.', ',', ')', ']', '}', '"', '\'')
    val found = mutableListOf<Pair<Int, String>>()
    Regex("""https?://[^\s<>"')\]}]+""").findAll(text).forEach { found += it.range.first to clean(it.value) }
    val knownHosts = listOf(
        "drive.google.com", "drive.usercontent.google.com", "alightcreative.com",
        "alight.link", "dropbox.com", "bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "rb.gy",
    )
    Regex("""(?:www\.)?[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?:/[^\s<>"')\]}]*)?""").findAll(text).forEach { match ->
        val value = clean(match.value)
        val host = value.substringBefore('/').lowercase()
        val known = knownHosts.any { host == it || host.endsWith(".$it") }
        if (known || host.startsWith("www.") || '/' in value) {
            found += match.range.first to if (value.startsWith("http")) value else "https://$value"
        }
    }
    return found.sortedBy { it.first }.map { it.second }.filter { it.length > 12 }.distinct().toList()
}

internal fun driveLinksOf(links: List<String>): List<String> =
    links.filter { it.contains("drive.google.com", true) || it.contains("drive.usercontent.google.com", true) }

internal fun alightLinksOf(links: List<String>): List<String> =
    links.filter { it.contains("alightcreative.com", true) || it.contains("alight.link", true) || it.contains("/alight", true) }

/** Extracts the playable address from a loaded TikTok player page. */
internal const val TIKTOK_PLAY_JS =
    """(function(){try{var s=document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__')||document.getElementById('SIGI_STATE');if(!s)return '';var r=JSON.parse(s.textContent);function f(n){if(!n||typeof n!=='object')return null;if(n.itemStruct)return n.itemStruct;for(var k in n){var x=f(n[k]);if(x)return x;}return null;}var v=(f(r)||{}).video||{};if(typeof v.playAddr==='string'&&v.playAddr)return v.playAddr;var bi=v.bitrateInfo||[];for(var i=0;i<bi.length;i++){var p=bi[i].PlayAddr;if(p&&p.UrlList&&p.UrlList[0])return p.UrlList[0];}var pa=v.playAddr||v.PlayAddr;if(pa&&pa.UrlList&&pa.UrlList[0])return pa.UrlList[0];return '';}catch(e){return '';}})()"""

internal fun parsePlayArg(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return null
    return text.takeIf { it.startsWith("http") }
}

/** Reads TikTok's own search results from the rendered search page DOM. */
internal const val TIKTOK_SEARCH_JS =
    """(function(){try{var a=document.querySelectorAll('a[href*="/video/"]');var seen={},out=[];for(var i=0;i<a.length&&out.length<48;i++){var h=(a[i].href||'').split('?')[0];if(!h||seen[h])continue;seen[h]=1;var holder=a[i];for(var j=0;j<6&&holder;j++){if(holder.innerText&&holder.innerText.trim().length>12)break;holder=holder.parentElement;}var img=a[i].querySelector('img')||(holder?holder.querySelector('img'):null);var tx=(holder?holder.innerText:'');var dm=tx.match(/(\d{1,2}):(\d{2})/);var dur=dm?(+dm[1])*60+(+dm[2]):0;out.push({url:h,cover:img?(img.src||''):'' ,text:tx.slice(0,240),dur:dur});}var t=(document.body&&document.body.innerText||'').slice(0,3000);var verify=/verify|captcha|Please wait|drag the slider|Security check/i.test(t)&&out.length===0;return JSON.stringify({items:out,verify:verify});}catch(e){return '';}})()"""

@Composable
internal fun TikTokScreen(onClose: () -> Unit, onImportXml: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<TikTokItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var moreLoading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var searchProgress by remember { mutableFloatStateOf(0f) }
    var searchStartedAt by remember { mutableLongStateOf(0L) }
    var etaText by remember { mutableStateOf("") }
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(loading, moreLoading, settling) {
        while (loading || moreLoading || settling) {
            val elapsed = System.currentTimeMillis() - searchStartedAt
            val p = searchProgress
            etaText = when {
                searchStartedAt <= 0L -> ""
                p <= 0.02f -> "Estimating…"
                elapsed <= 0 -> ""
                else -> {
                    val remaining = (elapsed * (1f - p) / p).toLong() / 1000
                    if (remaining < 60) "${remaining}s left" else "${remaining / 60}m ${remaining % 60}s left"
                }
            }
            delay(250)
        }
        etaText = ""
    }
    var open by remember { mutableStateOf<TikTokItem?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Streaming/progressive state: first results paint as soon as any
    // source answers; `settling` keeps a subtle progress line afterwards
    // while the remaining sources/merges finish in the background.
    var timedOut by remember { mutableStateOf(false) }
    var searchGen by remember { mutableIntStateOf(0) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var loadMoreJob by remember { mutableStateOf<Job?>(null) }
    var harvestedLinks by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var playUrls by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var scanActive by remember { mutableStateOf(false) }
    var scannedCount by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    // Serializes every items/map mutation (streaming callbacks arrive on
    // IO threads); harvest bookkeeping lives here too, off snapshot state.
    val mergeLock = remember { Any() }
    val harvestJobs = remember { mutableListOf<Job>() }
    val harvestQueued = remember { mutableSetOf<String>() }
    var harvestTaken by remember { mutableIntStateOf(0) }

    fun bumpProgress(fraction: Float) {
        synchronized(mergeLock) {
            if (fraction > searchProgress) searchProgress = fraction.coerceIn(0f, 1f)
        }
    }

    /** Merges a streamed batch into the grid in place (insertion order,
     *  existing cards keep their identity); returns newly appeared items. */
    fun mergeIntoItems(batch: List<TikTokItem>, onlyExisting: Boolean = false): List<TikTokItem> {
        if (batch.isEmpty()) return emptyList()
        val added = mutableListOf<TikTokItem>()
        synchronized(mergeLock) {
            val byId = LinkedHashMap<String, TikTokItem>()
            items.forEach { byId[it.id] = it }
            var changed = false
            for (raw in batch) {
                val old = byId[raw.id]
                when {
                    old == null && !onlyExisting -> {
                        byId[raw.id] = raw; added += raw; changed = true
                    }
                    old != null -> {
                        val merged = mergeTikTokItem(old, raw)
                        if (merged != old) { byId[raw.id] = merged; changed = true }
                    }
                }
            }
            if (changed) items = byId.values.toList()
        }
        return added
    }

    /** Background caption+comment link hunt, started only after results
     *  paint: two items at a time, 9s each, badges land in place. Capped
     *  per page (then reset by Load more) so a 60-result search doesn't
     *  fan out into 60 page+comment fetches at once. */
    fun scheduleLinkHarvest(fresh: List<TikTokItem>, gen: Int) {
        val toHarvest = mutableListOf<TikTokItem>()
        synchronized(mergeLock) {
            for (item in fresh) {
                if (harvestTaken >= HARVEST_CAP_PER_PAGE) break
                if (harvestQueued.add(item.id)) { toHarvest += item; harvestTaken++ }
            }
            if (toHarvest.isNotEmpty()) scanTotal += toHarvest.size
        }
        if (toHarvest.isEmpty()) return
        scanActive = true
        val job = scope.launch {
            try {
                toHarvest.chunked(HARVEST_PARALLEL).forEach { chunk ->
                    coroutineScope {
                        chunk.map { item ->
                            async {
                                val outcome = withTimeoutOrNull(HARVEST_ITEM_BUDGET_MS) {
                                    TikTokWeb.harvestItem(item)
                                }
                                if (gen == searchGen) {
                                    synchronized(mergeLock) {
                                        harvestedLinks = harvestedLinks + (item.id to (outcome?.links ?: emptyList()))
                                        outcome?.playUrl?.takeIf { it.isNotBlank() }?.let { play ->
                                            playUrls = playUrls + (item.id to play)
                                        }
                                        scannedCount++
                                    }
                                    if (outcome != null &&
                                        (outcome.durationSec != null || outcome.declaredFps != null || outcome.bitrateKbps != null)
                                    ) {
                                        mergeIntoItems(
                                            listOf(
                                                item.copy(
                                                    durationSec = outcome.durationSec ?: item.durationSec,
                                                    fps = outcome.declaredFps ?: item.fps,
                                                    bitrateKbps = outcome.bitrateKbps ?: item.bitrateKbps,
                                                ),
                                            ),
                                            onlyExisting = true,
                                        )
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
            } finally {
                coroutineContext[Job]?.let { self -> synchronized(harvestJobs) { harvestJobs.remove(self) } }
                if (synchronized(harvestJobs) { harvestJobs.isEmpty() } && gen == searchGen) {
                    scanActive = false
                }
            }
        }
        synchronized(harvestJobs) { harvestJobs += job }
    }

    fun cancelBackgroundWork() {
        searchJob?.cancel(); searchJob = null
        loadMoreJob?.cancel(); loadMoreJob = null
        synchronized(harvestJobs) {
            harvestJobs.forEach { it.cancel() }
            harvestJobs.clear()
        }
        synchronized(mergeLock) { harvestQueued.clear() }
        scanActive = false
    }

    // TikTok's own search, read from the rendered search page in a browser:
    // created on demand only (software layer, never over the resting UI),
    // shown as an overlay only when TikTok asks for verification.
    val webViewRef = remember { object { @Volatile var view: WebView? = null } }
    var searchWebUrl by remember { mutableStateOf<String?>(null) }
    var searchVisible by remember { mutableStateOf(false) }
    var scrapeCallback by remember { mutableStateOf<((List<TikTokItem>) -> Unit)?>(null) }

    LaunchedEffect(searchWebUrl) {
        val url = searchWebUrl ?: return@LaunchedEffect
        var view = webViewRef.view
        var waits = 0
        while (view == null && waits < 15) {
            delay(200)
            view = webViewRef.view
            waits++
        }
        if (view == null) {
            runCatching { scrapeCallback?.invoke(emptyList()) }
            return@LaunchedEffect
        }
        runCatching { view.loadUrl(url) }
        var found: List<TikTokItem> = emptyList()
        var attempts = 0
        while (found.isEmpty() && attempts < 16) {
            delay(500)
            val raw = withTimeoutOrNull(3_000) {
                runCatching {
                    suspendCancellableCoroutine<String?> { cont ->
                        view.evaluateJavascript(TIKTOK_SEARCH_JS) { value ->
                            if (!cont.isCancelled) cont.resume(value)
                        }
                    }
                }.getOrNull()
            }
            val parsed = parseSearchSummary(raw)
            if (parsed != null) {
                if (parsed.first.isNotEmpty()) {
                    found = parsed.first
                } else if (parsed.second) {
                    searchVisible = true
                }
            }
            attempts++
            bumpProgress(0.05f + 0.55f * (attempts / 16f))
        }
        runCatching { scrapeCallback?.invoke(found) }
    }

    suspend fun searchViaWeb(query: String, gen: Int): List<TikTokItem> {
        val result = try {
            withTimeoutOrNull(WEB_SEARCH_BUDGET_MS) {
                suspendCancellableCoroutine<List<TikTokItem>> { cont ->
                    scrapeCallback = { found ->
                        if (!cont.isCancelled) cont.resume(found)
                    }
                    searchWebUrl = "https://www.tiktok.com/search?q=" + URLEncoder.encode(query.trim(), "UTF-8")
                }
            } ?: emptyList()
        } finally {
            // Cleanup must run even when this search was cancelled
            // (timeout, Retry, or a newer search superseding it).
            withContext(NonCancellable + Dispatchers.Main) {
                if (gen == searchGen) {
                    searchWebUrl = null
                    scrapeCallback = null
                    searchVisible = false
                }
            }
        }
        return result
    }

    /** Single entry point for streamed batches (either source, any thread). */
    fun appendStream(batch: List<TikTokItem>, gen: Int) {
        if (gen != searchGen || batch.isEmpty()) return
        val added = mergeIntoItems(batch)
        if (added.isNotEmpty()) {
            hasMore = true
            // Any arrival paints immediately — including a late batch
            // from a source that outlived its budget — so never leave
            // the failure/loading branches covering a non-empty grid.
            failed = false
            loading = false
            scheduleLinkHarvest(added, gen)
        }
    }

    fun search() {
        if (query.isBlank()) return
        cancelBackgroundWork()
        searchGen++
        val gen = searchGen
        val q = query.trim()
        loading = true; moreLoading = false; settling = false
        failed = false; timedOut = false; notice = null; page = 1; hasMore = false
        items = emptyList()
        harvestedLinks = emptyMap(); playUrls = emptyMap()
        scannedCount = 0; scanTotal = 0
        synchronized(mergeLock) { harvestTaken = 0 }
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        val startedAt = searchStartedAt
        searchJob = scope.launch {
            // Both sources stream into the grid as batches land; nothing
            // waits for "every source done" before first paint.
            val web = async {
                runCatching { searchViaWeb(q, gen) }.getOrDefault(emptyList())
                    .also { if (it.isNotEmpty()) appendStream(it, gen) }
            }
            val engine = async {
                runCatching {
                    TikTokWeb.searchStreaming(
                        q, 1,
                        onProgress = { fraction -> if (gen == searchGen) bumpProgress(0.05f + 0.9f * fraction) },
                    ) { batch -> appendStream(batch, gen) }
                }.getOrDefault(emptyList())
            }
            // First-paint deadline: stop holding the spinner the moment
            // any result exists, or when the budget expires — the user
            // then gets progress + Retry instead of a minute-long wait.
            // A visible TikTok verification extends the deadline (the
            // user is solving it in the WebView above the list).
            while (items.isEmpty() && (engine.isActive || web.isActive)) {
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed >= FIRST_PAINT_BUDGET_MS && !(searchVisible && elapsed < 30_000L)) break
                delay(100)
            }
            if (gen != searchGen) return@launch
            if (items.isNotEmpty()) {
                loading = false
                settling = engine.isActive || web.isActive
                bumpProgress(0.85f)
            }
            // The slower source keeps streaming/merging in the background
            // (list already interactive) until the settle budget, then
            // both are stopped deterministically.
            val remaining = (SEARCH_SETTLE_BUDGET_MS - (System.currentTimeMillis() - startedAt)).coerceAtLeast(0L)
            if (remaining > 0L) {
                withTimeoutOrNull(remaining) {
                    engine.await()
                    if (!(searchVisible && items.isEmpty())) web.await()
                }
            }
            if (searchVisible && items.isEmpty() && web.isActive) {
                runCatching { web.await() }
            }
            if (gen != searchGen) return@launch
            web.cancel(); engine.cancel()
            searchProgress = 1f
            settling = false
            loading = false
            failed = items.isEmpty()
            timedOut = failed && System.currentTimeMillis() - startedAt >= FIRST_PAINT_BUDGET_MS
            hasMore = items.isNotEmpty() && page < 12
        }
    }
    fun loadMore() {
        if (moreLoading || loading || !hasMore) return
        val gen = searchGen
        val q = query.trim()
        moreLoading = true
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        // Fresh background-harvest allowance for the appended page.
        synchronized(mergeLock) { harvestTaken = 0 }
        loadMoreJob = scope.launch {
            // Keep paging until a page actually adds new videos (engine
            // offsets often repeat the same top results; stopping at the
            // first duplicate page made Load more look broken). The page
            // counter always advances, so retries reach further results.
            // Batches append into the existing grid as they arrive —
            // current results are never cleared or re-blocked.
            var next = page
            var anyNew = false
            var tries = 0
            val sizeBefore = items.size
            while (!anyNew && tries < 3 && next < 12) {
                next++
                tries++
                runCatching {
                    TikTokWeb.searchStreaming(
                        q, next,
                        onProgress = { fraction -> if (gen == searchGen) bumpProgress(fraction) },
                        mirrorBudgetMs = 6_000,
                        enrichBudgetMs = 3_000,
                    ) { batch -> appendStream(batch, gen) }
                }
                anyNew = items.size > sizeBefore
            }
            if (gen != searchGen) return@launch
            page = next
            hasMore = anyNew && next < 12
            searchProgress = 1f
            moreLoading = false
        }
    }
    fun importXml(item: TikTokItem, extraLinks: List<String> = emptyList()) {
        scope.launch {
            val xml = runCatching { TikTokWeb.xml(item.url, extraLinks) }.getOrNull()
            if (xml == null) notice = context.getString(R.string.tiktok_no_xml)
            else {
                val file = File(context.cacheDir, "tiktok-${item.id}.xml")
                file.writeText(xml)
                onImportXml(Uri.fromFile(file))
            }
        }
    }
    fun importAudio(item: TikTokItem) {
        scope.launch {
            try {
                val saved = if (VideoDownloader.available && VideoDownloader.installed(context)) {
                    runCatching {
                        val info = VideoDownloader.check(context, item.url)
                        VideoDownloader.download(context, item.url, info, SaveMode.AudioOnly, 0) {}
                    }.getOrElse { emptyList() }
                } else emptyList()
                val result = if (saved.isNotEmpty()) saved else {
                    val direct = TikTokWeb.playUrl(item)
                    if (direct == null) emptyList() else listOfNotNull(VideoDownloader.directAudio(context, direct, item.title))
                }
                notice = if (result.isEmpty()) context.getString(R.string.tiktok_audio_failed) else context.getString(R.string.tiktok_audio_saved)
            } catch (e: Exception) {
                notice = app.absentmotion.i18n.failureText(context.getString(R.string.tiktok_audio_failed), e)
            }
        }
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Am.HomeBg).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clickable(onClick = onClose), Alignment.Center) {
                    androidx.compose.material3.Icon(ExportIcons.Back, stringResource(R.string.action_close), Modifier.size(24.dp), tint = Am.Navy)
                }
                Text("TikTok · Alight Motion", Modifier.weight(1f), color = Am.Navy, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            SearchField(query, { query = it }, Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(40.dp),
                hint = stringResource(R.string.tiktok_search), background = Am.Card, content = Am.Navy, faint = Am.HomeDim)
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(40.dp).weight(1f).clip(RoundedCornerShape(20.dp)).background(Am.Navy).clickable(enabled = !loading) { search() }, Alignment.Center) {
                    Text(if (loading) stringResource(R.string.tiktok_searching) else stringResource(R.string.tiktok_search_button), color = Am.OnNavy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (loading || moreLoading || settling) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { searchProgress.coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Am.Accent,
                        trackColor = Am.Card,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${(searchProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                        if (settling && items.isNotEmpty()) {
                            Text("  ·  Showing first results, loading more…", color = Am.HomeMid, fontSize = 11.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        if (etaText.isNotBlank()) Text(etaText, color = Am.HomeMid, fontSize = 11.sp)
                        if (loading && items.isEmpty()) {
                            Spacer(Modifier.width(10.dp))
                            Box(
                                Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                                    .clickable { search() }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text("Retry", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            if (scanActive && items.isNotEmpty()) {
                Text(
                    "Scanning captions and comments for Drive/Alight/XML links… $scannedCount/$scanTotal",
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    color = Am.HomeDim, fontSize = 11.sp,
                )
            }
            if (searchWebUrl != null) {
                if (searchVisible) {
                    Text(
                        "TikTok is asking for verification — solve it here; results will load automatically.",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        color = Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                    AndroidView(
                        factory = { ctx ->
                            runCatching {
                                WebView(ctx).apply {
                                    setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                                    setBackgroundColor(android.graphics.Color.WHITE)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.userAgentString = UA
                                    webViewClient = WebViewClient()
                                    webViewRef.view = this
                                }
                            }.getOrDefault(android.view.View(ctx))
                        },
                        onRelease = { view ->
                            if (view is WebView) view.destroy()
                            if (webViewRef.view === view) webViewRef.view = null
                        },
                        modifier = if (searchVisible) {
                            Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(16.dp))
                        } else {
                            Modifier.size(1.dp)
                        },
                    )
                }
            }
            notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Am.HomeAccent, fontSize = 12.sp, lineHeight = 16.sp) }
            when {
                failed -> Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(stringResource(R.string.tiktok_empty), color = Am.HomeDim, fontSize = 14.sp)
                    if (timedOut) {
                        Text(
                            "This took too long — check your connection and try again.",
                            Modifier.padding(top = 6.dp), color = Am.HomeDim, fontSize = 12.sp,
                        )
                    }
                    Box(
                        Modifier.padding(top = 14.dp).clip(RoundedCornerShape(50)).background(Am.Accent)
                            .clickable { search() }
                            .padding(horizontal = 20.dp, vertical = 9.dp),
                    ) {
                        Text("Retry", color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                items.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                    Text(
                        if (loading || settling) "Searching TikTok…" else stringResource(R.string.tiktok_hint),
                        color = Am.HomeDim, fontSize = 14.sp,
                    )
                }
                else -> LazyVerticalGrid(
                    GridCells.Fixed(2), Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        TikTokCard(
                            item,
                            harvestedLinks = harvestedLinks[item.id] ?: emptyList(),
                            knownPlayUrl = playUrls[item.id],
                            onMeta = { updated -> mergeIntoItems(listOf(updated), onlyExisting = true) },
                        ) { open = item }
                    }
                    if (hasMore) item(span = { GridItemSpan(maxLineSpan) }, key = "tiktok-load-more") {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp).height(44.dp).clip(RoundedCornerShape(22.dp)).background(Am.Card)
                                .clickable(enabled = !moreLoading) { loadMore() },
                            Alignment.Center,
                        ) {
                            Text(if (moreLoading) "Loading…" else "Load more", color = Am.HomeAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
    open?.let { item -> TikTokPlayer(item, onClose = { open = null }, onXml = { links -> importXml(item, links) }, onAudio = { importAudio(item) }) }
}

@Composable
private fun TikTokOverlay(info: TikTokInfo, title: String, url: String) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (info.avatar != null) {
                coil3.compose.AsyncImage(
                    info.avatar, null,
                    Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            } else {
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)), Alignment.Center) {
                    Text(info.author.take(1).uppercase(), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
            TikTokRailButton(Icons.Filled.Favorite, compactCount(info.likes))
            TikTokRailButton(M3ChatBubble, compactCount(info.comments))
            TikTokRailButton(Icons.Filled.Share, compactCount(info.shares)) {
                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, url)
                }
                context.startActivity(android.content.Intent.createChooser(intent, null))
            }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = 92.dp, bottom = 14.dp)) {
            Text("@" + info.author.removePrefix("@"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(title, color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            if (info.plays > 0) {
                Row(
                    Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(12.dp), tint = Color.White.copy(alpha = 0.75f))
                    Text(compactCount(info.plays), color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun TikTokRailButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit = {}) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)),
            Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(26.dp), tint = Color.White)
        }
        Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun TikTokPlayer(item: TikTokItem, onClose: () -> Unit, onXml: (List<String>) -> Unit, onAudio: () -> Unit) {
    val context = LocalContext.current
    var direct by remember(item.id) { mutableStateOf<String?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var loading by remember(item.id) { mutableStateOf(true) }
    val fallbackWeb = remember(item.id) { arrayOfNulls<WebView>(1) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var buffering by remember(item.id) { mutableStateOf(true) }
    var info by remember(item.id) { mutableStateOf<TikTokInfo?>(null) }
    var localFile by remember(item.id) { mutableStateOf<File?>(null) }
    var triedFile by remember(item.id) { mutableStateOf(false) }
    var hasFrame by remember(item.id) { mutableStateOf(false) }
    var verifying by remember(item.id) { mutableStateOf(false) }
    val playerScope = rememberCoroutineScope()
    LaunchedEffect(item.id) { info = runCatching { TikTokWeb.itemInfo(item) }.getOrNull() }
    LaunchedEffect(item.id) {
        direct = runCatching { TikTokWeb.playUrl(item) }.getOrNull()
        failed = direct == null
        loading = false
    }
    // Custom viewer: ExoPlayer with TikTok's referer/UA headers (the CDN
    // refuses bare requests), tap to play/pause, buffering + error states.
    val player = remember(item.id, direct, localFile) {
        val file = localFile
        val url = direct
        if (file == null && url == null) return@remember null
        runCatching {
            val mediaItem = if (file != null) {
                androidx.media3.common.MediaItem.fromUri(Uri.fromFile(file))
            } else {
                val dataSource = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setUserAgent(UA)
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(mapOf("Referer" to "https://www.tiktok.com/"))
                val source = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(dataSource)
                    .createMediaSource(androidx.media3.common.MediaItem.fromUri(Uri.parse(url!!)))
                return@runCatching androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
                    setMediaSource(source)
                    repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    playWhenReady = true
                    prepare()
                }
            }
            androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
                setMediaItem(mediaItem)
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                playWhenReady = true
                prepare()
            }
        }.getOrNull()
    }
    fun fallbackToFile() {
        val url = direct
        if (localFile == null && !triedFile && url != null) {
            triedFile = true
            playerScope.launch(Dispatchers.IO) {
                val dest = File(context.cacheDir, "tiktok-${item.id}.mp4")
                val ok = runCatching {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty("Referer", "https://www.tiktok.com/")
                        instanceFollowRedirects = true
                    }
                    check(conn.responseCode in 200..299)
                    conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    dest.length() > 0
                }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        localFile = dest
                        failed = false
                    } else {
                        failed = true
                    }
                }
            }
        } else {
            failed = true
        }
    }
    LaunchedEffect(player) { hasFrame = false }
    LaunchedEffect(player) {
        player?.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { hasFrame = true }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == androidx.media3.common.Player.STATE_BUFFERING
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Stream refused/expired: download once with headers and play the file.
                fallbackToFile()
            }
        })
    }
    // Black-screen watchdog: READY but no first frame after 7s (e.g. an
    // undecodable HEVC-10 stream) falls into the same file/WebView chain.
    LaunchedEffect(player, hasFrame) {
        if (player == null || hasFrame) return@LaunchedEffect
        delay(7_000)
        if (!hasFrame && player.playbackState == androidx.media3.common.Player.STATE_READY) {
            fallbackToFile()
        }
    }
    DisposableEffect(player) {
        onDispose { runCatching { player?.release() } }
    }
    // When the direct page fetch was walled, read the play address out of
    // the loaded player page instead (handling any verification en route).
    LaunchedEffect(item.id, direct, failed) {
        if (direct != null && !failed) return@LaunchedEffect
        var view = fallbackWeb[0]
        var waits = 0
        while (view == null && waits < 25) {
            delay(200)
            view = fallbackWeb[0]
            waits++
        }
        val web = view ?: return@LaunchedEffect
        var attempts = 0
        while (attempts < 12 && direct == null) {
            delay(2_500)
            val raw = runCatching {
                suspendCancellableCoroutine<String?> { cont ->
                    web.evaluateJavascript(TIKTOK_PLAY_JS) { value -> cont.resume(value) }
                }
            }.getOrNull()
            val url = parsePlayArg(raw)
            if (!url.isNullOrBlank()) {
                direct = url
                failed = false
                verifying = false
                break
            }
            // Same verification wall Check-a-video handles: surface it so the
            // user can solve it in the visible WebView instead of a dead end.
            val check = runCatching {
                suspendCancellableCoroutine<Boolean> { cont ->
                    web.evaluateJavascript(
                        "(function(){var t=(document.body&&document.body.innerText||'');return /verify|captcha|Please wait|drag the slider|Security check/i.test(t);})()",
                    ) { value -> cont.resume(value == "true") }
                }
            }.getOrDefault(false)
            if (check) verifying = true
            attempts++
        }
    }
    val uriHandler = LocalUriHandler.current
    var commentLinks by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }
    var harvestedLinks by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }
    var harvest by remember(item.id) { mutableStateOf(false) }
    var linkScanDone by remember(item.id) { mutableStateOf(false) }
    var scanProgress by remember(item.id) { mutableStateOf(0.05f) }
    var scanStartedAt by remember(item.id) { mutableStateOf(0L) }
    val harvestWeb = remember(item.id) { arrayOfNulls<WebView>(1) }
    var fullDesc by remember(item.id) { mutableStateOf("") }
    LaunchedEffect(item.id) {
        scanStartedAt = System.currentTimeMillis()
        scanProgress = 0.15f
        fullDesc = runCatching { TikTokWeb.description(item.url) }.getOrDefault("")
        commentLinks = runCatching { TikTokWeb.commentLinks(item.id) }.getOrDefault(emptyList())
        scanProgress = 0.45f
        // TikTok's comment API is frequently blocked without a browser
        // session; fall back to harvesting the rendered page's comments.
        if (commentLinks.isEmpty()) {
            harvest = true
        } else {
            linkScanDone = true
            scanProgress = 1f
        }
    }
    val descLinks = remember(item.title, fullDesc) { scanLinks(item.title + "\n" + fullDesc) }
    val allLinks = remember(item.id, descLinks, commentLinks, harvestedLinks) {
        (descLinks + commentLinks + harvestedLinks).distinct()
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(52.dp).background(Am.HomeBg), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clickable(onClick = onClose), Alignment.Center) {
                    Icon(Icons.Filled.Close, stringResource(R.string.action_close), Modifier.size(24.dp), tint = Am.Navy)
                }
                Text(item.title, Modifier.weight(1f), color = Am.Navy, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                if (item.cover != null) coil3.compose.AsyncImage(item.cover, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                if (player != null && !failed) {
                    AndroidView(
                        factory = { ctx ->
                            androidx.media3.ui.PlayerView(ctx).apply {
                                this.player = player
                                useController = false
                                setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_NEVER)
                                resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        },
                        update = { it.player = player },
                        // Transparent until a real frame renders, so the cover
                        // shows instead of PlayerView's black shutter.
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (hasFrame) 1f else 0f }.clickable {
                            if (player.isPlaying) player.pause() else player.play()
                        },
                    )
                    if (buffering) {
                        androidx.compose.material3.CircularProgressIndicator(color = Am.Accent)
                    } else if (!playing) {
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)),
                            Alignment.Center,
                        ) { Icon(Icons.Filled.PlayArrow, null, Modifier.size(34.dp), tint = Color.White) }
                    }
                }
                info?.let { TikTokOverlay(it, item.title, item.url) }
                if (failed && player != null) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
                            .clip(RoundedCornerShape(50)).background(Am.Accent)
                            .clickable {
                                triedFile = false
                                localFile = null
                                hasFrame = false
                                verifying = false
                                failed = false
                                loading = true
                                playerScope.launch {
                                    direct = withContext(Dispatchers.IO) { runCatching { TikTokWeb.playUrl(item) }.getOrNull() }
                                    failed = direct == null
                                    loading = false
                                }
                            }.padding(horizontal = 18.dp, vertical = 10.dp),
                        Alignment.Center,
                    ) { Text("Retry", color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                }
                if (player == null || failed) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                fallbackWeb[0] = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.userAgentString = UA
                                setBackgroundColor(android.graphics.Color.BLACK)
                                webViewClient = object : WebViewClient() {
                                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                                        runCatching { view.destroy() }
                                        return true
                                    }
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        view?.evaluateJavascript(
                                            "(function(){var t=(document.body&&document.body.innerText||'');return /verify|captcha|Please wait|drag the slider|Security check/i.test(t);})()",
                                        ) { value -> if (value == "true") verifying = true }
                                    }
                                }
                                loadUrl("https://www.tiktok.com/player/v1/${item.id}?autoplay=1&loop=1&music_info=1&description=1")
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (verifying) {
                    Box(
                        Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                            .clip(RoundedCornerShape(50)).background(Am.Accent)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        Alignment.Center,
                    ) { Text("TikTok verification — solve it in the player", color = Am.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                }
                if (loading) androidx.compose.material3.CircularProgressIndicator(color = Am.Accent)
            }
            if (harvest) {
                // Hidden page load: scroll the comments and harvest their text
                // for links (used when TikTok blocks the comments API).
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            harvestWeb[0] = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = UA
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (view == null) return
                                    playerScope.launch {
                                        runCatching {
                                            withTimeoutOrNull(45_000) {
                                                // Open the comments panel first (logged-out pages
                                                // keep it collapsed, so nothing renders to harvest).
                                                withContext(Dispatchers.Main) {
                                                    view.evaluateJavascript(
                                                        "(function(){try{var b=document.querySelector('[data-e2e=\"comment-icon\"]');if(b)b.click();}catch(e){}return 'ok';})()",
                                                    ) {}
                                                }
                                                delay(1200)
                                                for (step in 0 until 10) {
                                                    withContext(Dispatchers.Main) {
                                                        view.evaluateJavascript(
                                                            "(function(){try{var c=document.querySelector('[data-e2e=\"comment-list\"]');if(c){c.scrollTop+=1500;if(c.parentElement)c.parentElement.scrollTop+=1500;}window.scrollBy(0,1500);return 'ok';}catch(e){return 'err';}})()",
                                                        ) {}
                                                        scanProgress = 0.45f + 0.5f * ((step + 1) / 10f)
                                                    }
                                                    delay(900)
                                                }
                                                val found = withContext(Dispatchers.Main) {
                                                    suspendCancellableCoroutine<List<String>> { cont ->
                                                        view.evaluateJavascript(
                                                            "(function(){try{var els=document.querySelectorAll('[data-e2e=\"comment-level-1\"],[data-e2e=\"comment-level-2\"]');var out=[];els.forEach(function(e){var t=e.innerText||'';if(t)out.push(t);});if(out.length===0){out.push((document.body&&document.body.innerText||'').slice(0,30000));}return JSON.stringify(out);}catch(e){return '[]';}})()",
                                                        ) { value ->
                                                            val links = runCatching {
                                                                val inner = JSONTokener(value ?: "[]").nextValue() as? String ?: "[]"
                                                                val arr = JSONArray(inner)
                                                                (0 until arr.length()).flatMap { scanLinks(arr.optString(it)) }
                                                            }.getOrDefault(emptyList())
                                                            cont.resume(links.distinct())
                                                        }
                                                    }
                                                }
                                                val resolved = withContext(Dispatchers.IO) { TikTokWeb.resolveShortLinks(found) }
                                                withContext(Dispatchers.Main) {
                                                    harvestedLinks = resolved
                                                    linkScanDone = true
                                                    scanProgress = 1f
                                                }
                                            }
                                        }
                                        harvest = false
                                        runCatching { harvestWeb[0]?.destroy() }
                                        harvestWeb[0] = null
                                    }
                                }
                            }
                            loadUrl(item.url)
                        }
                    },
                    modifier = Modifier.size(1.dp).graphicsLayer { alpha = 0f },
                )
            }
            val drives = driveLinksOf(allLinks)
            val alights = alightLinksOf(allLinks)
            val xmlLinks = allLinks.filter { it.contains(".xml", true) }
            val otherLink = allLinks.firstOrNull { it !in drives && it !in alights && it !in xmlLinks }
            if (drives.isNotEmpty() || alights.isNotEmpty() || xmlLinks.isNotEmpty() || otherLink != null) {
                Row(
                    Modifier.fillMaxWidth().background(Am.HomeBg).padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    drives.firstOrNull()?.let { url -> LinkPill("Drive", Color(0xFF2E9E63)) { uriHandler.openUri(url) } }
                    alights.firstOrNull()?.let { url -> LinkPill("Alight", Am.Accent) { uriHandler.openUri(url) } }
                    if (xmlLinks.isNotEmpty() || drives.isNotEmpty()) {
                        LinkPill("XML", Am.Accent) { onXml(allLinks) }
                    }
                    otherLink?.let { url -> LinkPill("Link", Am.Card) { uriHandler.openUri(url) } }
                }
            } else {
                val elapsedSec = if (scanStartedAt > 0) (System.currentTimeMillis() - scanStartedAt) / 1000.0 else 0.0
                val etaSec = if (!linkScanDone && scanProgress > 0.05f && scanStartedAt > 0) {
                    (elapsedSec * (1f - scanProgress) / scanProgress).toInt()
                } else 0
                Row(
                    Modifier.fillMaxWidth().background(Am.HomeBg).padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (linkScanDone) "No Drive/Alight/XML links found in the description or comments yet"
                            else "Scanning description and comments for project links…",
                            color = Am.HomeMid, fontSize = 12.sp,
                        )
                        if (!linkScanDone) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { scanProgress.coerceIn(0f, 1f) },
                                Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = Am.Accent,
                                trackColor = Am.Card,
                            )
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                Text("${(scanProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                                Spacer(Modifier.weight(1f))
                                if (etaSec > 0) Text("~${etaSec}s left", color = Am.HomeMid, fontSize = 11.sp)
                            }
                        }
                    }
                    if (linkScanDone) {
                        Spacer(Modifier.width(8.dp))
                        LinkPill("Retry scan", Am.Accent) {
                            linkScanDone = false
                            scanProgress = 0.05f
                            scanStartedAt = System.currentTimeMillis()
                            commentLinks = emptyList()
                            harvestedLinks = emptyList()
                            playerScope.launch {
                                commentLinks = runCatching { TikTokWeb.commentLinks(item.id) }.getOrDefault(emptyList())
                                scanProgress = 0.45f
                                if (commentLinks.isEmpty()) {
                                    harvest = true
                                } else {
                                    linkScanDone = true
                                    scanProgress = 1f
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(Am.HomeBg).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(Am.Navy).clickable { onXml(allLinks) }, Alignment.Center) {
                    Text(stringResource(R.string.tiktok_import_xml), color = Am.OnNavy, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(Am.Card).clickable(onClick = onAudio), Alignment.Center) {
                    Text(stringResource(R.string.tiktok_import_audio), color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    DisposableEffect(item.id) {
        onDispose {
            runCatching { fallbackWeb[0]?.destroy() }
            fallbackWeb[0] = null
            runCatching { harvestWeb[0]?.destroy() }
            harvestWeb[0] = null
        }
    }
}

private object TikTokWeb {
    private val gate = Mutex()
    private var lastRequest = 0L
    private val cache = HashMap<String, Pair<Long, List<TikTokItem>>>()
    private const val MAX_STREAM_RESULTS = 60

    /** Blocking (collect-all) search kept for compatibility; the screen
     *  uses [searchStreaming] so results paint as each source answers. */
    suspend fun search(query: String, page: Int = 1, onProgress: (Float) -> Unit = {}): List<TikTokItem> =
        searchStreaming(query, page, onProgress)

    /**
     * Streaming search: every mirror batch is emitted via [onBatch] the
     * moment it lands (bare cards first), then oEmbed enrichment emits
     * again as each cover/title arrives. Neither phase can hold the
     * caller past its budget ([mirrorBudgetMs] / [enrichBudgetMs]), and
     * mirror/probe fetches use short socket timeouts so a hung mirror
     * dies in seconds instead of the old 20s+25s. Returns the merged
     * result (also what was emitted, de-duplicated, capped per page).
     */
    suspend fun searchStreaming(
        query: String,
        page: Int = 1,
        onProgress: (Float) -> Unit = {},
        mirrorBudgetMs: Long = 8_000,
        enrichBudgetMs: Long = 6_000,
        onBatch: (List<TikTokItem>) -> Unit = {},
    ): List<TikTokItem> = withContext(Dispatchers.IO) {
        val key = query.trim()
        if (key.isEmpty()) return@withContext emptyList()
        val cacheKey = "$key#$page"
        cache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let {
            onBatch(it.second)
            onProgress(1f)
            return@withContext it.second
        }
        val sync = Any()
        val links = LinkedHashSet<String>()
        val emitted = LinkedHashMap<String, TikTokItem>()
        fun emit(rawItems: List<TikTokItem>) {
            val toSend = mutableListOf<TikTokItem>()
            synchronized(sync) {
                for (raw in rawItems) {
                    val old = emitted[raw.id]
                    when {
                        old == null -> {
                            if (emitted.size < MAX_STREAM_RESULTS) {
                                emitted[raw.id] = raw; toSend += raw
                            }
                        }
                        else -> {
                            val merged = mergeTikTokItem(old, raw)
                            if (merged != old) { emitted[raw.id] = merged; toSend += merged }
                        }
                    }
                }
            }
            if (toSend.isNotEmpty()) runCatching { onBatch(toSend) }
        }
        fun collectLinks(html: String): List<String> {
            val decoded = runCatching { URLDecoder.decode(html, "UTF-8") }.getOrDefault(html).replace("&amp;", "&")
            val out = LinkedHashSet<String>()
            Regex("""(?:https?:)?//(?:www\.)?tiktok\.com/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { match ->
                val link = match.value
                out += if (link.startsWith("//")) "https:$link" else if (link.startsWith("http")) link else "https://$link"
            }
            Regex("""/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { out += "https://www.tiktok.com" + it.value }
            return out.toList()
        }
        val quoted = URLEncoder.encode("site:tiktok.com $key", "UTF-8")
        val start = (page - 1) * 120
        val bing = URLEncoder.encode("site:tiktok.com $key", "UTF-8")
        val firstBase = (page - 1) * 40
        // Fetch the mirrors concurrently: eight sequential round trips was
        // the slowest part of the tool.
        val urls = listOf(start, start + 30, start + 60, start + 90).map { offset ->
            "https://html.duckduckgo.com/html/?q=$quoted&s=$offset"
        } + listOf(firstBase + 1, firstBase + 11, firstBase + 21, firstBase + 31).map { first ->
            "https://www.bing.com/search?q=$bing&first=$first"
        } + listOf("https://www.tiktok.com/search?q=" + URLEncoder.encode(key, "UTF-8") + "&offset=" + ((page - 1) * 30))
        var doneCount = 0
        // Each mirror emits its bare cards as soon as it answers; the
        // slowest mirror can no longer delay the others ( previously all
        // nine were awaited, then collected, then returned).
        withTimeoutOrNull(mirrorBudgetMs) {
            coroutineScope {
                urls.map { url ->
                    async {
                        try {
                            val html = fetch(url, connectMs = 3_000, readMs = 5_000)
                            if (html != null) {
                                val foundLinks = collectLinks(html)
                                synchronized(sync) { links.addAll(foundLinks) }
                                val bare = foundLinks.mapNotNull { link -> runCatching { item(link, metadata = false) }.getOrNull() }
                                if (bare.isNotEmpty()) emit(bare)
                            }
                        } finally {
                            synchronized(sync) {
                                doneCount++
                                onProgress(0.65f * doneCount / urls.size.toFloat())
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        // Metadata (oEmbed covers/titles) fetched in parallel batches —
        // 24 sequential round trips dominated search time.
        val capped = synchronized(sync) { links.toList() }.take(80)
        var metaDone = 0
        val metaGate = Semaphore(6)
        // Enrichment emits per item as covers/titles arrive (cards update
        // in place, stable keys) and is capped: it must never hold the
        // returned result — let alone first paint — hostage.
        if (capped.isNotEmpty() && enrichBudgetMs > 0) {
            withTimeoutOrNull(enrichBudgetMs) {
                coroutineScope {
                    capped.mapIndexed { index, link ->
                        async {
                            if (index < 24) {
                                val found = runCatching {
                                    metaGate.withPermit { item(link, metadata = true, connectMs = 3_000, readMs = 5_000) }
                                }.getOrNull()
                                if (found != null) emit(listOf(found))
                            }
                            synchronized(sync) {
                                metaDone++
                                onProgress(0.65f + 0.35f * metaDone / capped.size.coerceAtLeast(1))
                            }
                        }
                    }.awaitAll()
                }
            }
        }
        val result = synchronized(sync) { emitted.values.toList() }
        if (result.isNotEmpty()) cache[cacheKey] = System.currentTimeMillis() to result
        onProgress(1f)
        result
    }

    /** Creator + counts for the preview overlay (oEmbed author + page stats). */
    suspend fun itemInfo(item: TikTokItem): TikTokInfo? = withContext(Dispatchers.IO) {
        fun count(html: String, key: String): Long =
            Regex(""""$key"\s*:\s*"?(\d+)"?""").find(html)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val page = unescape(fetch(item.url) ?: return@withContext null)
        val oembed = runCatching {
            fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(item.url, "UTF-8"))?.let { JSONObject(it) }
        }.getOrNull()
        val author = oembed?.optString("author_name")?.takeIf { it.isNotBlank() }
            ?: item.author.substringAfter("@").ifBlank { item.author }
        val avatar = Regex(""""avatarThumb"\s*:\s*\{\s*"urlList"\s*:\s*\["(https:[^"]+)""")
            .find(page)?.groupValues?.get(1)?.takeIf { it.startsWith("http") }
        TikTokInfo(
            author = author,
            avatar = avatar,
            likes = count(page, "diggCount"),
            comments = count(page, "commentCount"),
            shares = count(page, "shareCount"),
            plays = count(page, "playCount"),
        )
    }

    suspend fun playUrl(item: TikTokItem, connectMs: Int = 20_000, readMs: Int = 25_000): String? = withContext(Dispatchers.IO) {
        val html = fetch(item.url, connectMs, readMs) ?: return@withContext null
        extractPlayUrl(unescape(html))
    }

    private fun extractPlayUrl(decoded: String): String? {
        val patterns = listOf(
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*\{[^}]*?"url_list"\s*:\s*\["(https:[^"]+)"""),
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*"(https:[^"]+)"""),
            Regex("""https://[^"']*(?:aweme|video)[^"']*\.mp4[^"']*"""),
        )
        return patterns.asSequence().mapNotNull { match -> match.find(decoded)?.let { it.groupValues.getOrNull(1)?.takeIf(String::isNotBlank) ?: it.value } }
            .firstOrNull { it.startsWith("http") }
    }

    /** Links mentioned in the video's comments (top-level, best effort). */
    suspend fun commentLinks(videoId: String): List<String> = withContext(Dispatchers.IO) {
        resolveShortLinks(commentTextsBlocking(videoId).flatMap(::scanLinks)).distinct()
    }

    /** Follows shortener redirects (bit.ly & friends) so pinned project
     *  links hidden behind them are classified as Drive/Alight/XML.
     *  [timeoutMs] bounds each hop; [maxResolve] caps how many shorteners
     *  are followed (0 = unlimited, the historical behaviour). */
    fun resolveShortLinks(links: List<String>, timeoutMs: Int = 8_000, maxResolve: Int = 0): List<String> {
        val shorteners = listOf("bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "shorturl.at", "rb.gy")
        var resolvedCount = 0
        return links.flatMap { link ->
            if (shorteners.none { link.contains(it, true) }) return@flatMap listOf(link)
            if (maxResolve > 0 && resolvedCount >= maxResolve) return@flatMap listOf(link)
            resolvedCount++
            val resolved = runCatching {
                val conn = (java.net.URL(link).openConnection() as java.net.HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("User-Agent", UA)
                }
                conn.connect()
                val finalUrl = conn.url.toString()
                conn.disconnect()
                finalUrl
            }.getOrNull()
            listOfNotNull(link, resolved?.takeIf { it != link })
        }.distinct()
    }

    /** Comment texts (creators pin XML/Drive links here, not in the description). */
    suspend fun commentTexts(videoId: String): List<String> = withContext(Dispatchers.IO) {
        commentTextsBlocking(videoId)
    }

    /** Full caption text from the video page (oEmbed titles truncate). */
    suspend fun description(url: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val page = unescape(fetch(url) ?: return@withContext "")
            val match = Regex(""""desc"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(page) ?: return@withContext ""
            runCatching { JSONObject("{\"d\":\"${match.groupValues[1]}\"}").optString("d") }.getOrDefault(match.groupValues[1])
        }.getOrDefault("")
    }

    internal data class HarvestOutcome(
        val links: List<String>,
        val durationSec: Int? = null,
        val bitrateKbps: Int? = null,
        val declaredFps: Float? = null,
        val playUrl: String? = null,
    )

    internal data class CardProbe(
        val fps: Float? = null,
        val durationSec: Int? = null,
        val bitrateKbps: Int? = null,
        val thumb: File? = null,
    )

    /**
     * One bounded background pass per card, run only after results paint:
     * a single short-timeout page fetch yields caption links, declared
     * duration/bitrate/fps and the play URL the card probe can reuse;
     * comments are capped at two pages with short socket timeouts.
     * The caller wraps this in a hard timeout.
     */
    suspend fun harvestItem(item: TikTokItem): HarvestOutcome = withContext(Dispatchers.IO) {
        val page = fetch(item.url, connectMs = 4_000, readMs = 6_000)?.let(::unescape).orEmpty()
        val desc = Regex(""""desc"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(page)?.let { match ->
            runCatching { JSONObject("{\"d\":\"${match.groupValues[1]}\"}").optString("d") }
                .getOrDefault(match.groupValues[1])
        } ?: ""
        val durationSec = Regex(""""duration"\s*:\s*(\d+)""").find(page)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..3_600 }
        val rawBitrate = Regex(""""(?:Bitrate|bitrate)"\s*:\s*(\d+)""").find(page)
            ?.groupValues?.get(1)?.toIntOrNull()
        val bitrateKbps = rawBitrate?.let { if (it > 10_000) it / 1000 else it }?.takeIf { it > 0 }
        val declaredFps = Regex(""""[Ff]rame[Rr]ate"\s*:\s*([0-9]+(?:\.[0-9]+)?)""").find(page)
            ?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }
        val commentLinks = commentTextsBlocking(
            item.id, maxPages = 2, connectMs = 3_000, readMs = 5_000,
        ).flatMap(::scanLinks)
        val links = resolveShortLinks(
            (scanLinks(item.title + "\n" + desc) + commentLinks).distinct(),
            timeoutMs = 3_000, maxResolve = 3,
        )
        HarvestOutcome(
            links = links.distinct(),
            durationSec = durationSec,
            bitrateKbps = bitrateKbps,
            declaredFps = declaredFps,
            playUrl = extractPlayUrl(page),
        )
    }

    /** Sampled real fps over the first ~1s / 120 frames (card budget). */
    private fun countCardFps(extractor: MediaExtractor, trackIndex: Int): Double {
        var counted = 0.0
        runCatching {
            extractor.selectTrack(trackIndex)
            var firstTs = -1L
            var lastTs = 0L
            var count = 0
            while (count < 120) {
                val ts = extractor.sampleTime
                if (ts < 0) break
                if (firstTs < 0L) firstTs = ts
                if (ts - firstTs > 1_000_000L) break
                count++
                lastTs = ts
                if (!extractor.advance()) break
            }
            if (count > 2 && lastTs > firstTs) {
                counted = (count - 1) * 1_000_000.0 / (lastTs - firstTs)
            }
        }
        return counted
    }

    /**
     * Lazy per-card probe (fps/duration/bitrate, plus a grabbed frame for
     * cover-less cards). Runs under [cardProbeGate] (2 at a time); the
     * caller applies the hard per-item timeout. Never called during
     * composition, so scrolling never pays for it synchronously.
     */
    suspend fun probeCard(item: TikTokItem, knownPlayUrl: String?, cacheDir: File): CardProbe? = withContext(Dispatchers.IO) {
        cardProbeGate.withPermit {
            val play = knownPlayUrl?.takeIf { it.startsWith("http") }
                ?: playUrl(item, connectMs = 4_000, readMs = 6_000)
                ?: return@withPermit null
            var fps: Float? = null
            var durationSec: Int? = null
            var bitrateKbps: Int? = null
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(play, mapOf("User-Agent" to UA, "Referer" to "https://www.tiktok.com/"))
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("video")) continue
                    val declared = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(0f)
                    val counted = countCardFps(extractor, i)
                    fps = (if (counted > 0.0) counted.toFloat() else declared).takeIf { it > 0f }
                    durationSec = runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
                        .takeIf { it > 0 }?.let { (it / 1_000_000L).toInt() }
                    bitrateKbps = runCatching { format.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(0)
                        .takeIf { it > 0 }?.let { if (it > 10_000) it / 1000 else it }
                    break
                }
            } catch (_: Exception) {
            } finally {
                runCatching { extractor.release() }
            }
            var thumb: File? = null
            if (item.cover == null) {
                thumb = runCatching {
                    val cached = File(cacheDir, "tiktok-thumb-${item.id}.jpg")
                    if (cached.exists() && cached.length() > 0) {
                        cached
                    } else {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(play, mapOf("User-Agent" to UA, "Referer" to "https://www.tiktok.com/"))
                            if (durationSec == null) {
                                durationSec = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull()?.takeIf { it > 0 }?.let { (it / 1000).toInt() }
                            }
                            val frame = retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            if (frame == null) {
                                null
                            } else {
                                cached.outputStream().use { frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
                                frame.recycle()
                                cached
                            }
                        } finally {
                            retriever.release()
                        }
                    }
                }.getOrNull()
            }
            if (fps == null && durationSec == null && bitrateKbps == null && thumb == null) null
            else CardProbe(fps = fps, durationSec = durationSec, bitrateKbps = bitrateKbps, thumb = thumb)
        }
    }

    private fun commentTextsBlocking(
        videoId: String,
        maxPages: Int = 10,
        connectMs: Int = 20_000,
        readMs: Int = 25_000,
    ): List<String> {
        val texts = ArrayList<String>()
        var cursor = 0L
        repeat(maxPages) {
            val body = fetch(
                "https://www.tiktok.com/api/comment/list/?aweme_id=$videoId&cursor=$cursor&count=50&aid=1988&app_language=en&app_name=tiktok_web&device_platform=web_pc",
                connectMs, readMs,
            ) ?: return texts
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return texts
            val arr = json.optJSONArray("comments") ?: return texts
            if (arr.length() == 0) return texts
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }?.let(texts::add)
            }
            val next = json.optLong("cursor", -1L)
            if (next <= cursor) return texts
            cursor = next
        }
        return texts
    }

    private suspend fun item(url: String, metadata: Boolean = true, connectMs: Int = 20_000, readMs: Int = 25_000): TikTokItem? {
        val id = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1) ?: return null
        val author = url.substringAfter("@", "").substringBefore("/")
        var title = "TikTok · @$author".trim()
        var cover: String? = null
        if (metadata) runCatching {
            fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8"), connectMs, readMs)?.let { JSONObject(it) }.let { json ->
                title = json?.optString("title").orEmpty().ifBlank { title }
                cover = json?.optString("thumbnail_url").orEmpty().takeIf { it.startsWith("http") }
            }
        }
        return TikTokItem(id, url, title, "@$author", cover)
    }

    suspend fun xml(url: String, extraLinks: List<String> = emptyList()): String? = withContext(Dispatchers.IO) {
        val (oembed, page) = kotlinx.coroutines.coroutineScope {
            val a = async { fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8")) }
            val b = async { fetch(url) }
            a.await() to b.await()
        }
        val text = unescape(listOfNotNull(oembed, page).joinToString(" "))
        xmlIn(text)?.let { return@withContext it }
        fun xmlCandidates(source: String): List<String> =
            Regex("""https?://[^\s"'<>]+""").findAll(source).map { it.value.trimEnd('.', ',', ')', ']', '}') }
                .filter { candidate ->
                    candidate.contains("drive.google.com", true) || candidate.contains("drive.usercontent.google.com", true) ||
                        candidate.contains("dropbox.com", true) || candidate.contains(".xml", true) || candidate.contains("/file/d/", true)
                }.distinct().take(8).toList()
        suspend fun tryCandidates(candidates: List<String>): String? {
            if (candidates.isEmpty()) return null
            // Candidate downloads in parallel (bounded): sequential fetches
            // across up to 8 links was most of the import wait.
            val gate = Semaphore(4)
            return kotlinx.coroutines.coroutineScope {
                candidates.map { candidate ->
                    async {
                        gate.withPermit {
                            val direct = driveDirect(candidate) ?: candidate.replace("?dl=0", "?dl=1")
                            val bytes = fetchBytes(direct) ?: return@withPermit null
                            xmlIn(bytes.toString(Charsets.UTF_8)) ?: xmlIn(zipText(bytes))
                        }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
        }
        tryCandidates(xmlCandidates(text))?.let { return@withContext it }
        // Creators usually pin the XML/Drive link in the comments, not the
        // description: scan comment texts (and any links the player already
        // harvested from the rendered page) before giving up.
        val videoId = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1)
        val comments = if (videoId != null) {
            runCatching { commentTexts(videoId) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        xmlIn(comments.joinToString("\n"))?.let { return@withContext it }
        tryCandidates(resolveShortLinks((extraLinks + comments.flatMap(::scanLinks)).distinct()).filter { candidate ->
            candidate.contains(".xml", true) || candidate.contains("drive.google.com", true) ||
                candidate.contains("drive.usercontent.google.com", true) || candidate.contains("dropbox.com", true) ||
                candidate.contains("/file/d/", true)
        })?.let { return@withContext it }
        tryCandidates(extraLinks)?.let { return@withContext it }
        null
    }

    private fun xmlIn(text: String): String? {
        val clean = unescape(text)
        return Regex("""<scene[\s\S]*?</scene>""").find(clean)?.value
            ?: Regex("""<project[\s\S]*?</project>""").find(clean)?.value
            ?: Regex("""(?:scene|project)"\s*:\s*"(<[a-zA-Z][\s\S]*?</(?:scene|project)>)""").find(clean)?.groupValues?.get(1)?.let(::unescape)
    }

    private fun driveDirect(url: String): String? {
        val id = Regex("""/file/d/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: Regex("""[?&]id=([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: return null
        return "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
    }

    private fun zipText(bytes: ByteArray): String {
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return ""
        return runCatching {
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory || !entry.name.endsWith(".xml", true)) continue
                    val data = zip.readNBytes(16 shl 20)
                    val text = data.toString(Charsets.UTF_8)
                    if (text.contains("<scene", true) || text.contains("<project", true)) return@use text
                }
                ""
            }
        }.getOrDefault("")
    }

    private fun fetchBytes(url: String): ByteArray? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/xml,application/zip,text/xml,application/octet-stream,*/*")
            instanceFollowRedirects = true
        }
        return try {
            if (c.responseCode !in 200..299) null else c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (total < (16 shl 20)) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    private fun unescape(value: String): String = value
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\/", "/")
        .replace("\\u003C", "<")
        .replace("\\u003c", "<")
        .replace("\\u003E", ">")
        .replace("\\u003e", ">")
        .replace("\\u0026", "&")
        .replace("\\u0022", "\"")
        .replace("\\u0027", "'")
        .replace("\\n", "\n")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private fun fetch(url: String, connectMs: Int = 20_000, readMs: Int = 25_000): String? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectMs
            readTimeout = readMs
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "en")
            setRequestProperty("Referer", "https://www.tiktok.com/")
            instanceFollowRedirects = true
        }
        return try {
            if (c.responseCode !in 200..299) null else c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }
}
