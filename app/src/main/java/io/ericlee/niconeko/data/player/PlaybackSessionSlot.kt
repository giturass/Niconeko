package io.ericlee.niconeko.data.player

/** Identity excludes display text; translating a title must not restart the stream. */
internal class PlaybackRequest(val videoId: String, private val cookie: String?, val reloadToken: Int) {
    fun matches(other: PlaybackRequest): Boolean =
        videoId == other.videoId && cookie == other.cookie && reloadToken == other.reloadToken

    fun matchesPlaybackOnly(other: PlaybackRequest): Boolean =
        videoId == other.videoId && reloadToken == other.reloadToken
}

/** One service-owned session. UI detach does not clear it; replacement and explicit close do. */
internal class PlaybackSessionSlot<T : Any>(private val release: (T) -> Unit) {
    var value: T? = null
        private set
    private var request: PlaybackRequest? = null

    fun obtain(nextRequest: PlaybackRequest, retainExisting: Boolean = false, create: () -> T): T {
        value?.takeIf { request?.matches(nextRequest) == true ||
            (retainExisting && request?.matchesPlaybackOnly(nextRequest) == true) }?.let { return it }
        clear()
        return create().also {
            value = it
            request = nextRequest
        }
    }

    fun clear() {
        val previous = value
        // Clear ownership before cleanup, even if cleanup fails or re-enters.
        value = null
        request = null
        previous?.let(release)
    }
}
