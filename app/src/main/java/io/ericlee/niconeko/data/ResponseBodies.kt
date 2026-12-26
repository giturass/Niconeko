package io.ericlee.niconeko.data

import java.io.IOException
import java.nio.charset.StandardCharsets
import okhttp3.ResponseBody

internal fun ResponseBody.readBoundedString(maxBytes: Long = 4L * 1024 * 1024): String {
    require(maxBytes in 1 until Long.MAX_VALUE)
    if (contentLength() > maxBytes) throw IOException("服务返回的数据过大，请稍后重试。")
    val input = source()
    input.request(maxBytes + 1)
    if (input.buffer.size > maxBytes) throw IOException("服务返回的数据过大，请稍后重试。")
    return input.readString(contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8)
}
