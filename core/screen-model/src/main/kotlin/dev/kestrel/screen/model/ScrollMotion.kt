package dev.kestrel.screen.model

/** The list's own vertical scroll during one controlled gesture, in pixels relative to the list. */
data class ScrollMotion(val delta: Int, val travel: Int, val count: Int = -1, val first: Int = -1, val last: Int = -1)
