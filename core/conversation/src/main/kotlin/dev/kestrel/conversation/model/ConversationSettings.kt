package dev.kestrel.conversation.model

import dev.kestrel.agent.goal.CreditLimit
import dev.kestrel.agent.goal.GoalLimits
import kotlinx.serialization.Serializable

/**
 * The Conversations page (design 13 of sub-project 7), stored encrypted in `SettingKeys.CONVERSATIONS` by `:app`: the quiet
 * time (D18), the follow-up window (D4), how long past conversations are kept (D6) and one round's limits (D7), with the
 * "Talking back" switches of the page "Voice and speech" (spec 15): whether typed requests get spoken replies, on unless the
 * owner turned it off, whether Kestrel says what it is doing during a task, and whether short sounds go with a spoken
 * request. The page offers only the choices below; a stored value outside them is read
 * within their bounds, so Kestrel reads [quietMillis], [followUpMillis], [keptDays] and [roundLimits], never the raw fields.
 */
@Serializable
data class ConversationSettings(
    val quietSeconds: Int = 60,
    val followUpSeconds: Int = 8,
    val speakTypedReplies: Boolean = true,
    val retentionDays: Int = 30,
    val limits: GoalLimits = GoalLimits(),
    val speakProgress: Boolean = false,
    val sounds: Boolean = true,
) {
    /** The quiet time between two commands. */
    val quietMillis: Long get() = quietSeconds.coerceIn(QUIET_CHOICES.first(), QUIET_CHOICES.last()) * 1_000L

    /** The follow-up window after a spoken final reply, within the page's choices and never longer than the quiet time; 0 is off. */
    val followUpMillis: Long
        get() = minOf(followUpSeconds.coerceIn(FOLLOW_UP_CHOICES.first(), FOLLOW_UP_CHOICES.last()) * 1_000L, quietMillis)

    /** How many days past conversations are kept. */
    val keptDays: Int get() = retentionDays.coerceIn(RETENTION_CHOICES.first(), RETENTION_CHOICES.last())

    /** One round's limits; "No limit" of AI Credits stays [CreditLimit.None] (plan 9B, decision 23). */
    val roundLimits: GoalLimits
        get() = GoalLimits(limits.replies.coerceIn(REPLIES), limits.workMinutes.coerceIn(WORK_MINUTES), within(limits.credits))

    companion object {
        val QUIET_CHOICES = listOf(30, 60, 120, 300, 600, 1_800)
        val FOLLOW_UP_CHOICES = listOf(0, 4, 8, 12, 20, 30)
        val RETENTION_CHOICES = listOf(1, 7, 30, 90, 365)
        val REPLIES = 50..2_000
        val WORK_MINUTES = 5..240
        val CREDITS = 10..5_000

        /** [credits] within [CREDITS], or [CreditLimit.None] as it is. */
        fun within(credits: CreditLimit): CreditLimit = when (credits) {
            is CreditLimit.Credits -> CreditLimit.Credits(credits.credits.coerceIn(CREDITS))
            CreditLimit.None -> CreditLimit.None
        }
    }
}
