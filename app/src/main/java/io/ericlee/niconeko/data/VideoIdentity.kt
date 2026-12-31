package io.ericlee.niconeko.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The watch URL can use a numeric channel alias; video APIs use the canonical so identifier. */
internal fun canonicalVideoId(data: JsonObject, requestedId: String): String? {
    val video = data["video"] as? JsonObject ?: return null
    val id = (video["id"] as? JsonPrimitive)?.contentOrNull
        ?.takeIf { videoIdPattern.matches(it) } ?: return null
    if (id == requestedId) return id
    val watchId = ((data["client"] as? JsonObject)?.get("watchId") as? JsonPrimitive)?.contentOrNull
    return id.takeIf { requestedId.isNotEmpty() && requestedId.all { it in '0'..'9' } &&
        it.startsWith("so") && watchId == it }
}
