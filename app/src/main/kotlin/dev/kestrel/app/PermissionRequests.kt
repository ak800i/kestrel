package dev.kestrel.app

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions

/**
 * Asks Android for permissions from [activity], which makes it before it starts, and calls [onAnswer] after each answer.
 * [openSettings] opens the app's settings, where the owner allows what Android no longer asks for.
 */
internal class PermissionRequests(private val activity: ComponentActivity, private val onAnswer: () -> Unit, private val openSettings: () -> Unit) {
    /** The permissions that were missing when the request started, and for which Android would show no explanation. */
    private var missingWithoutRationale = emptySet<String>()

    // After two refusals Android no longer shows its dialog. If a missing permission had no explanation both before and
    // after the request, Android showed no dialog for it, and the owner allows it in the app's settings instead.
    private val launcher = activity.registerForActivityResult(RequestMultiplePermissions()) { results ->
        onAnswer()
        val noDialog = results.any { (permission, granted) ->
            !granted && permission in missingWithoutRationale && !activity.shouldShowRequestPermissionRationale(permission)
        }
        if (noDialog) openSettings()
    }

    /** Asks for [wanted] after a tap on a button for them. */
    fun ask(vararg wanted: String) {
        missingWithoutRationale = wanted.filter { missing(it) && !activity.shouldShowRequestPermissionRationale(it) }.toSet()
        launcher.launch(arrayOf(*wanted))
    }

    /**
     * Asks for [permission] beside another choice of the owner's, such as a switch: never again after a refusal, and never
     * by the app's settings, which the owner did not ask for.
     */
    fun askOnce(permission: String) {
        // Android offers an explanation only after a refusal.
        if (activity.shouldShowRequestPermissionRationale(permission)) return
        missingWithoutRationale = emptySet()
        launcher.launch(arrayOf(permission))
    }

    private fun missing(permission: String) = activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
}
