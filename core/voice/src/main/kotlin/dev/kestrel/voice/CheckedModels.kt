package dev.kestrel.voice

import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.ModelStatus

/**
 * One check of every model's files (design spec, section 8.10), which the loads of one voice session's start take, so
 * that the start reads the files once and not once for each engine. Only [VoiceEngines.check] makes it, and a load of
 * those [VoiceEngines] takes it only while it is the newest check that they made: one check is good for one start
 * only, because a file can change between two starts. A start therefore checks again, and never keeps a check for a
 * later start.
 */
class CheckedModels internal constructor(private val statuses: List<ModelStatus>) {
    /**
     * Throws [ModelsNotReadyException] when this check found a model of [engine] missing or damaged: the models whose ids
     * are in [ids], or without [ids] every model of the engine that is not optional. An engine of which the check names
     * no model counts as ready.
     */
    fun requireReady(engine: Engine, ids: Set<String>? = null) {
        val notReady = statuses.filter { status ->
            status.model.engine == engine && !status.ready && (ids?.contains(status.model.id) ?: !status.model.optional)
        }
        if (notReady.isNotEmpty()) throw ModelsNotReadyException(engine, notReady)
    }
}
