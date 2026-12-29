package dev.kestrel.voice.sherpa

import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import dev.kestrel.voice.Keyword
import dev.kestrel.voice.KeywordTuning
import dev.kestrel.voice.NameEar
import dev.kestrel.voice.SAMPLE_RATE
import dev.kestrel.voice.SpokenName
import dev.kestrel.voice.Utterance
import dev.kestrel.voice.listen.Endpointer
import java.io.File
import com.k2fsa.sherpa.onnx.KeywordSpotter as SherpaSpotter

/**
 * [NameEar] with sherpa-onnx's keyword model, loaded once as the spotter and once as a plain recogniser of its word pieces.
 * The spotter's file, [others], holds the keywords other than the name, and each trial adds the name's lines to a stream of
 * its own, which sherpa-onnx searches together with the file's, so that a trial hears what the voice session's spotter would.
 */
internal class SherpaNameEar(
    encoder: File,
    decoder: File,
    joiner: File,
    tokens: File,
    others: File,
    private val tuning: KeywordTuning,
) : NameEar {
    // Read before the models load, so that a failed read leaves no native memory behind.
    private val known = BpeVocab.pieces(tokens.readText()).toSet()
    private val model = SherpaKeywordSpotter.keywordModel(encoder, decoder, joiner, tokens)
    private val spotter = SherpaSpotter(config = SherpaKeywordSpotter.config(model, others))
    private val reader = try {
        OnlineRecognizer(
            config = OnlineRecognizerConfig(
                featConfig = SherpaKeywordSpotter.FEATURES,
                modelConfig = model,
                enableEndpoint = false,
                decodingMethod = "modified_beam_search",
                maxActivePaths = SherpaKeywordSpotter.PATHS,
            ),
        )
    } catch (e: Throwable) {
        spotter.release()
        throw e
    }
    private var closed = false

    override fun hearsName(speech: Utterance, name: SpokenName): Boolean = synchronized(this) {
        check(!closed) { "The name's ear is closed" }
        // "/" separates the keywords of a stream.
        val lines = KeywordLines.name(tuning, KeywordLines.spellable(name, known)).trim().replace('\n', '/')
        val stream = spotter.createStream(lines)
        try {
            var seen = 0
            for (frame in frames(speech)) {
                stream.acceptWaveform(frame, SAMPLE_RATE)
                seen += frame.size
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    val keyword = KeywordLines.keyword(spotter.getResult(stream).keyword) ?: continue
                    if (keyword == Keyword.KESTREL && Endpointer.startsWithName(seen.toLong() - speech.lead)) return true
                    spotter.reset(stream)
                }
            }
            false
        } finally {
            stream.release()
        }
    }

    override fun pieces(speech: Utterance): List<String> = synchronized(this) {
        check(!closed) { "The name's ear is closed" }
        val stream = reader.createStream()
        try {
            for (frame in frames(speech)) stream.acceptWaveform(frame, SAMPLE_RATE)
            while (reader.isReady(stream)) reader.decode(stream)
            // sherpa-onnx writes the marker of a word's start as a space here.
            reader.getResult(stream).tokens.map { it.replace(' ', BoostWords.WORD_START) }
        } finally {
            stream.release()
        }
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            spotter.release()
            reader.release()
        }
    }

    // The microphone's frames, and then the silence in which the spotter reports a keyword at the end of the speech.
    private fun frames(speech: Utterance): Sequence<FloatArray> =
        (speech.samples + FloatArray(SAMPLE_RATE)).let { audio ->
            (audio.indices step FRAME).asSequence().map { audio.copyOfRange(it, minOf(it + FRAME, audio.size)) }
        }

    private companion object {
        const val FRAME = SAMPLE_RATE / 50
    }
}
