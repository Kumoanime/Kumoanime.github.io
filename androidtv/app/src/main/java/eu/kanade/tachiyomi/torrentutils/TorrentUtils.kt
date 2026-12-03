package eu.kanade.tachiyomi.torrentutils

import eu.kanade.tachiyomi.torrentutils.model.TorrentInfo
import kotlinx.coroutines.runBlocking

/**
 * Aniyomi resolves torrents through its own torrent server. Kumo has none, so
 * extensions that ask for torrent info get a clear error instead.
 */
object TorrentUtils {
    suspend fun getTorrentInfo(
        url: String,
        title: String,
    ): TorrentInfo {
        throw UnsupportedOperationException("Kumo doesn't play torrents from extensions")
    }

    @Deprecated(
        "Kept for extensions built when getTorrentInfo was not a suspend function",
        level = DeprecationLevel.HIDDEN,
    )
    @JvmName("getTorrentInfo")
    fun blockingShimForGetTorrentInfo(
        url: String,
        title: String,
    ): TorrentInfo = runBlocking { getTorrentInfo(url, title) }
}
