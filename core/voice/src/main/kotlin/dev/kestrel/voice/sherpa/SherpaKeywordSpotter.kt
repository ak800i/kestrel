package dev.kestrel.voice.sherpa

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dev.kestrel.voice.KeywordHit
import dev.kestrel.voice.KeywordSpotter
import dev.kestrel.voice.SAMPLE_RATE
import java.io.File
import com.k2fsa.sherpa.onnx.KeywordSpotter as SherpaSpotter

/**
 * sherpa-onnx's English keyword model, listening to one continuous stream of audio (B37) for the keywords of the file [others]
 * and those of [names], as [KeywordLines.names] writes them. A call after [close] throws
 * [IllegalStateException]; [close] waits for a call that is going on. Close the spotter only after the last call has
 * returned.
 */
internal class SherpaKeywordSpotter(encoder: File, decoder: File, joiner: File, tokens: File, others: File, names: String) : KeywordSpotter {
    private val spotter = SherpaSpotter(config = config(keywordModel(encoder, decoder, joiner, tokens), others))
    private val stream = spotter.createStream(names)
    private var samplesSeen = 0L
    private var closed = false

    override fun accept(samples: FloatArray): List<KeywordHit> = synchronized(this) {
        check(!closed) { "The keyword spotter is closed" }
        stream.acceptWaveform(samples, SAMPLE_RATE)
        samplesSeen += samples.size
        val hits = mutableListOf<KeywordHit>()
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val keyword = KeywordLines.keyword(spotter.getResult(stream).keyword) ?: continue
            hits += KeywordHit(keyword, samplesSeen / SAMPLE_RATE.toFloat())
            // Listens afresh, so that one spoken keyword gives one hit.
            spotter.reset(stream)
        }
        hits
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            stream.release()
            spotter.release()
        }
    }

    companion object {
        val FEATURES = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80)

        // With 4 active paths, the spotter missed "Kestrel" inside a sentence.
        const val PATHS = 8

        fun keywordModel(encoder: File, decoder: File, joiner: File, tokens: File) = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(encoder = encoder.path, decoder = decoder.path, joiner = joiner.path),
            tokens = tokens.path,
            modelType = "zipformer2",
            numThreads = 1,
        )

        fun config(model: OnlineModelConfig, keywords: File) =
            KeywordSpotterConfig(featConfig = FEATURES, modelConfig = model, maxActivePaths = PATHS, keywordsFile = keywords.path)
    }
}
