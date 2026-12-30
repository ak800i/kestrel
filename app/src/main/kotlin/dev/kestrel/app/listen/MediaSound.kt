package dev.kestrel.app.listen

import android.app.Activity
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The quiet notification that offers Android's question for the phone's sound with one tap. */
internal interface SoundOffer {
    /** Offers it, and says that the filter doesn't work without it. */
    fun show()

    fun clear()
}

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

    /**
     * Follows what the offer depends on, in [scope] on the main thread: the switch [filter], [kestrelOn], whose service the
     * consent needs, and what the microphone does [now].
     */
    fun follow(scope: CoroutineScope, filter: Flow<Boolean>, kestrelOn: Flow<Boolean>, now: Flow<HearingNow>) {
        scope.launch {
            combine(filter, kestrelOn, now.map { it.plays }.distinctUntilChanged(), consent.given) { filter, on, plays, given ->
                Need(filter && on, on, plays && !given)
            }
                .distinctUntilChanged()
                .collect(::update)
        }
    }

    private fun update(need: Need) {
        val ended = wanted && !need.wanted
        on = need.on
        wanted = need.wanted
        if (ended) consent.end()
        if (!need.wanted) {
            offered = false
            offer.clear()
        } else if (consent.given.value) {
            offered = false
            offer.clear()
        } else if (need.missing && !offered) {
            show()
        }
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
        if (!given && on) show()
    }

    /** Android or the owner ended the capture: from the status bar, for example. */
    fun lost() = show()

    private data class Need(val wanted: Boolean, val on: Boolean, val missing: Boolean)
}
