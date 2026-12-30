package dev.kestrel.app.listen

import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.SpokenName
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException

class CalledNamesTest {
    private val learned = LearnedName(MODELS, listOf("▁CA S T RO"), words = setOf("castro"))
    private val own = OwnName("Továri", LearnedName(MODELS, listOf("▁T O V AR"), 3f, 0.07f, setOf("dowry")))
    private val both = CalledNames.of(learned, own, MODELS)

    @Test
    fun kestrelAloneIsTheDefault() {
        val names = CalledNames.of(LearnedName(), OwnName(), MODELS)

        assertEquals(CalledNames(), names)
        assertEquals("Kestrel", names.shown)
        assertEquals(listOf(SpokenName()), names.spoken)
        assertEquals("Tovari, open Viber.", names.read("Tovari, open Viber.", spotted = true))
    }

    @Test
    fun theOwnNameCountsBesideKestrelWithWhatEachLessonTaught() {
        assertEquals("Továri", both.shown)
        assertEquals(NameKnowledge.Learned(own.learned), both.taught)
        assertEquals(
            listOf(SpokenName(learned.spellings), SpokenName(own.learned.spellings, KeywordTuning(3f, 0.07f), own = "tovari")),
            both.spoken,
        )
        for (name in listOf("Kestrel", "Tovari", "Castro", "Dowry")) assertEquals("Kestrel, open Viber.", both.read("$name, open Viber.", spotted = true))
        // A learned word is ordinary speech without the spotter; the names themselves are not.
        assertEquals("Dowry, open Viber.", both.read("Dowry, open Viber.", spotted = false))
        assertEquals("Kestrel, open Viber.", both.typed("továri, open Viber.", Requests.Words.TYPED))
    }

    @Test
    fun anotherSpeechModelForgetsTheLessonAndNotTheName() {
        val names = CalledNames.of(learned, own, "other")

        assertEquals("Továri", names.shown)
        assertEquals(NameKnowledge.ModelChanged, names.taught)
        assertEquals(listOf(SpokenName(), SpokenName(own = "tovari")), names.spoken)
    }

    // A name that 1.8.0's first builds stored has no place.
    @Test
    fun itSurvivesTheStore() {
        assertEquals(OwnName("Tovari"), Json.decodeFromString(OwnName.serializer(), """{"text":"Tovari"}"""))
        val stored = Json.encodeToString(OwnName.serializer(), own)

        assertEquals(own, Json.decodeFromString(OwnName.serializer(), stored))
    }

    // Section 13.5: what the owner calls Kestrel never reaches a log.
    @Test
    fun noTextFormHoldsTheName() {
        val lesson = NameLessonState(NamePhase.TEACHING, name = own.text)

        for (text in listOf(own, both, both.spoken, lesson).map { "$it" }) assertFalse(text, "tov" in text.lowercase())
    }

    // A store that cannot be read costs only what the owner taught, never Kestrel's start.
    @Test
    fun withoutAReadableStoreKestrelKeepsItsOwnName() = runTest {
        val reports = mutableListOf<String>()

        assertEquals(CalledNames(), flow<CalledNames> { throw IOException("unreadable") }.current { what, _ -> reports += what })
        assertEquals(1, reports.size)
        assertEquals(both, flowOf(both).current { what, _ -> reports += what })
        assertEquals(1, reports.size)
    }

    private companion object {
        const val MODELS = "a-b"
    }
}
