package com.flute.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Coroutine stream resolver.
 *
 * InnerTube leg: Flute's proven getStreamFastSync (ANDROID_VR 1.60.19
 * Oculus payload -> IOS 19.29.1 iPhone16,2, POST youtubei.googleapis.com
 * /player, contentCheckOk/racyCheckOk, visitorData, exact UA kept,
 * failure logs carry HTTP status + 200-char body + playability
 * status/reason + SABR/cipher flags, opus 251 / m4a 140 only).
 * NewPipe leg: real NewPipeExtractor v0.27.1 StreamInfo.getInfo.
 *
 * Both legs race on urgent resolve (Flute 1.8.68 lesson: sequential
 * wait behind a sick first client is the delay). First success wins.
 * Latest-track-wins: active/next ids are tracked; stale results are
 * dropped and logged [CANCEL]. Blocking HTTP inside the legs cannot
 * be socket-cancelled, so cancellation is enforced at result level —
 * a stale winner never reaches ExoPlayer.
 */
object StreamResolver {
    private val client = InnerTubeClient()
    /** Lab PoToken A/B test ke liye wahi client (visitorData shared). */
    val innerTubeClient: InnerTubeClient get() = client
    val searchClient = InnertubeSearchClient(client)

    @Volatile var activeVideoId: String = ""
    @Volatile var activeNextVideoId: String = ""

    private data class CacheEntry(val stream: ResolvedStream, val atMs: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    // Resolve attempts per track, counted in the log so a retry loop
    // is visible at a glance (Lab 1.0.2 repeated the same failure 4x).
    private val attemptCounts = ConcurrentHashMap<String, Int>()
    private const val TTL_MS = 20 * 60 * 1000L

    fun warmUp() { client.refreshVisitorData() }

    fun evict(videoId: String) {
        if (cache.remove(videoId) != null) {
            EngineLog.log("RESOLVE", "$videoId cache evicted (403/2004)")
        }
    }

    fun isWanted(videoId: String): Boolean =
        videoId == activeVideoId || videoId == activeNextVideoId

    suspend fun resolve(videoId: String, forceFresh: Boolean = false): ResolvedStream {
        if (!forceFresh) {
            cache[videoId]?.let {
                // Honour the URL's own expire= timestamp too: a cached
                // googlevideo link past expiry only earns a 403.
                val expireSec = Regex("[?&]expire=(\\d+)")
                    .find(it.stream.url)?.groupValues?.get(1)?.toLongOrNull()
                val urlExpired = expireSec != null &&
                    System.currentTimeMillis() / 1000 >= expireSec - 60
                if (!urlExpired &&
                    System.currentTimeMillis() - it.atMs < TTL_MS) {
                    EngineLog.log("RESOLVE", "$videoId CACHE itag=${it.stream.itag} src=${it.stream.sourceClient}")
                    return it.stream
                }
                cache.remove(videoId)
            }
        }
        val start = System.currentTimeMillis()
        val attempt = attemptCounts.merge(videoId, 1, Int::plus) ?: 1
        EngineLog.log("RESOLVE", "$videoId start attempt=$attempt active=$activeVideoId next=$activeNextVideoId")
        val winner: ResolvedStream = try {
            coroutineScope {
                val inner = async(Dispatchers.IO) { innerTubeLeg(videoId) }
                val newPipe = async(Dispatchers.IO) { newPipeLeg(videoId) }
                // Poll for first non-null; both legs log their own failures.
                var result: ResolvedStream? = null
                while (result == null) {
                    if (inner.isCompleted) inner.getCompletionExceptionOrNull()
                        ?.let { if (it !is CancellationException) EngineLog.log("RESOLVE", "$videoId ANDROID_VR/IOS leg error ${it.message}") }
                    if (newPipe.isCompleted) newPipe.getCompletionExceptionOrNull()
                        ?.let { if (it !is CancellationException) EngineLog.log("RESOLVE", "$videoId NEWPIPE leg error ${it.message}") }
                    val a = if (inner.isCompleted) runCatching { inner.await() }.getOrNull() else null
                    val b = if (newPipe.isCompleted) runCatching { newPipe.await() }.getOrNull() else null
                    result = a ?: b
                    if (result == null) {
                        if (inner.isCompleted && newPipe.isCompleted) break
                        kotlinx.coroutines.delay(25)
                    }
                }
                inner.cancel(); newPipe.cancel()
                result ?: run {
                    // Deterministic failure: every leg already gave its
                    // reason above. One final line, no auto-retry loop —
                    // re-resolving the same track cannot change the answer.
                    EngineLog.log(
                        "ERROR",
                        "$videoId final: all legs failed (attempt=$attempt) — no retry, tap another track or tap again manually"
                    )
                    throw IllegalStateException("both legs failed for $videoId")
                }
            }
        } catch (e: CancellationException) {
            EngineLog.log("CANCEL", "aborted stale resolve for $videoId (active=$activeVideoId)")
            throw e
        }
        val ms = System.currentTimeMillis() - start
        if (!isWanted(videoId)) {
            EngineLog.log("CANCEL", "aborted stale resolve for $videoId (active=$activeVideoId) winner dropped")
            throw CancellationException("stale $videoId")
        }
        cache[videoId] = CacheEntry(winner, System.currentTimeMillis())
        EngineLog.log(
            "RESOLVE",
            "$videoId OK src=${winner.sourceClient} itag=${winner.itag} mime=${winner.mimeType} ${ms}ms"
        )
        return winner
    }

    private fun innerTubeLeg(videoId: String): ResolvedStream? {
        val start = System.currentTimeMillis()
        val r = client.getStreamFastSync(videoId, "", 4000) ?: run {
            EngineLog.log("RESOLVE", "$videoId ANDROID_VR/IOS failed in ${System.currentTimeMillis() - start}ms (reason above)")
            return null
        }
        if (r.url.isNullOrEmpty()) return null
        EngineLog.log(
            "RESOLVE",
            "$videoId ${r.clientUsed} OK itag=${r.itag} mime=${r.mimeType} ${System.currentTimeMillis() - start}ms"
        )
        return ResolvedStream(
            url = r.url,
            userAgent = r.userAgent ?: "",
            itag = r.itag,
            mimeType = r.mimeType ?: "",
            sourceClient = r.clientUsed ?: "InnerTube",
            fetchedAtMs = System.currentTimeMillis(),
            alternateUrl = r.alternateUrl ?: "",
            alternateItag = r.alternateItag,
            alternateMimeType = r.alternateMimeType ?: "",
        )
    }

    private fun newPipeLeg(videoId: String): ResolvedStream? {
        val start = System.currentTimeMillis()
        val r = NewPipeFallback.extract(videoId, "")
        if (r.url.isNullOrEmpty()) {
            EngineLog.log(
                "RESOLVE",
                "$videoId NEWPIPE failed in ${System.currentTimeMillis() - start}ms: ${r.error}"
            )
            return null
        }
        EngineLog.log(
            "RESOLVE",
            "$videoId NEWPIPE OK itag=${r.itag} mime=${r.mimeType} ${System.currentTimeMillis() - start}ms"
        )
        return ResolvedStream(
            url = r.url,
            userAgent = r.userAgent ?: "",
            itag = r.itag,
            mimeType = r.mimeType ?: "",
            sourceClient = "NEWPIPE",
            fetchedAtMs = System.currentTimeMillis(),
            alternateUrl = r.alternateUrl ?: "",
            alternateItag = r.alternateItag,
            alternateMimeType = r.alternateMimeType ?: "",
        )
    }

    /** Alternate-format stream for in-place 2004 retry, if we have one. */
    fun alternateOf(videoId: String): ResolvedStream? {
        val e = cache[videoId] ?: return null
        val s = e.stream
        if (s.alternateUrl.isEmpty()) return null
        return s.copy(
            url = s.alternateUrl, itag = s.alternateItag,
            mimeType = s.alternateMimeType, alternateUrl = s.url,
            alternateItag = s.itag, alternateMimeType = s.mimeType,
        )
    }

    fun putCache(videoId: String, stream: ResolvedStream) {
        // Keep the original mint time: an alternate-format URL was
        // fetched with the primary, resetting TTL here would keep a
        // stale link alive past its real expiry.
        cache[videoId] = CacheEntry(stream, stream.fetchedAtMs)
    }
}
