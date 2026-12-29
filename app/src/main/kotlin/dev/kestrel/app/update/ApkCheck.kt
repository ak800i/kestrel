package dev.kestrel.app.update

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * What an APK, or the installed Kestrel, says of itself: [signers] are the SHA-256 digests of its signers' certificates, and
 * [abis] those of its native libraries.
 */
internal data class ApkFacts(val packageName: String, val code: Long, val signers: Set<String>, val abis: Set<String>)

/** Why a downloaded APK is no update of the installed Kestrel. */
enum class ApkProblem { UNREADABLE, OTHER_APP, NOT_NEWER, OTHER_SIGNER, OTHER_PHONE }

/**
 * What Kestrel checks of a downloaded APK before Android sees it (D57), after its hash: it is Kestrel, newer than the
 * [installed] one, by the same signer, and with libraries for this phone's ABIs. Android checks the first three again.
 */
internal object ApkCheck {
    fun problem(apk: ApkFacts?, installed: ApkFacts, phoneAbis: List<String>): ApkProblem? = when {
        apk == null -> ApkProblem.UNREADABLE
        apk.packageName != installed.packageName -> ApkProblem.OTHER_APP
        apk.signers.isEmpty() || apk.signers != installed.signers -> ApkProblem.OTHER_SIGNER
        apk.code <= installed.code -> ApkProblem.NOT_NEWER
        phoneAbis.none { it in apk.abis } -> ApkProblem.OTHER_PHONE
        else -> null
    }
}

/** Reads [ApkFacts] through Android's [packages]; both read files, so call them off the main thread. */
internal class ApkFactsReader(private val packages: PackageManager) {
    /** The facts of [file], or null when Android reads no signed app from it. */
    fun read(file: File): ApkFacts? = packages.getPackageArchiveInfo(file.path, SIGNERS)?.let { facts(it, file) }

    fun installed(packageName: String): ApkFacts {
        val info = packages.getPackageInfo(packageName, SIGNERS)
        return facts(info, File(checkNotNull(info.applicationInfo).sourceDir))
    }

    private fun facts(info: PackageInfo, apk: File) = ApkFacts(
        info.packageName,
        info.longVersionCode,
        info.signingInfo?.apkContentsSigners.orEmpty().map { digest(it.toByteArray()) }.toSet(),
        try {
            ZipFile(apk).use { zip -> zip.entries().asSequence().mapNotNull { LIBRARY.matchEntire(it.name)?.groupValues?.get(1) }.toSet() }
        } catch (e: IOException) {
            emptySet()
        },
    )

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val SIGNERS: PackageManager.PackageInfoFlags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val LIBRARY = Regex("lib/([^/]+)/[^/]+\\.so")
    }
}
