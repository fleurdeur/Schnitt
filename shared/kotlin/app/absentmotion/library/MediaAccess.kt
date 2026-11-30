package app.absentmotion.library

import app.absentmotion.platform.Context
import java.io.File
import java.net.URI

/** Accepts Android file:///... and the file://C:\... form produced on Windows. */
internal fun fileFromUri(uri: String): File? {
    if (!uri.startsWith("file:", ignoreCase = true)) return null
    var raw = uri.substring(5)
    if (raw.startsWith("//")) raw = raw.substring(2)
    if (raw.contains('?') || raw.contains('#')) return null
    raw = raw.replace('\\', '/')
    raw = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
    return if (raw.startsWith("/") || Regex("^[A-Za-z]:/").containsMatchIn(raw)) File(raw) else null
}

private fun realOrCanonical(file: File): File {
    val path = file.toPath()
    runCatching { path.toRealPath().toFile() }.getOrNull()?.let { return it }
    // A referenced file may not exist yet (for example a render target). Resolve
    // its parent so a symlinked folder still cannot smuggle the path outside.
    val parent = path.parent
    if (parent != null) {
        runCatching { parent.toRealPath() }.getOrNull()?.let { return it.resolve(path.fileName).toFile() }
    }
    return runCatching { file.canonicalFile }.getOrDefault(file)
}

fun openableUri(uri: String): String {
    if (uri.substringBefore(':', "").lowercase() !in OPENABLE_SCHEMES) throw SecurityException("Not a local media address")
    return uri
}

private val OPENABLE_SCHEMES = setOf("content", "file")

internal fun modelFolder(uri: String): File? {
    if (!uri.startsWith("file:", ignoreCase = true)) return null
    return runCatching { File(URI(uri)).canonicalFile.parentFile }.getOrNull()?.takeIf { it.name.startsWith("model-") && it.isDirectory }
}

class MediaAccess private constructor(private val filesDir: File?, private val own: List<File> = emptyList()) {
    fun allows(uri: String): Boolean {
        if (filesDir == null) return true
        return when (uri.substringBefore(':', "").lowercase()) {
            "content" -> uri.startsWith("content://", ignoreCase = true) && uri.substring("content://".length).substringBefore('/').isNotEmpty()
            "file" -> inMediaFolder(filesDir, uri) || own.any { inside(it, uri) } || app.absentmotion.platform.PlatformFeatures.userFiles && !inside(filesDir, uri)
            else -> false
        }
    }

    fun defused(uri: String): String = if (filesDir == null || uri.isEmpty() || uri.startsWith(BLOCKED) || allows(uri)) uri else BLOCKED + uri

    fun imported(uri: String): String = if (filesDir != null && (uri.startsWith("content:", ignoreCase = true) || uri.startsWith("file:", ignoreCase = true))) BLOCKED + uri else defused(uri)

    fun importedFont(font: String): File? {
        if (filesDir == null || !font.startsWith("imported?")) return null
        val name = File(font.substringAfter("name=", "").substringBefore('&')).name.takeIf(::safeSegment) ?: return null
        return File(filesDir, "fonts/imported/$name").takeIf { it.isFile }
    }

    companion object {
        private const val BLOCKED = "blocked-"

        val Unlimited = MediaAccess(null)

        fun forPhone(filesDir: File, vararg own: File?) = MediaAccess(filesDir, own.filterNotNull())

        fun forApp(context: Context): MediaAccess = forPhone(context.filesDir)

        private fun inside(dir: File, uri: String): Boolean = try {
            val base = dir.canonicalFile
            val path = fileFromUri(uri)?.let(::realOrCanonical) ?: return false
            path != base && path.path.startsWith(base.path + File.separator)
        } catch (e: Exception) {
            false
        }

        private fun inMediaFolder(filesDir: File, uri: String): Boolean = try {
            val base = filesDir.canonicalFile
            val file = fileFromUri(uri) ?: return false
            val path = realOrCanonical(file)
            val inside = path.relativeToOrNull(base) ?: return false
            val parts = inside.path.split(File.separatorChar).filter { it.isNotEmpty() }
            when (parts.firstOrNull()) {
                "media" -> parts.size > 1
                "templates" -> parts.size > 3 && parts[2] == "media"
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }
}
