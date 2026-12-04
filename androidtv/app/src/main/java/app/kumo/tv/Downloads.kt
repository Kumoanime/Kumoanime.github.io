package app.kumo.tv

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Episodes saved on the device to watch without internet. The video goes into
 * Media3's download cache; subtitles are plain files beside it. Each download's
 * request carries the show, the episode and the headers its link needs.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object Downloads {
    private const val TAG = "KumoDownload"
    private const val AGENT = "Kumo/1.0 (Android)"

    /** One episode being looked up before it can join the download queue. */
    class Pending(val key: String, val media: Media, val ep: Int) {
        var status by mutableStateOf("Finding links…")
        var failed by mutableStateOf(false)
    }

    /** One downloaded (or downloading) episode, read from its request's data. */
    class Item(val download: Download, val media: Media, val ids: ShowIds, val ep: Int, val epTitle: String?, val image: String?, val subs: List<Subtitle>, val quality: String?) {
        val key get() = download.request.id
        val done get() = download.state == Download.STATE_COMPLETED
        val failed get() = download.state == Download.STATE_FAILED
        val percent get() = download.percentDownloaded.takeIf { it >= 0 } ?: 0f
    }

    private lateinit var app: Context
    private var manager: DownloadManager? = null
    private var cache: SimpleCache? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lookups = Mutex()

    /** Bumps whenever a download changes, so screens redraw. */
    var version by mutableStateOf(0)
    val pending = mutableStateListOf<Pending>()
    var items by mutableStateOf<List<Item>>(emptyList())
        private set

    /** Highest video height to download; 0 means the best there is. */
    var maxHeight: Int
        get() = app.getSharedPreferences("kumo", Context.MODE_PRIVATE).getInt("dlHeight", 1080)
        set(v) { app.getSharedPreferences("kumo", Context.MODE_PRIVATE).edit().putInt("dlHeight", v).apply(); version++ }

    // Links often only answer with the headers their site gave. Downloads run one at
    // a time, so requests use the headers of the link's host, else of the one running.
    private val hostHeaders = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
    @Volatile private var runningHeaders: Map<String, String> = emptyMap()

    private fun withAgent(h: Map<String, String>) =
        if (h.keys.any { it.equals("user-agent", true) }) h else h + ("User-Agent" to AGENT)

    private val upstream: DataSource.Factory by lazy {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(25_000).setReadTimeoutMs(25_000).setUserAgent(null)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            val h = spec.uri.host?.let { hostHeaders[it] } ?: runningHeaders
            spec.withAdditionalHeaders(withAgent(h))
        }
        DefaultDataSource.Factory(app, resolving)
    }

    fun init(context: Context) {
        app = context.applicationContext
    }

    @Synchronized
    fun manager(): DownloadManager {
        manager?.let { return it }
        val db = StandaloneDatabaseProvider(app)
        val c = SimpleCache(File(app.filesDir, "downloads"), NoOpCacheEvictor(), db)
        cache = c
        val m = DownloadManager(app, db, c, upstream, Executors.newFixedThreadPool(3))
        m.maxParallelDownloads = 1
        m.requirements = Requirements(Requirements.NETWORK)
        m.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(dm: DownloadManager, download: Download, finalException: Exception?) {
                if (download.state == Download.STATE_DOWNLOADING) learn(download)
                if (finalException != null) Log.d(TAG, "${download.request.id} failed: $finalException")
                refresh()
            }
            override fun onDownloadRemoved(dm: DownloadManager, download: Download) { refresh() }
        })
        manager = m
        // Restores the host headers of downloads that were waiting when Kumo last closed.
        refresh()
        items.forEach { learn(it.download) }
        return m
    }

    private fun learn(d: Download) {
        val data = runCatching { JSONObject(String(d.request.data)) }.getOrNull() ?: return
        val h = headersOf(data)
        runningHeaders = h
        d.request.uri.host?.let { hostHeaders[it] = h }
    }

    private fun headersOf(o: JSONObject): Map<String, String> {
        val h = o.optJSONObject("headers") ?: return emptyMap()
        return h.keys().asSequence().associateWith { h.optString(it) }
    }

    /** Re-reads every download from the device's download index. */
    fun refresh() {
        val m = manager ?: return
        val list = mutableListOf<Item>()
        runCatching {
            m.downloadIndex.getDownloads().use { cur ->
                while (cur.moveToNext()) itemOf(cur.download)?.let(list::add)
            }
        }
        items = list.sortedWith(compareBy<Item> { it.media.title.lowercase() }.thenBy { it.ep })
        version++
    }

    private fun itemOf(d: Download): Item? {
        val o = runCatching { JSONObject(String(d.request.data)) }.getOrNull() ?: return null
        if (o.has("audioOf")) return null
        val media = mediaFrom(o.optJSONObject("media") ?: return null)
        val i = o.optJSONObject("ids")
        val ids = ShowIds(media.id, i?.int("mal"), i?.int("kitsu"), i?.str("imdb"), i?.int("imdbSeason"), i?.int("tmdb"))
        val subs = o.optJSONArray("subs").objects().map { Subtitle(it.optString("path"), it.optString("lang")) }
        return Item(d, media, ids, o.optInt("ep"), o.str("epTitle"), o.str("image"), subs, o.str("quality"))
    }

    fun item(key: String): Item? = items.firstOrNull { it.key == key }
    fun isDone(key: String): Boolean { manager(); return item(key)?.done == true }
    fun keyFor(m: Media, ep: Int) = "${m.route}:$ep"

    /** A play session for a downloaded episode, so it plays without looking anything up. */
    fun session(id: Int, ep: Int): PlaySession? {
        manager()
        val dl = items.firstOrNull { it.media.id == id && it.ep == ep && it.done } ?: return null
        return PlaySession(dl.media, ep, emptyList(), emptyList(), dl.ids)
    }

    // ---- adding ----

    /** Looks up the episode's links like playing does, then queues the best one that downloads. */
    fun add(context: Context, m: Media, ep: Int) {
        manager()
        val key = keyFor(m, ep)
        if (item(key) != null || pending.any { it.key == key }) return
        askForNotifications(context)
        val p = Pending(key, m, ep)
        pending.add(p)
        scope.launch {
            lookups.withLock {
                if (!pending.contains(p)) return@withLock
                runCatching { find(p) }.onFailure { Log.d(TAG, "lookup $key: $it"); p.status = "Couldn't download: ${it.message ?: "no link worked"}"; p.failed = true }
            }
        }
    }

    fun cancelPending(p: Pending) { pending.remove(p) }

    private fun askForNotifications(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val a = context as? android.app.Activity ?: return
        if (a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
    }

    private suspend fun find(p: Pending) {
        val m = p.media
        val ids = runCatching { AniList.showIds(m) }.getOrElse { ShowIds(m.id, m.idMal) }
        val info = runCatching { AniList.episodes(m.id)[p.ep] }.getOrNull()
        // Collects links until every extension answers, or 8 seconds after the first.
        val rows = mutableListOf<StreamRow>()
        var firstAt = 0L
        withTimeoutOrNull(90_000) {
            val job = launch {
                runCatching {
                    Exts.streams(m, p.ep).collect { (addon, list) ->
                        list.forEach { s ->
                            if (firstAt == 0L) firstAt = System.currentTimeMillis()
                            rows.add(StreamRow(addon, s, StreamLogic.audio(s), rows.size))
                        }
                        p.status = "Found ${rows.size} link${if (rows.size == 1) "" else "s"}…"
                    }
                }
            }
            while (job.isActive && !(firstAt > 0 && System.currentTimeMillis() - firstAt > 8000)) delay(200)
            job.cancel()
        }
        val cap = maxHeight
        val ranked = StreamLogic.byQuality(rows).filter { it.stream.url?.startsWith("http") == true }
            // At or under the chosen quality first, highest first; then the rest, lowest first.
            .sortedWith(compareBy<StreamRow> { val q = StreamLogic.quality(it.stream); if (cap == 0 || q <= cap) 0 else 1 }
                .thenBy { val q = StreamLogic.quality(it.stream); if (cap == 0 || q <= cap) -q else q })
        if (ranked.isEmpty()) throw Exception(if (rows.isEmpty()) "no links found" else "none of the links can be saved")
        for ((n, row) in ranked.take(6).withIndex()) {
            if (!pending.contains(p)) return
            p.status = "Checking link ${n + 1}…"
            val request = runCatching { request(p, row, ids, info) }.getOrElse { Log.d(TAG, "link ${n + 1}: $it"); null } ?: continue
            hostHeaders[request.uri.host ?: ""] = row.stream.headers
            runningHeaders = row.stream.headers
            DownloadService.sendAddDownload(app, KumoDownloadService::class.java, request, false)
            row.stream.audioTracks.take(3).forEachIndexed { i, t -> audioRequest(p.key, i, t, row.stream.headers)?.let { DownloadService.sendAddDownload(app, KumoDownloadService::class.java, it, false) } }
            pending.remove(p)
            delay(300)
            refresh()
            return
        }
        throw Exception("none of the links could be saved")
    }

    private fun mime(url: String, s: Stream?): String? {
        val path = url.substringBefore('?').lowercase()
        return when {
            s?.dash == true || path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            s?.hls == true || path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            else -> null
        }
    }

    /** Prepares the link (reading its playlist) and picks one video quality and one audio. */
    private suspend fun request(p: Pending, row: StreamRow, ids: ShowIds, info: EpisodeInfo?): DownloadRequest? {
        val s = row.stream
        val url = s.url ?: return null
        val item = MediaItem.Builder().setUri(url).setMediaId(p.key).apply { mime(url, s)?.let(::setMimeType) }.build()
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(20_000).setReadTimeoutMs(20_000)
            .setUserAgent(null).setDefaultRequestProperties(withAgent(s.headers))
        val q = StreamLogic.quality(s)
        val subs = saveSubtitles(p.key, s.subtitles.distinctBy { it.url }, p.media.id)
        val data = JSONObject()
            .put("media", mediaJson(p.media)).put("ep", p.ep)
            .put("ids", JSONObject().put("mal", ids.mal).put("kitsu", ids.kitsu).put("imdb", ids.imdb).put("imdbSeason", ids.imdbSeason).put("tmdb", ids.tmdb))
            .put("epTitle", info?.title).put("image", info?.image)
            .put("headers", JSONObject(s.headers))
            .put("subs", JSONArray(subs.map { JSONObject().put("path", it.url).put("lang", it.lang) }))
            .put("source", row.addon.name)
        val prefLang = Store.audioLang(p.media.id) ?: if ((Store.kindFor(p.media.id) ?: Store.prefer) == Audio.DUB) "en" else "ja"
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(40_000) {
                suspendCancellableCoroutine { cont ->
                    val helper = DownloadHelper.forMediaItem(app, item, DefaultRenderersFactory(app), http)
                    cont.invokeOnCancellation { helper.release() }
                    helper.prepare(object : DownloadHelper.Callback {
                        override fun onPrepared(h: DownloadHelper) {
                            val result = runCatching {
                                val cap = maxHeight
                                val params = DefaultTrackSelector.Parameters.Builder(app)
                                    .setForceHighestSupportedBitrate(true)
                                    .setPreferredAudioLanguage(prefLang)
                                    .setPreferredTextLanguage(Store.subLang(p.media.id) ?: "en")
                                    .setSelectUndeterminedTextLanguage(true)
                                    .apply { if (cap > 0) setMaxVideoSize(cap * 16 / 9 + 16, cap) }
                                    .build()
                                for (period in 0 until h.periodCount) {
                                    h.clearTrackSelections(period)
                                    h.addTrackSelection(period, params)
                                }
                                // The height actually chosen, for the list.
                                var height = q
                                if (h.periodCount > 0) {
                                    val t = h.getTracks(0)
                                    t.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.forEach { g -> for (i in 0 until g.length) if (g.isTrackSelected(i)) height = g.getTrackFormat(i).height }
                                }
                                if (height > 0) data.put("quality", "${height}p")
                                h.getDownloadRequest(p.key, data.toString().toByteArray())
                            }
                            helper.release()
                            if (cont.isActive) cont.resume(result.getOrNull())
                        }
                        override fun onPrepareError(h: DownloadHelper, e: java.io.IOException) {
                            Log.d(TAG, "prepare: $e")
                            helper.release()
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }
            }
        }
    }

    private fun audioRequest(key: String, i: Int, t: Subtitle, headers: Map<String, String>): DownloadRequest? {
        // A separate HLS or DASH audio playlist needs a track selection, so only plain files are saved this way.
        if (mime(t.url, null) != null) return null
        return DownloadRequest.Builder("$key#audio$i", Uri.parse(t.url))
            .setData(JSONObject().put("audioOf", key).put("lang", t.lang).put("headers", JSONObject(headers)).toString().toByteArray())
            .build()
    }

    /** Subtitle files are small, so they are saved straight away beside the download. */
    private suspend fun saveSubtitles(key: String, subs: List<Subtitle>, mediaId: Int): List<Subtitle> {
        val want = Store.subLang(mediaId) ?: "en"
        val chosen = subs.sortedBy { if (it.lang.lowercase().startsWith(want) || it.lang.contains("english", true)) 0 else 1 }.take(6)
        val dir = File(app.filesDir, "subs/" + key.hashCode().toUInt().toString(16)).apply { mkdirs() }
        return chosen.mapIndexedNotNull { i, s ->
            runCatching {
                val r = Net.get(s.url)
                if (!r.ok || r.body.isBlank()) return@runCatching null
                val lower = s.url.lowercase()
                val ext = when { lower.contains(".vtt") || lower.contains("format=vtt") || r.body.startsWith("WEBVTT") -> "vtt"; lower.contains(".ass") || lower.contains(".ssa") -> "ass"; else -> "srt" }
                val f = File(dir, "$i.$ext")
                f.writeText(r.body)
                Subtitle(f.absolutePath, s.lang)
            }.getOrNull()
        }
    }

    // ---- playing and removing ----

    /** Plays a downloaded episode from the device, with its saved subtitles and audio. */
    fun play(player: ExoPlayer, key: String, startMs: Long): Boolean {
        val dl = item(key)?.takeIf { it.done } ?: return false
        val c = cache ?: return false
        val factory = CacheDataSource.Factory().setCache(c).setUpstreamDataSourceFactory(upstream).setCacheWriteDataSinkFactory(null)
        val sources = DefaultMediaSourceFactory(factory)
        val subs = dl.subs.filter { File(it.url).exists() }.map { s ->
            val mime = when { s.url.endsWith(".vtt") -> MimeTypes.TEXT_VTT; s.url.endsWith(".ass") -> MimeTypes.TEXT_SSA; else -> MimeTypes.APPLICATION_SUBRIP }
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(s.url))).setMimeType(mime).setLanguage(s.lang.ifEmpty { null }).setLabel(s.lang.ifEmpty { "Subtitles" }).build()
        }
        val item = dl.download.request.toMediaItem().buildUpon().setSubtitleConfigurations(subs).build()
        val audio = (0 until 3).mapNotNull { i -> manager?.downloadIndex?.getDownload("$key#audio$i")?.takeIf { d -> d.state == Download.STATE_COMPLETED } }
            .map { d -> sources.createMediaSource(d.request.toMediaItem()) }
        val main = sources.createMediaSource(item)
        player.setMediaSource(if (audio.isEmpty()) main else MergingMediaSource(true, true, main, *audio.toTypedArray()), startMs)
        return true
    }

    fun remove(key: String) {
        DownloadService.sendRemoveDownload(app, KumoDownloadService::class.java, key, false)
        (0 until 3).forEach { DownloadService.sendRemoveDownload(app, KumoDownloadService::class.java, "$key#audio$it", false) }
        File(app.filesDir, "subs/" + key.hashCode().toUInt().toString(16)).deleteRecursively()
    }

    fun retry(it: Item) {
        DownloadService.sendAddDownload(app, KumoDownloadService::class.java, it.download.request, false)
    }

    /** Bytes the downloads take up, and bytes still free on the device. */
    fun space(): Pair<Long, Long> = (cache?.cacheSpace ?: 0L) to app.filesDir.usableSpace

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "${bytes shr 20} MB"
        else -> "${bytes shr 10} KB"
    }

    fun notificationText(list: List<Download>): String {
        val active = list.filter { it.state == Download.STATE_DOWNLOADING }
        val first = active.firstOrNull()?.let(::itemOf) ?: return "Downloading"
        val more = list.count { it.state == Download.STATE_QUEUED && itemOf(it) != null }
        return "${first.media.title} · Episode ${first.ep}" + if (more > 0) "  (+$more waiting)" else ""
    }

    private fun mediaJson(m: Media) = JSONObject().put("id", m.id).put("idMal", m.idMal).put("title", m.title).put("cover", m.cover).put("banner", m.banner)
        .put("format", m.format).put("status", m.status).put("episodes", m.episodes).put("seasonYear", m.seasonYear).put("score", m.score)
        .put("genres", JSONArray(m.genres)).put("synopsis", m.synopsis).put("nextEpisode", m.nextEpisode).put("romaji", m.romaji)

    private fun mediaFrom(o: JSONObject) = Media(
        id = o.optInt("id"), idMal = o.int("idMal"), title = o.optString("title"), cover = o.str("cover"), banner = o.str("banner"),
        format = o.str("format"), status = o.str("status"), episodes = o.int("episodes"), seasonYear = o.int("seasonYear"), score = o.int("score"),
        genres = o.optJSONArray("genres").strings(), synopsis = o.str("synopsis"), nextEpisode = o.int("nextEpisode"), romaji = o.str("romaji"),
    )
}

/** Keeps downloads going with the screen off or Kumo in the background, with a progress notification. */
@androidx.annotation.OptIn(UnstableApi::class)
class KumoDownloadService : DownloadService(7301, 1000L, "downloads", R.string.downloads_channel, 0) {
    override fun getDownloadManager(): DownloadManager = Downloads.manager()
    override fun getScheduler(): Scheduler? = null
    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        return DownloadNotificationHelper(this, "downloads")
            .buildProgressNotification(this, android.R.drawable.stat_sys_download, open, Downloads.notificationText(downloads), downloads, notMetRequirements)
    }
}
