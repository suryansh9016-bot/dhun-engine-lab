package com.flute.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.ForwardingPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Deterministic resolve failure (every leg failed with a logged
 * reason). Distinct type so the load-error policy can refuse
 * ExoPlayer's automatic data-source retries for it — Lab 1.0.2
 * re-resolved the same dead track 4x per tap because the default
 * policy retries IO errors. Only a transient HTTP 403/2004 on an
 * already-resolved URL earns one in-place retry (onPlayerError).
 */
class ResolveFailedIOException(message: String) : IOException(message)

/** UI-visible engine state (status chip + current song). */
object EngineState {
    val status = MutableStateFlow("IDLE")
    val currentTitle = MutableStateFlow("")
    val currentArtist = MutableStateFlow("")
    @Volatile var tapAtMs: Long = 0
}

/**
 * 1 ExoPlayer, 1 MediaSession, 1 channel (flute_lab_playback).
 * Queue items are flute://track/<videoId>; ResolvingDataSource
 * resolves at open time with exact UA/headers.
 */
class EnginePlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var retrying = false
    private var retryCount = 0
    private var retryVideoId = ""

    override fun onCreate() {
        super.onCreate()
        // A failure here must not crash the whole app on open: log it,
        // leave session null, and let the UI show the error instead.
        try {
            onCreateInternal()
        } catch (t: Throwable) {
            EngineLog.log(
                "ERROR",
                "playback service start failed: ${t.javaClass.simpleName}: ${t.message}"
            )
            session = null
            stopSelf()
        }
    }

    private fun onCreateInternal() {
        try { createChannel() } catch (t: Throwable) {
            EngineLog.log("ERROR", "notification channel failed: ${t.message}")
        }
        try { StreamResolver.warmUp() } catch (t: Throwable) {
            EngineLog.log("ERROR", "warmUp failed: ${t.message}")
        }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(8000)
        val resolvingFactory = ResolvingDataSource.Factory(httpFactory) { spec: DataSpec ->
            val uri = spec.uri
            if (uri.scheme != "flute") return@Factory spec
            val videoId = uri.lastPathSegment ?: throw InterruptedIOException("no videoId")
            if (!StreamResolver.isWanted(videoId)) {
                EngineLog.log("CANCEL", "aborted stale resolve for $videoId (active=${StreamResolver.activeVideoId})")
                throw InterruptedIOException("stale $videoId")
            }
            EngineState.status.value = "RESOLVING"
            // Bounded resolve: a hung leg must not freeze the loader
            // thread (and the tap) forever. 10s cap; blocking socket
            // reads inside legs have their own timeouts.
            val resolved = try {
                runBlocking {
                    withTimeoutOrNull(10_000) { StreamResolver.resolve(videoId) }
                } ?: throw ResolveFailedIOException(
                    "resolve timeout 10s $videoId")
            } catch (e: CancellationException) {
                // Stale track: cancellation, not a resolve failure —
                // never feed it into the retry/error path.
                throw InterruptedIOException("stale $videoId")
            } catch (e: ResolveFailedIOException) {
                EngineState.status.value = "ERROR"
                throw e
            } catch (e: Exception) {
                EngineState.status.value = "ERROR"
                throw ResolveFailedIOException("resolve failed $videoId: ${e.message}")
            }
            EngineState.status.value = resolved.sourceClient.uppercase()
            val headers = HashMap(resolved.headers)
            if (resolved.userAgent.isNotEmpty()) headers["User-Agent"] = resolved.userAgent
            spec.buildUpon()
                .setUri(Uri.parse(resolved.url))
                .setHttpRequestHeaders(headers)
                .build()
        }

        // Media3 invariants: minBufferMs >= bufferForPlaybackMs and
        // >= bufferForPlaybackAfterRebufferMs, maxBufferMs >= minBufferMs.
        // (Was 500/15000/500/1000 — minBuffer 500 < afterRebuffer 1000
        // threw IllegalArgumentException and the service never started.)
        // Fast start kept: play after 500ms buffered, resume after 1000ms.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 60000, 500, 1000)
            .build()
        // No automatic load retries for deterministic resolve failure
        // or stale-track cancellation; other IO errors keep defaults.
        val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(
                loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
            ): Long {
                var cause: Throwable? = loadErrorInfo.exception
                while (cause != null) {
                    if (cause is ResolveFailedIOException ||
                        cause is InterruptedIOException
                    ) return C.TIME_UNSET
                    cause = cause.cause
                }
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        }
        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(resolvingFactory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                val id = item?.mediaId ?: return
                StreamResolver.activeVideoId = id
                val nextIdx = player.currentMediaItemIndex + 1
                StreamResolver.activeNextVideoId =
                    if (nextIdx < player.mediaItemCount)
                        player.getMediaItemAt(nextIdx).mediaId else ""
                if (id != retryVideoId) retryCount = 0
                EngineState.currentTitle.value = item.mediaMetadata.title?.toString() ?: ""
                EngineState.currentArtist.value = item.mediaMetadata.artist?.toString() ?: ""
                EngineLog.log("PLAY", "$id transition reason=$reason index=${player.currentMediaItemIndex}")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    retrying = false
                    EngineState.status.value = "PLAYING"
                    val id = player.currentMediaItem?.mediaId ?: "?"
                    val tapMs = if (EngineState.tapAtMs > 0)
                        System.currentTimeMillis() - EngineState.tapAtMs else -1
                    EngineLog.log(
                        "PLAY",
                        "$id READY tapToAudio=${tapMs}ms bufferedAhead=${player.bufferedPosition - player.currentPosition}ms"
                    )
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                EngineLog.log("NOTIF", "isPlaying=$isPlaying index=${player.currentMediaItemIndex}")
            }

            override fun onPlayerError(error: PlaybackException) {
                val id = player.currentMediaItem?.mediaId ?: ""
                val cause = error.cause
                // Deterministic resolve failure: final line already
                // logged by StreamResolver; stop here, never retry.
                var chain: Throwable? = error
                while (chain != null) {
                    if (chain is ResolveFailedIOException) {
                        EngineState.status.value = "ERROR"
                        EngineLog.log("ERROR", "$id resolve failed — stopped, no retry loop")
                        return
                    }
                    chain = chain.cause
                }
                if (cause is InterruptedIOException ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
                    (cause?.message?.contains("stale") == true)
                ) {
                    EngineLog.log("CANCEL", "canceled load ignored for $id")
                    return
                }
                EngineLog.log(
                    "ERROR",
                    "$id code=${error.errorCode} ${error.message} cause=${cause?.message}"
                )
                // Max 1 in-place retry, only for transient HTTP
                // 403/2004 on an already-resolved URL.
                val httpish = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                    error.errorCode == 2004
                if (!httpish || id.isEmpty() || retryCount >= 1) {
                    EngineState.status.value = "ERROR"
                    return
                }
                retryCount++
                retryVideoId = id
                retrying = true
                EngineState.status.value = "RESOLVING"
                // Capture the alternate BEFORE evicting: evict first
                // (old order) made alternateOf() always return null.
                val alternate = StreamResolver.alternateOf(id)
                StreamResolver.evict(id)
                val index = player.currentMediaItemIndex
                val pos = player.currentPosition
                EngineLog.log("ERROR", "$id in-place retry index=$index attempt=$retryCount")
                scope.launch {
                    try {
                        val alt = alternate
                        if (alt != null && retryCount == 1) {
                            StreamResolver.putCache(id, alt)
                            EngineLog.log("RESOLVE", "$id alternate itag=${alt.itag} for retry")
                        } else {
                            StreamResolver.resolve(id, forceFresh = true)
                        }
                        player.seekTo(index, pos)
                        player.prepare()
                        player.play()
                    } catch (e: CancellationException) {
                        retrying = false
                        throw e
                    } catch (e: Exception) {
                        retrying = false
                        EngineState.status.value = "ERROR"
                        EngineLog.log("ERROR", "$id retry failed: ${e.message}")
                    }
                }
            }
        })

        val forwarding = object : ForwardingPlayer(player) {
            override fun getPlaybackState(): Int =
                if (retrying) Player.STATE_BUFFERING else super.getPlaybackState()

            override fun getPlayerError(): PlaybackException? =
                if (retrying) null else super.getPlayerError()

            override fun play() { EngineLog.log("NOTIF", "play"); super.play() }
            override fun pause() { EngineLog.log("NOTIF", "pause"); super.pause() }
            override fun seekToNext() { EngineLog.log("NOTIF", "next"); super.seekToNext() }
            override fun seekToPrevious() { EngineLog.log("NOTIF", "prev"); super.seekToPrevious() }
        }

        // Explicit provider + monochrome small icon + our channel,
        // so the card never renders blank/iconless on Android 13+.
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(
                this, { 1001 }, "flute_lab_playback",
                com.flute.enginelab.R.string.lab_channel_name,
            ).apply { setSmallIcon(com.flute.enginelab.R.drawable.ic_lab) }
        )
        session = MediaSession.Builder(this, forwarding)
            .setId("dhun_lab_session")
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!::player.isInitialized || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        try {
            session?.run { player.release(); release() }
        } catch (_: Throwable) {
        }
        session = null
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel("flute_lab_playback") == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        "flute_lab_playback", "Dhun playback",
                        NotificationManager.IMPORTANCE_LOW,
                    )
                )
            }
        }
    }

    companion object {
        fun mediaItem(song: Song): MediaItem = MediaItem.Builder()
            .setMediaId(song.videoId)
            .setUri("flute://track/${song.videoId}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setArtworkUri(
                        if (song.thumbnailUrl.isNotEmpty()) Uri.parse(song.thumbnailUrl) else null
                    )
                    .build()
            )
            .build()
    }
}
