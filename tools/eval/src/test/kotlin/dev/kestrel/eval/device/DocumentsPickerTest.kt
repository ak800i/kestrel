package dev.kestrel.eval.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picker's buttons in a uiautomator dump (main spec 22.9.1; plan 8D), by the ids and labels that spike S11 recorded. */
class DocumentsPickerTest {
    // The picker and its dialog as spike S11 recorded them on kestrel-api37 (spec 19.1): both buttons are android:id/button1.
    private val picker = """<hierarchy><node package="com.google.android.documentsui" text="USE THIS FOLDER" resource-id="android:id/button1" clickable="true" bounds="[700,2200][1040,2320]" /></hierarchy>"""
    private val dialog = """<hierarchy><node text="Cancel" resource-id="android:id/button2" clickable="true" bounds="[500,1200][740,1300]" />""" +
        """<node text="Allow" resource-id="android:id/button1" clickable="true" bounds="[760,1200][1000,1300]" /></hierarchy>"""

    // The node with the step's id and its label is tapped at its centre, also when a node with the label alone, such as the
    // toolbar's action, comes first in the dump.
    @Test
    fun theNodeWithTheStepsIdAndLabelWinsOverAnEarlierNodeWithTheLabelAlone() {
        val both = """<hierarchy><node package="com.google.android.documentsui" text="Use this folder" resource-id="com.google.android.documentsui:id/action_menu_select" """ +
            """clickable="true" bounds="[900,100][1060,200]" />""" + picker.removePrefix("<hierarchy>")

        assertEquals(870 to 2260, DocumentsPicker.centre(UiDump.parse(picker), DocumentsPicker.Step.USE))
        assertEquals(870 to 2260, DocumentsPicker.centre(UiDump.parse(both), DocumentsPicker.Step.USE))
    }

    @Test
    fun theDialogsAllowIsFoundAndNotTheCancelBesideIt() {
        assertEquals(880 to 1250, DocumentsPicker.centre(UiDump.parse(dialog), DocumentsPicker.Step.ALLOW))
    }

    @Test
    fun aScreenWithoutTheStepsButtonGivesNothingToTap() {
        assertNull(DocumentsPicker.centre(UiDump.parse(dialog), DocumentsPicker.Step.USE))
    }

    // Plan 8D, Task 10's device run: Back first goes up one folder in the picker, so a cancel knows the picker by the
    // package of its "Use this folder" and presses Back until a whole dump shows no node of that package; a dump that
    // uiautomator could not take is no proof that the picker is gone.
    @Test
    fun aCancelKnowsThePickerByItsPackageUntilAWholeDumpShowsItGone() {
        val shown = """<hierarchy><node package="com.google.android.documentsui" text="USE THIS FOLDER" resource-id="android:id/button1" bounds="[37,2211][1043,2337]" /></hierarchy>"""
        val home = """<hierarchy><node package="com.google.android.apps.nexuslauncher" text="" resource-id="" bounds="[0,0][1080,2400]" /></hierarchy>"""

        val pickerPackage = DocumentsPicker.pickerPackage(UiDump.parse(shown))

        assertEquals("com.google.android.documentsui", pickerPackage)
        assertNull(DocumentsPicker.pickerPackage(UiDump.parse(home)))
        assertFalse(DocumentsPicker.closed(UiDump.parse(shown), pickerPackage!!))
        assertTrue(DocumentsPicker.closed(UiDump.parse(home), pickerPackage))
        assertFalse(DocumentsPicker.closed(UiDump.parse("ERROR: could not get idle state."), pickerPackage))
    }
}
