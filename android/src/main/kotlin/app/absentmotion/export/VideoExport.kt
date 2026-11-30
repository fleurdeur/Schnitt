package app.absentmotion.export

import app.absentmotion.platform.alias
import app.absentmotion.platform.hardware
import app.absentmotion.platform.intOr
import android.hardware.HardwareBuffer
import android.media.ImageWriter
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.engine.EngineThread
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import app.absentmotion.model.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToInt

typealias AudioMix = (startUs: Long, endUs: Long) -> ShortArray

interface FloatMix {
    fun floats(startUs: Long, endUs: Long): FloatArray
}

object ExportDebug {
    @Volatile var forceBuffers = false
    @Volatile var fakeFreeBytes = -1L
    @Volatile var refuseHardware = false
    @Volatile var failPlayers = 0
}

object ExportAudio {
    const val SAMPLE_RATE = 44100
    const val CHANNELS = 2

    @Volatile var mixFor: ((Scene, Int) -> AudioMix?)? = null
}

private const val BASE_US = 1_000_000L

internal const val PrimingKey = "absentmotion-priming-frames"
private const val OpusLookaheadFrames = 312

internal suspend fun exportVideo(
    engine: EngineThread, scene: Scene, xml: String, s: ExportSettings, out: FileDescriptor, audio: AudioMix?,
    hotAtStart: Boolean = false, pauseMs: () -> Long = { 0L }, note: (UiText) -> Unit = {}, looks: (FrameLooks) -> Unit = {}, progress: (Float) -> Unit,
) {
    val (width, height) = exportSize(scene, s.shortSide, even = true)
    val frames = frameCount(scene, s.fps)
    EncoderTrouble.last = null
    holdingVideo(engine::holdVideo, engine::releaseVideo) {
        encode(engine, scene, xml, s, out, audio, width, height, frames, hotAtStart, pauseMs, note, looks, progress)
    }
}

private const val LookSide = 32

internal suspend fun <T> holdingVideo(hold: () -> Job?, release: () -> Job?, block: suspend () -> T): T {
    val held = hold()
    try {
        held?.join()
        return block()
    } finally {
        withContext(NonCancellable) { release()?.join() }
    }
}

private val HighRefused: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

internal object EncoderTrouble {
    val bad: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile var last: String? = null

    fun blameLast() { last?.let { bad += it } }
}

internal data class OpenedVideo(val codec: MediaCodec, val width: Int, val height: Int)

internal fun openVideoEncoderDetailed(s: ExportSettings, width: Int, height: Int, hot: Boolean, note: (UiText) -> Unit = {}, bitrate: Int? = null): OpenedVideo {
    val mime = s.codec.mime
    val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && !it.alias && mime in it.supportedTypes }
        .sortedWith(compareBy<MediaCodecInfo> { it.name in EncoderTrouble.bad }.thenByDescending { it.hardware })
    if (infos.isEmpty()) throw ExportError(txt(R.string.export_error_cannot_encode, s.codec.label, "${width}x$height"))
    var last: Throwable? = null
    for ((tryWidth, tryHeight) in encoderSizes(width, height)) {
        for (info in infos) {
            if (ExportDebug.refuseHardware && info.hardware) continue
            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
            val video = caps.videoCapabilities
            // isSizeSupported() is only a hint on many devices, and some encoders
            // report an empty/incorrect list while still accepting the size at
            // configure time. Treat configure() as the real test and keep the
            // advertised value only for ordering/logging.
            val announced = video?.let { runCatching { it.isSizeSupported(tryWidth, tryHeight) }.getOrDefault(false) } ?: false
            val rated = video?.let { runCatching { it.getSupportedFrameRatesFor(tryWidth, tryHeight).upper }.getOrDefault(0.0) } ?: 0.0
            val key = "${info.name} ${tryWidth}x$tryHeight ${s.fps}"
            val high = mime == MediaFormat.MIMETYPE_VIDEO_AVC && key !in HighRefused && caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }
            val codec = try { MediaCodec.createByCodecName(info.name) } catch (e: Exception) {
                last = e
                Log.w("AMExport", "cannot create ${info.name}", e)
                continue
            }
            var highFailed = false
            for (compat in 0..2) for (bestEffort in if (hot || rated < 2.0 * s.fps) listOf(true, false) else listOf(false, true)) for (profile in if (high) listOf(true, false) else listOf(false)) {
                try {
                    codec.configure(encoderFormat(info, caps, s, tryWidth, tryHeight, profile, bestEffort, hot, bitrate, compat), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    Log.i("AMExport", "encoding with ${info.name}${if (profile) " (High)" else ""}${if (bestEffort) " at best effort" else ""}${if (!announced) " despite unadvertised size" else ""}${if (compat > 0) " (compat $compat)" else ""}; rated for ${rated.toInt()} fps at ${tryWidth}x$tryHeight")
                    if (highFailed && !profile) HighRefused += key
                    if (!info.hardware && infos.any { it.hardware }) note(txt(R.string.export_note_software))
                    if (tryWidth != width || tryHeight != height) Log.i("AMExport", "using automatic fallback size ${tryWidth}x$tryHeight for ${s.codec.label}")
                    EncoderTrouble.last = info.name
                    return OpenedVideo(codec, tryWidth, tryHeight)
                } catch (e: Exception) {
                    last = e
                    if (profile) highFailed = true
                    Log.w("AMExport", "${info.name} refused ${tryWidth}x$tryHeight at ${s.fps} fps${if (profile) " (High)" else ""}${if (bestEffort) " at best effort" else ""}${if (compat > 0) " (compat $compat)" else ""}", e)
                    runCatching { codec.reset() }
                }
            }
            codec.release()
        }
    }
    throw ExportError(txt(R.string.export_error_encoder_busy), last)
}

internal fun openVideoEncoder(s: ExportSettings, width: Int, height: Int, hot: Boolean, note: (UiText) -> Unit = {}, bitrate: Int? = null): MediaCodec =
    openVideoEncoderDetailed(s, width, height, hot, note, bitrate).codec

/** Every even, aspect-preserving size to try when the requested one is not available. */
private fun encoderSizes(width: Int, height: Int): List<Pair<Int, Int>> {
    val out = LinkedHashSet<Pair<Int, Int>>()
    val w = width.coerceAtLeast(2)
    val h = height.coerceAtLeast(2)
    fun even(v: Int) = (v.coerceAtLeast(2) + 1) and 1.inv()
    out += w to h
    for (align in intArrayOf(2, 4, 8, 16)) out += (w / align * align).coerceAtLeast(16) to (h / align * align).coerceAtLeast(16)
    for (percent in 95 downTo 10 step 5) {
        val tw = even((w.toLong() * percent / 100).toInt())
        val th = even((h.toLong() * percent / 100).toInt())
        out += tw to th
        out += (tw / 16 * 16).coerceAtLeast(16) to (th / 16 * 16).coerceAtLeast(16)
    }
    return out.filter { it.first > 0 && it.second > 0 }.distinct()
}

private fun encoderFormat(info: MediaCodecInfo, caps: MediaCodecInfo.CodecCapabilities, s: ExportSettings, width: Int, height: Int,
                          profile: Boolean, bestEffort: Boolean, hot: Boolean, bitrate: Int?, compat: Int = 0) = MediaFormat.createVideoFormat(s.codec.mime, width, height).apply {
    val bitrates = caps.videoCapabilities?.bitrateRange ?: android.util.Range(1, Int.MAX_VALUE)
    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    setInteger(MediaFormat.KEY_BIT_RATE, (bitrate ?: videoBitrate(width, height, s)).coerceIn(bitrates.lower, bitrates.upper))
    // KEY_FRAME_RATE is a rate-control hint, not the sample clock (the
    // muxer uses each frame's real timestamp). Very high custom rates are
    // often outside the encoder's advertised range, so cap only the hint;
    // otherwise configure() rejects a perfectly timestamped export.
    val ratedUpper = caps.videoCapabilities?.let { runCatching { it.getSupportedFrameRatesFor(width, height).upper }.getOrDefault(0.0) } ?: 0.0
    val encoderRate = if (ratedUpper >= 1.0 && s.fps > ratedUpper) ratedUpper.toInt().coerceAtLeast(1) else s.fps
    setInteger(MediaFormat.KEY_FRAME_RATE, encoderRate)
    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    if (compat < 2) {
        setInteger(MediaFormat.KEY_COLOR_STANDARD, if (fixedBt601(info)) MediaFormat.COLOR_STANDARD_BT601_NTSC else MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }
    if (compat < 1) {
        if (profile) {
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            // A High-profile stream without a level is left to the encoder,
            // and several encoders pick level 1.0 and then emit corrupt
            // pictures at 4K/high frame rates. Select the smallest level that
            // actually covers this frame size, rate and bitrate.
            avcLevel(caps, width, height, s.fps, (bitrate ?: videoBitrate(width, height, s)).coerceIn(bitrates.lower, bitrates.upper))
                ?.let { setInteger(MediaFormat.KEY_LEVEL, it) }
        }
        if (bestEffort) setInteger(MediaFormat.KEY_PRIORITY, 1)
        if (hot) setInteger(MediaFormat.KEY_OPERATING_RATE, encoderRate)
    }
}

/** Smallest AVC level advertised for this profile that can carry the
 *  requested frame size, macroblock rate and bitrate. */
private fun avcLevel(caps: MediaCodecInfo.CodecCapabilities, width: Int, height: Int, fps: Int, bitrate: Int): Int? {
    val frameMacroblocks = ((width + 15) / 16).toLong() * ((height + 15) / 16)
    val macroblocksPerSecond = frameMacroblocks * fps.coerceAtLeast(1)
    val limits = listOf(
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel3, 1620, 40500, 10_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel31, 3600, 108000, 14_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel32, 5120, 216000, 20_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel4, 8192, 245760, 20_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel41, 8192, 245760, 50_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel42, 8704, 522240, 50_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel5, 22080, 589824, 135_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel51, 36864, 983040, 240_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel52, 36864, 2073600, 240_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel6, 139264, 4177920, 240_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel61, 139264, 8355840, 480_000_000),
        intArrayOf(MediaCodecInfo.CodecProfileLevel.AVCLevel62, 139264, 16711680, 800_000_000),
    )
    val supported = caps.profileLevels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }.map { it.level }.toSet()
    if (supported.isEmpty()) return null
    val needed = limits.indexOfFirst { frameMacroblocks <= it[1] && macroblocksPerSecond <= it[2].toLong() && bitrate <= it[3] }
    val from = if (needed >= 0) needed else limits.size - 1
    return limits.drop(from).map { it[0] }.firstOrNull { it in supported } ?: supported.maxOrNull()
}

private fun hardwareEncodes(mime: String, width: Int, height: Int): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any {
    it.isEncoder && !it.alias && it.hardware && mime in it.supportedTypes && it.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) == true
}

internal fun turnsForEncoder(s: ExportSettings, width: Int, height: Int): Boolean = Tier.compatible && width < height &&
    turnsToLandscape(width, height, s.container, hardwareEncodes(s.codec.mime, width, height), hardwareEncodes(s.codec.mime, height, width), true)

private suspend fun encode(
    engine: EngineThread, scene: Scene, xml: String, s: ExportSettings, out: FileDescriptor, audio: AudioMix?, width: Int, height: Int, frames: Int,
    hotAtStart: Boolean, pauseMs: () -> Long, note: (UiText) -> Unit, looks: (FrameLooks) -> Unit, progress: (Float) -> Unit,
) {
    val turn = turnsForEncoder(s, width, height)
    val opened = if (turn) openVideoEncoderDetailed(s, height, width, hotAtStart, note) else openVideoEncoderDetailed(s, width, height, hotAtStart, note)
    val encoder = opened.codec
    val renderWidth = if (turn) opened.height else opened.width
    val renderHeight = if (turn) opened.width else opened.height
    if (turn) Log.i("AMExport", "encoding ${width}x$height as ${opened.width}x${opened.height} turned a quarter, shown upright by the file's rotation")
    val stop = AtomicBoolean()
    val failure = AtomicReference<Throwable>()
    fun fail(t: Throwable) { failure.compareAndSet(null, t); stop.set(true) }
    val mux = try { Mux(openSink(s.container, out, s.fps, fixedBt601(encoder.codecInfo), if (turn) 90 else 0), if (audio != null) 2 else 1, MuxBudgetBytes, stop::get, ::fail) }
        catch (t: Throwable) { encoder.release(); throw t }
    val videoDone = AtomicBoolean()
    val workers = ArrayList<Thread>()
    var surface: Surface? = null
    var audioEncoder: MediaCodec? = null
    val spent = LongArray(3)
    fun worker(name: String, body: () -> Unit) { workers += thread(name = "am-export-$name") { try { body() } catch (t: Throwable) { fail(t) } } }
    try {
        val input = encoder.createInputSurface().also { surface = it }
        encoder.start()
        worker("video") { drain(encoder, mux, videoDone, BASE_US) }
        if (audio != null) {
            val sound = s.audio
            val coder = createAudioEncoder(sound).also { audioEncoder = it }
            val aac = sound.codec == AudioCodec.Aac
            val delay = AtomicInteger(if (aac) aacDelayFrames(null) else OpusLookaheadFrames)
            val totalUs = (scene.totalTime + 1) * 1000L
            worker("audio-out") { drain(coder, mux, stop, 0, delay.takeIf { aac }, totalUs, rate = sound.effectiveRate, zeroStart = !aac) }
            worker("audio-in") { feedAudio(coder, audio, totalUs, stop, delay, sound.effectiveRate, sound.channels) }
        }
        engine.exportSession(xml, s.smoothing, s.fps) {
            var firstLook: FloatArray? = null
            suspend fun look(k: Int) {
                val rgba = runCatching { still(exportFrameTimeMs(s.fps, k).roundToInt(), LookSide, LookSide) }.getOrNull() ?: return
                val seen = rgbaLook(rgba, LookSide, LookSide)
                if (k == 0) firstLook = seen
                if (k == frames / 2) firstLook?.let { looks(FrameLooks(k * 1_000_000L / s.fps, it, seen)) }
            }
            suspend fun eachFrame(flush: () -> Unit = {}, draw: suspend (k: Int, presentNs: Long) -> Unit) {
                // Render the preview stills before the first encoder buffer is
                // submitted. Switching the engine to an offscreen surface in
                // the middle of a high-frame-rate encode can leave a torn or
                // stale frame in the encoder queue on some drivers.
                look(0)
                if (frames > 1) look(frames / 2)
                val started = System.nanoTime()
                for (k in 0 until frames) {
                    currentCoroutineContext().ensureActive()
                    failure.get()?.let { throw it }
                    val drawing = System.nanoTime()
                    draw(k, (BASE_US + k * 1_000_000L / s.fps) * 1000)
                    spent[0] += System.nanoTime() - drawing
                    progress((k + 1f) / frames * 0.98f)
                    if (k % 30 == 0) ensureStorage()
                    pauseMs().takeIf { it > 0 }?.let { delay(it) }
                }
                flush()
                encoder.signalEndOfInputStream()
                spent[2] = System.nanoTime() - started
                fun perFrame(ns: Long) = "%.1f".format(java.util.Locale.ROOT, ns / 1e6 / frames.coerceAtLeast(1))
                Log.i("AMExport", "$frames frames in ${spent[2] / 1_000_000} ms; per frame: ${perFrame(spent[2])} ms, drawing ${perFrame(spent[0] - spent[1])} ms, waiting for copies ${perFrame(spent[1])} ms")
            }
            val buffers = turn || ExportDebug.forceBuffers || (Build.VERSION.SDK_INT < 33 && !openGl()) || !stampsPresentTime()
            Log.i("AMExport", "rendering $frames frames at ${renderWidth}x$renderHeight through ${if (buffers) "encoder buffers" else "the swapchain"}")
            if (buffers && !turn && Build.VERSION.SDK_INT >= 33) {
                val writer = ImageWriter.Builder(input).setMaxImages(2).setHardwareBufferFormat(HardwareBuffer.RGBA_8888)
                    .setUsage(HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE).build()
                try {
                    eachFrame { k, presentNs ->
                        val image = writer.dequeueInputImage()
                        try {
                            val drawn = image.hardwareBuffer!!.use { renderInto(it, exportFrameTimeMs(s.fps, k)) }
                            exportCheck(drawn) { txt(R.string.export_error_draw_frame, k.toString()) }
                            image.timestamp = presentNs
                            writer.queueInputImage(image)
                        } catch (t: Throwable) {
                            image.close()
                            throw t
                        }
                    }
                } finally {
                    releaseBuffers()
                    writer.close()
                }
            } else if (buffers) {
                val feed = EncoderFeed(input, renderWidth, renderHeight, turn)
                try {
                    eachFrame({ exportCheck(feed.flush().also { spent[1] = feed.waitedNs }) { txt(R.string.export_error_draw_frame, (frames - 1).toString()) } }) { k, presentNs ->
                        exportCheck(feed.ready().also { spent[1] = feed.waitedNs }) { txt(R.string.export_error_draw_frame, (k - 2).toString()) }
                        exportCheck(renderInto(feed.next, exportFrameTimeMs(s.fps, k))) { txt(R.string.export_error_draw_frame, k.toString()) }
                        feed.send(presentNs)
                    }
                } finally {
                    feed.close()
                    releaseBuffers()
                }
            } else {
                val target = attach(input)
                try {
                    eachFrame { k, presentNs -> exportCheck(render(target, exportFrameTimeMs(s.fps, k), presentNs)) { txt(R.string.export_error_draw_frame, k.toString()) } }
                } finally {
                    detach(target)
                }
            }
        }
        runInterruptible(Dispatchers.IO) { workers.forEach { it.join() } }
        failure.get()?.let { throw it }
        mux.finish()
        if (s.container == Container.Mov) markQuickTime(out)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            stop.set(true)
            videoDone.set(true)
            workers.forEach { it.join() }
            runCatching { encoder.stop() }; encoder.release(); surface?.release()
            audioEncoder?.let { runCatching { it.stop() }; it.release() }
            mux.release()
            (audio as? java.io.Closeable)?.close()
        }
    }
    progress(1f)
}

internal fun fixedBt601(info: MediaCodecInfo): Boolean = Build.VERSION.SDK_INT <= 30 && !info.hardware

internal fun drain(codec: MediaCodec, mux: Mux, stop: AtomicBoolean, ptsShift: Long,
                  audioDelay: AtomicInteger? = null, totalUs: Long = Long.MAX_VALUE, trace: Boolean = false, rate: Int = ExportAudio.SAMPLE_RATE,
                  zeroStart: Boolean = false) {
    var shift = ptsShift
    var first = !zeroStart
    val audioTime = audioDelay?.let { AacTimestamps(rate = rate, negative = mux.negativeTimes) }
    val info = MediaCodec.BufferInfo()
    var track = -1
    while (!stop.get()) {
        val index = codec.dequeueOutputBuffer(info, 10_000)
        when {
            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val format = codec.outputFormat
                if (audioDelay != null) {
                    val frames = aacDelayFrames(format.intOr(MediaFormat.KEY_ENCODER_DELAY, -1))
                    audioDelay.set(frames)
                    audioTime?.delayFrames = frames
                    if (trace) android.util.Log.i("AMAac", "delay=$frames format=$format")
                    shift = frames * 1_000_000L / rate
                    format.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
                    format.setInteger(PrimingKey, frames)
                }
                track = mux.addTrack(format)
            }
            index >= 0 -> {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (!first) { first = true; shift = info.presentationTimeUs }
                    if (trace) android.util.Log.i("AMAac", "packet pts=${info.presentationTimeUs} shift=$shift size=${info.size}")
                    val timestamp = if (audioTime != null) audioTime.map(info.presentationTimeUs)
                        else (info.presentationTimeUs - shift).takeIf { it >= 0 }
                    if (timestamp != null && timestamp < totalUs) {
                        info.presentationTimeUs = timestamp
                        mux.write(track, codec.getOutputBuffer(index)!!, info)
                    }
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    if (track >= 0) mux.end(track)
                    return
                }
            }
        }
    }
}

internal fun feedAudio(codec: MediaCodec, mix: AudioMix, totalUs: Long, stop: AtomicBoolean, delay: AtomicInteger,
                       rate: Int = ExportAudio.SAMPLE_RATE, channels: Int = ExportAudio.CHANNELS, onFed: (Long) -> Unit = {}) {
    val totalFrames = totalUs * rate / 1_000_000
    var fed = 0L
    fun queue(flags: Int, pcm: ShortArray, from: Int): Int {
        while (!stop.get()) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) continue
            val buffer = codec.getInputBuffer(index)!!.apply { clear(); order(ByteOrder.LITTLE_ENDIAN) }
            val n = minOf(pcm.size - from, buffer.remaining() / 2) / channels * channels
            if (n > 0) buffer.asShortBuffer().put(pcm, from, n)
            codec.queueInputBuffer(index, 0, n * 2, fed * 1_000_000 / rate, flags)
            fed += n / channels
            onFed(fed)
            return n
        }
        return 0
    }
    while (fed < aacInputFrames(totalUs, delay.get(), rate) && !stop.get()) {
        val want = minOf(rate / 2L, aacInputFrames(totalUs, delay.get(), rate) - fed).toInt()
        val real = minOf(want.toLong(), (totalFrames - fed).coerceAtLeast(0)).toInt()
        val pcm = if (real == 0) ShortArray(want * channels)
            else toChannels(mix(fed * 1_000_000 / rate, (fed + real) * 1_000_000 / rate), channels).copyOf(want * channels)
        var offset = 0
        while (offset < pcm.size && !stop.get()) offset += queue(0, pcm, offset)
    }
    queue(MediaCodec.BUFFER_FLAG_END_OF_STREAM, ShortArray(0), 0)
}

internal fun toChannels(stereo: ShortArray, channels: Int): ShortArray =
    if (channels != 1) stereo else ShortArray(stereo.size / 2) { ((stereo[2 * it] + stereo[2 * it + 1]) / 2).toShort() }

internal fun createAudioEncoder(a: AudioSettings): MediaCodec =
    startEncoder(MediaFormat.createAudioFormat(a.codec.mime, a.effectiveRate, a.channels).apply {
        if (a.codec == AudioCodec.Aac) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, a.bitrateKbps * 1000)
    }, a.codec.label)

internal fun startEncoder(format: MediaFormat, label: String): MediaCodec {
    val mime = format.getString(MediaFormat.KEY_MIME)!!
    val names = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && !it.alias && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) } }.map { it.name }
    if (names.isEmpty()) throw ExportError(txt(R.string.export_support_no_encoder, label))
    for (name in names) {
        val codec = try { MediaCodec.createByCodecName(name) } catch (e: Exception) { Log.w("AMExport", "cannot create $name", e); continue }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            return codec
        } catch (e: Exception) {
            Log.w("AMExport", "$name refused $format", e)
            codec.release()
        }
    }
    throw ExportError(txt(R.string.export_error_audio_encoder, label))
}

internal fun exportAacForTest(file: File, totalUs: Long) {
    val stop = AtomicBoolean()
    val failure = AtomicReference<Throwable>()
    val delay = AtomicInteger(aacDelayFrames(null))
    val codec = createAudioEncoder(AudioSettings())
    val mux = try { Mux(MuxerSink(file.path), 1) { failure.compareAndSet(null, it); stop.set(true) } }
        catch (t: Throwable) { codec.stop(); codec.release(); throw t }
    val output = thread(name = "am-aac-check") {
        try { drain(codec, mux, stop, 0, delay, totalUs, true) }
        catch (t: Throwable) { failure.compareAndSet(null, t); stop.set(true) }
    }
    try {
        feedAudio(codec, { from, to ->
            val frames = ((to - from) * ExportAudio.SAMPLE_RATE / 1_000_000).toInt()
            ShortArray(frames * ExportAudio.CHANNELS) { index ->
                val t = from / 1e6 + index / ExportAudio.CHANNELS.toDouble() / ExportAudio.SAMPLE_RATE
                if (t < 0.01 || t >= totalUs / 1e6 - 0.01) (10000 * kotlin.math.sin(t * 2 * Math.PI * 440)).toInt().toShort() else 0
            }
        }, totalUs, stop, delay)
        output.join()
        failure.get()?.let { throw it }
        mux.finish()
    } finally {
        stop.set(true)
        output.join()
        runCatching { codec.stop() }
        codec.release()
        mux.release()
    }
}