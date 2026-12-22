package com.flute.enginelab.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.flute.engine.EngineLog
import com.flute.engine.EnginePlaybackService
import com.flute.engine.EngineState
import com.flute.engine.Song
import com.flute.engine.PoTokenTest
import com.flute.engine.StreamResolver
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 13+: without runtime POST_NOTIFICATIONS the media
        // notification card stays hidden even though playback works.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
        installCrashHandler()
        showPreviousCrash()
        // Non-essential startup work must never kill the search screen.
        try {
            StreamResolver.warmUp()
        } catch (t: Throwable) {
            EngineLog.log("ERROR", "warmUp failed: ${t.javaClass.simpleName}: ${t.message}")
        }
        EngineLog.log("PLAY", "Lab 1.1.0 PoToken test open hua, screen ready")
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0B0B)) {
                    DhunScreen()
                }
            }
        }
    }

    /** Save any crash stack trace to a file so the next open shows it
     *  in the on-screen log (Copy Log can send it for diagnosis). */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = java.io.StringWriter().also {
                    error.printStackTrace(java.io.PrintWriter(it))
                }.toString()
                java.io.File(filesDir, "lab-crash.log")
                    .writeText("${java.util.Date()} thread=${thread.name}\n$trace")
            } catch (_: Throwable) {
                // Never let the crash handler itself crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun showPreviousCrash() {
        try {
            val f = java.io.File(filesDir, "lab-crash.log")
            if (f.exists()) {
                val text = f.readText().take(3000)
                EngineLog.log("ERROR", "pichla crash:\n$text")
                f.delete()
            }
        } catch (_: Throwable) {
        }
    }
}

@Composable
fun DhunScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var query by remember { mutableStateOf("") }
    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    val status by EngineState.status.collectAsState()
    val title by EngineState.currentTitle.collectAsState()
    val artist by EngineState.currentArtist.collectAsState()
    val logLines by EngineLog.lines.collectAsState()

    DisposableEffect(Unit) {
        // Service connection failure must NOT crash the app on open:
        // future.get() throws ExecutionException if the service died,
        // and an uncaught throw here kills the whole process.
        val future = try {
            val token = SessionToken(
                context, ComponentName(context, EnginePlaybackService::class.java)
            )
            MediaController.Builder(context, token).buildAsync()
        } catch (t: Throwable) {
            EngineLog.log("ERROR", "player service connect start failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
        var uiListener: Player.Listener? = null
        future?.addListener({
            try {
                val c = future.get()
                controller = c
                EngineLog.log("NOTIF", "player service connected")
                uiListener = object : Player.Listener {
                    override fun onIsPlayingChanged(p: Boolean) { isPlaying = p }
                }
                c.addListener(uiListener!!)
            } catch (t: Throwable) {
                val cause = (t as? java.util.concurrent.ExecutionException)?.cause ?: t
                EngineLog.log(
                    "ERROR",
                    "player service connect failed: ${cause.javaClass.simpleName}: ${cause.message} — search chalega, play nahi"
                )
            }
        }, MoreExecutors.directExecutor())
        onDispose {
            // Remove our listener before releasing, else reopening
            // the screen stacks duplicate listeners/ghost state.
            uiListener?.let { l -> controller?.removeListener(l) }
            future?.let { MediaController.releaseFuture(it) }
        }
    }

    LaunchedEffect(controller) {
        while (true) {
            controller?.let {
                positionMs = it.currentPosition.coerceAtLeast(0)
                durationMs = it.duration.coerceAtLeast(0)
                isPlaying = it.isPlaying
            }
            delay(500)
        }
    }

    fun runSearch(q: String) {
        if (q.isBlank()) return
        searchJob?.cancel()
        searchJob = scope.launch {
            searching = true
            try {
                songs = StreamResolver.searchClient.search(q.trim())
            } catch (e: CancellationException) {
                // Normal debounce behaviour: a newer keystroke cancelled
                // this search. Log as CANCEL and RETHROW — swallowing
                // cancellation breaks structured concurrency.
                EngineLog.log("CANCEL", "search cancelled (debounce) \"$q\"")
                throw e
            } catch (e: Exception) {
                EngineLog.log("SEARCH", "failed: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                // A cancelled job must not clear the spinner of the
                // newer search that replaced it.
                if (searchJob?.isActive != true) searching = false
            }
        }
    }

    // 300ms debounce while typing.
    LaunchedEffect(query) {
        if (query.isBlank()) return@LaunchedEffect
        delay(300)
        runSearch(query)
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Lab", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            "Engine lab — search + play speed test",
            color = Color.Gray, fontSize = 12.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Gaana search karo") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch(query) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.Gray,
                    unfocusedBorderColor = Color.DarkGray,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { runSearch(query) }) {
                Text(if (searching) "..." else "Search")
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val first = songs.firstOrNull()
                if (first == null) {
                    EngineLog.log("POTOKEN", "pehle gaana search karo, fir PoToken Test dabao")
                } else {
                    scope.launch {
                        PoTokenTest.run(
                            context, first.videoId, first.title,
                            songs.getOrNull(1)?.videoId
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("PoToken Test (pehla search result)") }
        Spacer(Modifier.height(8.dp))

        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(songs) { index, song ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            val c = controller ?: run {
                                EngineLog.log("ERROR", "tap hua lekin player service connected nahi hai")
                                return@clickable
                            }
                            EngineState.tapAtMs = System.currentTimeMillis()
                            StreamResolver.activeVideoId = song.videoId
                            StreamResolver.activeNextVideoId =
                                songs.getOrNull(index + 1)?.videoId ?: ""
                            EngineLog.log("PLAY", "tap ${song.videoId} \"${song.title}\" index=$index")
                            c.setMediaItems(
                                songs.map { EnginePlaybackService.mediaItem(it) }, index, 0L
                            )
                            c.prepare()
                            c.play()
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Thumb(song.thumbnailUrl)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            song.title, color = Color.White, fontSize = 15.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${song.artist} • ${fmt(song.durationMs)} • ${song.videoId}",
                            color = Color.Gray, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Player bar
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1A1A1A))
                .padding(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        title.ifEmpty { "Koi gaana nahi" }, color = Color.White,
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        artist, color = Color.Gray, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color(0xFF2E7D32))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(status, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            // Seek ONCE when the drag finishes: seeking on every
            // onValueChange fired dozens of seek commands per drag.
            var scrubFrac by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = scrubFrac
                    ?: if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                onValueChange = { scrubFrac = it },
                onValueChangeFinished = {
                    val frac = scrubFrac
                    scrubFrac = null
                    if (frac != null && durationMs > 0) {
                        controller?.seekTo((frac * durationMs).toLong())
                        EngineLog.log("PLAY", "seek to ${(frac * durationMs).toLong()}ms")
                    }
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${fmt(positionMs)} / ${fmt(durationMs)}",
                    color = Color.Gray, fontSize = 12.sp,
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { controller?.seekToPrevious() }) { Text("Prev") }
                Button(onClick = {
                    val c = controller ?: return@Button
                    if (c.isPlaying) c.pause() else c.play()
                }) { Text(if (isPlaying) "Pause" else "Play") }
                TextButton(onClick = { controller?.seekToNext() }) { Text("Next") }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showLog = !showLog }) {
                Text(if (showLog) "Log chhupao" else "Log dikhao")
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Dhun log", EngineLog.dump()))
                Toast.makeText(context, "Log copy ho gaya", Toast.LENGTH_SHORT).show()
            }) { Text("Copy Log") }
            TextButton(onClick = { EngineLog.clear() }) { Text("Clear") }
        }
        if (showLog) {
            val listState = rememberLazyListState()
            LaunchedEffect(logLines.size) {
                if (logLines.isNotEmpty()) listState.animateScrollToItem(logLines.size - 1)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().height(180.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black)
                    .padding(8.dp),
            ) {
                itemsIndexed(logLines) { _, line ->
                    Text(
                        line, color = Color(0xFF9CCC65), fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
fun Thumb(url: String) {
    var bmp by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isEmpty()) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                URL(url).openStream().use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A2A2A))
    ) {
        bmp?.let {
            Image(
                it.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            )
        }
    }
}

fun fmt(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
