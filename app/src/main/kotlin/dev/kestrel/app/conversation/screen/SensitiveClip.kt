package dev.kestrel.app.conversation.screen

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Copy on the transcript (spec 22.2.4; plan 8B): the owner's own tap puts a block on the clipboard, marked sensitive
 * (`ClipDescription.EXTRA_IS_SENSITIVE`, B78), so that the keyboard's clipboard preview hides it. Nothing else of Kestrel
 * writes the transcript to the clipboard.
 */
internal object SensitiveClip {
    const val LABEL = "Kestrel transcript"

    fun copy(context: Context, text: String) {
        val clip = ClipData.newPlainText(LABEL, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }
}
