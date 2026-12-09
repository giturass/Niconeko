package io.ericlee.niconeko.data.live

import io.ericlee.niconeko.data.Creator
import io.ericlee.niconeko.data.CreatorType
import io.ericlee.niconeko.data.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Display information for the shared media session, without video counters or video account actions. */
fun LiveProgram.toPlaybackItem(): Video = Video(
    id = id,
    title = title,
    thumbnailUrl = thumbnailUrl,
    description = description,
    author = providerName,
    publishedAt = startedAt,
    countsKnown = false,
    creator = creator,
)

/** IDs come from explicit user/channel fields, never a community or the current viewer. */
internal fun liveCreator(rawId: String?, name: String?, icon: String?, type: CreatorType): Creator? {
    val id = rawId?.let { if (type == CreatorType.Channel) it.removePrefix("ch") else it } ?: return null
    val displayName = name?.takeIf { it.isNotBlank() } ?: return null
    val image = icon?.replaceFirst("http://", "https://")?.toHttpUrlOrNull()
        ?.takeIf { it.isHttps }?.toString().orEmpty()
    return Creator(id, displayName, image, type).takeIf { it.isValid }
}
