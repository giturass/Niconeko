package io.ericlee.niconeko.data.actions

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.videoIdPattern
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class RemoteVideoPage(
    val videos: List<Video>,
    val totalCount: Int,
    val hasMore: Boolean,
    val hasUnavailableItems: Boolean = false,
)

interface VideoLibrarySource : FavoriteListDeletionSource {
    suspend fun libraryLists(): List<FavoriteList>
    /** Page is one-based; null identifies the official watch-later list. */
    suspend fun libraryPage(listId: String?, page: Int): RemoteVideoPage
}

internal fun parseRemoteVideoPage(root: JsonObject, watchLater: Boolean, page: Int, pageSize: Int): RemoteVideoPage {
    val list = root.obj("data")?.obj(if (watchLater) "watchLater" else "mylist") ?: invalidLibraryResponse()
    val raw = list["items"] as? JsonArray ?: invalidLibraryResponse()
    val total = list.number(if (watchLater) "totalCount" else "totalItemCount")
        ?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: invalidLibraryResponse()
    val hasNext = list.boolean("hasNext") ?: invalidLibraryResponse()
    val invisible = list.boolean("hasInvisibleItems") ?: invalidLibraryResponse()
    if (raw.size > pageSize || (hasNext && (raw.isEmpty() || page.toLong() * pageSize >= total)) ||
        (total == 0L && raw.isNotEmpty())) invalidLibraryResponse()
    val itemIds = raw.map { (it as? JsonObject)?.text("itemId") ?: invalidLibraryResponse() }
    if (itemIds.any { !it.all { digit -> digit in '0'..'9' } || it.toLongOrNull()?.let { id -> id > 0 } != true } ||
        itemIds.distinct().size != itemIds.size) invalidLibraryResponse()
    val videos = raw.mapNotNull { (it as? JsonObject)?.toLibraryVideo() }.distinctBy { it.id }
    // Continue according to the raw server page, even when every row was deleted or inaccessible.
    // Never silently truncate a list whose next page exceeds the application's bounded scan.
    if (hasNext && page >= 100) throw VideoActionException("列表超出可读取范围，请在官方客户端管理后重试。")
    return RemoteVideoPage(videos, total.toInt(), hasNext, invisible || videos.size != raw.size)
}

private fun JsonObject.toLibraryVideo(): Video? {
    if (text("status")?.lowercase() in setOf("deleted", "private", "hidden", "unavailable", "not_found")) return null
    val video = obj("video") ?: return null
    if (video.boolean("isDeleted") == true || video.boolean("isPrivate") == true) return null
    val id = text("watchId")?.takeIf { videoIdPattern.matches(it) } ?: return null
    val payloadId = video.text("id") ?: return null
    if (payloadId != id) return null
    val title = video.text("title")?.takeIf { it.isNotBlank() } ?: return null
    val count = video.obj("count")
    val thumbnail = video.obj("thumbnail")
    val owner = video.obj("owner")
    val creator = owner?.toLibraryCreator()
    return Video(
        id = id, title = title,
        thumbnailUrl = sequenceOf("listingUrl", "largeUrl", "middleUrl", "url")
            .mapNotNull { thumbnail?.text(it)?.secureImage() }.firstOrNull().orEmpty(),
        description = video.text("shortDescription") ?: video.text("description").orEmpty(),
        viewCount = count?.number("view")?.coerceAtLeast(0) ?: 0,
        commentCount = count?.number("comment")?.coerceAtLeast(0) ?: 0,
        likeCount = count?.number("like")?.coerceAtLeast(0) ?: 0,
        countsKnown = listOf("view", "comment", "like").all { count?.number(it)?.let { n -> n >= 0 } == true },
        durationSeconds = video.number("duration")?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
        publishedAt = video.text("registeredAt").orEmpty(),
        author = owner?.text("name").orEmpty(), creator = creator,
    )
}

private fun JsonObject.toLibraryCreator(): Creator? {
    val type = when (text("ownerType") ?: text("type")) {
        "user" -> CreatorType.User
        "channel" -> CreatorType.Channel
        else -> return null
    }
    val rawId = text("id") ?: return null
    val id = if (type == CreatorType.Channel) rawId.removePrefix("ch") else rawId
    return Creator(id, text("name").orEmpty(), text("iconUrl")?.secureImage().orEmpty(), type).takeIf { it.isValid }
}

private fun String.secureImage(): String? = replaceFirst("http://", "https://").toHttpUrlOrNull()
    ?.takeIf { it.isHttps }?.toString()
private fun JsonObject.obj(name: String) = get(name) as? JsonObject
private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
private fun JsonObject.boolean(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun invalidLibraryResponse(): Nothing = throw VideoActionException("账号列表返回了无法读取的数据，请刷新后重试。")
