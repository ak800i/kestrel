package dev.kestrel.eval.device

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Android's folder picker on kestrel-api37, tapped by the series (main spec 22.9.1 and 18.8, "The owner"; plan 8D): it
 * reads the screen with [UiDump], which writes no file and keeps nothing, and taps with `input tap`,
 * never with Kestrel's own screen-tap, so that Kestrel never presses what grants it a folder. A step's button is the node
 * that has one of its ids and one of its labels, in any letter case; only when no node has both, the label alone finds it.
 * The id alone is never enough: spike S11 found (spec 19.1) that "Use this folder" and the dialog's "Allow" share the id
 * `android:id/button1`. This is the rule of `scripts\lib\Picker.ps1` and of the device tests' `DocumentsPicker`. A screen
 * without the step's button is never tapped. Reading the screen unbinds Kestrel's accessibility service for a moment, so
 * the caller waits for its binding again afterwards.
 */
class DocumentsPicker(private val device: Device, private val clock: Clock) {
    enum class Step(val ids: List<String>, val labels: List<String>) {
        USE(listOf("android:id/button1"), listOf("Use this folder")),
        ALLOW(listOf("android:id/button1"), listOf("Allow")),
    }

    /** Taps "Use this folder" and then "Allow", each when it shows within [timeout]. */
    fun use(timeout: Duration = 20.seconds) {
        tap(Step.USE, timeout)
        tap(Step.ALLOW, timeout)
    }

    /**
     * Leaves the picker that shows within [timeout] with Back, as the owner's cancel does. Back first goes up one folder for
     * each folder that the picker opened below its storage's root (plan 8D, Task 10's device run), so it is pressed, once
     * at a time, until a dump shows the picker's package no more ([closed]), at most [MAX_BACKS] times.
     */
    fun cancel(timeout: Duration = 20.seconds) {
        var picker: String? = null
        if (!clock.waitUntil(timeout, POLL) { deadline -> pickerPackage(dump(deadline)).also { picker = it } != null }) {
            throw IllegalStateException("The picker did not show on ${device.serial} within $timeout.")
        }
        repeat(MAX_BACKS) {
            device.once("input keyevent KEYCODE_BACK")
            if (clock.waitUntil(BACK_WAIT, POLL) { deadline -> closed(dump(deadline), picker!!) }) return
        }
        throw IllegalStateException("The picker on ${device.serial} did not close after $MAX_BACKS presses of Back.")
    }

    private fun tap(step: Step, timeout: Duration) {
        var centre: Pair<Int, Int>? = null
        val shown = clock.waitUntil(timeout, POLL) { deadline ->
            centre = centre(dump(deadline), step)
            centre != null
        }
        val (x, y) = centre.takeIf { shown } ?: throw IllegalStateException("The picker showed no ${step.labels.first()} on ${device.serial} within $timeout.")
        device.once("input tap $x $y")
    }

    private fun dump(deadline: Deadline): UiDump = UiDump.read(device.until(deadline))

    companion object {
        private val POLL = 500.milliseconds
        private val BACK_WAIT = 2.seconds
        private const val MAX_BACKS = 8

        /** The centre of [step]'s button on [screen], or null when the screen does not show it. */
        fun centre(screen: UiDump, step: Step): Pair<Int, Int>? = button(screen, step)?.bounds?.centre

        /** The package of the picker whose "Use this folder" [screen] shows, or null when it shows none. */
        fun pickerPackage(screen: UiDump): String? = button(screen, Step.USE)?.packageName

        /** Whether [screen] is a whole screen with no node of the picker's [pickerPackage]; a failed dump proves nothing. */
        fun closed(screen: UiDump, pickerPackage: String): Boolean = screen.complete && screen.nodes.none { it.packageName == pickerPackage }

        private fun button(screen: UiDump, step: Step): UiNode? {
            val labelled = screen.nodes.filter { node -> node.text != null && step.labels.any { it.equals(node.text, ignoreCase = true) } }
            return labelled.firstOrNull { it.resourceId in step.ids } ?: labelled.firstOrNull()
        }
    }
}
