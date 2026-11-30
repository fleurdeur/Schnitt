package app.absentmotion

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

object ImportHandOff {
    private val waiting = ArrayList<String>()
    private val texts = ArrayList<String>()

    @Synchronized fun give(uris: List<String>) { waiting += uris }

    @Synchronized fun take(): List<String> = waiting.toList().also { waiting.clear() }

    @Synchronized fun giveText(text: String) { if (text.isNotBlank()) texts += text.take(16_384) }

    @Synchronized fun takeText(): List<String> = texts.toList().also { texts.clear() }

    fun start(uris: List<String>, launch: (grant: Boolean) -> Unit) {
        give(uris)
        try {
            try { launch(true) } catch (e: SecurityException) { launch(false) }
        } catch (t: Throwable) {
            take()
            throw t
        }
    }
}

class ImportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamExtra()).ifEmpty { clipUris().take(1) }
            Intent.ACTION_SEND_MULTIPLE -> streamExtras().ifEmpty { clipUris() }
            Intent.ACTION_VIEW -> listOfNotNull(intent.data).filter { it.scheme == "content" || it.scheme == "file" }
            else -> emptyList()
        }.filterNot(::isOwnPrivateFile)
        val sharedText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                ?: clipText()
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        val open: (Boolean, ClipData?) -> Unit = { grant, clip ->
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .apply { if (grant && clip != null) { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); clipData = clip } },
            )
        }
        if (uris.isEmpty() && !sharedText.isNullOrBlank()) {
            ImportHandOff.giveText(sharedText)
            open(false, null)
        }
        if (uris.isNotEmpty()) {
            val clip = ClipData.newRawUri("import", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            ImportHandOff.start(uris.map { it.toString() }) { grant -> open(grant, clip) }
        }
        finish()
    }

    private fun clipUris(): List<Uri> = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()

    private fun clipText(): String? = intent.clipData?.let { clip ->
        (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).text?.toString() }
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun streamExtras(): List<Uri> = runCatching {
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM).orEmpty().filterIsInstance<Uri>()
    }.getOrDefault(emptyList())

    private fun isOwnPrivateFile(uri: Uri): Boolean {
        if (uri.scheme != "file") return false
        val path = runCatching { java.io.File(uri.path.orEmpty()).canonicalPath }.getOrNull() ?: return true
        return listOf(applicationInfo.dataDir, applicationInfo.deviceProtectedDataDir).any { dir ->
            runCatching { java.io.File(dir).canonicalPath }.getOrNull()?.let { path == it || path.startsWith("$it/") } == true
        }
    }
}
