package io.ericlee.niconeko.data.comments

import java.io.EOFException
import java.io.IOException
import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.BufferedSource

/** Only official HTTPS message resources received from the current watching connection are accepted. */
internal fun liveCommentUrl(value: String): HttpUrl? = value.takeIf { it.length <= 16_384 }
    ?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
            it.host.endsWith(".nicovideo.jp")
    }

internal fun liveTimestampMs(value: JsonElement?): Long? {
    val primitive = value as? JsonPrimitive ?: return null
    return primitive.longOrNull?.takeIf { it in 1..253_402_300_799_999L }
        ?: runCatching { Instant.parse(primitive.content).toEpochMilli() }.getOrNull()
            ?.takeIf { it in 1..253_402_300_799_999L }
}

/** Official size-delimited protobuf transport, with a bound before allocating each frame. */
internal fun readLiveCommentFrame(source: BufferedSource): ByteArray? {
    if (source.exhausted()) return null
    var size = 0L
    for (index in 0..4) {
        val byte = source.readByte().toInt() and 0xff
        size = size or ((byte and 0x7f).toLong() shl (7 * index))
        if (byte and 0x80 == 0) {
            if (size > MAX_LIVE_FRAME_BYTES) throw IOException("直播评论消息过大。")
            return source.readByteArray(size)
        }
    }
    throw IOException("直播评论消息长度无效。")
}

internal const val MAX_LIVE_FRAME_BYTES = 1024 * 1024L

/** Minimal wire reader for the official schema; unknown fields are skipped without inventing data. */
private class ProtoFields(private val bytes: ByteArray) {
    private var offset = 0
    val values = linkedMapOf<Int, MutableList<Any>>()
    init {
        while (offset < bytes.size) {
            val tag = varint()
            val field = (tag ushr 3).toInt()
            if (field <= 0 || field > 0x1fffffff) throw IOException("直播评论消息字段无效。")
            val value: Any = when ((tag and 7).toInt()) {
                0 -> varint()
                1 -> take(8)
                2 -> {
                    val size = varint()
                    if (size < 0 || size > MAX_LIVE_FRAME_BYTES) throw IOException("直播评论消息过大。")
                    take(size.toInt())
                }
                5 -> take(4)
                else -> throw IOException("直播评论消息格式暂不支持。")
            }
            values.getOrPut(field) { mutableListOf() }.add(value)
        }
    }
    private fun take(size: Int): ByteArray {
        if (size < 0 || size > bytes.size - offset) throw EOFException("直播评论消息不完整。")
        return bytes.copyOfRange(offset, offset + size).also { offset += size }
    }
    private fun varint(): Long {
        var result = 0L
        for (index in 0..9) {
            if (offset >= bytes.size) throw EOFException("直播评论消息不完整。")
            val byte = bytes[offset++].toInt() and 0xff
            if (index == 9 && byte > 1) throw IOException("直播评论消息数字无效。")
            result = result or ((byte and 0x7f).toLong() shl (7 * index))
            if (byte and 0x80 == 0) return result
        }
        throw IOException("直播评论消息数字无效。")
    }
    fun bytes(field: Int): ByteArray? = values[field]?.lastOrNull() as? ByteArray
    fun text(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
    fun number(field: Int): Long? = values[field]?.lastOrNull() as? Long
    fun message(field: Int): ProtoFields? = bytes(field)?.let(::ProtoFields)
}

internal data class LiveCommentEntry(val segmentUri: String? = null, val nextAt: Long? = null)

internal fun decodeLiveCommentEntry(frame: ByteArray): LiveCommentEntry {
    val entry = ProtoFields(frame)
    // segment=1 and previous=3 are size-delimited ChunkedMessage streams. Backward is a
    // different PackedSegment format; recent live reception does not traverse its archive.
    val segment = entry.message(1) ?: entry.message(3)
    return LiveCommentEntry(segmentUri = segment?.text(3), nextAt = entry.message(4)?.number(1)?.takeIf { it > 0 })
}

private val LIVE_POSITIONS = listOf("naka", "shita", "ue")
private val LIVE_SIZES = listOf("medium", "small", "big")
private val LIVE_COLORS = listOf("white", "red", "pink", "orange", "yellow", "green", "cyan", "blue", "purple", "black",
    "white2", "red2", "pink2", "orange2", "yellow2", "green2", "cyan2", "blue2", "purple2", "black2")
private val LIVE_FONTS = listOf("defont", "mincho", "gothic")

internal fun decodeLiveComment(frame: ByteArray): DanmakuComment? {
    val chunk = ProtoFields(frame)
    val meta = chunk.message(1) ?: return null
    val id = meta.text(1)?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
    val message = chunk.message(2) ?: return null
    val chat = message.message(1) ?: message.message(20) ?: return null
    val body = chat.text(1)?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return null
    val vpos = chat.number(3) ?: 0L
    if (vpos < 0 || vpos > Int.MAX_VALUE) return null
    val commands = mutableListOf<String>()
    chat.message(7)?.let { modifier ->
        commands += LIVE_POSITIONS.getOrElse((modifier.number(1) ?: 0).toInt()) { "naka" }
        commands += LIVE_SIZES.getOrElse((modifier.number(2) ?: 0).toInt()) { "medium" }
        val full = modifier.message(4)
        if (full != null) {
            val components = (1..3).map { full.number(it) ?: 0L }
            if (components.all { it in 0..255 }) commands += "#" + components.joinToString("") { it.toString(16).padStart(2, '0') }
        } else commands += LIVE_COLORS.getOrElse((modifier.number(3) ?: 0).toInt()) { "white" }
        commands += LIVE_FONTS.getOrElse((modifier.number(5) ?: 0).toInt()) { "defont" }
        if (modifier.number(6) == 1L) commands += "translucent"
    }
    val at = meta.message(2)?.let { timestamp ->
        val seconds = timestamp.number(1) ?: 0
        val nanos = timestamp.number(2) ?: 0
        if (seconds > 0 && seconds < 253_402_300_800 && nanos in 0..999_999_999)
            runCatching { Instant.ofEpochSecond(seconds, nanos).toString() }.getOrNull() else null
    }.orEmpty()
    return DanmakuComment(id = id, body = body, positionMs = vpos * 10L, commands = commands,
        userId = chat.text(6) ?: chat.number(5)?.toString().orEmpty(), postedAt = at)
}

internal fun liveCommentPostMessage(body: String, positionMs: Long, commands: List<String>): String {
    if (body.isBlank()) throw LiveCommentException("请输入弹幕内容。")
    if (commentBodyCodePointCount(body) > 75) throw LiveCommentException("弹幕最多可输入 75 个字符。")
    if (body.any { it == '\u0000' || (it.code < 32 && it !in "\n\t") }) throw LiveCommentException("弹幕含有不支持的字符。")
    if (positionMs < 0 || positionMs / 10 > Int.MAX_VALUE) throw LiveCommentException("直播评论时间无效，请重新打开输入框。")
    val style = commands.map { command ->
        val normalized = command.lowercase(Locale.ROOT)
        val color = COMMENT_COLOR_COMMANDS[normalized]
        if (normalized !in LIVE_COLORS && color != null)
            LIVE_COLORS.firstOrNull { COMMENT_COLOR_COMMANDS[it] == color } ?: normalized
        else normalized
    }
    if (style.size > 16 || style.any { it !in LIVE_POSITIONS + LIVE_SIZES + LIVE_COLORS + LIVE_FONTS + "184" })
        throw LiveCommentException("直播暂不支持此弹幕命令。")
    val data = buildJsonObject {
        put("text", body); put("vpos", positionMs / 10); put("isAnonymous", "184" in style)
        style.firstOrNull { it in LIVE_SIZES }?.let { put("size", it) }
        style.firstOrNull { it in LIVE_POSITIONS }?.let { put("position", it) }
        style.firstOrNull { it in LIVE_COLORS }?.let { put("color", it) }
        style.firstOrNull { it in LIVE_FONTS }?.let { put("font", it) }
    }
    return buildJsonObject { put("type", "postComment"); put("data", data) }.toString()
}
