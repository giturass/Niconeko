package io.ericlee.niconeko.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class VideoIdentityTest {
    private fun id(requested: String, video: String, watch: String? = null): String? = canonicalVideoId(
        Json.parseToJsonElement("""{"video":{"id":"$video"},"client":{"watchId":${watch?.let { "\"$it\"" } ?: "null"}}}""").jsonObject,
        requested,
    )

    @Test fun `direct video identity stays exact`() {
        assertEquals("sm9", id("sm9", "sm9"))
        assertNull(id("sm9", "sm10", "sm10"))
    }

    @Test fun `numeric channel alias requires matching canonical watch metadata`() {
        assertEquals("so45005125", id("1747756024", "so45005125", "so45005125"))
        assertNull(id("1747756024", "so45005125"))
        assertNull(id("1747756024", "so45005125", "so1"))
    }

    @Test fun `aliases cannot replace regular identifiers or accept nonnumeric input`() {
        assertNull(id("1747756024", "sm9", "sm9"))
        assertNull(id("", "so1", "so1"))
        assertNull(id("数字", "so1", "so1"))
    }
}
