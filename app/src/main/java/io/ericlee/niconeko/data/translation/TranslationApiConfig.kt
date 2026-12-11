package io.ericlee.niconeko.data.translation

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Custom translation API configuration; blank fields fall back to default public Index-Translate. */
data class TranslationApiConfig(
    val endpoint: String = "",
    val apiKey: String = "",
    val model: String = "",
) {
    val normalizedEndpoint: String get() = endpoint.trim()
    val normalizedApiKey: String get() = apiKey.trim()
    val normalizedModel: String get() = model.trim()
    val isCustomEndpoint: Boolean get() = normalizedEndpoint.isNotEmpty()
    val hasApiKey: Boolean get() = normalizedApiKey.isNotEmpty()
    val hasCustomModel: Boolean get() = normalizedModel.isNotEmpty()

    fun resolvedEndpointOrNull(defaultEndpoint: HttpUrl = TranslationRepository.ENDPOINT.toHttpUrl()): HttpUrl? {
        if (!isCustomEndpoint) return defaultEndpoint
        val parsed = normalizedEndpoint.toHttpUrlOrNull() ?: return null
        return parsed.takeIf { it.isHttps }
    }

    fun resolvedModel(defaultModel: String = TranslationRepository.MODEL): String =
        if (hasCustomModel) normalizedModel else defaultModel

    fun endpointError(): String? {
        if (!isCustomEndpoint) return null
        return if (resolvedEndpointOrNull() == null) "请输入有效的 https:// 请求地址" else null
    }

    fun apiKeyError(): String? {
        if (!hasApiKey) return null
        val valid = normalizedApiKey.all { it in '\u0020'..'\u007E' }
        return if (!valid) "API Key 仅支持可见 ASCII 字符，不能包含换行或特殊控制字符" else null
    }

    fun modelError(): String? {
        if (!hasCustomModel) return null
        val valid = normalizedModel.length <= 128 && normalizedModel.all { it in '\u0021'..'\u007E' }
        return if (!valid) "模型名称不能包含空格或控制字符，且不超过 128 个字符" else null
    }

    val isValid: Boolean get() = endpointError() == null && apiKeyError() == null && modelError() == null

    fun summaryText(): String {
        val host = resolvedEndpointOrNull()?.host
        val parts = ArrayList<String>(3)
        if (isCustomEndpoint) parts.add("已自定义 · ${host ?: "自定义地址"}")
        else if (hasApiKey || hasCustomModel) parts.add("默认地址")
        if (hasCustomModel) parts.add(normalizedModel)
        if (hasApiKey) parts.add("已设置 API Key")
        return if (parts.isEmpty()) "默认（Bilibili Index-Translate）" else parts.joinToString(" · ")
    }

    override fun toString(): String =
        "TranslationApiConfig(endpoint=${if (isCustomEndpoint) "<custom>" else "<default>"}, model=${if (hasCustomModel) normalizedModel else "<default>"}, hasApiKey=$hasApiKey)"
}
