package dev.kestrel.app.listen

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import dev.kestrel.app.KestrelApplication

/**
 * Asks Android for the phone's own sound (design spec, section 8.11): a transparent activity that only shows Android's
 * question and passes the answer on. Only the owner's tap starts it, on the page "Hearing you over music" or on the
 * notification that offers it.
 */
class MediaSoundActivity : ComponentActivity() {
    private val sound: MediaSound get() = (application as KestrelApplication).graph.overSound.mediaSound

    private val question = registerForActivityResult(StartActivityForResult()) { answer ->
        sound.answered(answer.resultCode, answer.data)
        finishAndRemoveTask()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After a configuration change, Android gives the answer to this instance; asking again would show it twice.
        if (savedInstanceState != null) return
        val ask = sound.question()
        if (ask == null) {
            finishAndRemoveTask()
            return
        }
        try {
            question.launch(ask)
        } catch (e: ActivityNotFoundException) {
            // A phone without this question.
            sound.answered(RESULT_CANCELED, null)
            finishAndRemoveTask()
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, MediaSoundActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun pending(context: Context): PendingIntent = PendingIntent.getActivity(context, 0, intent(context), PendingIntent.FLAG_IMMUTABLE)
    }
}
