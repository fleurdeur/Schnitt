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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

private data class TikTokItem(val id: String, val url: String, val title: String, val author: String, val cover: String? = null)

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
        TikTokItem(id, url, title, "@$author", o.optString("cover").takeIf { it.startsWith("http") })
    }.distinctBy { it.id }
    return out to root.optBoolean("verify")
}

private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"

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
private fun TikTokCard(item: TikTokItem, onOpen: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    // Results without a cover image get a real frame grabbed from the video.
    var thumbFile by remember(item.id, item.cover) { mutableStateOf<File?>(null) }
    LaunchedEffect(item.id, item.cover) {
        if (item.cover != null) return@LaunchedEffect
        thumbFile = withContext(Dispatchers.IO) {
            runCatching {
                val cached = File(context.cacheDir, "tiktok-thumb-${item.id}.jpg")
                if (cached.exists() && cached.length() > 0) {
                    cached
                } else {
                    val url = TikTokWeb.playUrl(item) ?: return@runCatching null
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(url, mapOf("User-Agent" to UA, "Referer" to "https://www.tiktok.com/"))
                        val frame = retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: return@runCatching null
                        cached.outputStream().use { frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
                        frame.recycle()
                        cached
                    } finally {
                        retriever.release()
                    }
                }
            }.getOrNull()
        }
    }
    val links = remember(item.id, item.title) { scanLinks(item.title) }
    val drive = remember(item.id, links) { driveLinksOf(links).firstOrNull() }
    val alight = remember(item.id, links) { alightLinksOf(links).firstOrNull() }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(14.dp))
                .background(Am.HomeBg).clickable { onOpen() },
        ) {
            when {
                item.cover != null -> coil3.compose.AsyncImage(item.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                thumbFile != null -> coil3.compose.AsyncImage(thumbFile, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(30.dp), tint = Am.HomeAccent)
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
    """(function(){try{var a=document.querySelectorAll('a[href*="/video/"]');var seen={},out=[];for(var i=0;i<a.length&&out.length<48;i++){var h=(a[i].href||'').split('?')[0];if(!h||seen[h])continue;seen[h]=1;var holder=a[i];for(var j=0;j<6&&holder;j++){if(holder.innerText&&holder.innerText.trim().length>12)break;holder=holder.parentElement;}var img=a[i].querySelector('img')||(holder?holder.querySelector('img'):null);out.push({url:h,cover:img?(img.src||''):'' ,text:(holder?holder.innerText:'').slice(0,240)});}var t=(document.body&&document.body.innerText||'').slice(0,3000);var verify=/verify|captcha|Please wait|drag the slider|Security check/i.test(t)&&out.length===0;return JSON.stringify({items:out,verify:verify});}catch(e){return '';}})()"""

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
    LaunchedEffect(loading, moreLoading) {
        while (loading || moreLoading) {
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
        while (view == null && waits < 25) {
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
        while (found.isEmpty() && attempts < 14) {
            delay(600)
            val raw = runCatching {
                suspendCancellableCoroutine<String?> { cont ->
                    view.evaluateJavascript(TIKTOK_SEARCH_JS) { value -> cont.resume(value) }
                }
            }.getOrNull()
            val parsed = parseSearchSummary(raw)
            if (parsed != null) {
                if (parsed.first.isNotEmpty()) {
                    found = parsed.first
                } else if (parsed.second) {
                    searchVisible = true
                }
            }
            attempts++
            searchProgress = 0.05f + 0.55f * (attempts / 14f)
        }
        runCatching { scrapeCallback?.invoke(found) }
    }

    suspend fun searchViaWeb(query: String): List<TikTokItem> {
        val found = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<List<TikTokItem>> { cont ->
                scrapeCallback = { result -> cont.resume(result) }
                searchWebUrl = "https://www.tiktok.com/search?q=" + URLEncoder.encode(query.trim(), "UTF-8")
            }
        } ?: emptyList()
        withContext(Dispatchers.Main) {
            searchWebUrl = null
            scrapeCallback = null
            searchVisible = false
        }
        return found
    }

    fun search() {
        if (query.isBlank()) return
        loading = true; failed = false; notice = null; page = 1
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        scope.launch {
            // Race TikTok's own rendered search against the search-engine
            // mirrors: whichever answers first wins (the WebView used to be
            // awaited to a 45s timeout before the engines even started).
            var found = kotlinx.coroutines.coroutineScope {
                val web = async { searchViaWeb(query) }
                val engine = async {
                    runCatching { TikTokWeb.search(query, 1) { fraction -> searchProgress = 0.6f + 0.4f * fraction } }.getOrDefault(emptyList())
                }
                val first = withTimeoutOrNull(15_000) {
                    while (!web.isCompleted && !engine.isCompleted) delay(120)
                    if (web.isCompleted) web.await() else engine.await()
                }
                when {
                    !first.isNullOrEmpty() -> {
                        web.cancel(); engine.cancel()
                        first
                    }
                    engine.isActive -> engine.await()
                    else -> web.await()
                }
            }
            searchProgress = 1f
            items = found.distinctBy { it.id }
            hasMore = found.isNotEmpty()
            failed = found.isEmpty()
            loading = false
        }
    }
    fun loadMore() {
        if (moreLoading || loading || !hasMore) return
        moreLoading = true
        searchProgress = 0f
        searchStartedAt = System.currentTimeMillis()
        scope.launch {
            // Keep paging until a page actually adds new videos (engine
            // offsets often repeat the same top results; stopping at the
            // first duplicate page made Load more look broken). The page
            // counter always advances, so retries reach further results.
            var merged = items
            var next = page
            var anyFound = false
            var tries = 0
            while (merged.size == items.size && tries < 3 && next < 12) {
                next++
                tries++
                val found = runCatching { TikTokWeb.search(query, next) { fraction -> searchProgress = fraction } }.getOrDefault(emptyList())
                if (found.isNotEmpty()) anyFound = true
                merged = (merged + found).distinctBy { it.id }
            }
            searchProgress = 1f
            items = merged
            page = next
            hasMore = anyFound && next < 12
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
            if (loading || moreLoading) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { searchProgress.coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Am.Accent,
                        trackColor = Am.Card,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${(searchProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        if (etaText.isNotBlank()) Text(etaText, color = Am.HomeMid, fontSize = 11.sp)
                    }
                }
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
                failed -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { Text(stringResource(R.string.tiktok_empty), color = Am.HomeDim, fontSize = 14.sp) }
                items.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { Text(stringResource(R.string.tiktok_hint), color = Am.HomeDim, fontSize = 14.sp) }
                else -> LazyVerticalGrid(
                    GridCells.Fixed(2), Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(items.distinctBy { it.id }, key = { it.id }) { item ->
                        TikTokCard(item) { open = item }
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

    suspend fun search(query: String, page: Int = 1, onProgress: (Float) -> Unit = {}): List<TikTokItem> = withContext(Dispatchers.IO) {
        val key = query.trim()
        if (key.isEmpty()) return@withContext emptyList()
        val cacheKey = "$key#$page"
        cache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return@withContext it.second }
        val links = LinkedHashSet<String>()
        fun collect(html: String?) {
            if (html == null) return
            val decoded = runCatching { URLDecoder.decode(html, "UTF-8") }.getOrDefault(html).replace("&amp;", "&")
            Regex("""(?:https?:)?//(?:www\.)?tiktok\.com/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { match ->
                val link = match.value
                links += if (link.startsWith("//")) "https:$link" else if (link.startsWith("http")) link else "https://$link"
            }
            Regex("""/@[A-Za-z0-9._-]+/video/\d+""").findAll(decoded).forEach { links += "https://www.tiktok.com" + it.value }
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
        val progressLock = Any()
        var doneCount = 0
        kotlinx.coroutines.coroutineScope {
            urls.map { url ->
                async {
                    try {
                        fetch(url)
                    } finally {
                        synchronized(progressLock) {
                            doneCount++
                            onProgress(0.7f * doneCount / urls.size.toFloat())
                        }
                    }
                }
            }.map { it.await() }
                .forEach(::collect)
        }
        // Metadata (oEmbed covers/titles) fetched in parallel batches —
        // 24 sequential round trips dominated search time.
        val capped = links.take(80)
        var metaDone = 0
        val metaGate = Semaphore(6)
        val result = kotlinx.coroutines.coroutineScope {
            capped.mapIndexed { index, link ->
                async {
                    val found = metaGate.withPermit { item(link, metadata = index < 24) }
                    synchronized(progressLock) {
                        metaDone++
                        onProgress(0.7f + 0.3f * metaDone / capped.size.coerceAtLeast(1))
                    }
                    found
                }
            }.map { it.await() }.filterNotNull()
        }
        if (result.isNotEmpty()) cache[cacheKey] = System.currentTimeMillis() to result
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

    suspend fun playUrl(item: TikTokItem): String? = withContext(Dispatchers.IO) {
        val html = fetch(item.url) ?: return@withContext null
        val decoded = unescape(html)
        val patterns = listOf(
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*\{[^}]*?"url_list"\s*:\s*\["(https:[^"]+)"""),
            Regex("""(?:playAddr|downloadAddr|play_addr)"\s*:\s*"(https:[^"]+)"""),
            Regex("""https://[^"']*(?:aweme|video)[^"']*\.mp4[^"']*"""),
        )
        patterns.asSequence().mapNotNull { match -> match.find(decoded)?.let { it.groupValues.getOrNull(1)?.takeIf(String::isNotBlank) ?: it.value } }
            .firstOrNull { it.startsWith("http") }
    }

    /** Links mentioned in the video's comments (top-level, best effort). */
    suspend fun commentLinks(videoId: String): List<String> = withContext(Dispatchers.IO) {
        resolveShortLinks(commentTextsBlocking(videoId).flatMap(::scanLinks)).distinct()
    }

    /** Follows shortener redirects (bit.ly & friends) so pinned project
     *  links hidden behind them are classified as Drive/Alight/XML. */
    fun resolveShortLinks(links: List<String>): List<String> {
        val shorteners = listOf("bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "shorturl.at", "rb.gy")
        return links.flatMap { link ->
            if (shorteners.none { link.contains(it, true) }) return@flatMap listOf(link)
            val resolved = runCatching {
                val conn = (java.net.URL(link).openConnection() as java.net.HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 8_000
                    readTimeout = 8_000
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

    private fun commentTextsBlocking(videoId: String): List<String> {
        val texts = ArrayList<String>()
        var cursor = 0L
        repeat(10) {
            val body = fetch(
                "https://www.tiktok.com/api/comment/list/?aweme_id=$videoId&cursor=$cursor&count=50&aid=1988&app_language=en&app_name=tiktok_web&device_platform=web_pc"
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

    private suspend fun item(url: String, metadata: Boolean = true): TikTokItem? {
        val id = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1) ?: return null
        val author = url.substringAfter("@", "").substringBefore("/")
        var title = "TikTok · @$author".trim()
        var cover: String? = null
        if (metadata) runCatching {
            fetch("https://www.tiktok.com/oembed?url=" + URLEncoder.encode(url, "UTF-8"))?.let { JSONObject(it) }.let { json ->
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

    private fun fetch(url: String): String? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 25_000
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
