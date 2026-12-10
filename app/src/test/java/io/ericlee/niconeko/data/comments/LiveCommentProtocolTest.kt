package io.ericlee.niconeko.data.comments

import java.io.IOException
import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LiveCommentProtocolTest {
    @Test fun `official protobuf chat preserves server id program time user modifiers and timestamp`() {
        val modifier = proto(n(1, 2), n(2, 2), n(3, 11), n(5, 1), n(6, 1))
        val chat = proto(s(1, "真实直播评论"), n(3, 12345), s(6, "anonymous-user"), b(7, modifier), n(8, 77))
        val comment = decodeLiveComment(chunk("server-id", chat))!!
        assertEquals("server-id", comment.id)
        assertEquals("真实直播评论", comment.body)
        assertEquals(123450L, comment.positionMs)
        assertEquals("anonymous-user", comment.userId)
        assertEquals(listOf("ue", "big", "red2", "mincho", "translucent"), comment.commands)
        assertEquals("2026-12-10T00:00:00.500Z", comment.postedAt)
    }

    @Test fun `overflow chat rgb and raw user id are accepted without synthetic ids`() {
        val rgb = proto(n(1, 255), n(2, 64), n(3, 0))
        val chat = proto(s(1, "RGB"), n(3, 0), n(5, 42), b(7, proto(b(4, rgb))))
        val meta = proto(s(1, "overflow-id"))
        val comment = decodeLiveComment(proto(b(1, meta), b(2, proto(b(20, chat)))))!!
        assertEquals("42", comment.userId)
        assertTrue("#ff4000" in comment.commands)
        assertNull(decodeLiveComment(proto(b(2, proto(b(1, chat))))))
    }

    @Test fun `non chat state signal and malformed chat metadata never become comments`() {
        assertNull(decodeLiveComment(proto(n(5, 0))))
        assertNull(decodeLiveComment(proto(b(1, proto(s(1, "id"))), b(4, byteArrayOf()))))
        assertNull(decodeLiveComment(chunk("", proto(s(1, "body")))))
        assertNull(decodeLiveComment(chunk("id", proto(s(1, " ")))))
        assertNull(decodeLiveComment(chunk("id", proto(s(1, "negative"), n(3, -1L)))))
    }

    @Test fun `view entries follow supplied segment previous and continuation`() {
        val segment = proto(s(3, "https://mpn.live.nicovideo.jp/segment"))
        assertEquals("https://mpn.live.nicovideo.jp/segment", decodeLiveCommentEntry(proto(b(1, segment))).segmentUri)
        assertEquals("https://mpn.live.nicovideo.jp/segment", decodeLiveCommentEntry(proto(b(3, segment))).segmentUri)
        assertEquals(1730000000L, decodeLiveCommentEntry(proto(b(4, proto(n(1, 1730000000L))))).nextAt)
        assertNull(decodeLiveCommentEntry(proto(b(2, proto(s(2, "archive"))))).segmentUri)
    }

    @Test fun `delimited transport handles multiple frames and rejects truncation oversized and overflowing lengths`() {
        val buffer = Buffer().write(varint(3)).write(byteArrayOf(1,2,3)).write(varint(1)).writeByte(9)
        assertArrayEquals(byteArrayOf(1,2,3), readLiveCommentFrame(buffer))
        assertArrayEquals(byteArrayOf(9), readLiveCommentFrame(buffer))
        assertNull(readLiveCommentFrame(buffer))
        for (bad in listOf(Buffer().write(varint(10)).writeByte(1), Buffer().write(varint(MAX_LIVE_FRAME_BYTES+1)),
            Buffer().write(byteArrayOf(-128,-128,-128,-128,-128)))) {
            assertTrue(runCatching { readLiveCommentFrame(bad) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun `unknown valid protobuf fields are skipped but invalid wire and nested lengths fail safely`() {
        val frame = proto(chunk("id", proto(s(1, "hello"))), n(99, 123))
        assertEquals("hello", decodeLiveComment(frame)?.body)
        assertTrue(runCatching { decodeLiveComment(byteArrayOf(0)) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { decodeLiveComment(byteArrayOf(10, 127)) }.exceptionOrNull() is IOException)
    }

    @Test fun `live post maps commands to official structured fields and preserves unicode body`() {
        val message = Json.parseToJsonElement(liveCommentPostMessage("😀 原文", 123456,
            listOf("184", "shita", "small", "blue", "gothic"))).jsonObject
        assertEquals("postComment", message["type"]!!.jsonPrimitive.content)
        val data = message["data"]!!.jsonObject
        assertEquals("😀 原文", data["text"]!!.jsonPrimitive.content)
        assertEquals(12345L, data["vpos"]!!.jsonPrimitive.longOrNull)
        assertEquals(true, data["isAnonymous"]!!.jsonPrimitive.booleanOrNull)
        assertEquals("shita", data["position"]!!.jsonPrimitive.content)
        assertEquals("small", data["size"]!!.jsonPrimitive.content)
        assertEquals("blue", data["color"]!!.jsonPrimitive.content)
        assertEquals("gothic", data["font"]!!.jsonPrimitive.content)
        assertFalse(data.containsKey("postKey"))
        assertFalse(data.containsKey("mail"))
    }

    @Test fun `live post rejects unsupported commands invalid positions and excessive unicode without rewriting`() {
        for (commands in listOf(listOf("#ff0000"), listOf("unknown"), listOf("translucent"), List(17) { "184" }))
            assertTrue(runCatching { liveCommentPostMessage("body", 0, commands) }.exceptionOrNull() is LiveCommentException)
        for (position in listOf(-1L, Int.MAX_VALUE.toLong()*10+10))
            assertTrue(runCatching { liveCommentPostMessage("body", position, emptyList()) }.isFailure)
        assertTrue(runCatching { liveCommentPostMessage("😀".repeat(76), 0, emptyList()) }.isFailure)
        assertTrue(runCatching { liveCommentPostMessage("\u0000", 0, emptyList()) }.isFailure)
        assertTrue(runCatching { liveCommentPostMessage("😀".repeat(75), 0, emptyList()) }.isSuccess)
    }

    @Test fun `message resources reject foreign insecure credentialed and nonstandard URLs`() {
        assertNotNull(liveCommentUrl("https://mpn.live.nicovideo.jp/view"))
        for (url in listOf("http://mpn.live.nicovideo.jp/view", "https://mpn.live.nicovideo.jp.evil.example/view",
            "https://user:password@mpn.live.nicovideo.jp/view", "https://mpn.live.nicovideo.jp:8443/view")) assertNull(liveCommentUrl(url))
        assertEquals(1796860800000L, liveTimestampMs(JsonPrimitive("2026-12-10T09:00:00+09:00")))
        assertNull(liveTimestampMs(JsonPrimitive("invalid")))
    }

    private fun chunk(id: String, chat: ByteArray) = proto(
        b(1, proto(s(1, id), b(2, proto(n(1, 1796860800), n(2, 500000000))))), b(2, proto(b(1, chat))))
}

internal fun proto(vararg bytes: ByteArray): ByteArray = bytes.fold(byteArrayOf()) { all, value -> all + value }
internal fun n(field: Int, value: Long) = varint(field.toLong() shl 3) + varint(value)
internal fun s(field: Int, text: String) = b(field, text.toByteArray())
internal fun b(field: Int, value: ByteArray) = varint((field.toLong() shl 3) or 2) + varint(value.size.toLong()) + value
internal fun varint(number: Long): ByteArray {
    var n = number
    val result = mutableListOf<Byte>()
    do {
        val part = (n and 127).toInt()
        n = n ushr 7
        result += (part or if (n == 0L) 0 else 128).toByte()
    } while (n != 0L)
    return result.toByteArray()
}
