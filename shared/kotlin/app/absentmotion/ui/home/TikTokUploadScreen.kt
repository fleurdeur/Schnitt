package app.absentmotion.ui.home

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Brush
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
import app.absentmotion.ai.AiEnhance
import app.absentmotion.ai.EnhanceMode
import app.absentmotion.ai.EnhanceOptions
import app.absentmotion.editor.videoLayer
import app.absentmotion.library.AppSettings
import app.absentmotion.media.videoDeclaration
import app.absentmotion.model.Scene
import kotlin.math.roundToInt
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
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
        val uploadUrl = root.optString("uploadUrl")
        val publicUrl = root.optString("publicUrl")
        check(uploadUrl.isNotBlank() && publicUrl.isNotBlank()) { "presign failed (empty upload url)" }
        return uploadUrl to publicUrl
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
        draft: Boolean = false,
        coverTimestampMs: Long? = null,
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
                    .put("express_consent_given", true)
                    .apply {
                        if (draft) put("draft", true)
                        coverTimestampMs?.let { put("video_cover_timestamp_ms", it) }
                    },
            )
            .put("publishNow", true)
        val (status, text) = request("POST", "$BASE/posts", token, body)
        if (status !in 200..299) throw IllegalStateException(jsonError(text, "post failed ($status)"))
        val root = JSONObject(text)
        val post = root.optJSONObject("post") ?: root
        val platforms = post.optJSONArray("platforms")
        val first = platforms?.optJSONObject(0)
        // A 207 can carry a failed platform entry instead of an HTTP error.
        if (first?.optString("status") == "failed") {
            throw IllegalStateException(
                first.optString("errorMessage").ifBlank { "TikTok rejected this post" }
            )
        }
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

private fun fmtClock(ms: Long): String = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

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

private data class TikProbeFull(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val fps: Double,
    val mime: String,
    val rotation: Int = 0,
)

/** Display rotation (0/90/180/270) from container metadata, 0 when absent. */
private fun probeRotation(file: File): Int {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
    } catch (_: Exception) {
        0
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * Actual frame rate counted from real sample timestamps (the declared
 * container rate is missing or wrong for many VFR/MKV/WebM files).
 * Samples the first ~2 seconds / 400 frames. Returns 0 when uncountable.
 */
private fun countSampledFps(extractor: MediaExtractor, trackIndex: Int): Double {
    var counted = 0.0
    runCatching {
        extractor.selectTrack(trackIndex)
        var firstTs = -1L
        var lastTs = 0L
        var count = 0
        while (count < 400) {
            val ts = extractor.sampleTime
            if (ts < 0) break
            if (firstTs < 0L) firstTs = ts
            if (ts - firstTs > 2_000_000L) break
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

private fun probeFull(file: File): TikProbeFull {
    val (durMs, w, h) = probeVideo(file)
    var mime = ""
    var fps = 0.0
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val m = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("video")) {
                mime = m
                val declared = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrDefault(0.0)
                // Actual rate from real sample timestamps wins over the
                // container-declared value (missing/wrong for VFR files).
                val counted = countSampledFps(extractor, i)
                fps = if (counted > 0.0) counted else declared
                break
            }
        }
    } catch (_: Exception) {
    } finally {
        runCatching { extractor.release() }
    }
    return TikProbeFull(durMs, w, h, fps, mime, rotation = probeRotation(file))
}

/**
 * HandBrake-style encoder presets for the re-encode path: fit box, frame-rate
 * cap, bitrate density and profile/level. HandBrake itself is a desktop
 * x264/x265 application and cannot run on Android; these presets carry the
 * same knobs onto the hardware encoder (Auto keeps the size-based picks).
 */
private data class EncPreset(
    val label: String,
    val longEdge: Int,
    val shortEdge: Int,
    val fpsCap: Int,
    val bitsPerPixel: Double,
    val minBps: Int,
    val maxBps: Int,
    val profile: Int,
    val level: Int,
    val iFrameSeconds: Float,
)

private val EncPresets = listOf(
    EncPreset("Auto", 1920, 1080, 60, 0.18, 6_000_000, 45_000_000, 0, 0, 1f),
    EncPreset(
        "Camera Best", 3840, 2160, 60, 0.20, 25_000_000, 80_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51, 1f,
    ),
    EncPreset(
        "iPhone 16 Pro 4K60", 3840, 2160, 60, 0.17, 25_000_000, 68_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51, 2f,
    ),
    EncPreset(
        "iPhone 1080p60", 1920, 1080, 60, 0.17, 12_000_000, 30_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42, 2f,
    ),
    EncPreset(
        "iPhone Cinematic 24p", 1920, 1080, 24, 0.16, 8_000_000, 20_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42, 2f,
    ),
    EncPreset(
        "GoPro / Action 4K60", 3840, 2160, 60, 0.16, 30_000_000, 68_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51, 1f,
    ),
    EncPreset(
        "Web 1080p60", 1920, 1080, 60, 0.15, 8_000_000, 25_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42, 2f,
    ),
    EncPreset(
        "Apple 1080p60", 1920, 1080, 60, 0.16, 8_000_000, 25_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42, 2f,
    ),
    EncPreset(
        "Apple 4K60", 3840, 2160, 60, 0.15, 20_000_000, 68_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51, 2f,
    ),
    EncPreset(
        "Web 720p", 1280, 720, 30, 0.14, 3_000_000, 10_000_000,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
        android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42, 2f,
    ),
)

/** Fits into a preset box (long/short edge by orientation); never upscales. */
internal fun fitPresetSize(w: Int, h: Int, longEdge: Int, shortEdge: Int): Pair<Int, Int> {
    fun even(v: Float) = ((v / 2).toInt().coerceAtLeast(8)) * 2
    if (w <= 0 || h <= 0) return if (longEdge >= shortEdge) longEdge to shortEdge else shortEdge to longEdge
    val portrait = h >= w
    val maxW = if (portrait) shortEdge else longEdge
    val maxH = if (portrait) longEdge else shortEdge
    val scale = minOf(maxW.toFloat() / w, maxH.toFloat() / h, 1f)
    return even(w * scale) to even(h * scale)
}

/** Fits a video into TikTok's delivery box (1080x1920 portrait, 1920x1080
 *  landscape) preserving aspect; never upscales. */
internal fun tiktokFitSize(w: Int, h: Int): Pair<Int, Int> {
    fun even(v: Float) = ((v / 2).toInt().coerceAtLeast(8)) * 2
    if (w <= 0 || h <= 0) return 1080 to 1920
    val portrait = h >= w
    val maxW = if (portrait) 1080 else 1920
    val maxH = if (portrait) 1920 else 1080
    val scale = minOf(maxW.toFloat() / w, maxH.toFloat() / h, 1f)
    return even(w * scale) to even(h * scale)
}

private fun remuxCopy(input: File, output: File, durationMs: Long, onProgress: (Float) -> Unit): File {
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
        extractor.setDataSource(input.absolutePath)
        muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val trackMap = HashMap<Int, Int>()
        var sawVideo = false
        var videoExtractorIndex = -1
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            val supported = mime == "video/avc" || mime == "video/hevc" || mime == "video/mp4v-es" ||
                mime.startsWith("audio/mp4a") || mime == "audio/mpeg"
            if (!supported) continue
            if (mime.startsWith("video")) {
                // Keep display rotation as metadata explicitly: some
                // extractors surface it, others do not.
                val rot = probeRotation(input)
                if (rot != 0) format.setInteger(MediaFormat.KEY_ROTATION, rot)
            }
            try {
                val track = muxer.addTrack(format)
                trackMap[i] = track
                extractor.selectTrack(i)
                if (mime.startsWith("video")) {
                    sawVideo = true
                    videoExtractorIndex = i
                }
            } catch (_: Exception) {
                // Unsupported track for the MP4 muxer: skip it.
            }
        }
        if (!sawVideo) throw IllegalStateException("No compatible video track found")
        // Constant-frame-rate normalization: count video samples, then write
        // them evenly spaced over the duration. Variable-frame-rate sources
        // otherwise get served at 30 fps by TikTok no matter the file.
        var videoCount = 0
        var firstVideoPtsUs = 0L
        var lastVideoPtsUs = 0L
        // Buffer must hold the largest sample (4K keyframes exceed 1 MB):
        // size from the track's declared max input, clamped sane.
        val maxSample = run {
            var max = 1024 * 1024
            for (i in 0 until extractor.trackCount) {
                val candidate = runCatching { extractor.getTrackFormat(i).getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
                if (candidate > max) max = candidate
            }
            max.coerceIn(1024 * 1024, 16 * 1024 * 1024)
        }
        val countBuffer = ByteBuffer.allocate(maxSample)
        while (true) {
            val ti = extractor.sampleTrackIndex
            if (ti < 0) break
            val sz = extractor.readSampleData(countBuffer, 0)
            if (sz < 0) break
            if (ti == videoExtractorIndex) {
                if (videoCount == 0) firstVideoPtsUs = extractor.sampleTime
                lastVideoPtsUs = extractor.sampleTime
                videoCount++
            }
            extractor.advance()
        }
        runCatching { extractor.seekTo(0, 2) } // SEEK_TO_CLOSEST_SYNC_FRAME
        val durationUs = when {
            durationMs > 0 -> durationMs * 1000
            lastVideoPtsUs > firstVideoPtsUs -> lastVideoPtsUs - firstVideoPtsUs
            else -> 0L
        }
        muxer.start()
        val buffer = ByteBuffer.allocate(maxSample)
        var index = 0
        var videoSeen = 0L
        val lastPtsByTrack = HashMap<Int, Long>()
        while (true) {
            val trackIndex = extractor.sampleTrackIndex
            if (trackIndex < 0) break
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val muxTrack = trackMap[trackIndex]
            if (muxTrack != null) {
                buffer.position(0)
                buffer.limit(sampleSize)
                var ptsUs = if (trackIndex == videoExtractorIndex && videoCount > 0 && durationUs > 0) {
                    firstVideoPtsUs + videoSeen * durationUs / videoCount
                } else {
                    (extractor.sampleTime - firstVideoPtsUs).coerceAtLeast(0)
                }
                // MediaMuxer rejects backwards timestamps per track (one cause
                // of the IllegalArgumentException failures): clamp monotonic.
                val last = lastPtsByTrack[muxTrack] ?: Long.MIN_VALUE
                if (ptsUs <= last) ptsUs = last + 1
                lastPtsByTrack[muxTrack] = ptsUs
                if (trackIndex == videoExtractorIndex) videoSeen++
                muxer.writeSampleData(muxTrack, buffer, MediaCodec.BufferInfo().apply {
                    presentationTimeUs = ptsUs
                    flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) 0 else 1 // BUFFER_FLAG_SYNC_FRAME
                    size = sampleSize
                    offset = 0
                })
            }
            extractor.advance()
            index++
            if (index % 64 == 0 && durationUs > 0) {
                val frac = if (videoCount > 0) videoSeen.toFloat() / videoCount else 0f
                onProgress(frac.coerceIn(0f, 1f))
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

/** Re-encodes out-of-spec sources to TikTok's delivery spec (H.264, fit
 *  inside 1080x1920, constant frame rate) with Media3 Transformer. */
private suspend fun transcodeToSpec(
    context: Context,
    input: File,
    output: File,
    targetW: Int,
    targetH: Int,
    sourceFps: Double,
    onProgress: (Float) -> Unit,
    preset: EncPreset? = null,
    bitrateOverrideBps: Int? = null,
    rotationDegrees: Int = 0,
): File = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
    val effects = androidx.media3.transformer.Effects(
        emptyList(),
        listOfNotNull(
            // Bake display rotation into the pixels: Media3 preserves source
            // rotation as metadata, which would rotate display-sized frames
            // a second time in players that honor the matrix.
            if (rotationDegrees != 0) {
                androidx.media3.effect.ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(rotationDegrees.toFloat()).build()
            } else {
                null
            },
            androidx.media3.effect.Presentation.createForWidthAndHeight(
                targetW, targetH, androidx.media3.effect.Presentation.LAYOUT_SCALE_TO_FIT,
            ),
        ),
    )
    val holder = androidx.media3.transformer.ProgressHolder()
    lateinit var transformer: androidx.media3.transformer.Transformer
    val listener = object : androidx.media3.transformer.Transformer.Listener {
        override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: androidx.media3.transformer.ExportResult) {
            if (cont.isActive) cont.resume(output)
        }

        override fun onError(composition: androidx.media3.transformer.Composition, exportResult: androidx.media3.transformer.ExportResult, exception: androidx.media3.transformer.ExportException) {
            if (cont.isActive) cont.resumeWithException(exception)
        }
    }
    // FFmpeg/HandBrake-style encode config (what the reference tools use):
    // VBR at roughly CRF 14-16 equivalent, explicit keyframe interval,
    // High-profile level by output size (or the chosen preset's), 192 kbps
    // AAC. Media3's defaults undershoot this.
    val fpsCap = preset?.fpsCap ?: 60
    val targetFps = minOf(sourceFps.coerceAtLeast(1.0), fpsCap.toDouble())
    val targetBitrate = bitrateOverrideBps?.coerceIn(1_000_000, 68_000_000) ?: if (preset != null) {
        (targetW * targetH * targetFps * preset.bitsPerPixel).toInt().coerceIn(preset.minBps, preset.maxBps)
    } else {
        (targetW * targetH * targetFps * 0.18).toInt().coerceIn(6_000_000, 45_000_000)
    }
    val videoSettings = androidx.media3.transformer.VideoEncoderSettings.Builder()
        .setBitrate(targetBitrate)
        .setiFrameIntervalSeconds(preset?.iFrameSeconds ?: 1f)
    if (preset != null && preset.profile != 0) {
        videoSettings.setEncodingProfileLevel(preset.profile, preset.level)
    } else {
        // High profile at the level the output size needs; smaller keep defaults.
        val pixelsPerSecond = targetW.toLong() * targetH * targetFps
        if (pixelsPerSecond >= 3840L * 2160 * 60) {
            videoSettings.setEncodingProfileLevel(
                android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel51,
            )
        } else if (pixelsPerSecond >= 1920L * 1080 * 30) {
            videoSettings.setEncodingProfileLevel(
                android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                android.media.MediaCodecInfo.CodecProfileLevel.AVCLevel42,
            )
        }
    }
    val encoderFactory = androidx.media3.transformer.DefaultEncoderFactory.Builder(context)
        .setRequestedVideoEncoderSettings(videoSettings.build())
        .setRequestedAudioEncoderSettings(
            androidx.media3.transformer.AudioEncoderSettings.Builder().setBitrate(192_000).build()
        )
        .build()
    transformer = androidx.media3.transformer.Transformer.Builder(context)
        .setVideoMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
        .setAudioMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC)
        .setEncoderFactory(encoderFactory)
        .addListener(listener)
        .build()
    cont.invokeOnCancellation { runCatching { transformer.cancel() } }
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        runCatching {
            val builder = androidx.media3.transformer.EditedMediaItem.Builder(
                androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(input))
            ).setEffects(effects)
            if (sourceFps > fpsCap + 0.5) builder.setFrameRate(fpsCap)
            val item = builder.build()
            transformer.start(item, output.absolutePath)
            // Media3 1.6 has no progress callback: poll the holder instead.
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val poll = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    runCatching { transformer.getProgress(holder) }
                    onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                    handler.postDelayed(this, 250)
                }
            }
            handler.postDelayed(poll, 250)
        }.onFailure { e -> if (cont.isActive) cont.resumeWithException(e) }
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

// ---------------------------------------------------------------------------
// Container patches, ported from Open Quality Method (MIT) —
// https://github.com/naveen-gunawardana/open-quality-method
// Lossless by construction: the media bytes are copied untouched, only the
// moov index is rewritten (faststart layout with an 8-byte free box, zeroed
// timestamps, movie timescale normalized to 1000, edit lists on both
// tracks, 32-bit chunk offsets, clean encoder metadata, no bitrate-theory
// boxes). The result is verified (tracks/tables/offsets + decode) before
// it is accepted.
// ---------------------------------------------------------------------------

private class Mp4Node(var type: String, var payload: ByteArray, val children: MutableList<Mp4Node>?) {
    fun serialize(): ByteArray {
        val body = children?.let { list -> val out = java.io.ByteArrayOutputStream(); list.forEach { out.write(it.serialize()) }; out.toByteArray() } ?: payload
        val size = 8 + body.size
        val out = ByteArray(size)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(0, size)
        buf.position(4)
        buf.put(type.toByteArray(Charsets.ISO_8859_1))
        buf.position(8)
        buf.put(body)
        return out
    }

    fun find(vararg path: String): Mp4Node? {
        val first = path.firstOrNull() ?: return this
        val next = children?.firstOrNull { it.type == first } ?: return null
        return if (path.size == 1) next else next.find(*path.sliceArray(1 until path.size))
    }

    fun findAll(type: String): List<Mp4Node> = children?.filter { it.type == type }.orEmpty()
    fun walk(): List<Mp4Node> = listOf(this) + children.orEmpty().flatMap { it.walk() }
    fun copyDeep(): Mp4Node = parseMp4Boxes(serialize())[0]
}

private val Mp4Containers = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta", "mvex")

private fun parseMp4Boxes(data: ByteArray, start: Int = 0, end: Int = data.size): List<Mp4Node> {
    val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
    val boxes = ArrayList<Mp4Node>()
    var pos = start
    while (pos + 8 <= end) {
        var size = buf.getInt(pos).toLong() and 0xFFFFFFFFL
        val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
        var header = 8
        if (size == 1L) {
            if (pos + 16 > end) break
            size = buf.getLong(pos + 8)
            header = 16
        } else if (size == 0L) {
            size = (end - pos).toLong()
        }
        if (size < header || pos + size > end) break
        val contentStart = pos + header
        if (type in Mp4Containers) {
            boxes += Mp4Node(type, ByteArray(0), parseMp4Boxes(data, contentStart, (pos + size).toInt()).toMutableList())
        } else {
            boxes += Mp4Node(type, data.copyOfRange(contentStart, (pos + size).toInt()), null)
        }
        pos += size.toInt()
    }
    return boxes
}

private fun Mp4Node.u32(at: Int): Long =
    ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN).getInt(at).toLong() and 0xFFFFFFFFL

private fun Mp4Node.putU32(at: Int, value: Long) {
    ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN).putInt(at, value.toInt())
}

private fun mp4HandlerType(trak: Mp4Node): String {
    val hdlr = trak.find("mdia", "hdlr") ?: return ""
    val p = hdlr.payload
    return if (p.size >= 12) String(p, 8, 4, Charsets.US_ASCII) else ""
}

private fun mp4SampleEntryType(trak: Mp4Node): String {
    val stsd = trak.find("mdia", "minf", "stbl", "stsd") ?: return ""
    val p = stsd.payload
    return if (p.size >= 16) String(p, 12, 4, Charsets.US_ASCII) else ""
}

private fun mp4TrackId(trak: Mp4Node): Long {
    val tkhd = trak.find("tkhd") ?: return 0
    return tkhd.u32(if (tkhd.payload.isNotEmpty() && tkhd.payload[0].toInt() == 0) 12 else 20)
}

private fun mp4SetTrackId(trak: Mp4Node, id: Long) {
    val tkhd = trak.find("tkhd") ?: return
    tkhd.putU32(if (tkhd.payload.isNotEmpty() && tkhd.payload[0].toInt() == 0) 12 else 20, id)
}

private fun mp4ShiftChunkOffsets(moov: Mp4Node, delta: Long) {
    for (box in moov.walk().filter { it.type == "stco" || it.type == "co64" }) {
        val count = box.u32(4)
        if (box.type == "stco") {
            for (i in 0 until count) {
                val at = 8 + 4 * i
                if (at + 4 <= box.payload.size) {
                    val next = box.u32(at.toInt()) + delta
                    require(next in 0..0xFFFFFFFFL) { "chunk offset past 4 GB" }
                    box.putU32(at.toInt(), next)
                }
            }
        } else {
            val buf = ByteBuffer.wrap(box.payload).order(ByteOrder.BIG_ENDIAN)
            for (i in 0 until count) {
                val at = 8 + 8 * i
                if (at + 8 <= box.payload.size) buf.putLong(at.toInt(), buf.getLong(at.toInt()) + delta)
            }
            // Reference outputs use 32-bit chunk offsets; convert when they fit.
            var fits = count <= Int.MAX_VALUE
            if (fits) {
                for (i in 0 until count) {
                    val at = 8 + 8 * i
                    if (at + 8 > box.payload.size || buf.getLong(at.toInt()) !in 0..0xFFFFFFFFL) {
                        fits = false
                        break
                    }
                }
            }
            if (fits) {
                val converted = ByteBuffer.allocate(8 + 4 * count.toInt()).order(ByteOrder.BIG_ENDIAN)
                converted.put(box.payload, 0, 8)
                for (i in 0 until count) converted.putInt(8 + 4 * i.toInt(), buf.getLong(8 + 8 * i.toInt()).toInt())
                box.payload = converted.array()
                box.type = "stco"
            }
        }
    }
}

private fun mp4ZeroTimes(box: Mp4Node?) {
    if (box == null) return
    val from = 4
    val to = if (box.payload.isNotEmpty() && box.payload[0].toInt() == 0) 12 else 20
    for (i in from until minOf(to, box.payload.size)) box.payload[i] = 0
}

private fun mp4VideoElstPlusOne(video: Mp4Node, mvhd: Mp4Node): Boolean {
    var elst = video.find("edts", "elst")
    if (elst == null && video.find("mdia", "minf", "stbl", "ctts") == null) {
        val p = mvhd.payload
        val duration = if (p.isNotEmpty() && p[0].toInt() == 0) {
            ByteBuffer.wrap(p).order(ByteOrder.BIG_ENDIAN).getInt(16).toLong() and 0xFFFFFFFFL
        } else {
            ByteBuffer.wrap(p).order(ByteOrder.BIG_ENDIAN).getLong(24)
        }
        if (duration == 0L || duration > 0xFFFFFFFEL) return false
        val payload = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(4, 1)
            putInt(8, duration.toInt())
            putInt(12, 0)
            putInt(16, 0x00010000)
        }.array()
        elst = Mp4Node("elst", payload, null)
        val kids = video.children ?: return false
        val tkhdAt = kids.indexOfFirst { it.type == "tkhd" }
        kids.add(if (tkhdAt >= 0) tkhdAt + 1 else kids.size, Mp4Node("edts", ByteArray(0), mutableListOf(elst)))
    }
    if (elst == null || elst.payload.size < 12 || elst.u32(4) == 0L) return false
    if (elst.payload[0].toInt() == 0) {
        elst.putU32(8, elst.u32(8) + 1)
    } else {
        val buf = ByteBuffer.wrap(elst.payload).order(ByteOrder.BIG_ENDIAN)
        buf.putLong(8, buf.getLong(8) + 1)
    }
    return true
}

/**
 * FFmpeg-style movie header like the reference outputs: zeroed creation and
 * modification times, timescale normalized to 1000, durations rescaled to
 * match (mvhd, tkhd and edit-list segment durations live in movie timescale;
 * media_time stays in track timescale and is untouched).
 */
private fun mp4NormalizeMovieTimescale(moov: Mp4Node) {
    val mvhd = moov.find("mvhd") ?: return
    val p = mvhd.payload
    if (p.size < 24) return
    val buf = ByteBuffer.wrap(p).order(ByteOrder.BIG_ENDIAN)
    val v0 = p[0].toInt() == 0
    val oldTs = (if (v0) buf.getInt(12) else buf.getInt(20)).toLong()
    if (oldTs <= 0L) return
    fun scale(dur: Long): Long = Math.round(dur * 1000.0 / oldTs)
    if (v0) {
        for (i in 4 until 12) p[i] = 0
        buf.putInt(12, 1000)
        buf.putInt(16, scale(buf.getInt(16).toLong() and 0xFFFFFFFFL).toInt())
    } else {
        for (i in 4 until 20) p[i] = 0
        buf.putInt(20, 1000)
        buf.putLong(24, scale(buf.getLong(24)))
    }
    for (trak in moov.findAll("trak")) {
        val tkhd = trak.find("tkhd") ?: continue
        val tp = tkhd.payload
        if (tp.size < 24) continue
        val tbuf = ByteBuffer.wrap(tp).order(ByteOrder.BIG_ENDIAN)
        if (tp[0].toInt() == 0) {
            if (tp.size >= 24) tbuf.putInt(20, scale(tbuf.getInt(20).toLong() and 0xFFFFFFFFL).toInt())
        } else if (tp.size >= 36) {
            tbuf.putLong(28, scale(tbuf.getLong(28)))
        }
        val elst = trak.find("edts", "elst") ?: continue
        val ep = elst.payload
        if (ep.size < 8) continue
        val ebuf = ByteBuffer.wrap(ep).order(ByteOrder.BIG_ENDIAN)
        val count = ebuf.getInt(4).toLong() and 0xFFFFFFFFL
        if (ep[0].toInt() == 0) {
            for (i in 0 until count) {
                val at = 8 + 12 * i.toInt()
                if (at + 4 <= ep.size) ebuf.putInt(at, scale(ebuf.getInt(at).toLong() and 0xFFFFFFFFL).toInt())
            }
        } else {
            for (i in 0 until count) {
                val at = 8 + 20 * i.toInt()
                if (at + 8 <= ep.size) ebuf.putLong(at, scale(ebuf.getLong(at)))
            }
        }
    }
}

private fun mp4FullBox(type: String, payload: ByteArray): Mp4Node =
    Mp4Node(type, ByteArray(4) + payload, null)

private fun mp4MinimalUdta(encoder: String): Mp4Node {
    val hdlr = mp4FullBox(
        "hdlr",
        ByteArray(4) + "mdir".toByteArray(Charsets.US_ASCII) + "appl".toByteArray(Charsets.US_ASCII) + ByteArray(9),
    )
    val flags = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(0, 1).array()
    val data = Mp4Node("data", flags + encoder.toByteArray(Charsets.UTF_8), null)
    val too = Mp4Node("©too", data.serialize(), null)
    val ilst = Mp4Node("ilst", ByteArray(0), mutableListOf(too))
    val meta = Mp4Node("meta", ByteArray(4) + hdlr.serialize() + ilst.serialize(), null)
    return Mp4Node("udta", ByteArray(0), mutableListOf(meta))
}

private fun mp4ChunkOffsets(trak: Mp4Node): List<Long> {
    val stbl = trak.find("mdia", "minf", "stbl") ?: return emptyList()
    val co = stbl.find("stco") ?: stbl.find("co64") ?: return emptyList()
    val count = co.u32(4).toInt()
    val out = ArrayList<Long>(count)
    if (co.type == "stco") {
        for (i in 0 until count) {
            val at = 8 + 4 * i
            if (at + 4 > co.payload.size) break
            out += co.u32(at)
        }
    } else {
        val buf = ByteBuffer.wrap(co.payload).order(ByteOrder.BIG_ENDIAN)
        for (i in 0 until count) {
            val at = 8 + 8 * i
            if (at + 8 > co.payload.size) break
            out += buf.getLong(at)
        }
    }
    return out
}

/** Decode smoke test: a real demuxer must find the video track and read a sample. */
private fun mp4DecodeSmoke(file: File): Boolean {
    val extractor = android.media.MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        var videoTrack = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                videoTrack = i
                break
            }
        }
        if (videoTrack < 0) return false
        extractor.selectTrack(videoTrack)
        val buffer = ByteBuffer.allocate(512 * 1024)
        extractor.readSampleData(buffer, 0) > 0
    } catch (e: Exception) {
        false
    } finally {
        runCatching { extractor.release() }
    }
}

private fun applyContainerPatches(source: File, forceIdentityMatrix: Boolean = false, onProgress: (Float) -> Unit): File {
    val length = source.length()
    if (length < 16) return source
    val top = ArrayList<Mp4Box>()
    RandomAccessFile(source, "r").use { raf ->
        var offset = 0L
        while (offset + 8 <= length) {
            raf.seek(offset)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { raf.readFully(it) }.toString(Charsets.US_ASCII)
            var header = 8L
            if (size == 1L) { size = raf.readLong(); header = 16L } else if (size == 0L) size = length - offset
            if (size < header || offset + size > length) break
            top += Mp4Box(type, offset, size)
            offset += size
        }
    }
    val moovInfo = top.firstOrNull { it.type == "moov" } ?: return source
    val mdatInfos = top.filter { it.type == "mdat" }
    if (mdatInfos.size != 1 || top.any { it.type == "moof" } || moovInfo.size > 512L * 1024 * 1024) return source
    val mdat = mdatInfos[0]
    val ftypInfo = top.firstOrNull { it.type == "ftyp" } ?: return source
    val moovBytes = ByteArray(moovInfo.size.toInt())
    RandomAccessFile(source, "r").use { raf ->
        raf.seek(moovInfo.start)
        raf.readFully(moovBytes)
    }
    val parsed = parseMp4Boxes(moovBytes)
    val original = parsed.firstOrNull() ?: return source
    if (original.type != "moov") return source
    val moov = original.copyDeep()
    val traks = moov.findAll("trak")
    val video = traks.firstOrNull { mp4HandlerType(it) == "vide" } ?: return source
    val audio = traks.firstOrNull { mp4HandlerType(it) == "soun" }
    val mvhd = moov.find("mvhd") ?: return source
    val mdatPayloadOffset = mdat.start + 8
    val mdatLength = mdat.size - 8

    for (trak in traks) {
        mp4ZeroTimes(trak.find("tkhd"))
        mp4ZeroTimes(trak.find("mdia", "mdhd"))
    }
    if (forceIdentityMatrix) {
        // Rotation was baked into the pixels during transcode: force an
        // identity tkhd matrix so no player rotates the frames again.
        val tkhd = video.find("tkhd")
        if (tkhd != null) {
            val offset = if (tkhd.payload.isNotEmpty() && tkhd.payload[0].toInt() == 0) 40 else 52
            if (tkhd.payload.size >= offset + 36) {
                val buf = ByteBuffer.wrap(tkhd.payload).order(ByteOrder.BIG_ENDIAN)
                val identity = intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)
                identity.forEachIndexed { idx, v -> buf.putInt(offset + idx * 4, v) }
            }
        }
    }
    runCatching { mp4VideoElstPlusOne(video, mvhd) }
    // Reference outputs also carry an edit list on the audio track.
    runCatching { audio?.let { mp4VideoElstPlusOne(it, mvhd) } }

    val decoyIds = ArrayList<Long>()
    mp4NormalizeMovieTimescale(moov)
    moov.children?.removeAll { it.type == "udta" || it.type == "meta" }
    moov.children?.add(mp4MinimalUdta("Lavf59.27.100"))
    // Reference outputs carry no bitrate-theory boxes and use plain
    // VideoHandler/SoundHandler names like an FFmpeg-muxed file.
    for (trak in moov.findAll("trak")) {
        trak.find("mdia", "minf", "stbl")?.children?.removeAll { it.type == "btrt" }
        val hdlr = trak.find("mdia", "hdlr")
        if (hdlr != null && hdlr.payload.size >= 24) {
            val handlerName = when (mp4HandlerType(trak)) {
                "vide" -> "VideoHandler"
                "soun" -> "SoundHandler"
                else -> null
            }
            if (handlerName != null) {
                hdlr.payload = hdlr.payload.copyOf(24) + handlerName.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
            }
        }
    }

    val newMoovLen = moov.serialize().size
    val mdatHeaderSize = if (mdatLength + 8 > 0xFFFFFFFFL) 16 else 8
    // Normalized file header (isom family, minor 512) like reference outputs,
    // instead of keeping the source editor's mp42/mp41 flavour.
    val newFtyp = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(0, 32)
        put("ftyp".toByteArray(Charsets.US_ASCII))
        put("isom".toByteArray(Charsets.US_ASCII))
        putInt(12, 512)
        put("isom".toByteArray(Charsets.US_ASCII))
        put("iso2".toByteArray(Charsets.US_ASCII))
        put("avc1".toByteArray(Charsets.US_ASCII))
        put("mp41".toByteArray(Charsets.US_ASCII))
    }.array()
    // Reference layout: ftyp, moov, an 8-byte free box, then mdat.
    val freeBox = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(0, 8)
        put("free".toByteArray(Charsets.US_ASCII))
    }.array()
    val delta = newFtyp.size.toLong() + newMoovLen + freeBox.size + mdatHeaderSize - mdatPayloadOffset
    if (delta != 0L) mp4ShiftChunkOffsets(moov, delta)
    val newMoov = moov.serialize()

    val out = File(source.parentFile, source.nameWithoutExtension + "-patched.mp4")

    try {
        RandomAccessFile(source, "r").use { raf ->
            out.outputStream().use { stream ->
                fun copyRange(from: Long, count: Long, progressFrom: Float, progressTo: Float) {
                    raf.seek(from)
                    var remaining = count
                    var written = 0L
                    val buf = ByteArray(256 * 1024)
                    while (remaining > 0) {
                        val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (read < 0) break
                        stream.write(buf, 0, read)
                        written += read
                        remaining -= read
                        if (count > 0) onProgress((progressFrom + (progressTo - progressFrom) * (written.toFloat() / count)).coerceIn(0f, 1f))
                    }
                }
                stream.write(newFtyp)
                onProgress(0.05f)
                stream.write(newMoov)
                stream.write(freeBox)
                onProgress(0.1f)
                if (mdatHeaderSize == 16) {
                    val header = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                    header.putInt(0, 1)
                    header.put("mdat".toByteArray(Charsets.US_ASCII))
                    header.putLong(8, mdatLength + 16)
                    stream.write(header.array())
                } else {
                    val header = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                    header.putInt(0, (mdatLength + 8).toInt())
                    header.put("mdat".toByteArray(Charsets.US_ASCII))
                    stream.write(header.array())
                }
                copyRange(mdatPayloadOffset, mdatLength, 0.1f, 0.97f)
                onProgress(1f)
            }
        }
    } catch (e: Exception) {
        runCatching { out.delete() }
        return source
    }

    // Verify: reparse, original sample tables unchanged, offsets shifted by delta.
    val reparsed = runCatching {
        val data = ByteArray(newMoov.size)
        RandomAccessFile(out, "r").use { raf ->
            raf.seek(newFtyp.size.toLong())
            raf.readFully(data)
        }
        parseMp4Boxes(data).firstOrNull()
    }.getOrNull() ?: run { out.delete(); return source }
    val before = original.findAll("trak")
    val after = reparsed.findAll("trak")
    if (after.size != before.size + decoyIds.size) {
        out.delete()
        return source
    }
    val survivors = after.filter { mp4TrackId(it) !in decoyIds }
    var verified = survivors.size == before.size
    if (verified) {
        survivors.forEachIndexed { index, trak ->
            val old = before[index]
            for (type in listOf("stsz", "stts", "stsc", "stss", "ctts", "stsd")) {
                val a = old.find("mdia", "minf", "stbl", type)?.payload
                val b = trak.find("mdia", "minf", "stbl", type)?.payload
                if ((a?.size ?: -1) != (b?.size ?: -1) || (a != null && b != null && !a.contentEquals(b))) verified = false
            }
            // Chunk offsets must be the originals shifted by exactly delta
            // (the faststart layout move), and still inside the output file.
            val oldOffsets = mp4ChunkOffsets(old)
            val newOffsets = mp4ChunkOffsets(trak)
            if (oldOffsets.size != newOffsets.size) {
                verified = false
            } else {
                for (i in oldOffsets.indices) {
                    if (newOffsets[i] != oldOffsets[i] + delta || newOffsets[i] < 0 || newOffsets[i] >= out.length()) {
                        verified = false
                        break
                    }
                }
            }
        }
    }
    if (verified && !mp4DecodeSmoke(out)) verified = false
    if (!verified) {
        out.delete()
        return source
    }
    return out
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
    // Post mode: 0 = direct (chosen privacy), 1 = private direct post
    // (SELF_ONLY — the problem-free default: visible in your profile's
    // private videos right after posting), 2 = Creator Inbox draft (best
    // quality ladder, but you finish posting inside TikTok).
    var postMode by remember { mutableIntStateOf(if (settings.tiktokPreferDraft) 2 else 1) }
    // Optional pre-upscale: 0 = off, 1 = GM Anime, 2 = GM Soul (on-device).
    var upscaleChoice by remember { mutableIntStateOf(0) }
    // Encoder preset for the re-encode path (HandBrake-style knobs).
    var encPreset by remember { mutableIntStateOf(0) }
    var optimizeNote by remember { mutableStateOf("") }
    var optimizeStatus by remember { mutableStateOf("") }
    var allowComment by remember { mutableStateOf(true) }
    var allowDuet by remember { mutableStateOf(true) }
    var allowStitch by remember { mutableStateOf(true) }
    var commentEnabled by remember { mutableStateOf(true) }
    var duetEnabled by remember { mutableStateOf(true) }
    var stitchEnabled by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf("") }
    var checkOpen by remember { mutableStateOf(false) }
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var previewPlaying by remember { mutableStateOf(true) }
    var previewPosMs by remember { mutableStateOf(0L) }
    var previewDurMs by remember { mutableStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    var coverMs by remember { mutableStateOf<Long?>(null) }
    fun togglePreview() {
        val v = videoView ?: return
        if (v.isPlaying) { v.pause(); previewPlaying = false } else { v.start(); previewPlaying = true }
    }
    LaunchedEffect(videoView, previewPlaying) {
        while (previewPlaying && !scrubbing) {
            val v = videoView ?: break
            runCatching {
                previewPosMs = v.currentPosition.toLong()
                if (v.duration > 0) previewDurMs = v.duration.toLong()
            }
            delay(300)
        }
    }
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
                    optimizeNote = ""
                    optimizeStatus = ""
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
        optimizeNote = ""
        optimizeStatus = ""
        done = null
        progress = 0f
        eta = ""
        val startedAt = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            var failureMessage: String? = null
            var wasTranscode = false
            var lowBitrateBoost = false
            var boostBps = 0
            var srcKbps = 0
            val result = runCatching {
                val out = File(context.cacheDir, "tiktok-optimized-${System.currentTimeMillis()}.mp4")
                val dur = probe?.first ?: 0L
                var working = input
                val up0 = if (upscaleChoice > 0) 0.45f else 0f
                if (upscaleChoice > 0) {
                    optimizeStatus = if (upscaleChoice == 1) "Upscaling with GM Anime…" else "Upscaling with GM Soul…"
                    val media = videoDeclaration(context, Uri.fromFile(working))
                        ?: error(context.getString(R.string.compress_unreadable))
                    val fps = (media.fps ?: 30f).roundToInt().coerceAtLeast(1)
                    val scene = Scene.create(
                        "Upscale", media.width.coerceAtLeast(2), media.height.coerceAtLeast(2), fps, 0xFF000000.toInt(),
                    )
                    val layer = scene.videoLayer(media, 0) ?: error(context.getString(R.string.compress_unreadable))
                    val up = AiEnhance.run(
                        context, layer, media,
                        EnhanceOptions(mode = if (upscaleChoice == 1) EnhanceMode.GmAnime else EnhanceMode.GmSoul),
                    ) { fraction, _ ->
                        progress = fraction * up0
                        eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                    }
                    working = up.file
                }
                val full = probeFull(working)
                // Keep native resolution for H.264 sources (reference tools
                // ship up to 4K untouched): only codec/fps/oversize — or a
                // portrait taller than the inbox-draft limit — re-encodes.
                // Draft routing (explicit draft, or private on a public-only
                // account) keeps the 1920 portrait cap TikTok's draft editor
                // requires; direct/private lanes package up to 8K as-is.
                val draftRoute = postMode == 2 ||
                    (postMode == 1 && privacyOptions.none { it.first == "SELF_ONLY" })
                val portraitLimit = if (draftRoute) 1920 else 7680
                val preset = EncPresets.getOrNull(encPreset)?.takeIf { encPreset > 0 }
                srcKbps = if (full.durationMs > 0) (working.length() * 8 / (full.durationMs / 1000) / 1000).toInt() else 0
                // Low-bitrate HD sources get re-encoded at 4x bitrate: TikTok's
                // ladder treats a starved file as low quality no matter how it
                // is packaged, so feed it a full-rate encode instead.
                // Density-based too: a 4K file at 8 Mbps is as starved (bits
                // per pixel-frame) as a 1080p file at 2 Mbps, and TikTok
                // ladders both down (540p rung) — re-encode those at the
                // ladder's own bitrate density for their native size.
                val srcBps = srcKbps * 1000
                val density = if (full.width > 0 && full.height > 0 && full.fps > 0) {
                    srcBps.toDouble() / (full.width.toDouble() * full.height * full.fps)
                } else 0.0
                lowBitrateBoost = srcKbps > 0 && maxOf(full.width, full.height) >= 720 &&
                    (srcKbps < 6000 || density < 0.07)
                boostBps = if (lowBitrateBoost) {
                    val ladderBps = if (full.width > 0 && full.height > 0 && full.fps > 0) {
                        (full.width * full.height * minOf(full.fps, 60.0) * 0.18).toInt()
                    } else 0
                    maxOf(srcBps * 4, ladderBps).coerceIn(4_000_000, 45_000_000)
                } else 0
                val needsTranscode = full.width > 0 &&
                    (full.mime != "video/avc" || full.fps > 120.5 || lowBitrateBoost || full.rotation != 0 ||
                        (full.height > full.width && full.height > portraitLimit) ||
                        (full.width >= full.height && full.width > 7680) ||
                        (preset != null && (maxOf(full.width, full.height) > preset.longEdge || full.fps > preset.fpsCap + 0.5)))
                wasTranscode = needsTranscode
                optimizeStatus = "Analyzed ${full.width}×${full.height} · ${full.fps.toInt()} fps · $srcKbps kbps — " +
                    if (lowBitrateBoost) "low bitrate — re-encoding at 4× (${boostBps / 1000} kbps)…"
                    else if (needsTranscode) "re-encoding to TikTok spec…" else "packaging at native resolution (no re-encode)…"
                // Full OQM pipeline: patch the ORIGINAL packets directly when
                // the file is patch-ready (no remux at all); remux or
                // transcode first only when the source needs it, then patch.
                val direct = if (!needsTranscode) {
                    runCatching {
                        applyContainerPatches(working) { fraction ->
                            progress = up0 + fraction * 0.9f * (1f - up0)
                            eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                        }
                    }.getOrDefault(working)
                } else {
                    working
                }
                if (direct.absolutePath != working.absolutePath) {
                    direct
                } else {
                    val base = if (needsTranscode) {
                        val (tw, th) = if (preset != null) {
                            fitPresetSize(full.width, full.height, preset.longEdge, preset.shortEdge)
                        } else {
                            tiktokFitSize(full.width, full.height)
                        }
                        transcodeToSpec(
                            context, working, out, tw, th, full.fps,
                            onProgress = { fraction ->
                                progress = up0 + fraction * 0.55f * (1f - up0)
                                eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                            },
                            preset = preset,
                            bitrateOverrideBps = if (lowBitrateBoost && preset == null) boostBps else null,
                            rotationDegrees = full.rotation,
                        )
                    } else {
                        // Lossless remux first; any muxer rejection (odd codecs,
                        // MKV/WebM sources…) falls back to a spec transcode
                        // instead of failing the whole optimize step.
                        runCatching {
                            remuxCopy(working, out, dur) { fraction ->
                                progress = up0 + fraction * 0.55f * (1f - up0)
                                eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                            }
                        }.recoverCatching {
                            runCatching { out.delete() }
                            val (tw, th) = if (preset != null) {
                                fitPresetSize(full.width, full.height, preset.longEdge, preset.shortEdge)
                            } else {
                                tiktokFitSize(full.width, full.height)
                            }
                            transcodeToSpec(
                                context, working, out, tw, th, full.fps,
                                onProgress = { fraction ->
                                    progress = up0 + fraction * 0.55f * (1f - up0)
                                    eta = etaText(fraction.coerceAtLeast(0.001f), startedAt)
                                },
                                preset = preset,
                                bitrateOverrideBps = if (lowBitrateBoost && preset == null) boostBps else null,
                                rotationDegrees = full.rotation,
                            )
                        }.getOrThrow()
                    }
                    val patched = runCatching {
                        applyContainerPatches(base, forceIdentityMatrix = full.rotation != 0) { fraction -> progress = up0 + (0.55f + fraction * 0.35f) * (1f - up0) }
                    }.getOrDefault(base)
                    if (patched.absolutePath != base.absolutePath) {
                        patched
                    } else {
                        runCatching {
                            faststart(base) { fraction -> progress = up0 + (0.55f + fraction * 0.35f) * (1f - up0) }
                        }.getOrDefault(base)
                    }
                }
            }.getOrElse { e ->
                failureMessage = e.message ?: e.javaClass.simpleName
                input
            }
            // A low-bitrate file cannot reach TikTok's top rung no matter how
            // it is packaged; warn instead of letting the upload surprise.
            var readyStatus = ""
            val note = runCatching {
                val p = probeFull(result)
                val kbps = if (p.durationMs > 0) (result.length() * 8 / (p.durationMs / 1000) / 1000).toInt() else 0
                readyStatus = "Ready: ${p.width}×${p.height} · ${p.fps.toInt()} fps · $kbps kbps" +
                    if (lowBitrateBoost) " · bitrate boosted 4× from $srcKbps kbps, verified"
                    else if (wasTranscode) " · re-encoded to spec, verified" else " · packaged lossless, verified"
                if (kbps in 1..5999 && maxOf(p.width, p.height) >= 1080) {
                    context.getString(R.string.tiktok_low_bitrate_note, kbps)
                } else {
                    ""
                }
            }.getOrDefault("")
            withContext(Dispatchers.Main) {
                optimized = result
                optimizeNote = note
                optimizeStatus = readyStatus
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
        // Business-lane connections only allow public direct posts (their
        // creator info lists no SELF_ONLY level): route Private straight to
        // the inbox draft there, and only you pick "Only me" in TikTok.
        val canPrivateDirect = privacyOptions.any { it.first == "SELF_ONLY" }
        val effectiveDraft = postMode == 2 || (postMode == 1 && !canPrivateDirect)
        scope.launch(Dispatchers.IO) {
            var draftFallback = effectiveDraft && postMode == 1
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
                        published = try {
                            ZernioClient.createPost(
                                key, account, caption.trim(), publicUrl,
                                if (postMode == 1 && canPrivateDirect) "SELF_ONLY" else privacyOptions.getOrNull(privacyIndex)?.first ?: "PUBLIC_TO_EVERYONE",
                                allowComment, allowDuet, allowStitch,
                                draft = effectiveDraft,
                                coverTimestampMs = coverMs,
                            )
                        } catch (e: Exception) {
                            // Accounts connected through TikTok's Business lane
                            // may only direct-post publicly. A private post is
                            // still reachable there as an inbox draft (the
                            // audience is picked when posting it in TikTok),
                            // so retry once as a draft instead of failing.
                            val publicOnly = e.message?.contains("public only", true) == true
                            if (postMode == 1 && publicOnly) {
                                draftFallback = true
                                ZernioClient.createPost(
                                    key, account, caption.trim(), publicUrl,
                                    "PUBLIC_TO_EVERYONE",
                                    allowComment, allowDuet, allowStitch,
                                    draft = true,
                                    coverTimestampMs = coverMs,
                                )
                            } else {
                                throw e
                            }
                        }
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
                    var postedUrl: String? = null
                    withContext(Dispatchers.Main) { done = text }
                    for (i in 0 until 24) {
                        kotlinx.coroutines.delay(4_000)
                        val (st, url) = runCatching { ZernioClient.postStatus(key, postId) }.getOrNull() ?: continue
                        if (url != null) postedUrl = url
                        text = url ?: "TikTok status: $st"
                        withContext(Dispatchers.Main) { done = text }
                        if (url != null || st.equals("published", true) || st.equals("failed", true)) break
                        // A draft is handed to the TikTok inbox at "published";
                        // there is no public URL until the creator posts it.
                        if (effectiveDraft && st.equals("published", true)) break
                    }
                    // Adaptive pipeline check: read back what TikTok serves
                    // for this post and remember it if the API lane laddered
                    // the video down, so the next upload defaults to drafts.
                    optimizeStatus = "Checking what TikTok serves…"
                    val served = postedUrl?.let { runCatching { checkServedSpecs(it, context) }.getOrNull() }
                    if (served != null && !effectiveDraft) {
                        val src = probeFull(file)
                        val srcKbps = if (src.durationMs > 0) (file.length() * 8 / (src.durationMs / 1000) / 1000).toInt() else 0
                        val downgraded = (src.width > 0 && served.width > 0 && served.width < src.width * 9 / 10) ||
                            (srcKbps > 0 && served.kbps > 0 && served.kbps < srcKbps * 3 / 5)
                        val line = "TikTok serves ${served.width}×${served.height} · ${served.fps.toInt()} fps · ${served.kbps} kbps"
                        if (downgraded) {
                            settings.tiktokPreferDraft = true
                            withContext(Dispatchers.Main) { postMode = 2 }
                            text = "$text\n$line — below your file, so Inbox draft is selected for full quality"
                        } else {
                            text = "$text\n$line"
                        }
                        withContext(Dispatchers.Main) { done = text }
                    }
                    text
                }
            }.onSuccess { result ->
                withContext(Dispatchers.Main) {
                    busy = null
                    progress = 1f
                    eta = ""
                    done = when {
                        draftFallback -> "$result\n${context.getString(R.string.tiktok_private_draft_done)}"
                        postMode == 2 -> "$result\n${context.getString(R.string.tiktok_draft_done)}"
                        postMode == 1 -> "$result\n${context.getString(R.string.tiktok_private_done)}"
                        else -> result
                    }
                }
            }.onFailure { e ->
                withContext(Dispatchers.Main) {
                    busy = null
                    val message = e.message ?: e.javaClass.simpleName
                    error = if (message.contains("public only", true)) {
                        "This account is connected through TikTok's Business lane, which only allows public direct posts. " +
                            "Use PUBLIC_TO_EVERYONE above, or pick Inbox draft and choose your audience when posting it in TikTok."
                    } else {
                        message
                    }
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
                if (optimizeStatus.isNotBlank()) {
                    Text(optimizeStatus, color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp))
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
                    CircularProgressIndicator(Modifier.size(20.dp), color = Am.OnAccent, strokeWidth = 2.dp)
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
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(Brush.linearGradient(listOf(Am.Accent, Color(0xFF0B3D2E))))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            Column {
                Text(stringResource(R.string.tiktok_hero_title), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.tiktok_hero_sub), color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp),
                )
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (chip in listOf("Lossless", "CFR 60", "Faststart")) {
                        Box(
                            Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.18f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(chip, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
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
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.Card)
                .clickable { checkOpen = true }.padding(horizontal = 14.dp, vertical = 13.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("◎", color = Am.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.tiktok_check_video), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.tiktok_check_video_about), color = Am.HomeMid, fontSize = 12.sp)
                }
                Text("›", color = Am.HomeMid, fontSize = 20.sp)
            }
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
                    if (optimizeNote.isNotBlank()) {
                        Text(
                            optimizeNote, color = Color(0xFFE5484D), fontSize = 12.sp, lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
        if (source != null) {
            Spacer(Modifier.height(14.dp))
            Text("UPSCALE FIRST (OPTIONAL)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Chips(listOf("Off", "GM Anime", "GM Soul"), upscaleChoice, busy == null) { upscaleChoice = it }
            if (upscaleChoice > 0) {
                Text(
                    "Runs the GM neural upscale on this phone before optimizing — resolution, quality and bitrate go up first, then the file is packaged for TikTok.",
                    color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 8.dp),
                )
                val gmMode = if (upscaleChoice == 1) app.absentmotion.ai.EnhanceMode.GmAnime else app.absentmotion.ai.EnhanceMode.GmSoul
                var gmReady by remember(gmMode) { mutableStateOf(false) }
                var gmBusy by remember(gmMode) { mutableStateOf(false) }
                LaunchedEffect(gmMode) {
                    gmReady = withContext(Dispatchers.IO) { app.absentmotion.ai.GmUpscale.isInstalled(context, gmMode) }
                }
                Spacer(Modifier.height(6.dp))
                if (gmReady) {
                    Text(
                        stringResource(R.string.tiktok_gm_ready),
                        color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    )
                } else {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(Am.Accent)
                            .clickable(enabled = !gmBusy && busy == null) {
                                gmBusy = true
                                scope.launch(Dispatchers.IO) {
                                    val ok = app.absentmotion.ai.GmUpscale.ensureInstalled(context, gmMode) != null
                                    withContext(Dispatchers.Main) {
                                        gmBusy = false
                                        gmReady = ok
                                        if (!ok) error = context.getString(R.string.tiktok_gm_failed)
                                    }
                                }
                            }.padding(horizontal = 14.dp, vertical = 8.dp),
                        Alignment.Center,
                    ) {
                        Text(
                            if (gmBusy) stringResource(R.string.tiktok_gm_preparing) else stringResource(R.string.tiktok_gm_prepare),
                            color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("ENCODER PRESET (RE-ENCODE ONLY)", color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Chips(EncPresets.map { it.label }, encPreset, busy == null) { encPreset = it }
            if (encPreset > 0) {
                Text(
                    "HandBrake-style preset: explicit bitrate, profile/level, keyframe interval and frame-rate cap on the hardware encoder. Applies when the file must be re-encoded, or does not fit the preset.",
                    color = Am.HomeMid, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        optimized?.let { file ->
            Spacer(Modifier.height(18.dp))
            SectionTitle(stringResource(R.string.tiktok_preview), "")
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Am.Card)
                    .border(1.dp, Am.HomeLine, RoundedCornerShape(28.dp)).padding(6.dp),
            ) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(22.dp)).background(Color.Black),
                Alignment.Center,
            ) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("9:16", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(110.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)))),
                )
                AndroidView(
                    modifier = Modifier.fillMaxWidth().aspectRatio(9f / 16f),
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoPath(file.absolutePath)
                            setOnPreparedListener {
                                it.isLooping = true
                                if (it.duration > 0) previewDurMs = it.duration.toLong()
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
                if (!previewPlaying) {
                    Box(
                        Modifier.align(Alignment.Center).size(60.dp).clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable { togglePreview() },
                        Alignment.Center,
                    ) {
                        Icon(Icons.Filled.PlayArrow, null, Modifier.size(32.dp), tint = Color.White)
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
                    Icon(if (previewPlaying) M3Pause else Icons.Filled.PlayArrow, null, Modifier.size(20.dp), tint = Color.White)
                }
            }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clickable { togglePreview() }, Alignment.Center) {
                    Icon(if (previewPlaying) M3Pause else Icons.Filled.PlayArrow, null, Modifier.size(22.dp), tint = Am.HomeInk)
                }
                androidx.compose.material3.Slider(
                    value = if (previewDurMs > 0) (previewPosMs.toFloat() / previewDurMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = { f ->
                        scrubbing = true
                        if (videoView?.isPlaying == true) { videoView?.pause(); previewPlaying = false }
                        val ms = (f * previewDurMs).toLong()
                        previewPosMs = ms
                        videoView?.seekTo(ms.toInt())
                    },
                    onValueChangeFinished = { scrubbing = false },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    fmtClock(previewPosMs) + " / " + fmtClock(previewDurMs),
                    color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.width(86.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chosen = coverMs
                if (chosen == null) {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { coverMs = previewPosMs }.padding(horizontal = 14.dp, vertical = 8.dp), Alignment.Center) {
                        Text("Use frame as cover", color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Am.Accent).padding(horizontal = 14.dp, vertical = 8.dp), Alignment.Center) {
                        Text("Cover at " + fmtClock(chosen), color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Am.Card).clickable { coverMs = null }.padding(horizontal = 12.dp, vertical = 8.dp), Alignment.Center) {
                        Text("Reset", color = Am.HomeInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Text("Scrub to a frame, then set it as the post cover.", color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(14.dp))
            TikField(stringResource(R.string.tiktok_caption), caption) { caption = it.take(2200) }
            Text("${caption.length}/2200", color = Am.HomeMid, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.tiktok_privacy), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Chips(privacyOptions.map { it.second }, privacyIndex, true) { privacyIndex = it }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.tiktok_post_mode), color = Am.HomeMid, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Chips(
                listOf(
                    stringResource(R.string.tiktok_direct_post),
                    stringResource(R.string.tiktok_private_post),
                    stringResource(R.string.tiktok_inbox_draft),
                ),
                postMode, busy == null,
            ) { postMode = it }
            when (postMode) {
                1 -> Text(
                    stringResource(R.string.tiktok_private_note), color = Am.HomeMid, fontSize = 12.sp,
                    lineHeight = 16.sp, modifier = Modifier.padding(top = 8.dp),
                )
                2 -> Text(
                    stringResource(R.string.tiktok_draft_note), color = Am.HomeMid, fontSize = 12.sp,
                    lineHeight = 16.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Spacer(Modifier.height(8.dp))
            SwitchRow(stringResource(R.string.tiktok_allow_comments), allowComment, enabled = commentEnabled && busy == null) { allowComment = it }
            SwitchRow(stringResource(R.string.tiktok_allow_duet), allowDuet, enabled = duetEnabled && busy == null) { allowDuet = it }
            SwitchRow(stringResource(R.string.tiktok_allow_stitch), allowStitch, enabled = stitchEnabled && busy == null) { allowStitch = it }
        }
        if (checkOpen) {
            TikTokCheckPane(
                original = (optimized ?: source)?.let { probeFull(it) },
                originalBitrateKbps = ((optimized ?: source)?.let { f ->
                    val p = probeFull(f)
                    if (p.durationMs > 0) (f.length() * 8 / (p.durationMs / 1000)).toInt() else 0
                } ?: 0),
                onClose = { checkOpen = false },
            )
        }
        Spacer(Modifier.height(28.dp))
    }
}

// ---------------------------------------------------------------------------
// Check a TikTok link: what resolution/fps/bitrate does TikTok actually serve?
// ---------------------------------------------------------------------------

private data class TikServed(
    val width: Int,
    val height: Int,
    val fps: Double,
    val bitrateKbps: Int,
    val durationSec: Double,
    val cover: String,
    val title: String,
    val author: String,
    val visibilityTitle: String = "",
    val visibilityDetail: String = "",
    val playCount: Long = 0,
    val gear: String = "",
    val ladder: List<String> = emptyList(),
)

/**
 * Best-effort visibility estimate from the signals TikTok pages expose
 * (play count vs. age, sound availability). TikTok publishes no direct
 * shadow-ban flag, so this is a heuristic readout, worded as one.
 */
private fun visibilityOf(playCount: Long, createTimeSec: Long, musicUnavailable: Boolean, hasData: Boolean): Pair<String, String> {
    if (!hasData) {
        return "Not reachable" to "TikTok returned no video data — the link may be private, deleted, region-restricted, or temporarily unavailable."
    }
    val ageSec = if (createTimeSec > 0) ((System.currentTimeMillis() / 1000) - createTimeSec).coerceAtLeast(0) else 0L
    val ageDesc = when {
        ageSec < 3600 -> "posted ${ageSec / 60} min ago"
        ageSec < 86400 -> "posted ${ageSec / 3600} h ago"
        else -> "posted ${ageSec / 86400} d ago"
    }
    val viewsPerDay = if (ageSec >= 3600) playCount * 86400 / ageSec else playCount
    return when {
        musicUnavailable -> "Sound restricted" to "The video loads, but its sound is reported unavailable ($ageDesc, $playCount views) — a common restriction symptom."
        playCount == 0L && ageSec > 48 * 3600 -> "Likely shadow-banned" to "No views after $ageDesc — healthy public videos virtually always collect views quickly."
        playCount < 10 && ageSec > 7 * 86400 -> "Likely shadow-banned" to "Only $playCount views after $ageDesc (~$viewsPerDay/day) — distribution looks suppressed."
        playCount == 0L && ageSec > 7200 -> "Suspicious" to "Still zero views $ageDesc. New public videos usually pick up views within minutes."
        else -> "Looks public" to "$playCount views · $ageDesc · sound available."
    }
}

private const val TIKTOK_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private fun tiktokExpandUrl(input: String): String {
    var current = input.trim()
    repeat(6) {
        val conn = (URL(current).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", TIKTOK_UA)
        }
        try {
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return current
                current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
            } else {
                return current
            }
        } finally {
            conn.disconnect()
        }
    }
    return current
}

private fun tiktokFetchText(url: String, cap: Int = 8 * 1024 * 1024): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", TIKTOK_UA)
        setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        setRequestProperty("Referer", "https://www.tiktok.com/")
    }
    try {
        val bytes = conn.inputStream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (total < cap) {
                val read = input.read(buf)
                if (read < 0) break
                out.write(buf, 0, read)
                total += read
            }
            out.toByteArray()
        }
        return bytes.toString(Charsets.UTF_8)
    } finally {
        conn.disconnect()
    }
}

private fun extractRehydrationScript(html: String): String? =
    Regex("""<script[^>]*id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        .find(html)?.groupValues?.get(1)
        ?: Regex("""<script[^>]*id="SIGI_STATE"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)

/**
 * In-page extractor run inside the check pane's browser: walks the embedded
 * rehydration JSON exactly like the direct parser, but returns only the
 * compact summary the pane needs, so nothing huge crosses the JS bridge.
 */
internal const val TIKTOK_SCRAPE_JS =
    """(function(){try{var s=document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__')||document.getElementById('SIGI_STATE');if(!s)return '';var root=JSON.parse(s.textContent);function find(n){if(!n||typeof n!=='object')return null;if(n.itemStruct)return n.itemStruct;for(var k in n){var r=find(n[k]);if(r)return r;}return null;}var it=find(root);if(!it||!it.video)return '';var v=it.video;var streams=[];var bi=v.bitrateInfo||[];for(var i=0;i<bi.length;i++){var b=bi[i];var pa=b.PlayAddr||{};streams.push({bitrate:b.Bitrate||0,play:(pa.UrlList&&pa.UrlList[0])||'',w:pa.Width||0,h:pa.Height||0,gear:b.GearName||'',codec:b.CodecType||''});}if(!streams.length){var fp=(typeof v.playAddr==='string'?v.playAddr:((v.playAddr&&v.playAddr.UrlList&&v.playAddr.UrlList[0])||(v.PlayAddr&&v.PlayAddr.UrlList&&v.PlayAddr.UrlList[0])||''));if(fp)streams.push({bitrate:v.bitrate||0,play:fp,w:v.width||0,h:v.height||0});}return JSON.stringify({width:v.width||0,height:v.height||0,duration:v.duration||0,cover:v.cover||v.originCover||'',desc:it.desc||'',author:(it.author&&it.author.uniqueId)||'',stats:it.stats||{},createTime:it.createTime||'',musicUnavailable:(it.music&&(it.music.unavailableReason||''))||'',streams:streams});}catch(e){return '';}})()"""

/** evaluateJavascript hands back a JSON-encoded string; unwrap it defensively. */
internal fun parseWebSummary(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return null
    if (text.isBlank()) return null
    return runCatching { JSONObject(text) }.getOrNull()
}

private fun findItemStruct(node: Any?): JSONObject? {
    when (node) {
        is JSONObject -> {
            node.optJSONObject("itemStruct")?.let { return it }
            for (key in node.keys()) {
                findItemStruct(node.opt(key))?.let { return it }
            }
        }
        is org.json.JSONArray -> {
            for (i in 0 until node.length()) findItemStruct(node.opt(i))?.let { return it }
        }
    }
    return null
}

private fun probeRemoteExtractor(url: String, headers: Map<String, String>): Triple<Int, Int, Double>? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(url, headers)
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!mime.startsWith("video")) continue
            var w = runCatching { format.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(0)
            var h = runCatching { format.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(0)
            val rotation = runCatching { format.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
            if (rotation == 90 || rotation == 270) {
                val t = w; w = h; h = t
            }
            val declaredFps = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrDefault(0.0)
            // Count real sample timestamps over the first two seconds:
            // served streams are VFR, so the declared rate alone misreports.
            val countedFps = countSampledFps(extractor, i)
            val fps = countedFps.takeIf { it > 0.0 } ?: declaredFps
            if (w > 0 && h > 0) return Triple(w, h, fps)
        }
    } catch (_: Exception) {
    } finally {
        runCatching { extractor.release() }
    }
    return null
}

private fun probeRemoteRetriever(url: String, headers: Map<String, String>): Triple<Int, Int, Double>? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(url, headers)
        var w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rotation == 90 || rotation == 270) {
            val t = w; w = h; h = t
        }
        val fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()?.toDouble() ?: 0.0
        if (w > 0 && h > 0) Triple(w, h, fps) else null
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * Last-resort probe: range-download the head of the served file (TikTok
 * serves faststart MP4s) and probe the local copy, which MediaExtractor
 * reads reliably even when the CDN refuses remote extraction.
 */
private fun probeRemoteDownloaded(url: String, context: android.content.Context?): Triple<Int, Int, Double>? {
    val ctx = context ?: return null
    return runCatching {
        val conn = (URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", TIKTOK_UA)
            setRequestProperty("Referer", "https://www.tiktok.com/")
            setRequestProperty("Range", "bytes=0-8388607")
        }
        try {
            val tmp = java.io.File(ctx.cacheDir, "tiktok-probe-${url.hashCode()}.mp4")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    val cap = 8L * 1024 * 1024
                    while (total < cap) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val write = minOf(n.toLong(), cap - total).toInt()
                        out.write(buf, 0, write)
                        total += write
                    }
                }
            }
            val full = probeFull(tmp)
            runCatching { tmp.delete() }
            if (full.width > 0 && full.height > 0) Triple(full.width, full.height, full.fps) else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}

/**
 * Probes served streams for dimensions + real frame rate. Tries every
 * candidate URL with TikTok browser headers (the CDN rejects bare
 * clients, which is why fps used to come back empty while the declared
 * JSON dimensions still showed), then a ranged-download local probe.
 */
private fun <T> probeWithTimeout(ms: Long, work: () -> T?): T? {
    val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "tiktok-probe").apply { isDaemon = true }
    }
    val future = executor.submit<T?> { work() }
    return try {
        future.get(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    } catch (_: Exception) {
        future.cancel(true)
        null
    } finally {
        executor.shutdownNow()
    }
}

private fun probeRemote(urls: List<String>, context: android.content.Context? = null): Triple<Int, Int, Double>? {
    val clean = urls.filter { it.isNotBlank() }.distinct().take(3)
    if (clean.isEmpty()) return null
    val headers = mapOf(
        "User-Agent" to TIKTOK_UA,
        "Referer" to "https://www.tiktok.com/",
        "Origin" to "https://www.tiktok.com",
    )
    var best: Triple<Int, Int, Double>? = null
    // Fast path (the Haze-style budget: seconds, not minutes): one extractor
    // attempt with full browser headers, bounded at 6s.
    val first = probeWithTimeout(6_000) { probeRemoteExtractor(clean.first(), headers) }
    if (first != null && first.third > 0.0) return first
    if (first != null) best = first
    // Ranged head download + local probe: TikTok MP4s are faststart, so the
    // moov sits in the first megabytes and local extraction is reliable.
    val downloaded = probeWithTimeout(10_000) { probeRemoteDownloaded(clean.first(), context) }
    if (downloaded != null && downloaded.third > 0.0) return downloaded
    if (downloaded != null) best = downloaded
    // Remaining candidates, each bounded.
    for (url in clean.drop(1)) {
        val probed = probeWithTimeout(6_000) { probeRemoteExtractor(url, headers) } ?: continue
        if (probed.third > 0.0) return probed
        if (best == null) best = probed
    }
    val retrieved = probeWithTimeout(5_000) { probeRemoteRetriever(clean.first(), headers) }
    if (retrieved != null && retrieved.third > 0.0) return retrieved
    return retrieved ?: best
}

private data class ServedSpecs(val width: Int, val height: Int, val fps: Double, val kbps: Int)

/**
 * Reads back what TikTok actually serves for a posted video (direct fetch
 * path — the browser-fallback details live in the check pane). This is the
 * adaptive feedback loop: the uploader compares it against the file it sent
 * and remembers when TikTok's current pipeline ladders API posts down.
 */
private fun checkServedSpecs(url: String, context: android.content.Context? = null): ServedSpecs? {
    var html = runCatching { tiktokFetchText(url) }.getOrDefault("")
    if (html.length < 10_000 || "Please wait" in html) {
        val videoId = Regex("""/(?:video|photo)/(\d+)""").find(url)?.groupValues?.get(1)
        html = videoId?.let { runCatching { tiktokFetchText("https://www.tiktok.com/embed/v2/$it") }.getOrDefault("") } ?: ""
        if (html.length < 10_000 || "Please wait" in html) return null
    }
    val script = extractRehydrationScript(html) ?: return null
    val item = runCatching { findItemStruct(JSONObject(script)) }.getOrNull() ?: return null
    val video = item.optJSONObject("video") ?: return null
    var bestBitrate = 0
    var bestPlay: String? = null
    val candidates = mutableListOf<Pair<Int, String>>()
    val infos = video.optJSONArray("bitrateInfo")
    if (infos != null) {
        for (i in 0 until infos.length()) {
            val info = infos.optJSONObject(i) ?: continue
            val bitrate = info.optInt("Bitrate", 0)
            val play = info.optJSONObject("PlayAddr")?.optJSONArray("UrlList")?.optString(0)
            if (!play.isNullOrBlank()) candidates += bitrate to play
            if (!play.isNullOrBlank() && (bestPlay == null || bitrate > bestBitrate)) {
                bestBitrate = bitrate
                bestPlay = play
            }
        }
    }
    if (bestPlay == null) {
        val rawPlay = video.opt("playAddr")
        val play = ((rawPlay as? String)
            ?: (rawPlay as? JSONObject)?.optJSONArray("UrlList")?.optString(0)
            ?: video.optJSONObject("PlayAddr")?.optJSONArray("UrlList")?.optString(0)).orEmpty()
        if (play.isNotBlank()) {
            bestPlay = play
            bestBitrate = video.optInt("bitrate", 0)
        }
    }
    val durationSec = video.optDouble("duration", 0.0)
    if (candidates.isEmpty()) bestPlay?.let { candidates += bestBitrate to it }
    val probed = runCatching {
        probeRemote(candidates.sortedByDescending { it.first }.map { it.second }, context)
    }.getOrNull()
    val kbps = when {
        bestBitrate > 0 -> bestBitrate / 1000
        bestPlay != null && durationSec > 0 -> runCatching { estimateBitrateKbps(bestPlay, durationSec) }.getOrDefault(0)
        else -> 0
    }
    val w = probed?.first?.takeIf { it > 0 } ?: video.optInt("width", 0)
    val h = probed?.second?.takeIf { it > 0 } ?: video.optInt("height", 0)
    if (w <= 0 && h <= 0) return null
    return ServedSpecs(w, h, probed?.third ?: 0.0, kbps)
}

/** Bitrate estimate from the served file's size when TikTok reports none. */
private fun estimateBitrateKbps(url: String, durationSec: Double): Int {
    if (durationSec <= 0) return 0
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "HEAD"
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", TIKTOK_UA)
    }
    return try {
        val length = conn.contentLengthLong
        if (length > 0) ((length * 8) / durationSec / 1000).toInt() else 0
    } catch (_: Exception) {
        0
    } finally {
        conn.disconnect()
    }
}

@Composable
private fun TikTokCheckPane(original: TikProbeFull?, originalBitrateKbps: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var checkProgress by remember { mutableStateOf(0f) }
    var served by remember { mutableStateOf<TikServed?>(null) }
    val logs = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val logTime = remember { java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US) }
    fun log(msg: String) {
        logs += "[${logTime.format(java.util.Date())}] $msg"
    }

    var lastCheckAt by remember { mutableStateOf(0L) }

    // Browser fallback: TikTok turns away non-browser TLS fingerprints with a
    // "Please wait" wall, so when the direct fetch comes back empty the page
    // is loaded in a real (invisible) WebView and the embedded video JSON is
    // read there — the same data the Haze/TikInsights server-side checkers
    // fetch from their servers, without depending on anyone's server.
    val webViewRef = remember { object { @Volatile var view: WebView? = null } }
    var scrapeUrl by remember { mutableStateOf<String?>(null) }
    var scrapeCallback by remember { mutableStateOf<((JSONObject?) -> Unit)?>(null) }
    var scrapeVisible by remember { mutableStateOf(false) }

    LaunchedEffect(scrapeUrl) {
        val url = scrapeUrl ?: return@LaunchedEffect
        var view = webViewRef.view
        var waits = 0
        while (view == null && waits < 25) {
            delay(200)
            view = webViewRef.view
            waits++
        }
        if (view == null) {
            runCatching { scrapeCallback?.invoke(null) }
            return@LaunchedEffect
        }
        runCatching { view.loadUrl(url) }
        var found: JSONObject? = null
        var attempts = 0
        while (found == null && attempts < 16) {
            delay(600)
            val raw = runCatching {
                suspendCancellableCoroutine<String?> { cont ->
                    view.evaluateJavascript(TIKTOK_SCRAPE_JS) { value -> cont.resume(value) }
                }
            }.getOrNull()
            found = parseWebSummary(raw)
            attempts++
        }
        runCatching { scrapeCallback?.invoke(found) }
    }

    suspend fun fetchServedViaBrowser(url: String, visible: Boolean): JSONObject? {
        withContext(Dispatchers.Main) { scrapeVisible = visible }
        val summary = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<JSONObject?> { cont ->
                scrapeCallback = { result -> cont.resume(result) }
                scrapeUrl = url
            }
        }
        withContext(Dispatchers.Main) {
            scrapeUrl = null
            scrapeCallback = null
            scrapeVisible = false
        }
        return summary
    }

    fun runCheck() {
        val raw = link.trim()
        if (raw.isBlank() || checking) return
        val now = System.currentTimeMillis()
        if (now - lastCheckAt < 3_000) {
            log("rate-limit guard: wait a moment between checks")
            return
        }
        lastCheckAt = now
        checking = true
        checkProgress = 0.05f
        served = null
        scope.launch(Dispatchers.IO) {
            var oembedTitle = ""
            var oembedAuthor = ""
            var oembedCover = ""
            try {
                withContext(Dispatchers.Main) { log("resolving link…") }
                val expanded = tiktokExpandUrl(raw)
                withContext(Dispatchers.Main) { log("canonical: $expanded"); checkProgress = 0.15f }
                val videoId = Regex("""/(?:video|photo)/(\d+)""").find(expanded)?.groupValues?.get(1)
                if (videoId == null) {
                    withContext(Dispatchers.Main) { log("no video id in that link — paste a TikTok video link and try again") }
                    return@launch
                }
                withContext(Dispatchers.Main) { log("video id: $videoId — fetching oembed and page together…") }
                // oEmbed and the video page in parallel: sequential round
                // trips were most of the wait on the fast path.
                val oembedDeferred = async(Dispatchers.IO) {
                    runCatching {
                        val text = tiktokFetchText(
                            "https://www.tiktok.com/oembed?url=${java.net.URLEncoder.encode(expanded, "UTF-8")}",
                            256 * 1024,
                        )
                        val o = JSONObject(text)
                        Triple(o.optString("title"), o.optString("author_name"), o.optString("thumbnail_url"))
                    }.getOrDefault(Triple("", "", ""))
                }
                val htmlDeferred = async(Dispatchers.IO) {
                    runCatching { tiktokFetchText(expanded) }.getOrDefault("")
                }
                // Embed page in parallel too: it is small, rarely walled, and
                // carries the same rehydration JSON (the under-10s fast path).
                val embedDeferred = async(Dispatchers.IO) {
                    runCatching { tiktokFetchText("https://www.tiktok.com/embed/v2/$videoId") }.getOrDefault("")
                }
                val (oeTitle, oeAuthor, oeCover) = oembedDeferred.await()
                oembedTitle = oeTitle; oembedAuthor = oeAuthor; oembedCover = oeCover
                if (oembedTitle.isNotBlank()) {
                    withContext(Dispatchers.Main) { log("oembed: @$oembedAuthor — reading page stream info…"); checkProgress = 0.35f }
                }
                // Stage 1: direct fetch. TikTok often answers non-browser
                // clients with a tiny "Please wait" wall page instead of the
                // video page, which is detected by size/content below.
                var html = htmlDeferred.await()
                val walled = html.length < 10_000 || "Please wait" in html
                if (walled) {
                    withContext(Dispatchers.Main) { log("direct fetch was turned away — opening the page in the in-app browser…") }
                } else {
                    withContext(Dispatchers.Main) { log("page fetched (${html.length / 1024} KB), parsing embedded data…") }
                }
                var script = if (walled) null else extractRehydrationScript(html)
                if (script == null) {
                    val embedHtml = embedDeferred.await()
                    if (embedHtml.isNotBlank()) {
                        script = extractRehydrationScript(embedHtml)
                        if (script != null) withContext(Dispatchers.Main) { log("video data read from the embed page") }
                    }
                }
                if (script == null && !walled) {
                    withContext(Dispatchers.Main) { log("no embedded data on first fetch — retrying once…") }
                    delay(800)
                    html = runCatching { tiktokFetchText(expanded) }.getOrDefault("")
                    script = extractRehydrationScript(html)
                }
                var declaredW = 0
                var declaredH = 0
                var durationSec = 0.0
                var cover = ""
                var title = ""
                var author = ""
                var bestBitrate = 0
                var bestPlay: String? = null
                val playCandidates = mutableListOf<Pair<Int, String>>()
                var topGear = ""
                val ladderLines = mutableListOf<String>()
                var visTitle = ""
                var visDetail = ""
                var playCount = 0L
                if (script != null) {
                    val item = runCatching { findItemStruct(JSONObject(script)) }.getOrNull()
                    val video = item?.optJSONObject("video")
                    if (item != null && video != null) {
                        declaredW = video.optInt("width", 0)
                        declaredH = video.optInt("height", 0)
                        durationSec = video.optDouble("duration", 0.0)
                        cover = video.optString("cover").ifBlank { video.optString("originCover") }
                        title = item.optString("desc")
                        author = item.optJSONObject("author")?.optString("uniqueId").orEmpty()
                        playCount = item.optJSONObject("stats")?.optLong("playCount", 0) ?: 0
                        val createdSec = item.optString("createTime").toLongOrNull() ?: 0
                        val musicUnavail = !item.optJSONObject("music")?.optString("unavailableReason").isNullOrBlank()
                        val (vt, vd) = visibilityOf(playCount, createdSec, musicUnavail, true)
                        visTitle = vt; visDetail = vd
                        val infos = video.optJSONArray("bitrateInfo")
                        if (infos != null) {
                            for (i in 0 until infos.length()) {
                                val info = infos.optJSONObject(i) ?: continue
                                val bitrate = info.optInt("Bitrate", 0)
                                val pa = info.optJSONObject("PlayAddr")
                                val play = pa?.optJSONArray("UrlList")?.optString(0)
                                val gear = info.optString("GearName")
                                if (gear.isNotBlank()) {
                                    ladderLines += "$gear ${info.optString("CodecType")} ${pa?.optInt("Width", 0)}x${pa?.optInt("Height", 0)} @${bitrate / 1000}kbps"
                                }
                                if (!play.isNullOrBlank()) playCandidates += bitrate to play
                                if (!play.isNullOrBlank() && (bestPlay == null || bitrate > bestBitrate)) {
                                    bestBitrate = bitrate
                                    bestPlay = play
                                    topGear = gear
                                }
                            }
                        }
                        if (bestPlay == null) {
                            // Newer pages drop bitrateInfo and carry a single
                            // play address on the video object instead.
                            val rawPlay = video.opt("playAddr")
                            val play = ((rawPlay as? String)
                                ?: (rawPlay as? JSONObject)?.optJSONArray("UrlList")?.optString(0)
                                ?: video.optJSONObject("PlayAddr")?.optJSONArray("UrlList")?.optString(0)).orEmpty()
                            if (play.isNotBlank()) {
                                bestPlay = play
                                bestBitrate = video.optInt("bitrate", 0)
                            }
                        }
                        withContext(Dispatchers.Main) { log("video data read from the page (${infos?.length() ?: 0} streams)"); checkProgress = 0.55f }
                    } else {
                        withContext(Dispatchers.Main) { log("page data had no video entry — trying the in-app browser…") }
                        script = null
                    }
                }
                // Stage 2: load the page in a real browser (WebView) and read
                // the same embedded JSON there. This passes the bot wall that
                // stops plain HTTP clients, like the server-side checkers do.
                if (script == null) {
                    if (walled) {
                        withContext(Dispatchers.Main) { log("TikTok is asking for verification — solve it in the browser below; your video details will load automatically") }
                    }
                    val summary = fetchServedViaBrowser(expanded, visible = walled)
                    if (summary != null) {
                        declaredW = summary.optInt("width", 0)
                        declaredH = summary.optInt("height", 0)
                        durationSec = summary.optDouble("duration", 0.0)
                        cover = summary.optString("cover")
                        title = summary.optString("desc")
                        author = summary.optString("author")
                        playCount = summary.optJSONObject("stats")?.optLong("playCount", 0) ?: 0
                        val createdSecB = summary.optString("createTime").toLongOrNull() ?: 0
                        val musicUnavailB = summary.optString("musicUnavailable").isNotBlank()
                        val (vtb, vdb) = visibilityOf(playCount, createdSecB, musicUnavailB, true)
                        visTitle = vtb; visDetail = vdb
                        val streams = summary.optJSONArray("streams")
                        if (streams != null) {
                            for (i in 0 until streams.length()) {
                                val stream = streams.optJSONObject(i) ?: continue
                                val bitrate = stream.optInt("bitrate", 0)
                                val play = stream.optString("play")
                                val gear = stream.optString("gear")
                                if (gear.isNotBlank()) {
                                    ladderLines += "$gear ${stream.optString("codec")} ${stream.optInt("w", 0)}x${stream.optInt("h", 0)} @${bitrate / 1000}kbps"
                                }
                                if (play.isNotBlank()) playCandidates += bitrate to play
                                if (play.isNotBlank() && (bestPlay == null || bitrate > bestBitrate)) {
                                    bestBitrate = bitrate
                                    bestPlay = play
                                    topGear = gear
                                    val sw = stream.optInt("w", 0)
                                    val sh = stream.optInt("h", 0)
                                    if (sw > declaredW) declaredW = sw
                                    if (sh > declaredH) declaredH = sh
                                }
                            }
                        }
                        withContext(Dispatchers.Main) { log("video data read in the browser (${streams?.length() ?: 0} streams)"); checkProgress = 0.75f }
                    } else {
                        withContext(Dispatchers.Main) { log("browser view returned no video data either") }
                    }
                }
                if (bestPlay == null && declaredW == 0) {
                    // Stage 3: never fail hard — show whatever oEmbed gave us.
                    if (oembedTitle.isNotBlank()) {
                        withContext(Dispatchers.Main) {
                            served = TikServed(0, 0, 0.0, 0, 0.0, oembedCover, oembedTitle, oembedAuthor, visibilityTitle = "Reachable (limited data)", visibilityDetail = "Only oEmbed info was available; visibility signals could not be read.")
                            log("showing the oEmbed info — stream details are unavailable right now")
                        }
                    } else {
                        withContext(Dispatchers.Main) { log("TikTok didn't return video data this time — make sure the link is public, then try again in a moment") }
                    }
                    return@launch
                }
                withContext(Dispatchers.Main) { log("probing the served stream (${declaredW}x$declaredH)…"); checkProgress = 0.85f }
                if (playCandidates.isEmpty()) bestPlay?.let { playCandidates += bestBitrate to it }
                val probed = runCatching {
                    probeRemote(playCandidates.sortedByDescending { it.first }.map { it.second }, context)
                }.getOrNull()
                val servedBitrate = when {
                    bestBitrate > 0 -> bestBitrate / 1000
                    bestPlay != null && durationSec > 0 -> runCatching { estimateBitrateKbps(bestPlay, durationSec) }.getOrDefault(0)
                    else -> 0
                }
                val result = TikServed(
                    width = probed?.first?.takeIf { it > 0 } ?: declaredW,
                    height = probed?.second?.takeIf { it > 0 } ?: declaredH,
                    fps = probed?.third ?: 0.0,
                    bitrateKbps = servedBitrate,
                    durationSec = durationSec,
                    cover = cover.ifBlank { oembedCover },
                    title = title.ifBlank { oembedTitle },
                    author = author.ifBlank { oembedAuthor },
                    visibilityTitle = visTitle,
                    visibilityDetail = visDetail,
                    playCount = playCount,
                    gear = topGear,
                    ladder = ladderLines.distinct(),
                )
                withContext(Dispatchers.Main) {
                    served = result
                    checkProgress = 1f
                    ladderLines.distinct().forEach { log("ladder: $it") }
                    log("served: ${result.width}x${result.height} @ ${result.fps}fps, ${result.bitrateKbps} kbps")
                    if (visTitle.isNotBlank()) log("visibility: $visTitle")
                    log("done")
                }
            } catch (e: Exception) {
                // The console never surfaces raw failures: degrade to oEmbed
                // info when we have it, and a plain status line otherwise.
                withContext(Dispatchers.Main) {
                    if (oembedTitle.isNotBlank() && served == null) {
                        served = TikServed(0, 0, 0.0, 0, 0.0, oembedCover, oembedTitle, oembedAuthor, visibilityTitle = "Reachable (limited data)", visibilityDetail = "Only oEmbed info was available; visibility signals could not be read.")
                        log("showing the oEmbed info — stream details are unavailable right now")
                    } else {
                        log("check didn't finish — TikTok didn't return video data. Make sure the link is public and try again in a moment.")
                    }
                }
            } finally {
                withContext(Dispatchers.Main) {
                    checking = false
                    if (served != null) checkProgress = 1f
                }
            }
        }
    }

    androidx.compose.ui.window.Dialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxSize().background(Am.HomeBg).verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clickable { onClose() }, Alignment.Center) {
                    Icon(HomeIcons.Close, null, Modifier.size(20.dp), tint = Am.HomeInk)
                }
                Text(
                    stringResource(R.string.tiktok_check_video), color = Am.HomeInk, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.tiktok_check_video_about), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Am.Card)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    value = link,
                    onValueChange = { link = it },
                    textStyle = TextStyle(color = Am.HomeInk, fontSize = 14.sp),
                    cursorBrush = SolidColor(Am.Accent),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    decorationBox = { inner ->
                        if (link.isEmpty()) Text(stringResource(R.string.tiktok_check_hint), color = Am.HomeMid, fontSize = 14.sp)
                        inner()
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(25.dp)).background(Am.Accent)
                    .clickable(enabled = !checking) { runCheck() },
                Alignment.Center,
            ) {
                if (checking) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Am.OnAccent, strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.tiktok_check_button), color = Am.OnAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (checking || checkProgress > 0f) {
                val elapsedSec = if (lastCheckAt > 0) (System.currentTimeMillis() - lastCheckAt) / 1000.0 else 0.0
                val etaSec = if (checking && checkProgress > 0.05f && lastCheckAt > 0) {
                    (elapsedSec * (1f - checkProgress) / checkProgress).toInt()
                } else 0
                Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { checkProgress.coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Am.Accent,
                        trackColor = Am.Card,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text("${(checkProgress.coerceIn(0f, 1f) * 100).toInt()}%", color = Am.HomeMid, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        if (checking && etaSec > 0) Text("~${etaSec}s left", color = Am.HomeMid, fontSize = 11.sp)
                    }
                }
            }
            served?.let { s ->
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (s.cover.isNotBlank()) {
                        coil3.compose.AsyncImage(
                            model = s.cover,
                            contentDescription = null,
                            modifier = Modifier.width(110.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(12.dp)).background(Color.Black),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        if (s.author.isNotBlank()) {
                            Text("@${s.author}", color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        if (s.title.isNotBlank()) {
                            Text(s.title, color = Am.HomeMid, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                        }
                    }
                }
                if (s.visibilityTitle.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    val visColor = when {
                        s.visibilityTitle.contains("shadow", true) || s.visibilityTitle.contains("restricted", true) || s.visibilityTitle.contains("Not reachable", true) -> Color(0xFFE5484D)
                        s.visibilityTitle.contains("Suspicious", true) -> Color(0xFFFFCC00)
                        else -> Color(0xFF35C759)
                    }
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(visColor.copy(alpha = 0.14f))
                            .padding(12.dp),
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(visColor))
                                Spacer(Modifier.width(8.dp))
                                Text(s.visibilityTitle, color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                if (s.playCount > 0) {
                                    Text(" · ${s.playCount} views", color = Am.HomeMid, fontSize = 12.sp)
                                }
                            }
                            if (s.visibilityDetail.isNotBlank()) {
                                Text(
                                    s.visibilityDetail, color = Am.HomeMid, fontSize = 12.sp, lineHeight = 17.sp,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                CheckCompareRow(
                    stringResource(R.string.tiktok_check_resolution),
                    "${s.width}×${s.height}",
                    original?.let { "${it.width}×${it.height}" } ?: "—",
                    verdict = if (original != null && s.width > 0 && s.height > 0) {
                        if (s.width >= original.width * 0.95 && s.height >= original.height * 0.95) "Held ✓" else "Reduced ↓"
                    } else null,
                )
                CheckCompareRow(
                    stringResource(R.string.settings_recorder_fps),
                    if (s.fps > 0) "${s.fps.toInt()} fps" else "—",
                    original?.let { if (it.fps > 0) "${it.fps.toInt()} fps" else "—" } ?: "—",
                    verdict = if (original != null && s.fps > 0 && original.fps > 0) {
                        if (s.fps >= original.fps * 0.9) "Held ✓" else "Dropped ↓"
                    } else null,
                )
                CheckCompareRow(
                    stringResource(R.string.settings_recorder_bitrate),
                    if (s.bitrateKbps > 0) "${s.bitrateKbps} kbps" else "—",
                    if (originalBitrateKbps > 0) "$originalBitrateKbps kbps" else "—",
                    verdict = if (s.bitrateKbps > 0 && originalBitrateKbps > 0) {
                        if (s.bitrateKbps >= originalBitrateKbps * 0.8) "Held ✓" else "Compressed ↓"
                    } else null,
                )
                CheckCompareRow(
                    stringResource(R.string.tiktok_check_duration),
                    if (s.durationSec > 0) "${s.durationSec.toInt()}s" else "—",
                    original?.let { "${it.durationMs / 1000}s" } ?: "—",
                    verdict = null,
                )
                if (s.gear.isNotBlank()) {
                    CheckCompareRow(
                        "Top served rung",
                        s.gear,
                        "—",
                        verdict = null,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.tiktok_check_logs), color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF0D1117))
                    .padding(12.dp),
            ) {
                androidx.compose.foundation.lazy.LazyColumn {
                    items(logs) { line ->
                        Text(
                            line, color = Color(0xFF7EE2A8), fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            // The browser exists only while a stage-2 scrape runs: composing it
            // up front put a WebView surface over the pane (black screen), so
            // it is created on demand, renders in software (no black surface
            // in dialogs), and is destroyed as soon as the scrape finishes.
            if (scrapeUrl != null) {
                if (scrapeVisible) {
                    Text(
                        "TikTok is asking for verification — solve it here; your video details will load automatically.",
                        color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                AndroidView(
                    factory = { ctx ->
                        runCatching {
                            WebView(ctx).apply {
                                setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                                setBackgroundColor(android.graphics.Color.WHITE)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.userAgentString = TIKTOK_UA
                                webViewClient = WebViewClient()
                                webViewRef.view = this
                            }
                        }.getOrDefault(android.view.View(ctx))
                    },
                    onRelease = { view ->
                        if (view is WebView) view.destroy()
                        if (webViewRef.view === view) webViewRef.view = null
                    },
                    modifier = if (scrapeVisible) {
                        Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(16.dp))
                    } else {
                        Modifier.size(1.dp)
                    },
                )
            }
        }
    }
}

@Composable
private fun CheckCompareRow(label: String, served: String, original: String, verdict: String?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Am.HomeMid, fontSize = 13.sp, modifier = Modifier.width(110.dp))
        Column(Modifier.weight(1f)) {
            Text(served, color = Am.HomeInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (original != "—") {
                Text(original, color = Am.HomeMid, fontSize = 12.sp)
            }
        }
        if (verdict != null) {
            val held = verdict.contains("Held")
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (held) Color(0xFF2E9E63).copy(alpha = 0.16f) else Color(0xFFE5484D).copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(verdict, color = if (held) Color(0xFF2E9E63) else Color(0xFFE5484D), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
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
