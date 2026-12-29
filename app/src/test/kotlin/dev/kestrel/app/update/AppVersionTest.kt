package dev.kestrel.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    private fun version(text: String) = checkNotNull(AppVersion.of(text))

    @Test
    fun versionsCompareNumberByNumber() {
        val ascending = listOf("0.9", "1.9.0", "1.9.9", "1.10.0", "1.10.1", "2", "10.0.0").map(::version)

        for ((lower, higher) in ascending.zipWithNext()) assertTrue("$lower comes before $higher", lower < higher && higher > lower)
        assertEquals(0, version("1.6").compareTo(version("1.6.0")))
    }

    @Test
    fun aTextThatIsNoReleasesVersionIsNone() {
        for (text in listOf("", "v1.7.0", "1.7.0-rc.1", "1..7", "1.7.", "99999999999")) assertNull(text, AppVersion.of(text))
    }
}
