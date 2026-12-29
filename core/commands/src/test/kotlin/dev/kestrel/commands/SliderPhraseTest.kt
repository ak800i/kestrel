package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SliderPhraseTest {
    @Test
    fun aNameAndALevelNameASliderAlsoWithoutAVerbOrAUnit() {
        fun to(name: String, percent: Int) = Command.SetSlider(Target.Label(name), percent)
        assertEquals(to("Brightness", 100), SliderPhrase.read("Brightness max."))
        assertEquals(to("Brightness", 0), SliderPhrase.read("Brightness to the minimum, please"))
        assertEquals(to("Brightness", 100), SliderPhrase.read("Brightness all the way up"))
        assertEquals(to("Brightness", 50), SliderPhrase.read("Brightness 50"))
        assertEquals(to("Brightness", 50), SliderPhrase.read("set Brightness to 50"))
        assertEquals(to("Text size", 25), SliderPhrase.read("Text size at twenty five percent"))
    }

    @Test
    fun speechWithoutANameAndALevelAtItsEndNamesNoSlider() {
        for (said in listOf(
            "Brightness", "max", "50 percent", "5 50", "set it to max", "that to 50 percent", "Brightness to 50 for a while",
            "increase Brightness by 10 percent", "increase Brightness 10 percent", "Brightness 150", "Brightness all the way", "",
        )) {
            assertNull(said, SliderPhrase.read(said))
        }
    }
}
