package dev.kestrel.safety.testing

import java.lang.management.ManagementFactory
import java.lang.management.ThreadMXBean

/**
 * The tests of linear time (spec 12.6: the redactor's pass and the observation take time linear in the screen's size):
 * they compare how the work grows from a size to a larger one, never how long one run takes. The work is measured by the
 * CPU time of the test's own thread, which other processes on a loaded machine do not add to, and a machine that runs
 * slower runs both sizes slower alike, so the ratio stays; a step that grows with the square of the size multiplies it
 * by the sizes' ratio once more, which no slack hides.
 */
object Growth {
    /** How many rounds measure each size; the cheapest round counts, as a pause can only add time. */
    private const val ROUNDS = 3

    /** Each measurement repeats the work until it has taken this much CPU time, far above the clock's granularity. */
    private const val MIN_NANOS = 200_000_000L

    /** How far the ratio may pass the sizes' ratio: caches and the collector make a larger input a little slower. */
    private const val SLACK = 3.0

    /**
     * Fails when [work] for [large] takes more than [SLACK] times the CPU time that a linear growth from [small] would
     * give. [work] runs once for [small] first, so that the JIT has compiled it.
     */
    fun assertLinear(small: Int, large: Int, work: (Int) -> Unit) {
        val threads = ManagementFactory.getThreadMXBean()
        check(threads.isCurrentThreadCpuTimeSupported) { "This JVM cannot measure a thread's CPU time" }
        work(small)
        var smallest = Double.MAX_VALUE
        var largest = Double.MAX_VALUE
        repeat(ROUNDS) {
            smallest = minOf(smallest, perCall(threads, small, work))
            largest = minOf(largest, perCall(threads, large, work))
        }
        val ratio = largest / smallest
        val linear = large.toDouble() / small
        if (ratio > linear * SLACK) {
            throw AssertionError("The work grew %.1f times from %d to %d, a linear growth %.1f times".format(ratio, small, large, linear))
        }
    }

    // The CPU time of one call of [work] for [size], in nanoseconds: the mean of as many calls as take MIN_NANOS.
    private fun perCall(threads: ThreadMXBean, size: Int, work: (Int) -> Unit): Double {
        val started = threads.currentThreadCpuTime
        var calls = 0
        var spent: Long
        do {
            work(size)
            calls++
            spent = threads.currentThreadCpuTime - started
        } while (spent < MIN_NANOS)
        return spent.toDouble() / calls
    }
}
