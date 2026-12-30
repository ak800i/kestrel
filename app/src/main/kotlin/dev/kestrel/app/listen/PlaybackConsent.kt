package dev.kestrel.app.listen

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.kestrel.voice.listen.PlaybackCapture
import dev.kestrel.voice.listen.PlayedSound
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The owner's consent to take the phone's own sound for the filter (design spec, section 8.11). */
internal interface SoundConsent {
    /** Whether Android lets Kestrel take the sound now. */
    val given: StateFlow<Boolean>

    /** Starts taking the sound. Throws when Android refuses it. The caller closes it. */
    fun open(): PlayedSound
}

/** [SoundConsent] with what gives and ends it. The main thread alone calls these. */
internal interface OwnersConsent : SoundConsent {
    /** Android's question. */
    fun question(): Intent

    /** The owner said yes: [result] and [data] are Android's answer. Returns whether Kestrel can take the sound now. */
    fun accept(result: Int, data: Intent): Boolean

    /** Gives the consent back. */
    fun end()
}

/**
 * [OwnersConsent] through Android's screen-sharing consent, the only one that Android has for the sound of other apps
 * ([MediaProjection]). Kestrel uses it for the sound alone: it never makes the virtual display that would show it the screen,
 * which the audit checks (section 13.2), and because of that Android does not end it at the lock screen.
 *
 * Android's question opens only through [MediaSoundActivity], at the owner's tap. One yes lasts until he stops it, turns the
 * filter or Kestrel off, or Android ends it, and Android wants a new yes after that. While it lasts, ListeningService runs as a
 * service of the type mediaProjection too ([share]), without which Android gives no sound; so without that service there is no
 * consent. [lost] is called when Android or the owner ended it. The main thread alone calls the functions, except [open].
 */
internal class PlaybackConsent(
    private val context: Context,
    private val share: (Boolean) -> Boolean,
    private val report: (String, Throwable) -> Unit,
    private val lost: () -> Unit,
) : OwnersConsent {
    private val manager by lazy { context.getSystemService(MediaProjectionManager::class.java) }
    private val current = MutableStateFlow(false)
    override val given: StateFlow<Boolean> = current.asStateFlow()

    @Volatile
    private var projection: MediaProjection? = null

    // It offers the whole screen only, because the sound of one app alone would be the wrong one.
    override fun question(): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    } else {
        manager.createScreenCaptureIntent()
    }

    override fun accept(result: Int, data: Intent): Boolean {
        end()
        if (!share(true)) return false
        val granted = try {
            manager.getMediaProjection(result, data)
        } catch (e: RuntimeException) {
            // A SecurityException for a consent that Android no longer takes, or an IllegalStateException.
            report("Taking the phone's sound", e)
            null
        }
        if (granted == null) {
            share(false)
            return false
        }
        granted.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    // The end of an earlier one, or Kestrel's own.
                    if (projection !== granted) return
                    end()
                    lost()
                }
            },
            Handler(Looper.getMainLooper()),
        )
        projection = granted
        current.value = true
        return true
    }

    override fun end() {
        val ending = projection ?: return
        projection = null
        current.value = false
        ending.stop()
        share(false)
    }

    override fun open(): PlayedSound = PlaybackCapture.open(checkNotNull(projection) { "The owner has not allowed the phone's sound" })
}
