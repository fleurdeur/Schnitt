package app.absentmotion.ui.home

import app.absentmotion.platform.versionCodeLong
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import app.absentmotion.platform.Context
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

internal const val VARIANT_KEY = "app.absentmotion.variant"

internal data class ApkFacts(
    val packageName: String, val versionCode: Long, val versionName: String?, val variant: String?,
    val signers: Set<String>, val history: Set<String> = emptySet(), val keys: Set<String> = emptySet(),
)

internal data class InstalledApp(
    val packageName: String, val versionCode: Long, val versionName: String, val variant: String,
    val signers: Set<String>, val keys: Set<String> = emptySet(),
)

internal fun signersMatch(
    installed: Set<String>, current: Set<String>, history: Set<String>,
    installedKeys: Set<String> = emptySet(), currentKeys: Set<String> = emptySet(),
): Boolean {
    if (installed.isEmpty() || current.isEmpty()) return false
    if (current == installed) return true
    if (installed.size == 1 && current.size == 1 && installed.first() in history) return true
    // Some Android versions expose the signer through signatures but drop the
    // signing-info certificate. A certificate can also be renewed while keeping
    // the same key. In both cases the public key is the stable identity.
    return installed.size == 1 && current.size == 1 && installedKeys.size == 1 && currentKeys.size == 1 && installedKeys == currentKeys
}

internal fun judgeApk(apk: ApkFacts?, installed: InstalledApp, version: String): UpdateFailure? {
    apk ?: return UpdateFailure.WrongApp
    if (apk.packageName != installed.packageName) return UpdateFailure.WrongApp
    if (!signersMatch(installed.signers, apk.signers, apk.history, installed.keys, apk.keys)) return UpdateFailure.Signature
    if (apk.variant != installed.variant) return UpdateFailure.WrongApp
    if (apk.versionName != version || apk.versionCode <= installed.versionCode || isNewer(version, installed.versionName) != true) return UpdateFailure.NotNewer
    return null
}

internal fun installedApp(context: Context, versionName: String): InstalledApp? = runCatching {
    val info = packageInfo(context.packageManager, context.packageName)
    val signing = signers(info)
    InstalledApp(context.packageName, info.versionCodeLong, versionName, app.absentmotion.BuildConfig.FLAVOR, signing.current, signing.keys)
}.getOrNull()

internal fun installedSigning(context: Context): Pair<Set<String>, Set<String>>? = runCatching {
    val signing = signers(packageInfo(context.packageManager, context.packageName))
    signing.current to signing.history
}.getOrNull()

internal fun installerOf(context: Context): String? = runCatching {
    if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    else legacyInstaller(context.packageManager, context.packageName)
}.getOrNull()

@Suppress("DEPRECATION")
private fun legacyInstaller(manager: PackageManager, name: String): String? = manager.getInstallerPackageName(name)

internal fun apkFacts(context: Context, file: File): ApkFacts? = runCatching {
    val info = archiveInfo(context.packageManager, file.path) ?: return null
    val signing = signers(info)
    ApkFacts(info.packageName, info.versionCodeLong, info.versionName, info.applicationInfo?.metaData?.getString(VARIANT_KEY), signing.current, signing.history, signing.keys)
}.getOrNull()

private data class Signing(val current: Set<String>, val history: Set<String>, val keys: Set<String>)

private fun signers(info: PackageInfo): Signing {
    val signing = if (Build.VERSION.SDK_INT >= 28) info.signingInfo else null
    if (Build.VERSION.SDK_INT >= 28 && signing != null) {
        val signatures = signing.apkContentsSigners.orEmpty().filterNotNull()
        val current = signatures.map(::fingerprint).toSet()
        val history = if (signing.hasMultipleSigners()) emptySet() else signing.signingCertificateHistory.orEmpty().map(::fingerprint).toSet()
        if (current.isNotEmpty()) return Signing(current, history, signatures.mapNotNull(::keyFingerprint).toSet())
    }
    val legacy = legacySignatures(info)
    return Signing(
        legacy.map(::fingerprint).toSet(), emptySet(),
        legacy.mapNotNull(::keyFingerprint).toSet(),
    )
}

@Suppress("DEPRECATION")
private fun legacySignatures(info: PackageInfo): List<Signature> = info.signatures.orEmpty().filterNotNull()

private fun fingerprint(signature: Signature): String = hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()))

private fun keyFingerprint(signature: Signature): String? = runCatching {
    val certificate = CertificateFactory.getInstance("X.509").generateCertificate(signature.toByteArray().inputStream()) as X509Certificate
    hex(MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded))
}.getOrNull()

@Suppress("DEPRECATION")
private fun packageInfo(manager: PackageManager, name: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= 33) manager.getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong() or PackageManager.GET_SIGNATURES.toLong()))
    else legacyPackageInfo(manager, name)

@Suppress("DEPRECATION")
private fun legacyPackageInfo(manager: PackageManager, name: String): PackageInfo =
    manager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)

@Suppress("DEPRECATION")
private fun archiveInfo(manager: PackageManager, path: String): PackageInfo? =
    if (Build.VERSION.SDK_INT >= 33) {
        manager.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of((PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA).toLong()))
    } else legacyArchiveInfo(manager, path)

@Suppress("DEPRECATION")
private fun legacyArchiveInfo(manager: PackageManager, path: String): PackageInfo? =
    manager.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA)
