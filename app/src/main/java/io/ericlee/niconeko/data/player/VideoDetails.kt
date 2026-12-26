package io.ericlee.niconeko.data.player

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import io.ericlee.niconeko.data.videoIdPattern
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class VideoDetails(
    val id: String,
    val canonicalId: String = id,
    val title: String? = null,
    val description: String? = null,
    val tags: List<String>? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    val publishedAt: String? = null,
    val viewCount: Long? = null,
    val commentCount: Long? = null,
    val likeCount: Long? = null,
    val creator: Creator? = null,
) {
    fun withFallback(previous: VideoDetails?): VideoDetails {
        if (previous?.id != id) return this
        return copy(title = title ?: previous.title, description = description ?: previous.description,
            tags = tags ?: previous.tags, thumbnailUrl = thumbnailUrl ?: previous.thumbnailUrl,
            durationSeconds = durationSeconds ?: previous.durationSeconds, publishedAt = publishedAt ?: previous.publishedAt,
            viewCount = viewCount ?: previous.viewCount, commentCount = commentCount ?: previous.commentCount,
            likeCount = likeCount ?: previous.likeCount, creator = creator ?: previous.creator)
    }

    fun applyTo(video: Video): Video {
        if (id != video.id) return video
        return video.copy(
            title = title ?: video.title, description = description ?: video.description,
            tags = tags ?: video.tags, thumbnailUrl = thumbnailUrl ?: video.thumbnailUrl,
            durationSeconds = durationSeconds ?: video.durationSeconds, publishedAt = publishedAt ?: video.publishedAt,
            viewCount = viewCount ?: video.viewCount, commentCount = commentCount ?: video.commentCount,
            likeCount = likeCount ?: video.likeCount,
            countsKnown = video.countsKnown || viewCount != null && commentCount != null && likeCount != null,
            creator = creator ?: video.creator, author = creator?.name ?: video.author,
        )
    }
}

internal fun parseVideoDetails(data: JsonObject?, requestedId: String): VideoDetails? {
    val video = data?.get("video") as? JsonObject ?: return null
    val canonicalId = video.text("id")?.takeIf { videoIdPattern.matches(it) } ?: return null
    val alias = requestedId.all(Char::isDigit) && canonicalId.startsWith("so") &&
        (data["client"] as? JsonObject)?.text("watchId") == canonicalId
    if (canonicalId != requestedId && !alias) return null
    val tagItems = (data["tag"] as? JsonObject)?.get("items") as? JsonArray
    val tags = tagItems?.let { items ->
        items.mapNotNull { (it as? JsonObject)?.text("name")?.trim()?.takeIf(String::isNotBlank) }
            .distinct().takeIf { it.isNotEmpty() || items.isEmpty() }
    }
    val count = video["count"] as? JsonObject
    val thumbnail = video["thumbnail"] as? JsonObject
    val channel = data["channel"] as? JsonObject
    val owner = channel ?: data["owner"] as? JsonObject
    val creator = owner?.let {
        val type = if (channel != null) CreatorType.Channel else CreatorType.User
        val name = (it.text(if (channel != null) "name" else "nickname") ?: it.text("name"))?.takeIf(String::isNotBlank)
        val id = it.text("id")?.removePrefix("ch")
        if (name == null || id == null) null else Creator(id, name,
            (it.text("iconUrl") ?: (it["thumbnail"] as? JsonObject)?.text("url")).secureImage().orEmpty(), type)
            .takeIf(Creator::isValid)
    }
    return VideoDetails(requestedId, canonicalId = canonicalId, title = video.text("title")?.takeIf(String::isNotBlank),
        description = video.text("description"), tags = tags,
        thumbnailUrl = (thumbnail?.text("largeUrl") ?: thumbnail?.text("player") ?: thumbnail?.text("url")).secureImage(),
        durationSeconds = (video["duration"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 },
        publishedAt = video.text("registeredAt")?.takeIf(String::isNotBlank),
        viewCount = count.long("view"), commentCount = count.long("comment"), likeCount = count.long("like"), creator = creator)
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject?.long(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
private fun String?.secureImage(): String? = this?.replaceFirst("http://", "https://")
    ?.takeIf { it.toHttpUrlOrNull()?.isHttps == true }
