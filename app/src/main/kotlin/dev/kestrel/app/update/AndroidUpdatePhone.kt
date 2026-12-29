package dev.kestrel.app.update

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import dev.kestrel.app.BuildConfig
import dev.kestrel.app.MainActivity
import dev.kestrel.app.agent.SharedFileProvider
import dev.kestrel.app.download.NetworkKind
import dev.kestrel.app.download.networkKind
import dev.kestrel.app.settings.SettingsPage
import dev.kestrel.datatools.IntentSpecs
import dev.kestrel.datatools.files.FileAccess
import dev.kestrel.datatools.files.FileOffer
import dev.kestrel.safety.AndroidInstaller
import java.io.File

/**
 * The phone as Kestrel's update needs it (D57). [settingsInFront] says whether Kestrel's settings are in front, and
 * [serviceOn] whether its accessibility service runs: only then does Android let Kestrel open a screen over another app.
 */
internal class AndroidUpdatePhone(
    private val context: Context,
    private val settingsInFront: () -> Boolean,
    private val serviceOn: () -> Boolean,
) : UpdatePhone {
    private val packages = context.packageManager
    private val facts = ApkFactsReader(packages)

    override val installed: InstalledKestrel by lazy {
        val apk = facts.installed(context.packageName)
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        InstalledKestrel(
            packages.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
            apk,
            updatable = !debuggable && apk.signers == setOf(BuildConfig.RELEASE_SIGNER),
        )
    }

    override val abis: List<String> = Build.SUPPORTED_ABIS.toList()

    override fun read(apk: File): ApkFacts? = facts.read(apk)

    override fun network(): NetworkKind = networkKind(context)

    override fun mayOpenInstaller(): Boolean = FileAccess(context).installer()

    override fun pageInFront(): Boolean = settingsInFront()

    // A phone on silent or vibrate rings without the sound's mode of a call, which then only Telecom knows.
    override fun inCall(): Boolean = context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL ||
        (
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
                context.getSystemService(TelecomManager::class.java).isInCall
            )

    // As install_apk gives an APK to Android's installer (D56): by a read grant on this one file, and only to the installer.
    override fun openInstaller(apk: File): Boolean {
        if (!mayStart() || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        val view = FileOffer({ SharedFileProvider.address(context, it) }) { null }.view(apk)
        val installer = IntentSpecs.handlers(packages, view).firstOrNull { it in AndroidInstaller.PACKAGES } ?: return false
        context.startActivity(IntentSpecs.toIntent(view.copy(packageName = installer)))
        return true
    }

    override fun openPage() {
        if (mayStart()) context.startActivity(MainActivity.freshIntent(context).putExtra(MainActivity.EXTRA_PAGE, SettingsPage.ABOUT.name))
    }

    private fun mayStart() = settingsInFront() || serviceOn()
}
