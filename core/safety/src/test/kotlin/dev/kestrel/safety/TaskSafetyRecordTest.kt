package dev.kestrel.safety

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TaskSafetyRecordTest {
    private val json = Json

    @Test
    fun aRecordReadBackHoldsWhatTheCheckReadsAndNoValueOfTheVault() {
        val safety = TaskSafety.start("Send Ana the code at kestrel.example.com", setOf("Ana"))
            .withOwnerWords("yes, to +1 202 555 0160")
            .withRead(listOf("Ana Novak", "Room 12"))
            .withSecret("482913", "your one-time code")
            .copy(
                memoryValues = listOf("Ana Novak"),
                typed = listOf(TypedText("field", "Message", "com.example.chat", "The code is 482913")),
                shareFlow = ShareFlow("com.example.chat", listOf("Ana"), ShareCount(2, 1), serial = 1),
                trail = ProtectedTrail("Security"),
                flows = 1,
            )

        val text = json.encodeToString(TaskSafetyRecord.serializer(), TaskSafetyRecord.of(safety))
        val restored = json.decodeFromString(TaskSafetyRecord.serializer(), text).restore()

        assertFalse(text.contains("482913"))
        assertEquals(safety.copy(secrets = emptyMap(), typed = listOf(TypedText("field", "Message", "com.example.chat", "The code is your one-time code"))), restored)
        assertEquals(safety.owner, restored.owner)
        assertEquals(safety.read, restored.read)
    }
}
