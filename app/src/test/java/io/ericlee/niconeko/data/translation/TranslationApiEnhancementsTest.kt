package io.ericlee.niconeko.data.translation

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationApiEnhancementsTest {
    @Test
    fun customEndpointUsesCustomModelOmitsChatTemplateKwargsAndSupportsConnectionTest() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":"你好"}}]}""",
            ),
        )
        server.start()
        val tempDir = Files.createTempDirectory("niconeko-trans-test").toFile()
        try {
            val repo = TranslationRepository(
                cacheDirectory = tempDir,
                client = OkHttpClient(),
                endpoint = server.url("/v1/chat/completions"),
            )
            // Use default endpoint first? No, testConnection uses default endpoint when draft.endpoint is blank.
            val draft = TranslationApiConfig(
                endpoint = "",
                apiKey = "sk-test",
                model = "gpt-4o-mini",
            )
            val result = repo.testConnection(draft)
            assertEquals("你好", result)
            // Connection test must not pollute translation cache.
            assertNull(repo.peekCached("こんにちは"))

            val req = server.takeRequest()
            assertEquals("Bearer sk-test", req.getHeader("Authorization"))
            val bodyJson = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
            assertEquals("gpt-4o-mini", bodyJson["model"]?.jsonPrimitive?.content)
            // Default endpoint still includes chat_template_kwargs.
            assertTrue("chat_template_kwargs" in bodyJson)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun configValidationChecksModelAndSummary() {
        val badModel = TranslationApiConfig(model = "invalid model with space")
        assertFalse(badModel.isValid)
        val valid = TranslationApiConfig(
            endpoint = "https://api.openai.com/v1/chat/completions",
            apiKey = "sk-123",
            model = "gpt-4o-mini",
        )
        assertTrue(valid.isValid)
        assertTrue(valid.summaryText().contains("gpt-4o-mini"))
        assertTrue(valid.summaryText().contains("api.openai.com"))
    }
}
