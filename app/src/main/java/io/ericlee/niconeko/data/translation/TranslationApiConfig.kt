package io.ericlee.niconeko.data.translation

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Custom translation API configuration; blank fields fall back to default public Index-Translate. */
data class TranslationApiConfig(
    val endpoint: String = "",
    val apiKey: String = "",
) {
    val normalizedEndpoint: String get() = endpoint.trim()
    val normalizedApiKey: String get() = apiKey.trim()
    val isCustomEndpoint: Boolean get() = normalizedEndpoint.isNotEmpty()
    val hasApiKey: Boolean get() = normalizedApiKey.isNotEmpty()

    fun resolvedEndpointOrNull(defaultEndpoint: HttpUrl = TranslationRepository.ENDPOINT.toHttpUrl()): HttpUrl? {
        if (!isCustomEndpoint) return defaultEndpoint
        val parsed = normalizedEndpoint.toHttpUrlOrNull() ?: return null
        return parsed.takeIf { it.isHttps }
    }

    fun endpointError(): String? {
        if (!isCustomEndpoint) return null
        return if (resolvedEndpointOrNull() == null) "请输入有效的 https:// 请求地址" else null
    }

    fun apiKeyError(): String? {
        if (!hasApiKey) return null
        val valid = normalizedApiKey.all { it in '\u0020'..'\u007E' }
        return if (!valid) "API Key 仅支持可见 ASCII 字符，不能包含换行或特殊控制字符" else null
    }

    val isValid: Boolean get() = endpointError() == null && apiKeyError() == null

    fun summaryText(): String {
        val host = resolvedEndpointOrNull()?.host
        return when {
            isCustomEndpoint && hasApiKey -> "已自定义 · ${host ?: "自定义地址"} · 已设置 API Key"
            isCustomEndpoint -> "已自定义 · ${host ?: "自定义地址"}"
            hasApiKey -> "默认地址 · 已设置 API Key"
            else -> "默认（Bilibili Index-Translate）"
        }
    }

    override fun toString(): String =
        "TranslationApiConfig(endpoint=${if (isCustomEndpoint) "<custom>" else "<default>"}, hasApiKey=$hasApiKey)"
}
