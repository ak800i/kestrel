package dev.kestrel.testapp

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** The one [TouchPrompt] of this app's process, which [TouchPromptReceiver] drives and [TouchPromptActivity] shows. */
object TouchPrompts {
    val current = TouchPrompt { SystemClock.uptimeMillis() }
}

/**
 * The screen of a real-touch step (plan 9C): the task's own screen while the owner's finger is tested, so that his touch
 * lands on the screen that Kestrel's task works on, as any app's screen. It shows [TouchPrompt]'s words in large letters,
 * with the countdown, and the button TAP HERE for a step that asks for a tap of a button. It counts every touch that starts
 * on it, and passes each one on unchanged.
 */
class TouchPromptActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var big: TextView
    private lateinit var small: TextView
    private lateinit var countdown: TextView
    private val tick = object : Runnable {
        override fun run() {
            show()
            handler.postDelayed(this, TICK_MILLIS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = fixturePage("Real touch")
        big = TextView(this).apply {
            textSize = 56f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        countdown = TextView(this).apply {
            textSize = 96f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFFC62828.toInt())
            gravity = Gravity.CENTER
        }
        small = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
        }
        val fill = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT) }
        page.addView(big, fill())
        page.addView(countdown, fill())
        page.addView(small, fill())
        // Its click is the app's own click, which Kestrel's OwnerSignal reads on branch B of D19; it changes nothing.
        page.addView(Button(this).apply { text = "Tap here"; setOnClickListener { } }, fill())
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) TouchPrompts.current.touched()
        return super.dispatchTouchEvent(event)
    }

    private fun show() {
        val prompt = TouchPrompts.current
        val (words, line) = prompt.words()
        if (big.text != words) big.text = words
        big.setTextColor(tone(prompt.phase))
        if (small.text != line) small.text = line
        val left = prompt.secondsLeft()?.takeIf { it > 0 }?.toString().orEmpty()
        if (countdown.text != left) countdown.text = left
    }

    // Red while he must touch, green for a touch that Kestrel acted on, and dark grey otherwise.
    private fun tone(phase: TouchPrompt.Phase): Int = when {
        phase is TouchPrompt.Phase.Armed -> 0xFFC62828.toInt()
        phase is TouchPrompt.Phase.Finished && phase.outcome == TouchPrompt.Outcome.ACTED -> 0xFF2E7D32.toInt()
        else -> 0xFF424242.toInt()
    }

    private companion object {
        const val TICK_MILLIS = 200L
    }
}

/**
 * Drives the real-touch screen: `--es do arm --es target screen|button --ei seconds <n>` shows TOUCH NOW with its
 * countdown, `--es do finish --es outcome acted|not-acted|no-touch` shows the result, `--es do reset` says to wait again,
 * and `--es do state` changes nothing. Each answers [TouchPrompt.reply] as its result data, or `failed` with
 * [Activity.RESULT_CANCELED] for an order that it cannot take. Only a sender that holds DUMP, such as
 * `adb shell am broadcast`, reaches it.
 */
class TouchPromptReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prompt = TouchPrompts.current
        val taken = when (intent.getStringExtra(EXTRA_DO)) {
            "arm" -> TouchPrompt.Target.of(intent.getStringExtra(EXTRA_TARGET))?.let { target ->
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 0)
                if (seconds < TouchPrompt.MIN_SECONDS) null else prompt.arm(target, seconds)
            }
            "finish" -> TouchPrompt.Outcome.of(intent.getStringExtra(EXTRA_OUTCOME))?.let(prompt::finish)
            "reset" -> prompt.reset()
            "state" -> Unit
            else -> null
        }
        if (taken == null) setResult(Activity.RESULT_CANCELED, "failed", null) else setResult(Activity.RESULT_OK, prompt.reply(), null)
    }

    private companion object {
        const val EXTRA_DO = "do"
        const val EXTRA_TARGET = "target"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_OUTCOME = "outcome"
    }
}
