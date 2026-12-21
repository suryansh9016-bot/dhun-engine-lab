package com.flute.engine

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Search leg. Reuses Flute's proven InnerTube search (WEB_REMIX first,
 * ANDROID_MUSIC second, music.youtube.com/youtubei/v1/search, songs
 * filter params, generation-based cancellation of stale typing
 * searches, visitorData scrape). That path already works on the
 * phone, so the lab keeps it byte-for-byte instead of re-deriving a
 * runtime web-config scrape that could break the one leg that works.
 */
class InnertubeSearchClient(private val client: InnerTubeClient) {

    suspend fun search(query: String): List<Song> {
        val start = System.currentTimeMillis()
        val (tracks, used, error) = withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<Triple<List<InnerTubeClient.Track>, String, String>> { cont: CancellableContinuation<Triple<List<InnerTubeClient.Track>, String, String>> ->
                client.search(query) { tracks, clientUsed, err ->
                    if (cont.isActive) cont.resume(Triple(tracks ?: emptyList(), clientUsed ?: "", err ?: ""))
                }
            }
        }
        val ms = System.currentTimeMillis() - start
        val songs = tracks.filter { it.videoId.isNotEmpty() }.map {
            Song(
                videoId = it.videoId,
                title = it.title,
                artist = it.artist,
                durationMs = it.durationSec * 1000,
                thumbnailUrl = upgradeThumb(it.thumbnail),
            )
        }
        EngineLog.log(
            "SEARCH",
            "\"$query\" client=$used results=${songs.size} ${ms}ms" +
                if (error.isNotEmpty()) " error=$error" else ""
        )
        return songs
    }

    private fun upgradeThumb(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        // Square lh3/yt3 artwork -> 544px, same rule as Flute.
        return url.replace(Regex("=w\\d+-h\\d+[^/]*$"), "=w544-h544-l90-rj")
    }
}
