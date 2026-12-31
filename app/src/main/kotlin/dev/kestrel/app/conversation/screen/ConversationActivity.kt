package dev.kestrel.app.conversation.screen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.MainActivity
import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.screen.CustomizationsActivity
import dev.kestrel.app.setKestrelContent
import dev.kestrel.app.settings.SettingsPage
import dev.kestrel.app.settings.SetupChecklist
import dev.kestrel.app.settings.SetupState
import dev.kestrel.app.settings.SetupStep
import dev.kestrel.app.settings.stepTitle
import dev.kestrel.conversation.model.ConversationId
import kotlinx.coroutines.launch

/**
 * Kestrel's conversation screen (design 10.1 of sub-project 7), the launcher's activity (D20). It holds no conversation
 * state of its own: [ConversationScreenViewModel] keeps the screen's model, and [ConversationApp] draws it and gives the
 * text channel the owner's typed words and buttons. Typed words count as the owner's only from here (design 12.2): the
 * window drops a touch that passed through another app's window, from Android 14 only accessibility tools may act on it,
 * and no intent carries words: "Reply…" names only a question's number ([EXTRA_QUESTION]), which puts the keyboard on the
 * field once, and only while that question is open, the outcome notification's tap names only its conversation's random id
 * ([outcome]), and the Skills tab's "Run" hands its `/name ` over inside Kestrel's process ([ComposerHandoff]; [showOffer]). The screen takes that number from a later intent and keeps the intent
 * that started it as its own, so that no other app's intent, with its words and data, becomes the screen's.
 */
class ConversationActivity : ComponentActivity() {
    private val graph by lazy { (application as KestrelApplication).graph }
    private val screen: ConversationScreenViewModel by viewModels { viewModelFactory { initializer { ConversationScreenViewModel(graph, createSavedStateHandle()) } } }
    private var nextStep by mutableStateOf<SetupStep?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Take the splash from SystemUI instead of letting its window fade over the first tappable frame.
        splashScreen.setOnExitAnimationListener { it.remove() }
        // While this screen is in front, the owner's folder is scanned every minute (spec 22.4.3; plan 8D).
        graph.folderScheduler.watch(lifecycle)
        ScreenGuard.secure(this, graph.screenshotsAllowed)
        ScreenGuard.guard(window.decorView)
        // After a rotation the view model keeps a "Reply…" that the screen has not acted on yet. Reopened from the recent
        // apps, Android gives the screen the task's first intent again, which may be an old "Reply…".
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) opened(intent)
        // A leave that the model asked for while no activity was there, as during a rotation, waits for this one.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { screen.leaves.collect { moveTaskToBack(true) } } }
        setKestrelContent {
            val reviewCount by graph.reviewCount.collectAsState()
            CompositionLocalProvider(LocalScreenshotsAllowed provides graph.screenshotsAllowed) {
                ConversationApp(screen, nextStep?.let(::stepTitle), ::openSettings, ::openPage, ::openCustomizations, reviewCount, ::openReview, ::openReference) {
                    moveTaskToBack(true)
                }
            }
        }
    }

    // singleTask: the launcher, the notifications and "Reply…" bring this screen back with their intent.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened(intent)
    }

    private fun opened(intent: Intent) {
        question(intent)?.let(screen::reply)
        outcomeOf(intent)?.let(screen::openOutcome)
    }

    // Spec 22.4.3: "N changes to review" counts the candidates that wait now, also after a scan while the screen was away.
    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(graph.errors) { graph.refreshReviewCount() }
    }

    override fun onResume() {
        super.onResume()
        screen.inFront(true)
        // The launcher opens this screen, so a grant of READ_PHONE_STATE made outside Kestrel starts the call watch here too.
        graph.phoneStateGrant.check()
        refreshSetup()
    }

    override fun onPause() {
        // A configuration change, such as a rotation, makes the activity again at once: the screen stays in front for its
        // model, which keeps waiting for the goal's service, and the card stays on the screen (review N3).
        if (!isChangingConfigurations) screen.inFront(false)
        super.onPause()
    }

    // Design 12.2: only a question's number, which is no command; any other extra and any data are ignored.
    private fun question(intent: Intent): Int? = intent.extras?.let { extras -> ScreenExtras.question { key -> extras.getInt(key, 0) } }

    private fun openSettings() {
        startActivity(Intent(this, MainActivity::class.java))
    }

    // Spec 22.3.7: the menu's "Customizations", Kestrel's own screen, which is agent-free like the rest of Kestrel's app.
    private fun openCustomizations() {
        CustomizationsActivity.open(this)
    }

    // Spec 22.4.3 (plan 8D): "N changes to review" opens the Customizations screen's Review tab.
    private fun openReview() {
        CustomizationsActivity.open(this, review = true)
    }

    // Spec 22.2.1 item 2 (plan 8C): a reference in the transcript opens its file on the Customizations screen.
    private fun openReference(reference: GuidanceReference) {
        CustomizationsActivity.open(this, reference)
    }

    private fun openPage(page: SettingsPage) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, page.name))
    }

    // The banner names the first step of the setup checklist that is to do or needs attention, as the settings' checklist reads it.
    private fun refreshSetup() {
        lifecycleScope.launch(graph.errors) {
            val coroutine = coroutineContext
            val states = SetupState.read(graph, applicationContext) { error -> graph.errors.handleException(coroutine, error) }
            nextStep = SetupChecklist.next(states)
        }
    }

    companion object {
        /** The number of the question that "Reply…" opened the screen for (design 10.3); the only extra that the screen reads. */
        const val EXTRA_QUESTION = "dev.kestrel.app.extra.QUESTION"

        private const val ACTION_OUTCOME = "dev.kestrel.app.action.OUTCOME"

        private const val OUTCOME_SCHEME = "kestrel-outcome"

        /**
         * The tap on an outcome's notification (spec 14.6): the screen in front, at [conversation], also when Kestrel's process
         * ended meanwhile. The intent's data holds the conversation's id, which is random and says nothing of its words, so that
         * Android gives each conversation's notification a PendingIntent of its own; a conversation that was deleted since then
         * opens as one that is no longer kept.
         */
        internal fun outcome(context: Context, conversation: ConversationId): PendingIntent =
            PendingIntent.getActivity(context, 0, at(context, conversation), PendingIntent.FLAG_IMMUTABLE)

        /** The screen at [conversation], as [outcome]'s tap opens it; the activity log's link starts it too. */
        internal fun at(context: Context, conversation: ConversationId): Intent = Intent(context, ConversationActivity::class.java)
            .setAction(ACTION_OUTCOME)
            .setData(Uri.fromParts(OUTCOME_SCHEME, conversation.value, null))

        /** The conversation that [outcome]'s [intent] names; null for any other intent. */
        internal fun outcomeOf(intent: Intent): ConversationId? = intent.data
            ?.takeIf { intent.action == ACTION_OUTCOME && it.scheme == OUTCOME_SCHEME }
            ?.schemeSpecificPart?.let { id -> runCatching { ConversationId(id) }.getOrNull() }

        /** "Reply…" on the overlay's card: the screen in front, with question [question] in focus and the keyboard up. */
        internal fun reply(context: Context, question: Int) {
            context.startActivity(
                Intent(context, ConversationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_QUESTION, question),
            )
        }

        /**
         * The Skills tab's "Run" (spec 22.3.7 and 22.6.3; plan 8F, change to the design 6): the screen in front, which
         * takes the `/name ` that the tab offered to the [ComposerHandoff] into its field, never from its intent, which
         * carries nothing. It starts from the application's [context], which outlives every screen, as a new task's
         * start, which brings back the one screen (singleTask), so that the Customizations screen's view model holds no
         * activity while its action runs (fix 93).
         */
        internal fun showOffer(context: Context) {
            context.startActivity(Intent(context, ConversationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/**
 * What the conversation screen reads of an intent's extras (design 12.2 of sub-project 7; plan 8F): only "Reply…"'s
 * question number, through [extra], which gives the number under a key, 0 for none. No extra fills the field: the
 * Skills tab's "Run" hands its `/name ` over inside Kestrel's process ([ComposerHandoff]).
 */
internal object ScreenExtras {
    fun question(extra: (String) -> Int): Int? = extra(ConversationActivity.EXTRA_QUESTION).takeIf { it > 0 }
}
