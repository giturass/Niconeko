package io.ericlee.niconeko.data.player

import android.net.Uri
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Nico's future encrypted part can be published with a new KEY after its preload hint.
 * Media3 otherwise decrypts that response using the hint's old key and retries the same
 * chunk forever until its load budget expires. Keep published parts and wait for their
 * actual encryption metadata, rather than fetching speculative encrypted parts.
 * This factory is used only for live playback; it does not change video HLS or HTTP.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class LiveHlsPlaylistParserFactory : HlsPlaylistParserFactory {
    private val delegate = DefaultHlsPlaylistParserFactory()

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        wrap(delegate.createPlaylistParser())

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> = wrap(delegate.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

    private fun wrap(parser: ParsingLoadable.Parser<HlsPlaylist>) = object : ParsingLoadable.Parser<HlsPlaylist> {
        override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = inputStream.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_PLAYLIST_BYTES) {
                    throw ParserException.createForMalformedManifest("直播 HLS 列表过大。", null)
                }
                output.write(buffer, 0, count)
            }
            val playlist = publishedLivePartsOnly(output.toString(Charsets.UTF_8.name()))
            return parser.parse(uri, ByteArrayInputStream(playlist.toByteArray(Charsets.UTF_8)))
        }
    }

    private companion object { const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024 }
}

/** Preserve every server URI, IV, key, sequence, duration and published part verbatim. */
internal fun publishedLivePartsOnly(playlist: String): String {
    var aes128 = false
    return playlist.lineSequence().filter { line ->
        val tag = line.trimStart()
        if (tag.startsWith("#EXT-X-KEY:")) {
            aes128 = Regex("(?:^|,)METHOD=AES-128(?:,|$)").containsMatchIn(tag.substringAfter(':'))
        }
        !(aes128 && tag.startsWith("#EXT-X-PRELOAD-HINT:") &&
            Regex("(?:^|,)TYPE=PART(?:,|$)").containsMatchIn(tag.substringAfter(':')))
    }.joinToString("\n")
}
