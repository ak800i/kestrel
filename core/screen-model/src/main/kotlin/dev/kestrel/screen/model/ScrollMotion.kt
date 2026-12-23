package dev.kestrel.screen.model

/**
 * A list's own vertical scroll during one measured drag and its settling (spec 11.4): the sum of its scroll events' [delta]
 * in pixels, the drag's length ([travel]), and from its last event the item [count] and the [first] and [last] visible
 * items. [from] and [to] are the list's absolute offset before and after the drag. Each is -1 when the list reports none.
 */
data class ScrollMotion(
    val delta: Int,
    val travel: Int,
    val count: Int = -1,
    val first: Int = -1,
    val last: Int = -1,
    val from: Int = -1,
    val to: Int = -1,
)

/** What one measured drag proves about a list's movement (spec 11.4). */
sealed interface ScrollEvidence {
    /** The list sent no scroll event, so by its own report its content did not move. */
    data object Absent : ScrollEvidence

    /** The events contradict one another, the screen or their timing, so they prove nothing; [why] says how in fixed words. */
    data class Invalid(val why: String) : ScrollEvidence

    data class Valid(val motion: ScrollMotion) : ScrollEvidence
}

/**
 * One measured drag of a list: its [evidence], the screen that the drag started on ([before]), and the settled screen that
 * the evidence describes ([after]), which Kestrel read while the list sent no scroll event. [id] names the drag, so that
 * the next drag can prove that the list did not move in between ([ScrollMeasure.after]).
 */
class MeasuredScroll(val id: Long, val evidence: ScrollEvidence, val before: ScreenSnapshot, val after: ScreenSnapshot) {
    override fun toString(): String = "MeasuredScroll(id=$id, evidence=$evidence)"
}

/** A request to measure a drag of a list. [after] is the drag whose page this one continues, null for a read's first drag. */
data class ScrollMeasure(val after: Long?)
