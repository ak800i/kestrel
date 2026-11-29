package dev.kestrel.screen.model

/**
 * Which element texts the snapshot measures by the box of their characters (spec 12.6): the texts that could be one
 * group of a card or a JMBG that several texts split, one group of 3 to 6 digits of any script. The redactor's gap rule
 * ([ReadingOrder.adjacent]) needs their own box, because a table's cell or a weighted column fills its column, so the
 * views of a row's cells touch while their texts stand far apart. Asking an app for character locations is one round
 * trip to it for each text, so only these few texts are asked.
 */
object TextBounds {
    private val GROUP = 3..6

    /** Whether the snapshot asks for the box of [text]'s characters. */
    fun wanted(text: String): Boolean {
        val group = text.trim()
        return group.length in GROUP && group.all(Character::isDigit)
    }
}
