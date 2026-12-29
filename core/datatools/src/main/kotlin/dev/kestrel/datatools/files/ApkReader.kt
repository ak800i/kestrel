package dev.kestrel.datatools.files

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import dev.kestrel.agent.port.InstalledApp
import java.io.File

/** What an APK says of itself, before anything is installed (D56). */
class ApkFacts(val app: String, val packageName: String, val version: String, val code: Long)

/** Reads APKs and installed apps for `install_apk`, which itself installs nothing (D56). */
interface ApkReader {
    /** What [file] says of itself, or null when Android reads no app from it, as from a damaged file. */
    fun read(file: File): ApkFacts?

    fun installed(packageName: String): InstalledApp?
}

class AndroidApkReader(private val packages: PackageManager) : ApkReader {
    override fun read(file: File): ApkFacts? {
        val info = packages.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(0)) ?: return null
        // Android reads the app's name from the file only when the app's info names that file.
        val app = info.applicationInfo?.apply {
            sourceDir = file.path
            publicSourceDir = file.path
        } ?: return null
        return ApkFacts(app.loadLabel(packages).toString().ifBlank { info.packageName }, info.packageName, version(info), info.longVersionCode)
    }

    override fun installed(packageName: String): InstalledApp? = try {
        packages.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).let { InstalledApp(version(it), it.longVersionCode, it.lastUpdateTime) }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun version(info: PackageInfo): String = info.versionName?.ifBlank { null } ?: info.longVersionCode.toString()

    override fun toString(): String = "AndroidApkReader"
}
