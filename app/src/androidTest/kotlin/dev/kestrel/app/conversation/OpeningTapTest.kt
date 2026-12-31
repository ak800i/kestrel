package dev.kestrel.app.conversation

import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.R
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.KESTREL
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test

class OpeningTapTest {
    @get:Rule
    val screen = ScreenServiceRule()

    @Test
    fun theFirstTapOnTheOpeningConversationOpensTheMenu() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(KESTREL)?.component)
        try {
            screen.shell("am start -W --activity-clear-task -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${launcher.flattenToShortString()}")
            // A settled snapshot can outlast the entire splash animation.
            withTimeout(15_000) {
                while (true) {
                    val more = screen.session.snapshots.reread().snapshot.elements.firstOrNull {
                        it.packageName == KESTREL && it.label == context.getString(R.string.conversation_more)
                    }
                    if (more != null) {
                        screen.shell("input tap ${more.bounds.centerX} ${more.bounds.centerY}")
                        break
                    }
                    delay(10)
                }
            }
            screen.awaitElement { it.packageName == KESTREL && it.label == context.getString(R.string.conversation_settings) }
        } finally {
            screen.shell("input keyevent KEYCODE_HOME")
        }
    }
}
