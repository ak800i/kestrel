package dev.kestrel.app.customization.screen

import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import dev.kestrel.app.conversation.screen.ScreenGuard

/**
 * Spec 22.3.7 and 22.2.4: every window of the Customizations screen sets `FLAG_SECURE`, so that no screenshot, recording
 * or recent apps' preview holds a file, and is guarded as the conversation screen's are (design 12.2 of sub-project 7).
 */
internal object SecureScreen {
    fun secure(window: Window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ScreenGuard.guard(window.decorView)
    }

    /** The window of the dialog that holds [view], or null outside a dialog. */
    fun dialogWindow(view: View): Window? {
        if (view is DialogWindowProvider) return view.window
        var parent = view.parent
        while (parent != null) {
            if (parent is DialogWindowProvider) return parent.window
            parent = parent.parent
        }
        return null
    }
}

/** Secures the dialog's window that holds this composable: a dialog is a window of its own. */
@Composable
internal fun SecureWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        SecureScreen.dialogWindow(view)?.let(SecureScreen::secure)
        onDispose {}
    }
}
