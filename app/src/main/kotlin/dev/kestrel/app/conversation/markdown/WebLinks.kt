package dev.kestrel.app.conversation.markdown

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.kestrel.app.R
import dev.kestrel.app.conversation.screen.GuardWindow

/**
 * What a [MarkdownView]'s links do (spec 22.2.5): a link could hide another address, so its tap asks first, and [open] gets
 * the address after the owner's yes. The dialog is a window of its own, guarded as the screen's are.
 */
@Composable
internal fun askedLinks(open: (String) -> Unit): (String) -> Unit {
    var asking by remember { mutableStateOf<String?>(null) }
    asking?.let { address ->
        AlertDialog(
            onDismissRequest = { asking = null },
            text = {
                GuardWindow()
                Text(stringResource(R.string.transcript_open_link, address))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        asking = null
                        open(address)
                    },
                ) { Text(stringResource(R.string.transcript_open)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.conversation_cancel)) } },
        )
    }
    return remember { { address -> asking = address } }
}

/**
 * Opens a web address that the owner confirmed (only http and https reach here, [MarkdownBlocks.isWeb]). Only a browser opens
 * it, as the question said: the selector picks among the browsers, so a verified App Link of another app does not take it.
 * Without a browser, the tap does nothing.
 */
internal fun openInBrowser(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .apply { selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER) }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
