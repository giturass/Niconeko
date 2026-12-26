package io.ericlee.niconeko.data

import java.io.IOException
import okhttp3.MediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.*
import org.junit.Test

class ResponseBodiesTest {
    @Test fun `exact byte limit preserves unicode`() {
        assertEquals("猫", "猫".toResponseBody().readBoundedString(3))
    }

    @Test fun `known oversized body is rejected before reading`() {
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = 100L
            override fun source(): BufferedSource = error("Must not read oversized response")
        }
        try { body.readBoundedString(4); fail("Expected byte limit") } catch (_: IOException) { }
    }

    @Test fun `unknown length body cannot bypass the limit`() {
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source(): BufferedSource = Buffer().writeUtf8("12345678")
        }
        try { body.readBoundedString(4); fail("Expected byte limit") } catch (_: IOException) { }
    }
}
