package dev.kestrel.datatools

import android.content.Intent
import dev.kestrel.agent.port.IntentExtra
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.datatools.clock.ClockIntents
import dev.kestrel.datatools.files.FileOffer
import dev.kestrel.datatools.navigation.NavigationIntents
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class IntentSpecsTest {
    private val freshTask = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK

    @Test
    fun aScreenForANewItemOpensInAFreshTaskEachTime() {
        val newItems = mapOf(
            "calendar insert" to IntentSpec(
                Intent.ACTION_INSERT,
                "content://com.android.calendar/events",
                extras = mapOf("title" to IntentExtra.Text("Dentist")),
            ),
            "SMS compose" to IntentSpec(Intent.ACTION_SENDTO, "smsto:+381601234567", extras = mapOf("sms_body" to IntentExtra.Text("Hi"))),
            "share of one item" to IntentSpec(Intent.ACTION_SEND, packageName = "org.telegram.messenger", type = "image/*"),
            "share of several items" to IntentSpec(Intent.ACTION_SEND_MULTIPLE, packageName = "org.telegram.messenger", type = "*/*"),
            "alarm" to ClockIntents.alarm(7, 30, "Gym", emptyList(), showClock = false),
            "timer" to ClockIntents.timer(300, null),
            "mailto link" to IntentSpec(IntentSpec.VIEW, "mailto:ana@example.com?subject=Hi", browsable = true),
            "sms link" to IntentSpec(IntentSpec.VIEW, "SMS:+381601234567?body=Hi", browsable = true),
            "APK to install" to FileOffer({ "content://dev.kestrel.files/a.apk" }) { null }.view(File("a.apk")),
        )
        for ((name, spec) in newItems) assertEquals(name, freshTask, IntentSpecs.launchFlags(spec))
    }

    @Test
    fun aScreenThatShowsWhatExistsKeepsItsTask() {
        val shows = mapOf(
            "web page" to IntentSpec(IntentSpec.VIEW, "https://en.wikipedia.org/", "org.mozilla.firefox", browsable = true),
            "map" to IntentSpec(IntentSpec.VIEW, "geo:0,0?q=Kalemegdan", "com.google.android.apps.maps", browsable = true),
            "dial screen" to IntentSpec(IntentSpec.VIEW, "tel:+381601234567", browsable = true),
            "route" to NavigationIntents.waze("Home"),
            "file to look at" to FileOffer({ "content://dev.kestrel.files/a.pdf" }) { "application/pdf" }.view(File("a.pdf")),
            "settings page" to IntentSpec("android.settings.DISPLAY_SETTINGS"),
        )
        for ((name, spec) in shows) assertEquals(name, Intent.FLAG_ACTIVITY_NEW_TASK, IntentSpecs.launchFlags(spec))
    }
}
