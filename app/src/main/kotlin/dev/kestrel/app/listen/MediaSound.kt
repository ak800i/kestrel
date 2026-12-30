package dev.kestrel.app.listen

import android.app.Activity
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The quiet notification that offers Android's question for the phone's sound with one tap. */
internal interface SoundOffer {
    /** Offers it, and says that the filter doesn't work without it. */
    fun show()

    fun clear()
}

/**
 * What Kestrel needs of the phone's own sound now: whether it is [wanted] at all, and whether the notification [offers] the
 * question for it. One value, so that no moment between two changes offers it by mistake.
 */
internal data class SoundNeed(val wanted: Boolean, val offers: Boolean)

/**
 * When Kestrel asks the owner for the phone's own sound (design spec, section 8.11). Android's question never comes by
 * itself. While the filter is on, Kestrel listens and the phone's loudspeaker plays, but Kestrel may not take the sound, the
 * [offer] asks once, quietly, and a tap on it opens the question. It asks again only when something new happened: he said no,
 * Android or he ended the capture, or Kestrel was off meanwhile. Without a yes Kestrel listens on as without the filter. When he
 * turns the filter on while Kestrel listens, the page opens the question at once, because he asked for it.
 *
 * The main thread calls every function.
 */
internal class MediaSound(
    private val consent: OwnersConsent,
    private val offer: SoundOffer,
) {
    // Whether the owner knows, from an offer that he has seen or dismissed.
    private var offered = false
    private var on = false
    private var wanted = false
    private var had = false

    /** Follows [need] and [kestrelOn], whose service the consent needs, in [scope] on the main thread. */
    fun follow(scope: CoroutineScope, need: Flow<SoundNeed>, kestrelOn: Flow<Boolean>) {
        scope.launch {
            combine(need, kestrelOn, consent.given) { need, on, given -> Need(need.wanted && on, on, need.offers, given) }
                .distinctUntilChanged()
                .collect(::update)
        }
    }
    private fun update(need: Need) {
        val ended = wanted && !need.wanted
        on = need.on
        wanted = need.wanted
        if (ended) {
            consent.end()
            offered = false
            offer.clear()
        } else if (!need.wanted) {
            // With the filter off nothing is touched.
            return
        } else if (need.given) {
            offered = false
            offer.clear()
        } else if (had || (need.offers && !offered)) {
            // The capture ended, from the status bar for example, or the phone plays and Kestrel may not take the sound.
            show()
        }
        had = need.wanted && need.given
    }

    private fun show() {
        offered = true
        offer.show()
    }

    /** Android's question, or null while Kestrel is off, because Android then gives it no sound. */
    fun question(): Intent? = if (on) consent.question() else null

    /** The owner answered Android's question. */
    fun answered(result: Int, data: Intent?) {
        val given = result == Activity.RESULT_OK && data != null && on && consent.accept(result, data)
        if (given || !on) return
        had = false
        show()
    }

    private data class Need(val wanted: Boolean, val on: Boolean, val offers: Boolean, val given: Boolean)
}
