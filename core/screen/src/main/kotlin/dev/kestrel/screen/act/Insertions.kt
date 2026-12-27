package dev.kestrel.screen.act

import dev.kestrel.screen.read.Labels

/** Where a text goes that is added beside the text that a field holds (design spec, section 11.4). */
internal object Insertions {
    /**
     * The offset in [shown], the field's own text now, at its start ([atStart]) or its end; null when the field no longer
     * holds [held], the value that a snapshot gave ([Labels.value]) and that the caller decided on.
     */
    fun offset(shown: String, held: String, atStart: Boolean): Int? = when {
        Labels.value(shown).orEmpty() != held -> null
        atStart -> 0
        else -> shown.length
    }
}
