package dev.kestrel.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SliderPhraseTest {
    @Test
    fun aNameAndALevelNameASliderAlsoWithoutAVerbOrAUnit() {
        fun to(name: String, percent: Int) = Command.SetSlider(Target.Label(name), percent)
        assertEquals(to("Contrast", 100), SliderPhrase.read("Contrast max."))
        assertEquals(to("Contrast", 0), SliderPhrase.read("Contrast to the minimum, please"))
        assertEquals(to("Contrast", 100), SliderPhrase.read("Contrast all the way up"))
        assertEquals(to("Contrast", 50), SliderPhrase.read("Contrast 50"))
        assertEquals(to("Contrast", 50), SliderPhrase.read("set Contrast to 50"))
        assertEquals(to("Text size", 25), SliderPhrase.read("Text size at twenty five percent"))
    }

    @Test
    fun speechWithoutANameAndALevelAtItsEndNamesNoSlider() {
        for (said in listOf(
            "Contrast", "max", "50 percent", "5 50", "set it to max", "that to 50 percent", "Contrast to 50 for a while",
            "increase Contrast by 10 percent", "increase Contrast 10 percent", "Contrast 150", "Contrast all the way", "",
        )) {
            assertNull(said, SliderPhrase.read(said))
        }
    }
}
