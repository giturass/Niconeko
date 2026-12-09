package io.ericlee.niconeko.ui.player

/** Only public video identifiers become player URLs; arbitrary persisted URLs are never loaded. */
internal object PlayerUrls {
    private val videoId = Regex("(?:sm|nm|so)?[0-9]+")

    fun watch(id: String): String? = when {
        Regex("lv[1-9][0-9]{0,18}").matches(id) && id.drop(2).toLongOrNull() != null -> "https://live.nicovideo.jp/watch/$id"
        videoId.matches(id) -> "https://www.nicovideo.jp/watch/$id"
        else -> null
    }

}
