package dev.kestrel.app.listen

import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.NameEar
import dev.kestrel.voice.SpokenName
import dev.kestrel.voice.Utterance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.roundToInt

class NameLearnerTest {
    private val ear = FakeNameEar()
    private val learner = NameLearner(ear)

    private fun tried(transcript: String, pieces: String = "", needs: KeywordTuning? = null, spotted: Boolean = false) =
        NameTry(ear.speech(pieces, needs, spotted), transcript)

    @Test
    fun itLearnsTheSpellingsAndTheWordsOfTheTriesThatTheDefaultsMiss() {
        val named = listOf(
            tried("Kestrel.", "▁K ES T RE L", spotted = true),
            tried("Castro.", "▁GU ES S ▁TH ROW"),
            tried("Castro.", "▁GU ES S ▁TH ROW"),
            tried("Castro, open the settings.", "▁GU ES S ▁TH ROW ▁O PE N"),
            tried("Guess true.", "▁GU ES S ▁TH ROW"),
            tried("Guess true.", "▁GU ES S ▁TH ROW"),
        )

        val result = learner.learn(named, listOf(tried("Open the door.", "▁O PE N ▁THE")), LearnedName(), MODELS)

        assertEquals(listOf("▁GU ES S ▁TH ROW"), result.name.spellings)
        // Two of his tries are no proof that the recogniser writes that for his name.
        assertEquals(setOf("castro"), result.name.words)
        assertEquals(null, result.name.boost)
        assertEquals(NameCounts(6, 1, 1), result.before)
        assertEquals(NameCounts(6, 6, 6), result.after)
        assertEquals(MODELS, result.name.models)
    }

    @Test
    fun withEveryTryHeardItLearnsNothing() {
        val result = learner.learn(List(3) { tried("Kestrel.", "▁CA S T RO", spotted = true) }, emptyList(), LearnedName(), MODELS)

        assertEquals(emptyList<String>(), result.name.spellings)
        assertEquals(emptySet<String>(), result.name.words)
        assertEquals(result.before, result.after)
    }

    @Test
    fun aSpellingThatFiresOnHisOtherSentencesIsNotLearned() {
        val others = listOf(tried("I guess throwing it is fine.", "▁GU ES S ▁TH ROW"))

        val result = learner.learn(listOf(tried("Kestrel.", "▁GU ES S ▁TH ROW")), others, LearnedName(), MODELS)

        assertEquals(emptyList<String>(), result.name.spellings)
        assertEquals(NameCounts(1, 1, 0), result.after)
    }

    @Test
    fun theMostCarefulTuningThatHearsHimIsTaken() {
        val named = listOf(tried("Kestrel.", needs = NameLearner.EAGERER[1]), tried("Kestrel.", spotted = true))

        val result = learner.learn(named, listOf(tried("Hello.")), LearnedName(), MODELS)

        assertEquals(NameLearner.EAGERER[1], result.name.spoken.tuning)
        assertEquals(2, result.after.paused)
    }

    @Test
    fun aTuningThatFiresOnHisOtherSentencesIsNotTaken() {
        val eager = NameLearner.EAGERER[0]

        val result = learner.learn(listOf(tried("Kestrel.", needs = eager)), listOf(tried("Hello.", needs = eager)), LearnedName(), MODELS)

        assertEquals(null, result.name.spoken.tuning)
        assertEquals(0, result.after.paused)
    }

    @Test
    fun anOrdinaryWordIsNamedAndNotLearned() {
        val result = learner.learn(listOf(tried("Castle, open the settings."), tried("Hey castle."), tried("Thank you.")), emptyList(), LearnedName(), MODELS)

        assertEquals(emptySet<String>(), result.name.words)
        assertEquals(listOf("castle"), result.ordinary)
        assertEquals(0, result.after.listening)
    }

    @Test
    fun aWordThatStartsOneOfHisOtherSentencesIsNotLearned() {
        val result = learner.learn(List(3) { tried("Castro.") }, listOf(tried("Castro was in Cuba.")), LearnedName(), MODELS)

        assertEquals(emptySet<String>(), result.name.words)
        assertEquals(0, result.falseAlarms)
    }

    @Test
    fun anEarlierLessonStaysUnlessTheNewOneHearsMore() {
        val earlier = LearnedName(MODELS, listOf("▁GU ES S ▁TH ROW"))
        fun lesson(pieces: String) = learner.learn(List(3) { tried("Castro.", pieces) }, emptyList(), earlier, MODELS).name.spellings

        assertEquals(earlier.spellings, lesson("▁GU ES S ▁TH ROW ▁O PE N"))
        assertEquals(listOf("▁K IS S TE LL"), lesson("▁K IS S TE LL"))
    }

    @Test
    fun theNamesPartLeavesOutAGreetingAndTheRestOfTheSentence() {
        assertEquals(listOf("castro"), NameLearner.namePart(listOf("hey", "castro", "open")))
        assertEquals(listOf("cast", "true"), NameLearner.namePart(listOf("cast", "true", "wake")))
        assertEquals(listOf("castle"), NameLearner.namePart(listOf("castle", "is")))
        assertEquals(emptyList<String>(), NameLearner.namePart(emptyList()))
        assertEquals("▁CA S T RO", NameLearner.spelling("▁HE Y ▁CA S T RO ▁O PE N".split(' ')))
        assertEquals("▁K ES S ▁STILL", NameLearner.spelling("▁AND ▁K ES S ▁STILL ▁O PE N".split(' ')))
        assertEquals(null, NameLearner.spelling("▁CA S T LE".split(' ')))
        assertEquals(null, NameLearner.spelling("▁K IS S AL".split(' ')))
        assertEquals(null, NameLearner.spelling(emptyList()))
    }

    // Section 13.5: how the owner speaks never reaches a log.
    @Test
    fun noTextFormHoldsWhatWasLearned() {
        val name = LearnedName(MODELS, listOf("▁CA S T RO"), 3f, 0.1f, setOf("castro"))

        for (text in listOf(name, name.spoken, NameKnowledge.Learned(name), NameResult(name, NameCounts(), NameCounts(), listOf("castle"), 0)).map { "$it" }) {
            assertFalse(text, "castro" in text.lowercase() || "CA S" in text || "castle" in text)
        }
    }

    @Test
    fun whatWasLearnedCountsOnlyWithTheModelsThatLearnedIt() {
        val name = LearnedName(MODELS, listOf("▁CA S T RO"), 3f, 0.1f, setOf("castro"))
        val stored = Json.decodeFromString(LearnedName.serializer(), Json.encodeToString(LearnedName.serializer(), name))

        assertEquals(NameKnowledge.Learned(name), NameKnowledge.of(stored, MODELS))
        assertEquals(KeywordTuning(3f, 0.1f), NameKnowledge.of(stored, MODELS).name.spoken.tuning)
        assertEquals(NameKnowledge.ModelChanged, NameKnowledge.of(stored, "other"))
        assertEquals(LearnedName(), NameKnowledge.ModelChanged.name)
        assertEquals(NameKnowledge.Defaults, NameKnowledge.of(LearnedName(), MODELS))
        assertTrue(LearnedName().spoken == SpokenName())
    }

    // A store that cannot be read costs only what Kestrel learned, never its start.
    @Test
    fun withoutAReadableStoreKestrelUsesItsDefaults() = runTest {
        val reports = mutableListOf<String>()

        assertEquals(LearnedName(), flow<NameKnowledge> { throw IOException("unreadable") }.current { what, _ -> reports += what })
        assertEquals(1, reports.size)
        assertEquals(LearnedName(MODELS), flowOf(NameKnowledge.Learned(LearnedName(MODELS))).current { what, _ -> reports += what })
        assertEquals(1, reports.size)
    }

    private companion object {
        const val MODELS = "a-b"
    }
}

/** A keyword model that hears what each piece of made-up audio says that it holds, by the audio's first sample. */
internal class FakeNameEar : NameEar {
    private class Sound(val pieces: String, val needs: KeywordTuning?, val spotted: Boolean)

    private val sounds = mutableListOf<Sound>()
    var closed = false

    /**
     * Speech in which the model writes [pieces]. The spotter hears the name in it with the defaults when [spotted], else
     * with a tuning at least as eager as [needs], or with a spelling that starts [pieces].
     */
    fun speech(pieces: String, needs: KeywordTuning? = null, spotted: Boolean = false, seconds: Float = 1f, level: Float = 0.1f): Utterance {
        sounds += Sound(pieces, needs, spotted)
        return Utterance(0, FloatArray((seconds * 16_000).toInt()) { if (it == 0) sounds.lastIndex * MARK else level })
    }

    override fun hearsName(speech: Utterance, name: SpokenName): Boolean {
        val sound = sound(speech)
        val eager = name.tuning?.let { sound.needs != null && it.boost >= sound.needs.boost } ?: false
        return sound.spotted || eager || name.spellings.any { sound.pieces.startsWith(it) }
    }

    override fun pieces(speech: Utterance): List<String> = sound(speech).pieces.split(' ').filter { it.isNotEmpty() }

    // The first sample is the sound's number, too small to be heard.
    private fun sound(speech: Utterance) = sounds[(speech.samples[0] / MARK).roundToInt()]

    override fun close() {
        closed = true
    }

    private companion object {
        const val MARK = 0.000001f
    }
}
