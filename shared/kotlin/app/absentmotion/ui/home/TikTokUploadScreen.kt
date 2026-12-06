package app.absentmotion.ui.home

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

// ---------------------------------------------------------------------------
// Zernio client (https://docs.zernio.com): presign -> PUT upload -> create post.
// ---------------------------------------------------------------------------

private data class ZernioCreatorInfo(
    val privacyLevels: List<Pair<String, String>>,
    val allowCommentEnabled: Boolean = true,
    val allowCommentDefault: Boolean = false,
    val allowDuetEnabled: Boolean = true,
    val allowDuetDefault: Boolean = false,
    val allowStitchEnabled: Boolean = true,
    val allowStitchDefault: Boolean = false,
    val nickname: String = "",
)

private object ZernioClient {
    private const val BASE = "https://zernio.com/api/v1"

    private fun request(method: String, url: String, token: String, body: JSONObject? = null): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
            return status to text
        } finally {
            conn.disconnect()
        }
    }

    private fun jsonError(text: String, fallback: String): String = runCatching {
        val obj = JSONObject(text)
        val err = obj.opt("error")
        when (err) {
            is JSONObject -> err.optString("message").ifBlank { err.optString("code") }
            is String -> err.ifBlank { obj.optString("message") }
            null -> obj.optString("message")
            else -> obj.optString("message")
        }.ifBlank { text.take(300) }
    }.getOrDefault(fallback)

    fun profiles(token: String): List<String> {
        val (status, text) = request("GET", "$BASE/profiles", token)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "profiles failed ($status)"))
        val root = JSONObject(text)
        val arr = root.optJSONArray("profiles") ?: root.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("id").ifBlank { o.optString("_id") }.takeIf { it.isNotBlank() }
        }
    }

    fun tiktokAccountId(token: String, profileId: String): String? {
        val (status, text) = request("GET", "$BASE/accounts?profileId=${java.net.URLEncoder.encode(profileId, "UTF-8")}", token)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "accounts failed ($status)"))
        val root = JSONObject(text)
        val arr = root.optJSONArray("accounts") ?: root.optJSONArray("data") ?: return null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val platform = o.optString("platform").ifBlank { o.optString("type") }
            if (platform.equals("tiktok", ignoreCase = true)) {
                return o.optString("id").ifBlank { o.optString("_id") }.takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    fun postStatus(token: String, postId: String): Pair<String, String?> {
        val (status, text) = request("GET", "$BASE/posts/$postId", token)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "status failed ($status)"))
        val root = JSONObject(text)
        val post = root.optJSONObject("post") ?: root
        val first = post.optJSONArray("platforms")?.optJSONObject(0)
        val st = first?.optString("status").orEmpty().ifBlank { post.optString("status") }
        val url = first?.optString("platformPostUrl")?.takeIf { it.isNotBlank() }
        return st to url
    }

    fun connectUrl(token: String, profileId: String): String {
        val (status, text) = request("GET", "$BASE/connect/tiktok?profileId=${java.net.URLEncoder.encode(profileId, "UTF-8")}", token)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "connect failed ($status)"))
        return JSONObject(text).optString("authUrl")
    }

    fun creatorInfo(token: String, accountId: String): ZernioCreatorInfo {
        val (status, text) = request("GET", "$BASE/accounts/$accountId/tiktok/creator-info?mediaType=video", token)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "creator info failed ($status)"))
        val root = JSONObject(text)
        val levels = root.optJSONArray("privacyLevels")
        val privacy = if (levels != null) (0 until levels.length()).mapNotNull { i ->
            val o = levels.optJSONObject(i) ?: return@mapNotNull null
            o.optString("value").takeIf { it.isNotBlank() }?.let { it to o.optString("label", it) }
        } else emptyList()
        val limits = root.optJSONObject("postingLimits")?.optJSONObject("interactionSettings")
        fun toggle(name: String): Pair<Boolean, Boolean> {
            val o = limits?.optJSONObject(name) ?: return true to false
            return o.optBoolean("enabled", true) to o.optBoolean("default", false)
        }
        val (ce, cd) = toggle("allow_comment")
        val (de, dd) = toggle("allow_duet")
        val (se, sd) = toggle("allow_stitch")
        return ZernioCreatorInfo(
            privacyLevels = privacy,
            allowCommentEnabled = ce, allowCommentDefault = cd,
            allowDuetEnabled = de, allowDuetDefault = dd,
            allowStitchEnabled = se, allowStitchDefault = sd,
            nickname = root.optJSONObject("creator")?.optString("nickname").orEmpty(),
        )
    }

    fun presign(token: String, filename: String, size: Long): Pair<String, String> {
        val body = JSONObject().put("filename", filename).put("contentType", "video/mp4").put("size", size)
        val (status, text) = request("POST", "$BASE/media/presign", token, body)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "presign failed ($status)"))
        val root = JSONObject(text)
        return root.optString("uploadUrl") to root.optString("publicUrl")
    }

    fun putFile(uploadUrl: String, file: File, onProgress: (Float, Long?) -> Unit) {
        val conn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 30_000
            readTimeout = 600_000
            setRequestProperty("Content-Type", "video/mp4")
            setFixedLengthStreamingMode(file.length())
        }
        try {
            conn.outputStream.use { out ->
                file.inputStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    var written = 0L
                    var lastNs = System.nanoTime()
                    var lastWritten = 0L
                    var rateBps = 0.0
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        written += read
                        if (file.length() > 0) {
                            val now = System.nanoTime()
                            val dt = (now - lastNs) / 1e9
                            if (dt >= 0.25) {
                                val inst = (written - lastWritten) / dt
                                rateBps = if (rateBps == 0.0) inst else rateBps * 0.65 + inst * 0.35
                                lastNs = now
                                lastWritten = written
                            }
                            val remaining = file.length() - written
                            val etaSec = if (rateBps > 0) (remaining / rateBps).toLong().coerceAtLeast(0) else null
                            onProgress((written.toFloat() / file.length()).coerceIn(0f, 1f), etaSec)
                        }
                    }
                }
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                val text = conn.errorStream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
                throw IllegalStateException(text.take(300).ifBlank { "upload failed ($status)" })
            }
        } finally {
            conn.disconnect()
        }
    }

    fun createPost(
        token: String, accountId: String, caption: String, publicUrl: String,
        privacy: String, allowComment: Boolean, allowDuet: Boolean, allowStitch: Boolean,
    ): Pair<String, String?> {
        val body = JSONObject()
            .put("content", caption)
            .put("mediaItems", org.json.JSONArray().put(JSONObject().put("type", "video").put("url", publicUrl)))
            .put("platforms", org.json.JSONArray().put(JSONObject().put("platform", "tiktok").put("accountId", accountId)))
            .put(
                "tiktokSettings",
                JSONObject()
                    .put("privacy_level", privacy)
                    .put("allow_comment", allowComment)
                    .put("allow_duet", allowDuet)
                    .put("allow_stitch", allowStitch)
                    .put("content_preview_confirmed", true)
                    .put("express_consent_given", true),
            )
            .put("publishNow", true)
        val (status, text) = request("POST", "$BASE/posts", token, body)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "post failed ($status)"))
        val root = JSONObject(text)
        val post = root.optJSONObject("post") ?: root
        val platforms = post.optJSONArray("platforms")
        val first = platforms?.optJSONObject(0)
        val url = first?.optString("platformPostUrl").orEmpty()
        val st = first?.optString("status").orEmpty()
        val postId = post.optString("_id").ifBlank { post.optString("id") }.takeIf { it.isNotBlank() }
        val label = if (url.isNotBlank()) url else if (st.isNotBlank()) "TikTok status: $st" else "Posted"
        return label to postId
    }
}

// ---------------------------------------------------------------------------
// Lossless optimize: copy-remux to MP4 (no re-encode), then move the moov
// atom to the front (faststart) so playback/posting starts instantly.
// ---------------------------------------------------------------------------

private fun probeVideo(file: File): Triple<Long, Int, Int> {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        var w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) {
            val t = w; w = h; h = t
        }
        Triple(durMs, w, h)
    } catch (_: Exception) {
        Triple(0L, 0, 0)
    } finally {
        runCatching { retriever.release() }
    }
}

private fun remuxCopy(input: File, output: File, durationMs: Long, onProgress: (Float) -> Unit): File {
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
        extractor.setDataSource(input.absolutePath)
        muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val trackMap = HashMap<Int, Int>()
        var sawVideo = false
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            val supported = mime == "video/avc" || mime == "video/hevc" || mime == "video/mp4v-es" ||
                mime.startsWith("audio/mp4a") || mime == "audio/mpeg"
            if (!supported) continue
            try {
                val track = muxer.addTrack(format)
                trackMap[i] = track
                extractor.selectTrack(i)
                if (mime.startsWith("video")) sawVideo = true
            } catch (_: Exception) {
                // Unsupported track for the MP4 muxer: skip it.
            }
        }
        if (!sawVideo) throw IllegalStateException("No compatible video track found")
        muxer.start()
        val buffer = ByteBuffer.allocate(1024 * 1024)
        var index = 0
        while (true) {
            val trackIndex = extractor.sampleTrackIndex
            if (trackIndex < 0) break
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val muxTrack = trackMap[trackIndex]
            if (muxTrack != null) {
                buffer.position(0)
                buffer.limit(sampleSize)
                muxer.writeSampleData(muxTrack, buffer, MediaCodec.BufferInfo().apply {
                    presentationTimeUs = extractor.sampleTime
                    flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) 0 else 1 // BUFFER_FLAG_SYNC_FRAME
                    size = sampleSize
                    offset = 0
                })
            }
            extractor.advance()
            index++
            if (index % 64 == 0 && durationMs > 0) {
                val t = extractor.sampleTime
                if (t > 0) onProgress((t / 1000f / durationMs).coerceIn(0f, 1f))
            }
        }
        onProgress(1f)
        return output
    } finally {
        runCatching { muxer?.stop() }
        runCatching { muxer?.release() }
        runCatching { extractor.release() }
    }
}

private data class Mp4Box(val type: String, val start: Long, val size: Long)

private fun readBoxes(raf: RandomAccessFile, from: Long, to: Long): List<Mp4Box> {
    val boxes = ArrayList<Mp4Box>()
    var offset = from
    while (offset + 8 <= to) {
        raf.seek(offset)
        val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
        val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.US_ASCII)
        var header = 8L
        var size = size32
        if (size == 1L) {
            size = raf.readLong()
            header = 16L
        } else if (size == 0L) {
            size = to - offset
        }
        if (size < header || offset + size > to) break
        boxes.add(Mp4Box(type, offset, size))
        offset += size
    }
    return boxes
}

/** Moves the moov atom before mdat (faststart), adjusting chunk offsets.
 *  Best-effort: any failure keeps the original file untouched. */
private fun faststart(file: File, onProgress: (Float) -> Unit): File {
    val length = file.length()
    if (length < 16) return file
    val raf = RandomAccessFile(file, "r")
    val boxes = readBoxes(raf, 0, length)
    val mdat = boxes.firstOrNull { it.type == "mdat" } ?: run { raf.close(); return file }
    val moov = boxes.firstOrNull { it.type == "moov" } ?: run { raf.close(); return file }
    if (moov.start < mdat.start) { raf.close(); return file }
    if (moov.size > 64L * 1024 * 1024) { raf.close(); return file }
    val delta = moov.size
    val moovBytes = ByteArray(moov.size.toInt())
    raf.seek(moov.start)
    raf.readFully(moovBytes)
    // Adjust stco/co64 chunk offsets inside the moov copy.
    val buf = ByteBuffer.wrap(moovBytes).order(ByteOrder.BIG_ENDIAN)
    fun walk(start: Int, end: Int) {
        var offset = start
        while (offset + 8 <= end) {
            val size32 = buf.getInt(offset).toLong() and 0xFFFFFFFFL
            val type = String(moovBytes, offset + 4, 4, Charsets.US_ASCII)
            var header = 8
            var size = size32
            if (size == 1L) { size = buf.getLong(offset + 8); header = 16 }
            else if (size == 0L) size = (end - offset).toLong()
            if (size < header || offset + size > end) break
            val contentStart = offset + header
            when (type) {
                "stco" -> {
                    val count = buf.getInt(contentStart + 4)
                    for (i in 0 until count) {
                        val at = contentStart + 8 + i * 4
                        if (at + 4 <= offset + size) buf.putInt(at, ((buf.getInt(at).toLong() and 0xFFFFFFFFL) + delta).toInt())
                    }
                }
                "co64" -> {
                    val count = buf.getInt(contentStart + 4)
                    for (i in 0 until count) {
                        val at = contentStart + 8 + i * 8
                        if (at + 8 <= offset + size) buf.putLong(at, buf.getLong(at) + delta)
                    }
                }
                "moov", "trak", "mdia", "minf", "stbl", "edts", "udta" -> walk(contentStart, (offset + size).toInt())
            }
            offset += size.toInt()
        }
    }
    walk(0, moovBytes.size)
    val out = File(file.parentFile, file.nameWithoutExtension + "-faststart.mp4")
    try {
    raf.seek(0)
    out.outputStream().use { stream ->
        var written = 0L
        fun copy(from: Long, to: Long) {
            val channel = java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ)
            try {
                channel.position(from)
                var remaining = to - from
                val chunk = ByteArray(256 * 1024)
                while (remaining > 0) {
                    val read = channel.read(ByteBuffer.wrap(chunk, 0, minOf(chunk.size.toLong(), remaining).toInt()))
                    if (read < 0) break
                    stream.write(chunk, 0, read)
                    written += read
                    remaining -= read
                    if (length > 0) onProgress((written.toFloat() / length).coerceIn(0f, 1f))
                }
            } finally {
                channel.close()
            }
        }
        copy(0, mdat.start)
        stream.write(moovBytes)
        written += moovBytes.size
        copy(mdat.start, moov.start)
        copy(moov.start + moov.size, length)
    }
    } catch (e: Exception) {
        runCatching { raf.close() }
        runCatching { out.delete() }
        return file
    }
    raf.close()
    return if (out.length() > 0) out else file
}

private fun etaTextSeconds(eta: Long): String {
    val secs = eta.coerceAtLeast(0)
    val m = secs / 60
    val s = secs % 60
    return if (m > 0) "${m}m ${s}s" else "${s}s"
}

private fun etaText(progress: Float, startedAtMs: Long): String {
    if (progress <= 0.001f) return ""
    val elapsed = (System.currentTimeMillis() - startedAtMs) / 1000f
    val eta = (elapsed * (1f - progress) / progress).toInt().coerceAtLeast(0)
    return etaTextSeconds(eta.toLong())
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

@Composable
internal fun TikTokUploadScreen(settings: AppSettings, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var apiKey by remember { mutableStateOf(settings.zernioApiKey) }
    var profileId by remember { mutableStateOf(settings.zernioProfileId) }
    var accountId by remember { mutableStateOf(settings.zernioAccountId) }
    var source by remember { mutableStateOf<File?>(null) }
    var sourceName by remember { mutableStateOf("") }
    var probe by remember { mutableStateOf<Triple<Long, Int, Int>?>(null) }
    var optimized by remember { mutableStateOf<File?>(null) }
    var caption by remember { mutableStateOf("") }
    var privacyOptions by remember {
        mutableStateOf(
            listOf(
                "PUBLIC_TO_EVERYONE" to "Public to everyone",
                "MUTUAL_FOLLOW_FRIENDS" to "Mutual follow friends",
                "FOLLOWER_OF_CREATOR" to "Followers",
                "SELF_ONLY" to "Only me",
            )
        )
    }
    var privacyIndex by remember { mutableIntStateOf(0) }
    var allowComment by remember { mutableStateOf(true) }
    var allowDuet by remember { mutableStateOf(true) }
    var allowStitch by remember { mutableStateOf(true) }
    var commentEnabled by remember { mutableStateOf(true) }
    var duetEnabled by remember { mutableStateOf(true) }
    var stitchEnabled by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf("") }
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var previewPlaying by remember { mutableStateOf(true) }
    var progress by remember { mutableFloatStateOf(0f) }
    var eta by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) } // optimize | upload
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }

    fun loadCreatorInfo(manual: Boolean = false) {
        val key = apiKey.trim()
        val account = accountId.trim()
        if (key.isBlank() || account.isBlank() || checking) return
        checking = true
        scope.launch(Dispatchers.IO) {
            runCatching { ZernioClient.creatorInfo(key, account) }
                .onSuccess { info ->
                    withContext(Dispatchers.Main) {
                        checking = false
                        if (info.privacyLevels.isNotEmpty()) {
                            privacyOptions = info.privacyLevels
                            privacyIndex = 0
                        }
                        commentEnabled = info.allowCommentEnabled
                        duetEnabled = info.allowDuetEnabled
                        stitchEnabled = info.allowStitchEnabled
                        allowComment = info.allowCommentEnabled && info.allowCommentDefault
                        allowDuet = info.allowDuetEnabled && info.allowDuetDefault
                        allowStitch = info.allowStitchEnabled && info.allowStitchDefault
                        nickname = info.nickname
                    }
                }
                .onFailure { e -> withContext(Dispatchers.Main) { checking = false; if (manual) error = e.message } }
        }
    }
    // API key in, everything else auto-filled: profile + TikTok account are
    // discovered from the key, then creator info loads privacy/toggles.
    var autoFilledFor by remember { mutableStateOf("") }
    LaunchedEffect(apiKey) {
        val key = apiKey.trim()
        if (key.length < 10) return@LaunchedEffect
        if (autoFilledFor == key && accountId.isNotBlank()) {
            loadCreatorInfo()
            return@LaunchedEffect
        }
        autoFilledFor = key
        withContext(Dispatchers.IO) {
            runCatching {
                val pid = profileId.ifBlank { ZernioClient.profiles(key).firstOrNull().orEmpty() }
                val aid = accountId.ifBlank { if (pid.isNotBlank()) ZernioClient.tiktokAccountId(key, pid).orEmpty() else "" }
                withContext(Dispatchers.Main) {
                    if (pid.isNotBlank()) { profileId = pid; settings.zernioProfileId = pid }
                    if (aid.isNotBlank()) { accountId = aid; settings.zernioAccountId = aid }
                }
            }
        }
        loadCreatorInfo()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                var name = "tiktok-video.mp4"
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { raw ->
                        name = raw.substringAfterLast('/').substringAfterLast('\\')
                            .replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(80).ifBlank { "tiktok-video.mp4" }
                    }
                }
                val file = File(context.cacheDir, "tiktok-source-$name")
                context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
                    ?: throw IllegalStateException("read failed")
                file to name
            }.onSuccess { (file, name) ->
                val p = probeVideo(file)
                withContext(Dispatchers.Main) {
                    source = file
                    sourceName = name
                    probe = p
                    optimized = null
                    done = null
                    error = null
                }
            }.onFailure { e -> withContext(Dispatchers.Main) { error = e.message } }
        }
    }

    fun optimize() {
        val input = source ?: return
        busy = "optimize"
        error = null
        done = null
        progress = 0f
        eta = ""
        val startedAt = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            var failureMessage: String? = null
            val result = runCatching {
                val out = File(context.cacheDir, "tiktok-optimized-${System.currentTimeMillis()}.mp4")
                val dur = probe?.first ?: 0L
                val remuxed = remuxCopy(input, out, dur) { fraction ->
                    progress = fraction * 0.7f
                    eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                }
                runCatching {
                    faststart(remuxed) { fraction -> progress = 0.7f + fraction * 0.3f }
                }.getOrDefault(remuxed)
            }.getOrElse { e ->
                failureMessage = e.message ?: e.javaClass.simpleName
                input
            }
            withContext(Dispatchers.Main) {
                optimized = result
                busy = null
                progress = 1f
                eta = ""
                if (failureMessage != null) {
                    error = "Optimize failed — using the original file. $failureMessage"
                }
            }
        }
    }

    fun upload() {
        val file = optimized ?: return
        val key = apiKey.trim()
        val account = accountId.trim()
        if (key.isBlank() || account.isBlank()) {
            error = context.getString(R.string.tiktok_need_setup)
            return
        }
        busy = "upload"
        error = null
        done = null
        progress = 0f
        eta = ""
        val startedAt = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            runCatching {
                var published: Pair<String, String?>? = null
                var lastError: Exception? = null
                for (attempt in 0..1) {
                    try {
                        val (uploadUrl, publicUrl) = ZernioClient.presign(key, file.name, file.length())
                        ZernioClient.putFile(uploadUrl, file) { fraction, etaSec ->
                            progress = fraction * 0.85f
                            eta = etaSec?.let { etaTextSeconds(it) } ?: etaText(fraction.coerceAtLeast(0.001f), startedAt)
                        }
                        progress = 0.9f
                        published = ZernioClient.createPost(
                            key, account, caption.trim(), publicUrl,
                            privacyOptions.getOrNull(privacyIndex)?.first ?: "PUBLIC_TO_EVERYONE",
                            allowComment, allowDuet, allowStitch,
                        )
                        break
                    } catch (e: Exception) {
                        lastError = e
                        if (attempt == 0) {
                            // One retry with a freshly presigned URL (expired
                            // presigns and transient storage errors recover).
                            progress = 0f
                            eta = ""
                        }
                    }
                }
                val (label, postId) = published ?: throw (lastError ?: IllegalStateException("upload failed"))
                if (postId == null) {
                    label
                } else {
                    // Zernio publishes asynchronously: "uploading" is not the
                    // end state. Poll until TikTok resolves the post.
                    var text = label
                    withContext(Dispatchers.Main) { done = text }
                    for (i in 0 until 24) {
                        kotlinx.coroutines.delay(4_000)
                        val (st, url) = runCatching { ZernioClient.postStatus(key, postId) }.getOrNull() ?: continue
                        text = url ?: "TikTok status: $st"
                        withContext(Dispatchers.Main) { done = text }
                        if (url != null || st.equals("published", true) || st.equals("failed", true)) break
                    }
                    text
                }
            }.onSuccess { result ->
                withContext(Dispatchers.Main) {
                    busy = null
                    progress = 1f
                    eta = ""
                    done = result
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    busy = null
                    error = e.message ?: e.javaClass.simpleName
                }
            }
        }
    }

    ToolSheet(stringResource(R.string.tools_tiktok_upload), onClose, bottom = {
        val label = when {
            busy == "optimize" -> stringResource(R.string.tiktok_optimizing)
            busy == "upload" -> stringResource(R.string.tiktok_uploading)
            optimized == null -> stringResource(R.string.tiktok_optimize)
            else -> stringResource(R.string.tiktok_upload_now)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (busy != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                )
                if (eta.isNotBlank()) {
                    Text("ETA $eta", color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Box(
                Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                    .background(if (busy == null) Am.Accent else Am.Card)
                    .clickable(enabled = busy == null) {
                        if (optimized == null) optimize() else upload()
                    },
                Alignment.Center,
            ) {
                if (busy != null) {
                    CircularProgressIndicator(Modifier.height(20.dp), color = Am.OnAccent, strokeWidth = 2.dp)
                } else {
                    Text(label, color = Am.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            error?.let {
                Text(it, color = Color(0xFFE5484D), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
            done?.let {
                Text(it, color = Am.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }) {
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Am.Accent.copy(alpha = 0.14f))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column {
                Text(stringResource(R.string.tiktok_hero_title), color = Am.HomeInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.tiktok_hero_sub), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.tiktok_setup_note), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(12.dp))
        TikField(stringResource(R.string.tiktok_api_key), apiKey, password = true) {
            apiKey = it
            settings.zernioApiKey = it
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TikPill(stringResource(R.string.tiktok_connect)) {
                val key = apiKey.trim()
                val profile = profileId.trim()
                if (key.isBlank() || profile.isBlank()) {
                    error = context.getString(R.string.tiktok_need_setup)
                } else {
                    scope.launch(Dispatchers.IO) {
                        runCatching { ZernioClient.connectUrl(key, profile) }
                            .onSuccess { url -> withContext(Dispatchers.Main) { if (url.isNotBlank()) runCatching { uriHandler.openUri(url) } } }
                            .onFailure { e -> withContext(Dispatchers.Main) { error = e.message } }
                    }
                }
            }
            TikPill(if (checking) "…" else stringResource(R.string.tiktok_check)) { loadCreatorInfo(manual = true) }
        }
        Spacer(Modifier.height(20.dp))
        SectionTitle(stringResource(R.string.tiktok_pick_video), sourceName)
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Am.Card)
                .clickable(enabled = busy == null) { picker.launch("video/*") }
                .padding(18.dp),
            Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.tiktok_pick_video), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val p = probe
                if (p != null) {
                    val (durMs, w, h) = p
                    val sizeText = optimized?.length() ?: source?.length() ?: 0L
                    Text(
                        "$sourceName · ${w}×$h · ${durMs / 1000}s · ${sizeText / 1024} KB",
                        color = Am.HomeMid, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        optimized?.let { file ->
            Spacer(Modifier.height(18.dp))
            SectionTitle(stringResource(R.string.tiktok_preview), "")
            Box(
                Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(16.dp)).background(Color.Black),
                Alignment.Center,
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().aspectRatio(9f / 16f),
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoPath(file.absolutePath)
                            setOnPreparedListener {
                                it.isLooping = true
                                it.start()
                                previewPlaying = true
                            }
                            setOnErrorListener { _, _, _ -> true }
                            setOnClickListener {
                                if (isPlaying) { pause(); previewPlaying = false } else { start(); previewPlaying = true }
                            }
                            videoView = this
                        }
                    },
                    onRelease = { it.stopPlayback() },
                )
                Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 64.dp, bottom = 14.dp)) {
                    if (nickname.isNotBlank()) {
                        Text(
                            "@$nickname", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            style = TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 6f)),
                            maxLines = 1,
                        )
                    }
                    if (caption.isNotBlank()) {
                        Text(
                            caption, color = Color.White, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 6f)),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(12.dp).size(44.dp).clip(RoundedCornerShape(22.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable {
                            val view = videoView
                            if (view != null) {
                                if (view.isPlaying) { view.pause(); previewPlaying = false } else { view.start(); previewPlaying = true }
                            }
                        },
                    Alignment.Center,
                ) {
                    Text(if (previewPlaying) "❚❚" else "▶", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(14.dp))
            TikField(stringResource(R.string.tiktok_caption), caption) { caption = it.take(2200) }
            Text("${caption.length}/2200", color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.tiktok_privacy), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Chips(privacyOptions.map { it.second }, privacyIndex, true) { privacyIndex = it }
            Spacer(Modifier.height(8.dp))
            SwitchRow(stringResource(R.string.tiktok_allow_comments), allowComment, enabled = commentEnabled && busy == null) { allowComment = it }
            SwitchRow(stringResource(R.string.tiktok_allow_duet), allowDuet, enabled = duetEnabled && busy == null) { allowDuet = it }
            SwitchRow(stringResource(R.string.tiktok_allow_stitch), allowStitch, enabled = stitchEnabled && busy == null) { allowStitch = it }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun SectionTitle(title: String, sub: String) {
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(title, color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (sub.isNotBlank()) Text(sub, color = Am.HomeMid, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TikField(label: String, value: String, password: Boolean = false, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(label, color = Am.HomeMid, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Am.Card).padding(horizontal = 12.dp, vertical = 12.dp)) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = TextStyle(color = Am.HomeInk, fontSize = 15.sp),
                cursorBrush = SolidColor(Am.Accent),
                visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }
    }
}

@Composable
private fun TikPill(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        Alignment.Center,
    ) {
        Text(label, color = Am.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
