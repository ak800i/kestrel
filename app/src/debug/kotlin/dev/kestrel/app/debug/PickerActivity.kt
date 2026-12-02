package dev.kestrel.app.debug

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.kestrel.app.customization.folder.ChooseFolder
import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * The folder picker for the device tests and the evaluation's sessions (plan 8D), in debug builds only. Android blocks an
 * activity that a hook would start from the background (plan 8D's amendment of 2026-12-02), so a session's hook only
 * records its request in [DebugPicks] and answers its generation, and adb's shell starts this activity with
 * `--es request` and `--es generation`; the device tests start it from their own process the same way ([intent]). It is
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
                DebugPicks.deliver(request(), generation(), pick)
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

        /** The picker for [asked], started from Kestrel's own process, as the device tests start it. */
        fun intent(context: Context, asked: DebugPicks.Asked): Intent =
            Intent(context, PickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_REQUEST, asked.request).putExtra(EXTRA_GENERATION, asked.generation)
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

    /** Runs the consumer of [request] with [pick], once, and only while the request still asks for [generation]. */
    suspend fun deliver(request: String, generation: String, pick: PickResult?) {
        val asked = waiting[request]?.takeIf { it.generation == generation } ?: return
        if (waiting.remove(request, asked)) asked.consumer(pick)
    }
}
