package dev.kestrel.voice

import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.ModelFiles
import dev.kestrel.voice.models.ModelStatus
import dev.kestrel.voice.sherpa.BpeVocab
import dev.kestrel.voice.sherpa.KeywordLines
import dev.kestrel.voice.sherpa.SherpaKeywordSpotter
import dev.kestrel.voice.sherpa.SherpaKokoroSynthesizer
import dev.kestrel.voice.sherpa.SherpaNameEar
import dev.kestrel.voice.sherpa.SherpaRecognizer
import dev.kestrel.voice.sherpa.SherpaSpeechDetector
import dev.kestrel.voice.sherpa.SherpaSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Creates Kestrel's speech engines from the model files that [models] checks (design spec, section 8.2). Loading a model
 * takes up to a few seconds, so the engines are created on [Dispatchers.IO], and the caller closes each engine. A damaged
 * model file could end Kestrel's process inside sherpa-onnx, so each load first makes sure that its engine's models are
 * ready, and throws [ModelsNotReadyException] when they are not: by the voice session's one [check] (section 8.10), which
 * it gets as `checked`, or else by a check of its own. [workFolder] is a private folder for files that the engines
 * derive from the models.
 */
class VoiceEngines(private val models: ModelFiles, private val workFolder: File) {
    // The newest result of [check], the only one that a load takes.
    @Volatile
    private var newestCheck: CheckedModels? = null

    /**
     * One check of every model, which a voice session gives each of its loads, so that a start checks the files once and
     * not once for each engine (section 8.10). Each check replaces the one before, and a load takes only the newest, so
     * the result is good for the start that made it alone.
     */
    suspend fun check(): CheckedModels = CheckedModels(models.check()).also { newestCheck = it }

    /**
     * The voice of [options]: each voice needs only its own models and espeak-ng's data (section 8.2). It reads its [speed]
     * at each text, so that the owner's new speed counts from the next reply.
     */
    suspend fun synthesizer(options: VoiceOptions = VoiceOptions(), checked: CheckedModels? = null, speed: () -> Float = { options.speed }): Synthesizer =
        when (options.voice) {
            VoiceChoice.PIPER -> load(Engine.TTS, PIPER_MODELS, checked) {
                SherpaSynthesizer(models.file(TTS_MODEL), models.file(TTS_TOKENS), models.file(ESPEAK_DATA), options.variation, speed)
            }
            VoiceChoice.KOKORO -> load(Engine.TTS, KOKORO_MODELS, checked) {
                SherpaKokoroSynthesizer(
                    models.file(KOKORO_MODEL),
                    models.file(KOKORO_VOICES),
                    models.file(KOKORO_TOKENS),
                    models.file(ESPEAK_DATA),
                    speed,
                )
            }
        }

    /**
     * The keyword spotter's boost and threshold for the spotters that load from now on (design spec, section 8.2). Only
     * the debug hook voice-spotter changes it, so that the A71 session can try other values without a new build (plan 2E);
     * a change lasts until the end of the process. Any thread may set it.
     */
    @Volatile
    var keywordTuning = KeywordTuning()

    /** The file of the Kokoro model that [synthesizer] loads, which names a measure of Kokoro's speed (plan 2E). */
    val kokoroModel: String get() = KOKORO_MODEL

    /**
     * Kokoro with the model file [model], a path in the models folder such as "tts-kokoro-int8/model.int8.onnx", and
     * [threads] threads, for the voice device test that compares Kokoro's models on a phone (plan 2E); Kestrel's voice
     * session uses [synthesizer]. Throws [ModelsNotReadyException] when the model's files are missing or damaged.
     */
    suspend fun kokoro(model: String, threads: Int): Synthesizer {
        val ids = if (model == KOKORO_INT8_MODEL) KOKORO_MODELS + KOKORO_INT8_ID else KOKORO_MODELS
        return load(Engine.TTS, ids) {
            SherpaKokoroSynthesizer(
                models.file(model),
                models.file(KOKORO_VOICES),
                models.file(KOKORO_TOKENS),
                models.file(ESPEAK_DATA),
                speed = { 1f },
                threads = threads,
            )
        }
    }

    suspend fun speechDetector(checked: CheckedModels? = null): SpeechDetector = load(Engine.VAD, checked = checked) {
        SherpaSpeechDetector(models.file(VAD_MODEL))
    }

    /** The keyword spotter, which hears each of [names] as Kestrel's name. */
    suspend fun keywordSpotter(checked: CheckedModels? = null, names: List<SpokenName> = listOf(SpokenName())): KeywordSpotter = load(Engine.KWS, checked = checked) {
        SherpaKeywordSpotter(
            models.file(KWS_ENCODER),
            models.file(KWS_DECODER),
            models.file(KWS_JOINER),
            models.file(KWS_TOKENS),
            keywordsFile(),
            KeywordLines.names(names, keywordPieces(), keywordTuning),
        )
    }

    private fun keywordPieces(): Set<String> = BpeVocab.pieces(models.file(KWS_TOKENS).readText()).toSet()

    /** Whether the keyword model can spell [name], letters from a to z, in its word pieces (section 8.2). Throws when it cannot read them. */
    suspend fun spells(name: String): Boolean = withContext(Dispatchers.IO) { KeywordLines.splits(name, keywordPieces()).isNotEmpty() }

    // sherpa-onnx reads keywords from a file, which holds only those that say nothing about the owner. An earlier build wrote
    // his spellings of the name into another file, which goes, with what a write of it left behind.
    internal fun keywordsFile(): File {
        deleteWorkFile("keywords.txt")
        return writeWorkFile("other-keywords.txt", KeywordLines.others(keywordTuning))
    }

    /** What tries the owner's recordings of the name against the keyword spotter (section 8.2). */
    suspend fun nameEar(checked: CheckedModels? = null): NameEar = load(Engine.KWS, checked = checked) {
        SherpaNameEar(models.file(KWS_ENCODER), models.file(KWS_DECODER), models.file(KWS_JOINER), models.file(KWS_TOKENS), keywordsFile(), keywordTuning)
    }

    suspend fun recognizer(checked: CheckedModels? = null): Recognizer = load(Engine.ASR, checked = checked) {
        val vocab = writeWorkFile("parakeet-bpe.vocab", BpeVocab.fromTokens(models.file(ASR_TOKENS).readText()))
        SherpaRecognizer(models.file(ASR_ENCODER), models.file(ASR_DECODER), models.file(ASR_JOINER), models.file(ASR_TOKENS), vocab)
    }

    /**
     * Makes sure that [engine]'s models are ready and creates the engine on [Dispatchers.IO]: the models whose ids are in
     * [ids], or without [ids] every model of the engine that is not optional, as [checked] says, or as a check of their own
     * says without [checked]. Throws [IllegalArgumentException] when [checked] is not the newest [check] of these engines.
     * If the caller is cancelled while the engine loads, `withContext` drops the loaded engine, so this closes it before
     * the cancellation goes on.
     */
    internal suspend fun <T : AutoCloseable> load(
        engine: Engine,
        ids: Set<String>? = null,
        checked: CheckedModels? = null,
        create: () -> T,
    ): T {
        if (checked != null) require(checked === newestCheck) { "A load takes only the newest check of its own engines" }
        var created: T? = null
        try {
            return withContext(Dispatchers.IO) {
                (checked ?: CheckedModels(models.check())).requireReady(engine, ids)
                create().also { created = it }
            }
        } catch (e: CancellationException) {
            // An exception from close() must not hide the cancellation.
            runCatching { created?.close() }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }

    /**
     * Writes [text] to [name] in [workFolder] through a temporary file of its own, so that two loads at once never read a
     * file that the other is writing: sherpa-onnx ends the process on a torn word piece. A process that ended during a
     * write left its temporary file behind, so this first deletes the temporary files of [name]. The writes take one lock,
     * so that this never deletes the temporary file of a write that is going on in this process.
     */
    internal fun writeWorkFile(name: String, text: String): File = synchronized(WORK_FILES) {
        workFolder.mkdirs()
        deleteLeftovers(name)
        val file = File(workFolder, name)
        val temporary = File.createTempFile(name, TEMPORARY, workFolder)
        try {
            temporary.writeText(text)
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
        file
    }

    private fun deleteWorkFile(name: String) = synchronized(WORK_FILES) {
        File(workFolder, name).delete()
        deleteLeftovers(name)
    }

    private fun deleteLeftovers(name: String) {
        val leftover = Regex(Regex.escape(name) + "-?[0-9]+" + Regex.escape(TEMPORARY))
        workFolder.listFiles { file -> leftover.matches(file.name) }?.forEach { it.delete() }
    }

    internal companion object {
        // File.createTempFile names a temporary file after its prefix, a random number and this suffix.
        private const val TEMPORARY = ".tmp"
        private val WORK_FILES = Any()
        const val VAD_MODEL = "vad-silero/silero_vad.onnx"
        const val TTS_MODEL = "tts-piper-ljspeech/en_US-ljspeech-medium.onnx"
        const val TTS_TOKENS = "tts-piper-ljspeech/tokens.txt"
        const val ESPEAK_DATA = "espeak-ng-data"

        // The ids in models/manifest.json of the models that each voice needs.
        val PIPER_MODELS = setOf("tts-piper-ljspeech", "tts-espeak-ng-data")
        val KOKORO_MODELS = setOf("tts-kokoro", "tts-espeak-ng-data")
        const val KOKORO_MODEL = "tts-kokoro/model.onnx"
        const val KOKORO_VOICES = "tts-kokoro/voices.bin"
        const val KOKORO_TOKENS = "tts-kokoro/tokens.txt"

        // Kokoro's int8 model, which only a voice device test loads until the A71 session has compared it (plan 2E).
        const val KOKORO_INT8_ID = "tts-kokoro-int8"
        const val KOKORO_INT8_MODEL = "tts-kokoro-int8/model.int8.onnx"
        const val KWS_ENCODER = "kws-gigaspeech/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        const val KWS_DECODER = "kws-gigaspeech/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
        const val KWS_JOINER = "kws-gigaspeech/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
        const val KWS_TOKENS = "kws-gigaspeech/tokens.txt"
        const val ASR_ENCODER = "asr-parakeet-v3/encoder.int8.onnx"
        const val ASR_DECODER = "asr-parakeet-v3/decoder.int8.onnx"
        const val ASR_JOINER = "asr-parakeet-v3/joiner.int8.onnx"
        const val ASR_TOKENS = "asr-parakeet-v3/tokens.txt"
    }
}

/** The models of [engine] are missing or damaged; [statuses] say which files. */
class ModelsNotReadyException(val engine: Engine, val statuses: List<ModelStatus>) :
    IllegalStateException("The models of $engine are missing or damaged")
