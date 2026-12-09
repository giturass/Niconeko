package io.ericlee.niconeko.data

import io.ericlee.niconeko.data.comments.parseComments
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class CommentRepositoryTest {
    @Test fun `public comments are sorted deduplicated and preserve style commands`() {
        val comments = parseComments("""
          {"meta":{"status":200},"data":{"threads":[
            {"id":"123","fork":"main","comments":[
              {"id":"2","vposMs":5000,"body":"Second","commands":["ue","red"]},
              {"id":"1","vposMs":1000,"body":"First","commands":["184"],"score":-100},
              {"id":"1","vposMs":1000,"body":"First","commands":["184"]},
              {"id":"3","vposMs":-1,"body":"Invalid"},
              {"id":"4","vposMs":500,"body":""}
            ]},
            {"id":"123","fork":"easy","comments":[
              {"id":"1","vposMs":2000,"body":"Easy","commands":[]}
            ]}
          ]}}
        """.trimIndent())
        assertEquals(listOf("First", "Easy", "Second"), comments.map { it.body })
        assertEquals(listOf(1000L, 2000L, 5000L), comments.map { it.positionMs })
        assertEquals(listOf("ue", "red"), comments.last().commands)
        assertEquals(-100, comments.first().score)
    }

    @Test(expected = IOException::class)
    fun `expired thread key is an error instead of an empty successful response`() {
        parseComments("""{"meta":{"status":400,"errorCode":"EXPIRED_TOKEN"}}""")
    }

    @Test fun `video with no comment threads returns empty list`() {
        assertTrue(parseComments("""{"meta":{"status":200},"data":{"threads":[]}}""").isEmpty())
    }
}
