package dev.kestrel.customization.learning

/**
 * How far the learning loop runs in a context (spec 22.8 and 22.8.3; D49; plan 8H, "Changes to the design" 17):
 * [FULL] counts the runs' uses and makes suggestions, offers, drafts and expiry (the owner with "Suggest memories,
 * instructions and skills" on, or an evaluation session with its debug switch); [COUNTS] only counts, lists "May be out
 * of date" and turns a failing routine off, which only report or protect (the owner with the switch off); [OFF] does
 * none of it (an evaluation session without its switch).
 */
enum class LearningScope { OFF, COUNTS, FULL }
