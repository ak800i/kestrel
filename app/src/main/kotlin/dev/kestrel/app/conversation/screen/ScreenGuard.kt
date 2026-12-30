package dev.kestrel.app.conversation.screen

import android.os.Build
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.lifecycleScope
import dev.kestrel.app.R
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Design 12.2 of sub-project 7: a window of Kestrel's conversation screen, and of its Customizations screen (spec 22.3.7),
 * drops a touch that passed through another app's window over it, and from Android 14 only accessibility tools may act on
 * its views, which inherit this from [root].
 */
internal object ScreenGuard {
    fun guard(root: View) {
        root.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) root.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
    }

    /**
     * Spec 22.2.4 and D35: the conversation screen shows screen text and the owner's words, and the Customizations screen
     * (spec 22.3.7) his files, so Android keeps [activity]'s window out of screenshots, screen recordings and casting
     * (`FLAG_SECURE`, B79) unless and as long as the owner's switch says [allowed]. Its picture in the recent apps stays
     * hidden either way. Its dialogs and menus take the flag when they open (Compose's `SecureFlagPolicy.Inherit`), and
     * [GuardWindow] keeps the open ones in step.
     */
    fun secure(activity: ComponentActivity, allowed: StateFlow<Boolean>) {
        activity.window.addFlags(FLAG_SECURE)
        activity.setRecentsScreenshotEnabled(false)
        activity.lifecycleScope.launch {
            allowed.collect { allows -> if (allows) activity.window.clearFlags(FLAG_SECURE) else activity.window.addFlags(FLAG_SECURE) }
        }
    }

    /** Makes the window whose topmost view is [root], once it is shown, [secure] or not. */
    fun set(root: View, secure: Boolean) {
        val params = root.layoutParams as? WindowManager.LayoutParams ?: return
        if (!root.isAttachedToWindow || (params.flags and FLAG_SECURE != 0) == secure) return
        params.flags = if (secure) params.flags or FLAG_SECURE else params.flags and FLAG_SECURE.inv()
        root.context.getSystemService(WindowManager::class.java).updateViewLayout(root, params)
    }
}

/** Whether the owner allows screenshots of the screen around it; null where the screen is not kept out of them. */
internal val LocalScreenshotsAllowed = staticCompositionLocalOf<StateFlow<Boolean>?> { null }

/** Guards the window that holds this composable: a dialog's or a menu's, which are windows of their own (design 12.2). */
@Composable
internal fun GuardWindow() {
    val view = LocalView.current
    val allowed = LocalScreenshotsAllowed.current
    DisposableEffect(view) {
        ScreenGuard.guard(view.rootView)
        onDispose {}
    }
    LaunchedEffect(view, allowed) { allowed?.collect { ScreenGuard.set(view.rootView, secure = !it) } }
}

/**
 * Keeps the window that holds this composable, a field for a key or a password, out of screenshots, recordings and casting
 * while the field is there, whatever the owner's switch says.
 */
@Composable
internal fun SecretWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        val root = view.rootView

        // A page may have several such fields: the last one that goes lets the window go.
        fun count(change: Int) {
            val fields = (root.getTag(R.id.secret_fields) as? Int ?: 0) + change
            root.setTag(R.id.secret_fields, fields)
            ScreenGuard.set(root, secure = fields > 0)
        }
        count(1)
        onDispose { count(-1) }
    }
}
