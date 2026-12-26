package dev.kestrel.app.settings

import kotlinx.serialization.Serializable

/**
 * The Advanced page's settings (design D13 of sub-project 6; spec 11.3 and 15). [datamarking] is the owner's choice for
 * "Mark untrusted text", or null while he has made none, so that the default that sub-project 6's evaluation sets
 * ([DATAMARKING_DEFAULT]) reaches every phone where nobody touched the switch, and a choice that he made stays.
 * [dataTools] is "Use data tools" (plan 9B, decision 20): on by default; off, Kestrel works only through the screen and
 * reads and changes nothing through Android's data access (`Capabilities`).
 */
@Serializable
data class AdvancedSettings(val datamarking: Boolean? = null, val dataTools: Boolean = true) {
    /** Whether Kestrel marks untrusted text: the owner's choice, else [DATAMARKING_DEFAULT]. */
    val marking: Boolean get() = datamarking ?: DATAMARKING_DEFAULT

    companion object {
        /** Datamarking's default, which plan 6C set by design D13's rule of sub-project 6: on. */
        const val DATAMARKING_DEFAULT = true
    }
}
