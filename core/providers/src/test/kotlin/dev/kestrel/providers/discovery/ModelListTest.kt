package dev.kestrel.providers.discovery

import dev.kestrel.providers.catalog.InputKind
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ModelListTest {
    @Test
    fun aListSurvivesJsonAndPrintsNoModelNames() {
        val list = ModelList(
            listOf(DiscoveredModel("my-private-finetune", "My private finetune", input = setOf(InputKind.TEXT, InputKind.IMAGE), tools = false)),
            refreshedAt = 1_700_000_000_000,
        )

        val printed = list.toString() + list.models.single().toString()

        assertEquals(list, Json.decodeFromString(ModelList.serializer(), Json.encodeToString(ModelList.serializer(), list)))
        assertFalse(printed, printed.contains("private"))
        assertEquals("ModelList(models=1, refreshedAt=1700000000000)", list.toString())
    }

    // Plan 9A, decision 1: a list stored before Kestrel kept the provider's prompt limit reads that limit as unknown, and a
    // stored limit survives the settings' JSON (SettingsStore's form: unknown keys ignored, defaults written).
    @Test
    fun aListStoredWithoutThePromptLimitReadsItAsUnknownAndAStoredLimitSurvives() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val older = """{"models":[{"id":"gpt-6-luna","name":"GPT-6 Luna","input":["TEXT"],"reasoning":false,"reasoningEfforts":null,""" +
            """"contextWindow":400000,"maxTokens":128000,"tools":true,"streaming":true,"style":"RESPONSES","copilotPath":"/responses"}],"refreshedAt":1}"""

        val read = json.decodeFromString(ModelList.serializer(), older).models.single()

        assertEquals(400_000, read.contextWindow)
        assertNull(read.promptLimit)
        val limited = ModelList(listOf(read.copy(promptLimit = 272_000)), refreshedAt = 2)
        assertEquals(272_000, json.decodeFromString(ModelList.serializer(), json.encodeToString(ModelList.serializer(), limited)).models.single().promptLimit)
    }
}
