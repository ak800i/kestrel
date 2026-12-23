package dev.kestrel.screen.act

import dev.kestrel.screen.model.ScrollMotion

internal class ScrollTrace(private val travel: Int) {
    private var last: ScrollMotion? = null
    private var invalid = false

    @Synchronized
    fun record(delta: Int, count: Int, first: Int, end: Int) {
        val old = last
        val pixels = (old?.delta ?: 0).toLong() + delta
        val noRange = first == -1 && end == -1
        if (delta < 0 || pixels > Int.MAX_VALUE || (!noRange && (first < 0 || first > end || end >= count)) ||
            (old != null && (count != old.count || first < old.first || end < old.last))
        ) {
            invalid = true
        }
        last = ScrollMotion(pixels.toInt(), travel, count, first, end)
    }

    @Synchronized
    fun motion(): ScrollMotion? = last?.takeUnless { invalid }
}
