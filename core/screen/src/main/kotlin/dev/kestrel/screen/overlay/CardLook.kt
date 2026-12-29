package dev.kestrel.screen.overlay

import android.content.Context
import android.view.ContextThemeWrapper

/**
 * The question card's look in Android's light or dark mode now (spec 9.4): one theme gives its [background], its texts and its
 * buttons, whose views [context] makes, so that they always fit each other. A new card reads the mode anew.
 */
internal class CardLook private constructor(val context: Context) {
    val background: Int = color(android.R.attr.colorBackgroundFloating)
    val text: Int = color(android.R.attr.textColorPrimary)
    val quietText: Int = color(android.R.attr.textColorSecondary)

    private fun color(attribute: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attribute))
        return try {
            checkNotNull(values.getColorStateList(0)) { "The card's theme has the colour" }.defaultColor
        } finally {
            values.recycle()
        }
    }

    companion object {
        fun of(context: Context): CardLook {
            val night = context.resources.configuration.isNightModeActive
            return CardLook(ContextThemeWrapper(context, if (night) android.R.style.Theme_Material else android.R.style.Theme_Material_Light))
        }
    }
}
