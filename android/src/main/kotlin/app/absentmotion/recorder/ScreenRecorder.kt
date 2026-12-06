package app.absentmotion.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.compose.ui.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.absentmotion.library.AppSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Recording size: the app content scaled so its short side matches the
 *  chosen tier (0 = native content size). Always even dimensions for H.264. */
internal fun recorderSize(contentW: Int, contentH: Int, tierShortSide: Int): Pair<Int, Int> {
    fun even(v: Float) = ((v / 2).toInt().coerceAtLeast(8)) * 2
    if (contentW <= 0 || contentH <= 0) return 720 to 1280
    if (tierShortSide <= 0) return even(contentW.toFloat()) to even(contentH.toFloat())
    val short = minOf(contentW, contentH)
    val scale = if (tierShortSide >= short) 1f else tierShortSide.toFloat() / short
    return even(contentW * scale) to even(contentH * scale)
}

/** Consent result + content metrics handed from the settings screen to the service. */
object ScreenRecorderHolder {
    @Volatile var projection: MediaProjection? = null
    @Volatile var contentWidth = 0
    @Volatile var contentHeight = 0
    @Volatile var densityDpi = 0
}

object ScreenRecorderState {
    val recording = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
}

class ScreenRecorderService : Service() {
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var callback: MediaProjection.Callback? = null
    private var uri: Uri? = null
    private var fd: ParcelFileDescriptor? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRecording()
                stopSelf()
            }
            else -> if (!started) startRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        val projection = ScreenRecorderHolder.projection ?: run { stopSelf(); return }
        started = true
        val settings = AppSettings(applicationContext)
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) {
            try { startForeground(NOTIF_ID, notification) } catch (_: Exception) { }
        }
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                stopRecording()
                stopSelf()
            }
        }
        callback = cb
        projection.registerCallback(cb, Handler(Looper.getMainLooper()))
        try {
            val (w, h) = recorderSize(ScreenRecorderHolder.contentWidth, ScreenRecorderHolder.contentHeight, settings.recorderResolution)
            val values = ContentValues().apply {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                put(MediaStore.Video.Media.DISPLAY_NAME, "screen-recording-$stamp.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Schnitt")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val outUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("media store insert failed")
            uri = outUri
            val descriptor = contentResolver.openFileDescriptor(outUri, "w")
                ?: throw IllegalStateException("media store fd failed")
            fd = descriptor
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            recorder = rec
            if (settings.recorderAudio) rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setOutputFile(descriptor.fileDescriptor)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(w, h)
            rec.setVideoFrameRate(settings.recorderFps.coerceIn(1, 120))
            rec.setVideoEncodingBitRate((settings.recorderBitrateMbps.coerceIn(1, 25) * 1_000_000))
            if (settings.recorderAudio) {
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioSamplingRate(44100)
                rec.setAudioEncodingBitRate(128_000)
            }
            rec.prepare()
            val dpi = ScreenRecorderHolder.densityDpi.takeIf { it > 0 } ?: resources.displayMetrics.densityDpi
            // OWN_CONTENT_ONLY mirrors just this app's windows, so the system
            // status bar and navigation buttons never enter the recording.
            display = try {
                projection.createVirtualDisplay(
                    "schnitt-recorder", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                    rec.surface, null, null,
                )
            } catch (_: Exception) {
                projection.createVirtualDisplay(
                    "schnitt-recorder", w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    rec.surface, null, null,
                )
            }
            rec.start()
            ScreenRecorderState.recording.value = true
            ScreenRecorderState.message.value = null
        } catch (e: Exception) {
            ScreenRecorderState.message.value = "Couldn't start recording: ${e.message ?: e.javaClass.simpleName}"
            stopRecording(failed = true)
            stopSelf()
        }
    }

    private fun stopRecording(failed: Boolean = false) {
        if (!started && recorder == null) return
        started = false
        ScreenRecorderState.recording.value = false
        try { recorder?.stop() } catch (_: Exception) { }
        try { display?.release() } catch (_: Exception) { }
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        display = null
        val outUri = uri
        try { fd?.close() } catch (_: Exception) { }
        fd = null
        uri = null
        val proj = ScreenRecorderHolder.projection
        try { callback?.let { proj?.unregisterCallback(it) } } catch (_: Exception) { }
        callback = null
        try { proj?.stop() } catch (_: Exception) { }
        ScreenRecorderHolder.projection = null
        if (outUri != null) {
            try {
                if (failed) {
                    contentResolver.delete(outUri, null, null)
                } else if (Build.VERSION.SDK_INT >= 29) {
                    val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(outUri, done, null, null)
                    ScreenRecorderState.message.value = "Saved to Movies/Schnitt"
                }
            } catch (_: Exception) { }
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this, 7,
            Intent(this, ScreenRecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Schnitt is recording")
            .setContentText("Screen recording in progress")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "app.absentmotion.recorder.START"
        const val ACTION_STOP = "app.absentmotion.recorder.STOP"
        private const val CHANNEL_ID = "screen-recorder"
        private const val NOTIF_ID = 4217

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ScreenRecorderService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ScreenRecorderService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** Five-second countdown overlay shown just before recording begins. */
class RecorderCountdownActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var left by remember { mutableIntStateOf(5) }
            LaunchedEffect(Unit) {
                val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()
                while (left > 0) {
                    runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 180) }
                    runCatching {
                        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                            (getSystemService(VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
                        } else {
                            @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as? Vibrator
                        }
                        if (Build.VERSION.SDK_INT >= 26) {
                            vibrator?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
                        } else {
                            @Suppress("DEPRECATION") vibrator?.vibrate(60)
                        }
                    }
                    delay(1000)
                    left--
                }
                runCatching { tone?.release() }
                ScreenRecorderService.start(this@RecorderCountdownActivity)
                finish()
            }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$left", color = Color.White, fontSize = 120.sp, fontWeight = FontWeight.Bold)
                    Text("Recording starts…", color = Color.White, fontSize = 18.sp)
                    Spacer(Modifier.height(24.dp))
                    Text(
                        "Cancel", color = Color.White, fontSize = 16.sp,
                        modifier = Modifier.clickable { finish() }.padding(16.dp),
                    )
                }
            }
        }
    }
}
