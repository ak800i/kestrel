package dev.kestrel.agent.goal

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * One round's limits (D7 and D22 of sub-project 7): model replies, Kestrel's working minutes, and AI Credits for a profile
 * that counts them, which may be [CreditLimit.None] (plan 9B, decision 23). The defaults are the owner's (design 7.4);
 * `:core:conversation` gives each round the limits of the Conversations page with its plan.
 */
@Serializable
data class GoalLimits(val replies: Int = 500, val workMinutes: Int = 60, val credits: CreditLimit = CreditLimit.Credits(1000)) {
    init {
        require(replies > 0 && workMinutes > 0) { "A round's limits must be positive" }
    }
}

/**
 * A round's limit of AI Credits (plan 9B, decision 23): [Credits], a positive number, or [None], "No limit", which the
 * round never reaches, so that its "Continue?" never asks about credits. It is stored as the number, which every stored
 * setting from before holds, or as the word `none`.
 */
@Serializable(with = CreditLimitSerializer::class)
sealed interface CreditLimit {
    data class Credits(val credits: Int) : CreditLimit {
        init {
            require(credits > 0) { "A round's AI Credits must be positive" }
        }
    }

    data object None : CreditLimit

    companion object {
        /** The stored word of [None]. */
        const val NONE_WORD = "none"
    }
}

/** [CreditLimit] in JSON, which every setting and hook uses: a number for [CreditLimit.Credits], `"none"` for [CreditLimit.None]. */
internal object CreditLimitSerializer : KSerializer<CreditLimit> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("dev.kestrel.agent.goal.CreditLimit", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: CreditLimit) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("A credit limit is stored as JSON only")
        json.encodeJsonElement(
            when (value) {
                is CreditLimit.Credits -> JsonPrimitive(value.credits)
                CreditLimit.None -> JsonPrimitive(CreditLimit.NONE_WORD)
            },
        )
    }

    override fun deserialize(decoder: Decoder): CreditLimit {
        val json = decoder as? JsonDecoder ?: throw SerializationException("A credit limit is stored as JSON only")
        val element = json.decodeJsonElement() as? JsonPrimitive ?: throw SerializationException("A credit limit is a number or \"${CreditLimit.NONE_WORD}\"")
        if (element.isString) {
            if (element.content == CreditLimit.NONE_WORD) return CreditLimit.None
            throw SerializationException("A credit limit is a number or \"${CreditLimit.NONE_WORD}\"")
        }
        val credits = element.intOrNull?.takeIf { it > 0 } ?: throw SerializationException("A credit limit is a positive number or \"${CreditLimit.NONE_WORD}\"")
        return CreditLimit.Credits(credits)
    }
}
