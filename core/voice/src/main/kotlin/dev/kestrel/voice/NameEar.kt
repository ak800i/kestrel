package dev.kestrel.voice

/**
 * Tries a recording of the owner against the keyword spotter, for the page "Teach Kestrel your voice" (design spec, section
 * 8.2): whether the spotter would hear the name in it with other spellings and another tuning, and what the spotter's model
 * itself hears in it. It keeps no audio. Not thread-safe: use it from one thread at a time. Close it after the last call.
 */
interface NameEar : AutoCloseable {
    /** Whether a spotter with [name] hears "Kestrel" at the start of [speech], as the voice session's would. */
    fun hearsName(speech: Utterance, name: SpokenName): Boolean

    /** The word pieces that the spotter's model writes for [speech], without looking for a keyword. */
    fun pieces(speech: Utterance): List<String>
}
