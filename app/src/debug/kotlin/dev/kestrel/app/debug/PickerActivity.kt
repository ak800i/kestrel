package dev.kestrel.app.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.kestrel.app.customization.folder.ChooseFolder
import dev.kestrel.customization.folder.PickResult
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * The folder picker for the device tests and the evaluation's sessions (plan 8D), in debug builds only: it opens
 * Android's picker through [ChooseFolder] at `--es initial`, and runs the consumer of the request `--es request`, which
 * [DebugPicks] holds, with the result (null when it was cancelled) before it finishes, because the pick's transient grant
 * lasts only while the receiving activity runs (B76) and the consumer's checks take the persistable grant from it. Not
 * exported: Kestrel's own hooks and its device tests start it.
 */
class PickerActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ChooseFolder()) { pick ->
        lifecycleScope.launch {
            try {
                DebugPicks.deliver(intent.getStringExtra(EXTRA_REQUEST).orEmpty(), pick)
            } finally {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) picker.launch(intent.getStringExtra(EXTRA_INITIAL))
    }

    companion object {
        const val EXTRA_REQUEST = "request"
        const val EXTRA_INITIAL = "initial"
    }
}

/** What runs with each pick that [PickerActivity] gets, by its request, once. */
object DebugPicks {
    private val waiting = ConcurrentHashMap<String, suspend (PickResult?) -> Unit>()

    fun expect(request: String, consumer: suspend (PickResult?) -> Unit) {
        waiting[request] = consumer
    }

    suspend fun deliver(request: String, pick: PickResult?) {
        waiting.remove(request)?.invoke(pick)
    }
}
