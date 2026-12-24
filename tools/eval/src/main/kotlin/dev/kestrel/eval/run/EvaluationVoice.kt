package dev.kestrel.eval.run

import dev.kestrel.eval.device.Clock
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.device.waitUntil
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks
import kotlin.time.Duration.Companion.seconds

/** The selection is durable on the device; a host takes over an interrupted series' selection, never its samples. */
internal class EvaluationVoice(private val hooks: Hooks, private val clock: Clock, private val console: Console) {
    private var sessionStart: Sample? = null
    private var runStart: Sample? = null

    var summary = VoiceFinding.UNKNOWN
        private set

    fun acquire(restores: Restores, beforeRelease: () -> Unit = {}) {
        val initial = quietly { hooks.evaluationClip() }
        if (initial == null || initial["selected"] !in setOf("own", "clip", SILENT)) {
            throw Refusal("Kestrel cannot verify the evaluation microphone; install the current debug build.")
        }
        // These are the silent source's counters even while it is idle. Its first frames precede engine readiness.
        sessionStart = counters(initial)
        val what = "Kestrel's own microphone"
        val byHand = "Run the evaluation's voice-clip clear hook as described in docs/evaluation.md."
        restores.push(what, byHand) {
            beforeRelease()
            hooks.evaluationClip(quiet = false)
            await("own")
            console.line("evaluation-microphone restored=own")
        }
        restores.push("the evaluation's voice observation", "None: this observation is read only.") {
            summary = report("session", sessionStart)
        }
        restores.change(what, byHand) { hooks.evaluationClip(quiet = true) }
        await(SILENT)
        console.line("evaluation-microphone active=silent")
    }

    fun waitSilent() {
        await(SILENT)
    }

    fun beforeRun() {
        runStart = counters(await(SILENT))
    }

    fun afterRun(number: Int) {
        report("run=$number", runStart)
    }

    private fun await(wanted: String): HookAnswer {
        var sample: HookAnswer? = null
        val ready = clock.waitUntil(120.seconds, 1.seconds) { deadline ->
            sample = unlessLost { hooks.until(deadline).evaluationClip() }
            sample?.let {
                it["selected"] == wanted && when {
                    wanted == SILENT -> it["mode"] == "listening" && it["active"] == wanted && it["session"] == "ready"
                    it["mode"] == "off" -> it["active"] == "none" && it["session"] == "closed"
                    else -> it["active"] == wanted && it["session"] == "ready"
                }
            } == true
        }
        if (!ready) throw Refusal("Kestrel did not confirm the $wanted microphone within 120 s.")
        return checkNotNull(sample)
    }

    private fun report(window: String, before: Sample?): VoiceFinding {
        val after = quietly { hooks.evaluationClip() }?.takeIf { it["selected"] == SILENT && it["active"] == SILENT }?.let(::counters)
        val finding = after?.since(before) ?: VoiceFinding.UNKNOWN
        val source = if (after != null) SILENT else "unknown"
        console.line("evaluation-voice $window input=$source keyword=${finding.keyword.name.lowercase()} start=${finding.start.name.lowercase()}")
        return finding
    }

    private class Sample(val epoch: String?, val frames: Long?, val hits: Long?, val starts: Long?) {
        fun since(before: Sample?): VoiceFinding {
            if (epoch == null || before == null || epoch != before.epoch || frames == null || before.frames == null || frames <= before.frames) return VoiceFinding.UNKNOWN
            fun signal(first: Long?, last: Long?): VoiceSignal = when {
                first == null || last == null || last < first -> VoiceSignal.UNKNOWN
                first == last -> VoiceSignal.NO
                else -> VoiceSignal.YES
            }
            return VoiceFinding(signal(before.hits, hits), signal(before.starts, starts))
        }
    }

    private companion object {
        const val SILENT = "silent"
        val EPOCH = Regex("[0-9a-f]+")

        fun counters(answer: HookAnswer): Sample {
            fun count(field: String) = answer[field]?.toLongOrNull()?.takeIf { it >= 0 }
            return Sample(answer["epoch"]?.takeIf(EPOCH::matches), count("frames"), count("hits"), count("starts"))
        }
    }
}
