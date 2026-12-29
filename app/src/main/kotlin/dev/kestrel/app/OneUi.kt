package dev.kestrel.app

import android.os.Build

/** Samsung's One UI, which every Samsung phone with Kestrel's Android versions runs. */
internal object OneUi {
    val here: Boolean get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
}
