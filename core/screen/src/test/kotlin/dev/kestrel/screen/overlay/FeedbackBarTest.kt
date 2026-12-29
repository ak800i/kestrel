package dev.kestrel.screen.overlay

import android.accessibilityservice.AccessibilityService
import android.util.TypedValue
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

/** The bar follows a font size that the owner changes while Kestrel's service runs (spec 8.9). */
@RunWith(RobolectricTestRunner::class)
class FeedbackBarTest {
    class Service : AccessibilityService() {
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

        override fun onInterrupt() = Unit
    }

    private val service = Robolectric.setupService(Service::class.java)

    private fun shown(): TextView =
        Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java)).views.filterIsInstance<TextView>().single()

    @Test
    fun aNewFontSizeCountsFromTheNextText() {
        val bar = FeedbackBar(OverlayHost(service))
        bar.show("Listening")
        val before = shown().textSize

        RuntimeEnvironment.setFontScale(2f)
        bar.show("Paused")

        val wanted = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, service.resources.displayMetrics)
        assertEquals(wanted, shown().textSize, 0.5f)
        assertEquals("the font size changed", true, wanted > before)
    }
}
