package dev.kestrel.app.debug

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.customization.folder.ChooseFolder
import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * The folder picker for the device tests and the evaluation's sessions (plan 8D), in debug builds only. Android blocks an
 * activity that a hook would start from the background (plan 8D's amendment of 2026-12-02), so a session's hook only
 * records its request in [DebugPicks] and answers its generation, and adb's shell starts this activity with
 * `--es request` and `--es generation`, and the generation as the intent's identity (`-i`); the device tests start it
 * from their own process the same way ([intent]). It is
 * exported only to callers that hold DUMP, in practice adb's shell, and opens Android's picker through [ChooseFolder]
 * only while [DebugPicks] still asks for that request's generation, at the folder that the request names; it finishes at
 * once for any other, such as a late, older or forgotten request. It runs the request's consumer with the result (null
 * when it was cancelled) before it finishes, because the pick's transient grant lasts only while the receiving activity
 * runs (B76) and the consumer's checks take the persistable grant from it.
 */
class PickerActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ChooseFolder()) { pick ->
        lifecycleScope.launch {
            try {
                // A consumer's failure is reported by its classes only, and never ends Kestrel's process.
                DebugPicks.deliver(request(), generation(), pick) { error -> (application as KestrelApplication).graph.report(CONSUMER, error) }
            } finally {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val initial = DebugPicks.pending(request(), generation()) ?: return finish()
        picker.launch(initial)
    }

    private fun request(): String = intent.getStringExtra(EXTRA_REQUEST).orEmpty()

    private fun generation(): String = intent.getStringExtra(EXTRA_GENERATION).orEmpty()

    companion object {
        const val EXTRA_REQUEST = "request"
        const val EXTRA_GENERATION = "generation"
        private const val CONSUMER = "A debug folder pick's consumer"

        /**
         * The picker for [asked], started from Kestrel's own process, as the device tests start it. Each pick's start has its
         * generation as its intent's identity, as adb's start of the evaluation's sessions has it (`am start -i`, the
         * SessionFolders of :tools:eval), because Android compares a start with FLAG_ACTIVITY_NEW_TASK with the root intents
         * of the tasks without their extras: a start that equals the previous pick's would only bring that pick's task to
         * the front, also while its activity is finishing, and no picker would open (gate 8H-3).
         */
        fun intent(context: Context, asked: DebugPicks.Asked): Intent =
            Intent(context, PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_REQUEST, asked.request).putExtra(EXTRA_GENERATION, asked.generation)
                .setIdentifier(asked.generation)
    }
}

/**
 * The picks that [PickerActivity] may open, by their requests: each request keeps only its newest generation, with the
 * folder to open at and what runs with its result, once.
 */
object DebugPicks {
    /** A recorded request and its generation, which the starter of [PickerActivity] passes on. toString prints neither. */
    class Asked(val request: String, val generation: String) {
        override fun toString(): String = "Asked"
    }

    private class Waiting(val generation: String, val initial: String, val consumer: suspend (PickResult?) -> Unit)

    private val waiting = ConcurrentHashMap<String, Waiting>()
    private val random = SecureRandom()

    /**
     * Records [request] with a new generation, which replaces an earlier one of the same request, to open the picker at
     * [initial], a folder below the primary storage, and to run [consumer] with its result.
     */
    fun expect(request: String, initial: String, consumer: suspend (PickResult?) -> Unit): Asked {
        val generation = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        waiting[request] = Waiting(generation, initial, consumer)
        return Asked(request, generation)
    }

    /** The folder to open the picker at, while [request] still asks for [generation]; null otherwise. */
    fun pending(request: String, generation: String): String? = waiting[request]?.takeIf { it.generation == generation }?.initial

    /**
     * Runs the consumer of [request] with [pick], once, and only while the request still asks for [generation]. A failure
     * of the consumer goes to [failed] and is never thrown, because the caller is [PickerActivity]'s lifecycle scope,
     * where a throw would end Kestrel's process (the fix round after Task 11, M3); a cancellation is thrown.
     */
    suspend fun deliver(request: String, generation: String, pick: PickResult?, failed: (Throwable) -> Unit) {
        val asked = waiting[request]?.takeIf { it.generation == generation } ?: return
        if (!waiting.remove(request, asked)) return
        try {
            asked.consumer(pick)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
        }
    }

    /**
     * Forgets [request] whatever its generation: the picker no longer opens for it, and a result that returns for it
     * later runs nothing. A session's close calls it before its folder's steps (the fix round after Task 11, M3).
     */
    fun forget(request: String) {
        waiting.remove(request)
    }
}
