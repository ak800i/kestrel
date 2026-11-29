package dev.kestrel.agent.observe

/**
 * Who wrote a line that a request quotes as data (spec 16.5): Kestrel, whose own lines put each untrusted text that they
 * hold in quotes, such as the ledger's `turned on "Wi-Fi hotspot"` or a data note's values, or the model, whose earlier
 * words, such as its answer, its questions and its checklist's items, are its own even where they hold quotes.
 */
enum class WrittenBy { KESTREL, MODEL }
