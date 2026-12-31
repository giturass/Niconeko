package io.ericlee.niconeko.data.live

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun parseFollowedOnAirLive(root: JsonObject): List<LiveProgram> {
    val reason = root.textField("reason")?.trim()
    if (!reason.isNullOrBlank()) {
        if (reason.equals("Unauthorized", ignoreCase = true)) throw followedLiveError(401)
        throw invalidFollowedLiveResponse()
    }
    val meta = root["meta"] as? JsonObject
    val status = meta?.longField("status")?.takeIf { it in 100L..599L }?.toInt()
    if (status != null && status !in 200..299) {
        throw followedLiveError(status)
    }
    val onair = root["onair"] as? JsonObject ?: throw invalidFollowedLiveResponse()
    val rawItems = onair["items"] ?: return emptyList()
    if (rawItems is JsonNull) return emptyList()
    val items = rawItems as? JsonArray ?: throw invalidFollowedLiveResponse()
    if (items.size > 100) throw invalidFollowedLiveResponse()
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = item.textField("id")?.let(::parseLiveProgramId) ?: return@mapNotNull null
        val normalizedStatus = item.textField("status")?.trim()?.uppercase()
        if (normalizedStatus != null && normalizedStatus != "ON_AIR" && normalizedStatus != "ONAIR") {
            return@mapNotNull null
        }
        val providerType = item.textField("providerType")?.trim()?.lowercase()
        val socialGroup = item["socialGroup"] as? JsonObject
        val userId = item.textField("userId")?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L }
        val userName = item.textField("userName")?.trim().orEmpty()
        val ownerIconUrl = item.textField("ownerIconUrl")?.secureHttpsImage().orEmpty()
        val groupName = socialGroup?.textField("name")?.trim().orEmpty()
        val groupIconUrl = socialGroup?.textField("thumbnailUrl")?.secureHttpsImage().orEmpty()
        val channelId = socialGroup?.textField("id")?.trim()
            ?.takeIf { it.startsWith("ch") }
            ?.removePrefix("ch")
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && (it.toLongOrNull() ?: 0L) > 0L }
        val isChannel = providerType == "channel" || channelId != null
        val creator = when {
            isChannel && channelId != null -> Creator(
                id = channelId,
                name = groupName.ifBlank { userName },
                iconUrl = groupIconUrl.ifBlank { ownerIconUrl },
                type = CreatorType.Channel,
            ).takeIf(Creator::isValid)
            userId != null -> Creator(
                id = userId,
                name = userName,
                iconUrl = ownerIconUrl,
                type = CreatorType.User,
            ).takeIf(Creator::isValid)
            else -> null
        }
        val providerName = if (isChannel) groupName.ifBlank { userName } else userName.ifBlank { groupName }
        val providerIconUrl = if (isChannel) groupIconUrl.ifBlank { ownerIconUrl } else ownerIconUrl.ifBlank { groupIconUrl }
        val listingThumbnail = item["listingThumbnail"] as? JsonObject
        val thumbnailUrl = listingThumbnail?.textField("middle")?.secureHttpsImage()
            ?: listingThumbnail?.textField("xlarge")?.secureHttpsImage()
            ?: providerIconUrl
        val title = item.textField("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: item.textField("shortTitle")?.trim()?.takeIf { it.isNotBlank() }
            ?: providerName.ifBlank { id }
        val statistics = item["statistics"] as? JsonObject
        LiveProgram(
            id = id,
            title = title,
            thumbnailUrl = thumbnailUrl,
            providerName = providerName,
            providerIconUrl = providerIconUrl,
            status = "ON_AIR",
            viewerCount = statistics?.longField("watchCount")?.coerceAtLeast(0L),
            commentCount = statistics?.longField("commentCount")?.coerceAtLeast(0L),
            isMemberOnly = item.boolField("isMemberOnly") == true,
            isPaid = item.boolField("isPayProgram") == true,
            creator = creator,
        )
    }.distinctBy { it.id }
}

internal fun parseCreatorOnAirLive(root: JsonObject, fallbackCreator: Creator): LiveProgram? {
    val meta = root["meta"] as? JsonObject ?: throw invalidFollowedLiveResponse()
    val status = meta.longField("status")?.takeIf { it in 100L..599L }?.toInt()
        ?: throw invalidFollowedLiveResponse()
    if (status !in 200..299) throw followedLiveError(status)
    val data = root["data"] as? JsonObject ?: return null
    val rawList = data["programsList"] ?: return null
    if (rawList is JsonNull) return null
    val programs = rawList as? JsonArray ?: throw invalidFollowedLiveResponse()
    return programs.firstNotNullOfOrNull { element ->
        val item = element as? JsonObject ?: return@firstNotNullOfOrNull null
        val id = (item["id"] as? JsonObject)?.textField("value")?.let(::parseLiveProgramId)
            ?: return@firstNotNullOfOrNull null
        val program = item["program"] as? JsonObject ?: return@firstNotNullOfOrNull null
        val schedule = program["schedule"] as? JsonObject ?: return@firstNotNullOfOrNull null
        val normalizedStatus = schedule.textField("status")?.trim()?.uppercase()
        if (normalizedStatus != "ON_AIR" && normalizedStatus != "ONAIR") {
            return@firstNotNullOfOrNull null
        }
        val provider = item["programProvider"] as? JsonObject
        val socialGroup = item["socialGroup"] as? JsonObject
        val icons = provider?.get("icons") as? JsonObject
        val isChannel = fallbackCreator.type == CreatorType.Channel ||
            program.textField("provider")?.equals("CHANNEL", ignoreCase = true) == true
        val providerName = when {
            isChannel -> socialGroup?.textField("name")?.trim().orEmpty()
                .ifBlank { provider?.textField("name")?.trim().orEmpty() }
                .ifBlank { fallbackCreator.name }
            else -> provider?.textField("name")?.trim().orEmpty()
                .ifBlank { fallbackCreator.name }
        }
        val providerIconUrl = when {
            isChannel -> socialGroup?.textField("thumbnail")?.secureHttpsImage()
                ?: socialGroup?.textField("thumbnailSmall")?.secureHttpsImage()
                ?: fallbackCreator.iconUrl.secureHttpsImage().orEmpty()
            else -> icons?.textField("uri150x150")?.secureHttpsImage()
                ?: icons?.textField("uri50x50")?.secureHttpsImage()
                ?: fallbackCreator.iconUrl.secureHttpsImage().orEmpty()
        }
        val thumbnail = item["thumbnail"] as? JsonObject
        val listing = thumbnail?.get("listing") as? JsonObject
        val screenshot = thumbnail?.get("screenshot") as? JsonObject
        val thumbnailUrl = listing?.textField("middle")?.secureHttpsImage()
            ?: (listing?.get("xlarge") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: (listing?.get("large") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: (thumbnail?.get("large") as? JsonObject)?.textField("value")?.secureHttpsImage()
            ?: screenshot?.textField("middle")?.secureHttpsImage()
            ?: providerIconUrl
        val creator = Creator(
            id = fallbackCreator.id,
            name = providerName,
            iconUrl = providerIconUrl,
            type = fallbackCreator.type,
        ).takeIf(Creator::isValid) ?: fallbackCreator
        val title = program.textField("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: providerName.ifBlank { id }
        val statistics = item["statistics"] as? JsonObject
        LiveProgram(
            id = id,
            title = title,
            thumbnailUrl = thumbnailUrl,
            providerName = providerName,
            providerIconUrl = providerIconUrl,
            status = "ON_AIR",
            viewerCount = (statistics?.get("viewers") as? JsonObject)?.longField("value")?.coerceAtLeast(0L),
            commentCount = (statistics?.get("comments") as? JsonObject)?.longField("value")?.coerceAtLeast(0L),
            creator = creator,
        )
    }
}

private fun JsonObject.textField(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.longField(name: String): Long? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolField(name: String): Boolean? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun String.secureHttpsImage(): String? =
    replaceFirst("http://", "https://").toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()
internal fun invalidFollowedLiveResponse() =
    LiveDiscoveryException("关注直播返回了无法读取的数据，请稍后重试。")
internal fun followedLiveError(status: Int) = LiveDiscoveryException(
    when (status) {
        401 -> "登录已失效，请重新登录后重试。"
        403 -> "关注直播服务拒绝访问，请稍后重试。"
        429 -> "请求过于频繁，请稍后重试。"
        else -> "关注直播暂时无法加载（HTTP $status），请稍后重试。"
    },
    requiresLogin = status == 401,
)
