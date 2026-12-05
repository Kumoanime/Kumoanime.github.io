package app.kumo.tv

import android.net.Uri
import android.view.KeyEvent as NativeKey
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

val SubSizes = listOf("Small", "Medium", "Large")
private val SubFractions = listOf(0.043f, 0.0533f, 0.07f)

class PlaySession(val media: Media, val ep: Int, val candidates: List<StreamRow>, val subtitles: List<Subtitle>, val ids: ShowIds)

private fun clock(sec: Double): String {
    val s = sec.toInt().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private const val KUMO_AGENT = "Kumo/1.0 (Android TV)"

/** One per player, so each source can bring its own request headers. */
@UnstableApi
private val httpFactories = java.util.WeakHashMap<ExoPlayer, DefaultHttpDataSource.Factory>()
@UnstableApi
private val sourceFactories = java.util.WeakHashMap<ExoPlayer, DefaultMediaSourceFactory>()

/**
 * The stream's video, plus any audio that comes as separate files, played together.
 * Each separate audio file becomes a choice under Audio.
 */
@OptIn(UnstableApi::class)
private fun play(player: ExoPlayer, item: MediaItem, s: Stream, startMs: Long) {
    val factory = sourceFactories[player]
    if (s.audioTracks.isEmpty() || factory == null) { player.setMediaItem(item, startMs); return }
    val audio = s.audioTracks.take(8).mapIndexed { i, t ->
        val path = t.url.substringBefore('?').lowercase()
        val b = MediaItem.Builder().setUri(t.url).setMediaId("audio$i")
        if (path.endsWith(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (path.endsWith(".mpd")) b.setMimeType(MimeTypes.APPLICATION_MPD)
        factory.createMediaSource(b.build())
    }
    val merged = androidx.media3.exoplayer.source.MergingMediaSource(true, true, factory.createMediaSource(item), *audio.toTypedArray())
    player.setMediaSource(merged, startMs)
}

/** CloudStream links often only answer with the Referer or User-Agent their site gave. */
@OptIn(UnstableApi::class)
private fun useHeaders(player: ExoPlayer, headers: Map<String, String>) {
    val http = httpFactories[player] ?: return
    val agent = headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value
    http.setUserAgent(agent ?: KUMO_AGENT)
    http.setDefaultRequestProperties(headers.filterKeys { !it.equals("user-agent", true) })
}

@OptIn(UnstableApi::class)
private fun buildPlayer(context: android.content.Context): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(25_000)
        .setReadTimeoutMs(25_000)
        .setUserAgent(KUMO_AGENT)
    // Small buffers: this TV has 1.4 GB of memory and a 32-bit system.
    val load = DefaultLoadControl.Builder()
        .setBufferDurationsMs(12_000, 30_000, 1_500, 4_000)
        .setTargetBufferBytes(64 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()
    val sources = DefaultMediaSourceFactory(context).setDataSourceFactory(http)
    return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setMediaSourceFactory(sources)
        .setLoadControl(load)
        .setSeekForwardIncrementMs(10_000)
        .build().also {
            httpFactories[it] = http
            sourceFactories[it] = sources
            // Effects must be set before the first prepare, so changing the level applies to the next video.
            val fx = runCatching { Upscale.effects(context, Store.upscale) }.getOrDefault(emptyList())
            if (fx.isNotEmpty()) it.setVideoEffects(fx)
        }
}

@OptIn(UnstableApi::class)
private fun itemFor(s: Stream, id: String, extra: List<Subtitle>): MediaItem {
    val url = s.url ?: ""
    val b = MediaItem.Builder().setUri(url).setMediaId(id)
    when {
        s.dash -> b.setMimeType(MimeTypes.APPLICATION_MPD)
        s.hls || url.substringBefore('?').lowercase().endsWith(".m3u8") -> b.setMimeType(MimeTypes.APPLICATION_M3U8)
    }
    val subs = (s.subtitles + extra).distinctBy { it.url }.take(20).map { sub ->
        val path = sub.url.lowercase()
        val mime = when {
            path.contains(".vtt") || path.contains("format=vtt") -> MimeTypes.TEXT_VTT
            path.contains(".ass") || path.contains(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url)).setMimeType(mime).setLanguage(sub.lang.ifEmpty { null }).setLabel(sub.lang.ifEmpty { "Subtitles" }).build()
    }
    if (subs.isNotEmpty()) b.setSubtitleConfigurations(subs)
    return b.build()
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(session: PlaySession) {
    val context = LocalContext.current
    val m = session.media
    val key = "${m.route}:${session.ep}"
    val label = if (m.isMovie) "Movie" else "Episode ${session.ep}"
    val player = remember { buildPlayer(context) }
    val focus = remember { FocusRequester() }

    var index by remember { mutableIntStateOf(0) }
    // A downloaded episode plays from the device; if that fails it streams instead.
    var offline by remember { mutableStateOf(Downloads.isDone(key)) }
    var tracksTick by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var time by remember { mutableDoubleStateOf(0.0) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var paused by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var overlayUntil by remember { mutableStateOf(System.currentTimeMillis() + 3000) }
    var skips by remember { mutableStateOf<SkipTimes?>(null) }
    var opDone by remember { mutableStateOf(false) }
    var edDone by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(-1) }
    var nextCancelled by remember { mutableStateOf(false) }
    var recapDone by remember { mutableStateOf(false) }
    var jumped by remember { mutableStateOf(false) }
    var episodeInfo by remember { mutableStateOf<Map<Int, EpisodeInfo>>(emptyMap()) }
    val info = episodeInfo[session.ep]
    // Auto Next's target. Moves past filler when that's turned on.
    var nextEp by remember { mutableIntStateOf(session.ep + 1) }
    val hasNext = { !m.isMovie && nextEp <= m.episodeCount }
    LaunchedEffect(Unit) { if (!m.isMovie) episodeInfo = AniList.episodes(m.id) }
    LaunchedEffect(Unit) {
        if (m.isMovie || !Store.skipFiller) return@LaunchedEffect
        val filler = Filler.episodes(m.idMal)
        var n = session.ep + 1
        while (n in filler) n++
        nextEp = n
    }

    val save = {
        val d = player.duration
        if (ready && d > 0) Store.saveProgress(key, player.currentPosition / 1000.0, d / 1000.0, m.route, m.title, m.cover, label)
    }
    val leave = { save(); Nav.pop(); if (Nav.stack.last() is Route.Watch) Nav.pop() }
    val goNext = {
        save()
        Nav.pop()
        val next = Route.Watch(m.id, nextEp, true)
        if (Nav.stack.last() is Route.Watch) Nav.replace(next) else Nav.push(next)
    }
    val nextSource: (String) -> Unit = { why ->
        if (offline) {
            offline = false
            ready = false
            if (session.candidates.isEmpty()) {
                LastFailure.message = "The downloaded copy didn't play. Delete it in Downloads and save it again."
                Nav.pop()
                if (Nav.stack.last() is Route.Watch) Nav.pop()
            }
        } else if (index + 1 < session.candidates.size) {
            ready = false
            index += 1
        } else {
            LastFailure.message = "$why No other stream worked. Try again, or pick one from Streams in the player menu."
            Nav.pop()
            if (Nav.stack.last() is Route.Watch) Nav.pop()
        }
    }
    val currentNext by androidx.compose.runtime.rememberUpdatedState(nextSource)
    val restart = {
        save()
        Nav.pop()
        val again = Route.Watch(m.id, session.ep, true)
        if (Nav.stack.last() is Route.Watch) Nav.replace(again) else Nav.push(again)
    }
    val currentRestart by androidx.compose.runtime.rememberUpdatedState(restart)

    // If the GPU can't keep up, step the upscaler down rather than let the picture stutter.
    var upscaleLevel by remember { mutableIntStateOf(Store.upscale) }
    LaunchedEffect(Unit) {
        var lastDropped = -1
        var told = false
        while (upscaleLevel > 0) {
            delay(5_000)
            // The upscaler times its first frames and steps down by itself if the GPU is too slow.
            val settled = Upscale.settled
            if (!told && settled >= 0) {
                told = true
                if (settled < upscaleLevel) {
                    upscaleLevel = settled
                    Store.upscale = settled
                    Toast.makeText(context, if (settled > 0) "This device is too slow for Strong upscaling, so it's set to Light." else "This device's graphics chip is too slow for upscaling, so it's been turned off.", Toast.LENGTH_LONG).show()
                }
            }
            val counters = player.videoDecoderCounters ?: continue
            counters.ensureUpdated()
            val dropped = counters.droppedBufferCount
            val playing = player.isPlaying && ready
            if (playing && lastDropped >= 0 && dropped - lastDropped >= 12) {
                upscaleLevel -= 1
                Store.upscale = upscaleLevel
                runCatching { player.setVideoEffects(Upscale.effects(context, upscaleLevel)) }
                Toast.makeText(context, if (upscaleLevel > 0) "Upscale lowered to ${Upscale.names[upscaleLevel]} to keep playback smooth." else "Upscale turned off to keep playback smooth.", Toast.LENGTH_LONG).show()
                android.util.Log.d("KumoUpscale", "dropped ${dropped - lastDropped} frames in 5s; level now $upscaleLevel")
            }
            lastDropped = if (playing) dropped else -1
        }
    }

    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    val d = player.duration
                    val row = session.candidates.getOrNull(index)
                    // Debrid add-ons answer a blocked file with a short error clip.
                    if (!offline && row != null && StreamLogic.isDebrid(row.stream) && d in 1..39_999) { currentNext("That file is blocked."); return }
                    ready = true
                }
                if (state == Player.STATE_ENDED) ended = true
            }
            override fun onPlayerError(error: PlaybackException) {
                // The upscaler failed, not the source: turn it off and start this episode again.
                if (Store.upscale > 0 && error.errorCode in listOf(PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED, PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED)) {
                    android.util.Log.w("KumoUpscale", "upscaling failed", error)
                    Store.upscale = 0
                    Toast.makeText(context, "Upscaling doesn't work on this device, so it's been turned off.", Toast.LENGTH_LONG).show()
                    currentRestart()
                    return
                }
                currentNext("That source didn't play.")
            }
            override fun onTracksChanged(tracks: Tracks) {
                tracksTick++
                if (tracks.isEmpty) return
                for (g in tracks.groups) for (i in 0 until g.length) {
                    val f = g.getTrackFormat(i)
                    if (g.type == C.TRACK_TYPE_VIDEO || g.type == C.TRACK_TYPE_AUDIO) android.util.Log.d("KumoPlay", "${f.sampleMimeType} ${f.codecs} ${f.width}x${f.height} ${f.frameRate}fps ${f.bitrate}bps support=${g.getTrackSupport(i)}")
                }
                // Exceeding the TV's stated limits is only a warning and many such files play.
                // A real failure ends in onPlayerError or the timeout, which move to the next source.
                val noVideo = tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)
                val noAudio = tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, true)
                // 10-bit H.264 has no decoder here at all, and trying it can hang on a black screen.
                val hi10 = tracks.groups.any { g -> g.type == C.TRACK_TYPE_VIDEO && (0 until g.length).all { g.getTrackFormat(it).codecs?.lowercase()?.let { c -> listOf("avc1.6e", "avc1.7a", "avc1.f4").any(c::startsWith) } == true } }
                // A stream with a picture but no sound at all (its audio was a separate file it didn't name).
                val silent = tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.containsType(C.TRACK_TYPE_AUDIO)
                if (silent) android.util.Log.d("KumoPlay", "no audio track in this stream")
                if (hi10) currentNext("That video is 10-bit H.264, which this TV can't play.")
                else if (silent) currentNext("That stream had no sound.")
                else if (noVideo) currentNext("This TV can't decode that video.")
                else if (noAudio) currentNext("This TV can't decode that audio.")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { paused = !isPlaying && !player.playWhenReady }
        }
        // When the TV goes to standby, save the place and let go of the video
        // decoder and the network. The episode waits, paused, for the TV to wake.
        val lifecycle = lifecycleOwner.lifecycle
        val standby = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> { save(); player.pause(); player.stop() }
                Lifecycle.Event.ON_START -> if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
                else -> {}
            }
        }
        lifecycle.addObserver(standby)
        player.addListener(listener)
        onDispose { lifecycle.removeObserver(standby); save(); Store.syncNow(); player.removeListener(listener); player.release() }
    }

    // Load the current source, resuming where this episode was left. A source
    // that isn't ready in 30 seconds is abandoned.
    LaunchedEffect(index, offline) {
        val row = session.candidates.getOrNull(index)
        if (!offline && row == null) return@LaunchedEffect
        val prefLang = Store.audioLang(m.id) ?: if ((Store.kindFor(m.id) ?: Store.prefer) == Audio.DUB) "en" else "ja"
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(prefLang).setPreferredTextLanguage(Store.subLang(m.id) ?: "en").setSelectUndeterminedTextLanguage(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, Store.subOff(m.id)).build()
        val saved = Store.rowFor(m.route, session.ep)
        val t = saved?.optDouble("t", 0.0) ?: 0.0
        val d = saved?.optDouble("d", 0.0) ?: 0.0
        val startMs = if (t > 0 && d > 0 && t / d < 0.92) (t * 1000).toLong() else 0L
        if (offline) {
            // Missing: fall back to streaming (this effect runs again with offline off).
            if (!Downloads.play(player, key, startMs)) { currentNext("The download is missing."); return@LaunchedEffect }
        } else {
            row ?: return@LaunchedEffect
            useHeaders(player, row.stream.headers)
            play(player, itemFor(row.stream, key, session.subtitles), row.stream, startMs)
        }
        player.playWhenReady = true
        player.prepare()
        delay(30_000)
        if (!ready) currentNext("That source took too long.")
    }

    LaunchedEffect(Unit) {
        focus.requestFocus()
        var tick = 0
        while (true) {
            delay(250)
            time = player.currentPosition / 1000.0
            duration = player.duration.takeIf { it > 0 }?.div(1000.0) ?: 0.0
            if (++tick % 20 == 0) save()
            val s = skips
            // Rewinding to before the intro or outro offers the skip again.
            if (s?.op != null && time < s.op.start) opDone = false
            if (s?.ed != null && time < s.ed.start) edDone = false
            if (s?.recap != null && time < s.recap.start) recapDone = false
            if (Store.autoSkip && s != null) {
                if (!opDone && SkipSources.inside(time, s.op)) { opDone = true; player.seekTo((s.op!!.endInclusive * 1000).toLong()) }
                if (!recapDone && SkipSources.inside(time, s.recap)) { recapDone = true; player.seekTo((s.recap!!.endInclusive * 1000).toLong()) }
                if (!edDone && SkipSources.inside(time, s.ed)) { edDone = true; player.seekTo((s.ed!!.endInclusive * 1000).toLong()) }
            }
            val nearEnd = duration > 30 && duration - time <= 12
            if (hasNext() && Store.autoNext && !nextCancelled && countdown < 0 && (nearEnd || ended)) countdown = 8
            if (!hasNext() && ended) { leave(); break }
            if (ended && (!Store.autoNext || nextCancelled)) { leave(); break }
        }
    }
    // Skip times are looked up fresh on every play. While any are missing, check
    // again every two minutes in case someone submits them.
    LaunchedEffect(ready) {
        if (!ready || m.isMovie) return@LaunchedEffect
        while (true) {
            val d = player.duration / 1000.0
            if (d > 1) {
                val found = SkipSources.find(session.ids, session.ep, d)
                if (found.op != null || found.ed != null) skips = found
                if (found.op != null && found.ed != null) break
            }
            delay(120_000)
        }
    }
    LaunchedEffect(countdown > 0) {
        while (countdown > 0) {
            delay(1000)
            if (countdown > 0) countdown -= 1
        }
        if (countdown == 0) goNext()
    }

    val s = skips
    val inOp = !opDone && SkipSources.inside(time, s?.op)
    val inEd = !edDone && SkipSources.inside(time, s?.ed)
    val inRecap = !recapDone && SkipSources.inside(time, s?.recap)
    val poke = { overlayUntil = System.currentTimeMillis() + 3500 }
    // No intro times for this episode: while the controls show in the first 7 minutes,
    // offer a plain 85 second jump (a typical opening).
    val fallbackSkip = ready && !m.isMovie && countdown < 0 && s?.op == null && !jumped && time in 5.0..420.0 &&
        (paused || System.currentTimeMillis() < overlayUntil)
    val skip85 = { jumped = true; player.seekTo(player.currentPosition + 85_000); poke() }
    val togglePause = { player.playWhenReady = !player.playWhenReady; paused = !player.playWhenReady; poke() }
    val seekBy = { ms: Long -> player.seekTo((player.currentPosition + ms).coerceAtLeast(0)); poke() }
    // OK on the remote, or tapping the skip pill / up-next card.
    val ok = {
        when {
            countdown >= 0 -> countdown = 0
            inRecap -> { recapDone = true; player.seekTo((s!!.recap!!.endInclusive * 1000).toLong()) }
            inOp -> { opDone = true; player.seekTo((s!!.op!!.endInclusive * 1000).toLong()) }
            inEd -> { edDone = true; player.seekTo((s!!.ed!!.endInclusive * 1000).toLong()) }
            else -> togglePause()
        }
        Unit
    }
    // The Streams / Audio / Subtitles panel. Null when closed.
    var panel by remember { mutableStateOf<PlayerTab?>(null) }
    var lastTab by remember { mutableStateOf(PlayerTab.STREAMS) }
    val openPanel = { t: PlayerTab -> lastTab = t; panel = t }
    val closePanel = { panel = null; runCatching { focus.requestFocus() }; Unit }
    val touch = Device.touch

    BackHandler {
        when {
            countdown >= 0 -> { countdown = -1; nextCancelled = true }
            else -> leave()
        }
    }
    // Registered later, so Back closes the panel first.
    BackHandler(panel != null) { closePanel() }

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || panel != null) return@onKeyEvent false
            val native = e.nativeKeyEvent
            when (native.keyCode) {
                NativeKey.KEYCODE_DPAD_CENTER, NativeKey.KEYCODE_ENTER -> {
                    if (native.repeatCount == 0) ok()
                    true
                }
                NativeKey.KEYCODE_MEDIA_PLAY_PAUSE, NativeKey.KEYCODE_MEDIA_PLAY, NativeKey.KEYCODE_MEDIA_PAUSE -> {
                    player.playWhenReady = !player.playWhenReady; paused = !player.playWhenReady; poke(); true
                }
                NativeKey.KEYCODE_DPAD_LEFT, NativeKey.KEYCODE_MEDIA_REWIND -> {
                    player.seekTo((player.currentPosition - if (native.repeatCount > 4) 30_000 else 10_000).coerceAtLeast(0)); poke(); true
                }
                NativeKey.KEYCODE_DPAD_RIGHT, NativeKey.KEYCODE_MEDIA_FAST_FORWARD -> {
                    player.seekTo(player.currentPosition + if (native.repeatCount > 4) 30_000 else 10_000); poke(); true
                }
                NativeKey.KEYCODE_DPAD_DOWN -> { if (fallbackSkip && native.repeatCount == 0) skip85() else poke(); true }
                NativeKey.KEYCODE_DPAD_UP, NativeKey.KEYCODE_MENU -> {
                    if (native.repeatCount == 0) openPanel(lastTab)
                    true
                }
                else -> false
            }
        }.then(
            // Tap shows or hides the controls; double-tap the left or right half to jump 10 seconds.
            if (!touch) Modifier else Modifier.pointerInput(Unit) {
                detectTapGestures(
                    onTap = { if (!paused && System.currentTimeMillis() < overlayUntil) overlayUntil = 0 else overlayUntil = System.currentTimeMillis() + 3500 },
                    onDoubleTap = { o -> player.seekTo((player.currentPosition + if (o.x < size.width / 2) -10_000 else 10_000).coerceAtLeast(0)); overlayUntil = System.currentTimeMillis() + 3500 },
                )
            },
        ),
    ) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    this.player = player
                    // White text with a black outline and no box behind it. Embedded
                    // styles are ignored because anime subtitles often bring their own box.
                    subtitleView?.apply {
                        setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null))
                        setApplyEmbeddedStyles(false)
                        setApplyEmbeddedFontSizes(false)
                    }
                }
            },
            update = { view ->
                Store.version  // Applies a size or position change straight away.
                view.subtitleView?.setFractionalTextSize(SubFractions[Store.subSizeFor(m.id)])
                view.subtitleView?.setBottomPaddingFraction(if (Store.subHighFor(m.id)) 0.18f else 0.07f)
            },
            modifier = Modifier.fillMaxSize(),
        )

        val pill: String? = when {
            countdown >= 0 -> null
            inRecap -> "Skip recap"
            inOp -> "Skip intro"
            inEd -> "Skip outro"
            fallbackSkip -> if (touch) "Skip 85s" else "▼  Skip 85s"
            else -> null
        }
        val controls = ready && (paused || System.currentTimeMillis() < overlayUntil)
        if (ready && paused) Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        if (!ready) {
            PlayerLoading(m.title, listOfNotNull(label, info?.title).joinToString("  ·  "),
                if (offline) "Opening your download…" else if (index == 0) "Loading the stream…" else "Trying link ${index + 1} of ${session.candidates.size}…")
        } else if (buffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(40.dp), color = Color.White, strokeWidth = 3.dp)
        } else if (paused && !touch) {
            Box(Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(Color(0x80000000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, "Paused", Modifier.size(44.dp), tint = Color.White)
            }
        }
        if (controls) {
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent)))
                    .padding(start = 36.dp, end = 36.dp, top = 24.dp, bottom = 44.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (touch) TapCircle(44.dp, onTap = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.size(24.dp), tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        KText(m.title, 20, bold = true, lines = 1)
                        KText(listOfNotNull(label, info?.title).joinToString("  ·  "), 13, Color(0xFFD5D5DB), lines = 1)
                    }
                    if (touch) PlayerTab.entries.forEach { t ->
                        KText(t.label, 14, Color.White, bold = true, modifier = Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0x40FFFFFF)).clickable { openPanel(t); poke() }.padding(horizontal = 18.dp, vertical = 10.dp))
                    }
                }
            }
            if (touch) Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
                TapCircle(64.dp, onTap = { seekBy(-10_000) }) { KText("−10", 18, bold = true) }
                TapCircle(84.dp, onTap = { togglePause() }) {
                    if (paused) Icon(Icons.Filled.PlayArrow, "Play", Modifier.size(48.dp), tint = Color.White)
                    else Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) { repeat(2) { Box(Modifier.size(8.dp, 30.dp).background(Color.White, RoundedCornerShape(2.dp))) } }
                }
                TapCircle(64.dp, onTap = { seekBy(10_000) }) { KText("+10", 18, bold = true) }
            }
            if (paused) info?.overview?.let {
                KText(it, 14, Color(0xFFE2E2E8), lines = 4, modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(0.55f).padding(start = 36.dp, bottom = 96.dp))
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .padding(start = 36.dp, end = 36.dp, top = 56.dp, bottom = 22.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    KText(clock(time), 13, bold = true)
                    Box(Modifier.weight(1f)) {
                        if (touch) SeekBar(if (duration > 0) (time / duration).toFloat() else 0f) { f -> if (duration > 0) { player.seekTo((f * duration * 1000).toLong()); poke() } }
                        else Bar(if (duration > 0) (time / duration).toFloat() else 0f)
                    }
                    KText(clock(duration), 13, Color(0xFFD5D5DB))
                }
                if (!touch) KText("▲  Streams  ·  Audio  ·  Subtitles", 12, Muted, modifier = Modifier.padding(top = 9.dp))
            }
        }
        if (countdown >= 0) {
            val up = episodeInfo[nextEp]
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = 36.dp, bottom = 36.dp).width(420.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE6101014))
                    .then(if (touch) Modifier.clickable { ok() } else Modifier).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(up?.image ?: m.banner ?: m.cover, null, Modifier.size(150.dp, 84.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF26262C)), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) {
                    KText("Up next  ·  Episode $nextEp", 12, Orange, bold = true, lines = 1)
                    KText(up?.title ?: m.title, 15, bold = true, lines = 2)
                    KText(if (touch) "Plays in $countdown   ·   Tap to play now   ·   Back to cancel" else "Plays in $countdown   ·   OK now   ·   Back to cancel", 11, Muted, lines = 1, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
        pill?.let {
            KText(it, 15, Color.Black, bold = true, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 36.dp, bottom = if (controls) 84.dp else 36.dp).clip(RoundedCornerShape(24.dp)).background(Color.White).then(if (touch) Modifier.clickable { if (!inRecap && !inOp && !inEd && fallbackSkip) skip85() else ok() } else Modifier).padding(horizontal = 22.dp, vertical = 10.dp))
        }
        panel?.let { tab ->
            tracksTick // Redraws when the file's tracks change.
            val streams = session.candidates.mapIndexed { i, row ->
                val q = StreamLogic.quality(row.stream)
                val title = row.stream.label.substringAfter('\n', row.stream.label).ifBlank { row.stream.label }.lines().first()
                PanelRow(title, row.addon.name, i == index, if (q >= 2160) "4K" else if (q > 0) "${q}p" else null) {
                    if (i != index || offline) { save(); ready = false; offline = false; index = i }
                    closePanel()
                }
            }
            val audio = trackRows(player, C.TRACK_TYPE_AUDIO, m.id)
            val subsOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            val subs = buildList {
                add(PanelRow("Off", null, subsOff, null) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    Store.setSubOff(m.id); tracksTick++
                })
                trackRows(player, C.TRACK_TYPE_TEXT, m.id).forEach { add(if (subsOff) it.copy(selected = false) else it) }
                val size = Store.subSizeFor(m.id)
                val high = Store.subHighFor(m.id)
                add(PanelRow("Size", SubSizes[size], false, null, setting = true) { Store.setSubSize(m.id, (size + 1) % SubSizes.size) })
                add(PanelRow("Position", if (high) "Higher" else "Bottom", false, null, setting = true) { Store.setSubHigh(m.id, !high) })
            }
            PlayerPanel(tab, onTab = { lastTab = it; panel = it }, rows = when (tab) {
                PlayerTab.STREAMS -> streams
                PlayerTab.AUDIO -> audio.ifEmpty { listOf(PanelRow("Only one audio track", null, true, null) {}) }
                PlayerTab.SUBS -> subs
            }, onClose = closePanel, onChanged = { tracksTick++ })
        }
    }
}

/** A round see-through button for the tablet player. */
@Composable
private fun TapCircle(size: androidx.compose.ui.unit.Dp, onTap: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(0x80000000)).clickable { onTap() }, contentAlignment = Alignment.Center) { content() }
}

/** The progress bar, but tap or drag along it to seek. Seeks when the finger lifts. */
@Composable
private fun SeekBar(pct: Float, onSeek: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val shown = drag ?: pct
    Box(
        Modifier.fillMaxWidth().height(32.dp)
            .pointerInput(Unit) { detectTapGestures { o -> onSeek((o.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f) },
                    onHorizontalDrag = { c, _ -> drag = (c.position.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { drag?.let(onSeek); drag = null },
                    onDragCancel = { drag = null },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Bar(shown)
        Box(Modifier.fillMaxWidth(shown.coerceIn(0f, 1f)), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(Orange))
        }
    }
}

enum class PlayerTab(val label: String) { STREAMS("Streams"), AUDIO("Audio"), SUBS("Subtitles") }

data class PanelRow(
    val title: String, val detail: String?, val selected: Boolean, val badge: String?,
    val setting: Boolean = false, val apply: () -> Unit,
)

/** The audio or subtitle tracks of the playing file. */
@OptIn(UnstableApi::class)
private fun trackRows(player: ExoPlayer, type: Int, show: Int): List<PanelRow> {
    val out = ArrayList<PanelRow>()
    for (group in player.currentTracks.groups) {
        if (group.type != type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val f = group.getTrackFormat(i)
            val lang = f.language?.takeIf { it != "und" }?.let { code ->
                runCatching { java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.ENGLISH) }.getOrNull()?.takeIf { it.isNotBlank() } ?: code
            }
            val title = f.label ?: lang ?: "Track ${out.size + 1}"
            val channels = f.channelCount.takeIf { type == C.TRACK_TYPE_AUDIO && it > 0 }?.let { if (it >= 6) "5.1" else if (it == 2) "Stereo" else if (it == 1) "Mono" else "$it ch" }
            val detail = listOfNotNull(lang?.takeIf { it != title }, channels).joinToString("  ·  ").ifEmpty { null }
            out.add(PanelRow(title, detail, group.isTrackSelected(i), null) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(type, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)).build()
                if (type == C.TRACK_TYPE_AUDIO) f.language?.let { Store.setAudioLang(show, it) } else Store.setSubLang(show, f.language)
            })
        }
    }
    return out
}

/** A sheet on the right with Streams, Audio and Subtitles tabs. Left and Right on the tabs switch them. */
@Composable
private fun BoxScope.PlayerPanel(tab: PlayerTab, onTab: (PlayerTab) -> Unit, rows: List<PanelRow>, onClose: () -> Unit, onChanged: () -> Unit) {
    val first = remember { FocusRequester() }
    val tabFocus = remember { PlayerTab.entries.associateWith { FocusRequester() } }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    // Tapping beside the sheet closes it.
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) { detectTapGestures { onClose() } })
    Column(
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(440.dp)
            .background(Color(0xF0111115), RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp))
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 18.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF1E1E24), RoundedCornerShape(22.dp)).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PlayerTab.entries.forEach { t ->
                val on = t == tab
                Tile(
                    Modifier.weight(1f), requester = tabFocus.getValue(t), radius = 18.dp, grow = 1f, outline = false,
                    background = if (on) Color(0xFF34343C) else Color.Transparent, focusedBackground = Color.White,
                    onFocused = { if (!Device.touch) onTab(t) }, onClick = { onTab(t) },
                ) { f ->
                    KText(t.label, 14, if (f) Color.Black else if (on) Orange else Muted, bold = true, lines = 1,
                        modifier = Modifier.align(Alignment.Center).padding(vertical = 10.dp))
                }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(rows) { i, row ->
                if (row.setting && (i == 0 || !rows[i - 1].setting)) {
                    KText("Appearance", 12, Muted, bold = true, modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 4.dp))
                }
                val isFirst = if (rows.any { it.selected }) row.selected && rows.indexOfFirst { it.selected } == i else i == 0
                Tile(
                    Modifier.fillMaxWidth().then(if (isFirst) Modifier.focusRequester(first) else Modifier)
                        .focusProperties { if (i == 0) up = tabFocus.getValue(tab) },
                    radius = 16.dp, grow = 1f, outline = false,
                    background = if (row.selected) Color(0x1FFF8A1F) else Color.Transparent, focusedBackground = Color.White,
                    onClick = { row.apply(); onChanged() },
                ) { f ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!row.setting) Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .background(if (row.selected) Orange else Color.Transparent)
                                .border(2.dp, if (row.selected) Orange else if (f) Color.Gray else Color(0xFF55555E), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { if (row.selected) Box(Modifier.size(8.dp).clip(CircleShape).background(Color.Black)) }
                        Column(Modifier.weight(1f)) {
                            KText(row.title, 15, if (f) Color.Black else Color.White, bold = row.selected || f, lines = 1)
                            if (!row.setting) row.detail?.let { KText(it, 12, if (f) Color.DarkGray else Muted, lines = 1) }
                        }
                        if (row.setting) row.detail?.let { KText("$it  ›", 14, if (f) Color.Black else Orange, bold = true) }
                        row.badge?.let {
                            KText(it, 11, if (f) Color.White else Color.Black, bold = true,
                                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (f) Color.Black else Orange).padding(horizontal = 7.dp, vertical = 3.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The player before the picture starts: title at the top, spinner, and what it's doing. */
@Composable
fun PlayerLoading(title: String, sub: String, status: String, spinning: Boolean = true) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.align(Alignment.TopStart).padding(start = 36.dp, end = 36.dp, top = 24.dp)) {
            KText(title, 20, bold = true, lines = 1)
            KText(sub, 13, Color(0xFFD5D5DB), lines = 1)
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (spinning) CircularProgressIndicator(Modifier.size(40.dp), color = Orange, strokeWidth = 3.dp)
            KText(status, 14, Muted)
        }
    }
}
