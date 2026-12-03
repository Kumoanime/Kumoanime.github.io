package app.kumo.tv

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.extractorApis
import dalvik.system.PathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * CloudStream plugins (.cs3 files) from repos the user adds. Kumo searches each loaded
 * source by the show's title and lists what it finds beside the Stremio add-on links.
 * Kumo ships no repo and picks none: a repo only arrives as a link the user pastes.
 */
object CloudStream {
    private const val TAG = "KumoCS"

    class Repo(val url: String, val name: String, val description: String)

    class Ext(
        val internalName: String,
        val name: String,
        val repo: String,
        val url: String,
        val version: Int,
        val description: String,
        val language: String,
        val types: List<String>,
        val status: Int,
        val iconUrl: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().put("internalName", internalName).put("name", name).put("repo", repo).put("url", url)
            .put("version", version).put("description", description).put("language", language).put("types", JSONArray(types)).put("status", status).put("iconUrl", iconUrl ?: JSONObject.NULL)

        companion object {
            fun parse(o: JSONObject, repo: String) = Ext(
                internalName = o.str("internalName") ?: o.str("name") ?: "",
                name = o.str("name") ?: o.str("internalName") ?: "Plugin",
                repo = repo,
                url = o.str("url") ?: "",
                version = o.int("version") ?: 0,
                description = o.str("description") ?: "",
                language = o.str("language") ?: "",
                types = o.optJSONArray("tvTypes").strings(),
                status = o.int("status") ?: 1,
                // Repos often use a "%size%" placeholder that CloudStream fills in.
                iconUrl = o.str("iconUrl")?.replace("%size%", "128"),
            )
        }
    }

    class Installed(val ext: Ext, var enabled: Boolean, var failed: String? = null)

    private lateinit var app: Context
    private lateinit var sp: android.content.SharedPreferences
    val repos = ArrayList<Repo>()
    val installed = ArrayList<Installed>()

    /** Compose reads this to redraw the extension lists. */
    var version by mutableIntStateOf(0)

    private val loadLock = Mutex()
    private val loadedFiles = HashSet<String>()

    fun init(context: Context) {
        app = context.applicationContext
        sp = app.getSharedPreferences("kumo_cs", Context.MODE_PRIVATE)
        com.lagradost.api.setContext(app)
        runCatching {
            JSONArray(sp.getString("repos", "[]")).objects().forEach { repos.add(Repo(it.getString("url"), it.optString("name"), it.optString("description"))) }
        }
        runCatching {
            JSONArray(sp.getString("installed", "[]")).objects().forEach {
                installed.add(Installed(Ext.parse(it.getJSONObject("ext"), it.optString("repo")), it.optBoolean("enabled", true)))
            }
        }
    }

    private fun save() {
        val r = JSONArray().also { a -> repos.forEach { a.put(JSONObject().put("url", it.url).put("name", it.name).put("description", it.description)) } }
        val i = JSONArray().also { a -> installed.forEach { a.put(JSONObject().put("ext", it.ext.toJson()).put("repo", it.ext.repo).put("enabled", it.enabled)) } }
        sp.edit().putString("repos", r.toString()).putString("installed", i.toString()).apply()
        version++
    }

    // ---- repos ----

    /** CloudStream's own link forms, and GitHub raw links through a CDN (as CloudStream does). */
    private fun repoUrl(raw: String): String {
        var u = raw.trim()
        Regex("^(cloudstreamrepo://|https://cs\\.repo/\\??)", RegexOption.IGNORE_CASE).find(u)?.let { u = u.substring(it.value.length) }
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) u = "https://$u"
        return u
    }

    /** True when the text looks like it's meant for CloudStream rather than a Stremio add-on. */
    fun looksLikeRepo(raw: String) = Regex("^(cloudstreamrepo://|https://cs\\.repo/)", RegexOption.IGNORE_CASE).containsMatchIn(raw.trim())

    private suspend fun getJson(url: String): String {
        val r = Net.get(url)
        if (!r.ok) throw Exception("The link answered with error ${r.code}")
        return r.body
    }

    /** Reads a repo link and keeps it. Throws when the link isn't a CloudStream repo. */
    suspend fun addRepo(raw: String): Repo {
        val url = repoUrl(raw)
        val o = runCatching { JSONObject(getJson(url)) }.getOrNull()
        if (o == null || !o.has("pluginLists")) throw Exception("That link isn't a CloudStream repo")
        val repo = Repo(url, o.str("name") ?: "CloudStream repo", o.str("description") ?: "")
        withContext(Dispatchers.Main) {
            repos.removeAll { it.url == url }
            repos.add(repo)
            save()
        }
        return repo
    }

    fun removeRepo(r: Repo) {
        repos.remove(r)
        save()
    }

    /** Every plugin a repo lists. */
    suspend fun plugins(r: Repo): List<Ext> = coroutineScope {
        val lists = JSONObject(getJson(r.url)).optJSONArray("pluginLists").strings()
        lists.map { list ->
            async {
                runCatching { JSONArray(getJson(list)).objects().map { Ext.parse(it, r.url) } }
                    .onFailure { Log.w(TAG, "plugin list failed: ${it.message}") }.getOrDefault(emptyList())
            }
        }.flatMap { it.await() }.filter { it.url.isNotEmpty() && it.internalName.isNotEmpty() }.distinctBy { it.internalName }
    }

    /** Every plugin from every repo, the newest version of each. */
    suspend fun allPlugins(): List<Ext> = coroutineScope {
        repos.toList().map { r -> async { runCatching { plugins(r) }.getOrDefault(emptyList()) } }
            .flatMap { it.await() }
            .groupBy { it.internalName }.values.map { list -> list.maxBy { it.version } }
    }

    // ---- install and load ----

    private fun fileFor(internalName: String): File {
        val safe = internalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(app.filesDir, "cs3/$safe.cs3")
    }

    suspend fun install(e: Ext) {
        val file = fileFor(e.internalName)
        withContext(Dispatchers.IO) {
            val bytes = Net.client.newCall(okhttp3.Request.Builder().url(e.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw Exception("Download failed (${r.code})")
                r.body!!.bytes()
            }
            // A loaded file can't be replaced while it's in use: write a fresh one under a new name.
            file.parentFile?.mkdirs()
            if (file.exists()) { file.setWritable(true); file.delete() }
            val tmp = File(file.parentFile, file.name + ".part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) throw Exception("Couldn't save the plugin")
            // Android 14 refuses to load code from a file the app can still write to.
            file.setReadOnly()
        }
        withContext(Dispatchers.Main) {
            installed.removeAll { it.ext.internalName == e.internalName }
            installed.add(Installed(e, true))
            save()
        }
        loadLock.withLock { loadedFiles.remove(file.absolutePath); load(installed.first { it.ext.internalName == e.internalName }) }
    }

    fun remove(i: Installed) {
        val path = fileFor(i.ext.internalName).absolutePath
        unregister(path)
        installed.remove(i)
        save()
        runCatching { File(path).apply { setWritable(true) }.delete() }
        loadedFiles.remove(path)
    }

    fun toggle(i: Installed) {
        i.enabled = !i.enabled
        save()
    }

    private fun unregister(path: String) {
        APIHolder.allProviders.withLock { APIHolder.allProviders.removeAll { it.sourcePlugin == path } }
        extractorApis.withLock { extractorApis.removeAll { it.sourcePlugin == path } }
    }

    /** Must hold loadLock. */
    private suspend fun load(i: Installed) = withContext(Dispatchers.IO) {
        val file = fileFor(i.ext.internalName)
        if (file.absolutePath in loadedFiles || !file.exists()) return@withContext
        i.failed = null
        try {
            file.setReadOnly()
            val loader = PathClassLoader(file.absolutePath, app.classLoader)
            val manifest = loader.getResourceAsStream("manifest.json")?.use { JSONObject(it.reader().readText()) }
                ?: throw Exception("No manifest in the plugin")
            val cls = loader.loadClass(manifest.getString("pluginClassName"))
            val plugin = cls.getDeclaredConstructor().newInstance() as BasePlugin
            plugin.filename = file.absolutePath
            unregister(file.absolutePath)
            if (plugin is Plugin) plugin.load(app) else plugin.load()
            loadedFiles.add(file.absolutePath)
            Log.i(TAG, "loaded ${i.ext.internalName}")
        } catch (t: Throwable) {
            // A plugin may need parts of the CloudStream app that Kumo doesn't have.
            i.failed = t.javaClass.simpleName
            Log.w(TAG, "load failed ${i.ext.internalName}: $t")
        }
        withContext(Dispatchers.Main) { version++ }
    }

    /** Loads every installed plugin once; later calls return at once. */
    suspend fun ensureLoaded() = loadLock.withLock {
        installed.toList().forEach { load(it) }
    }

    // ---- sources ----

    private fun providers(): List<MainAPI> {
        val on = installed.filter { it.enabled }.map { fileFor(it.ext.internalName).absolutePath }.toSet()
        return APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
            .filter { it.sourcePlugin in on }
            .filter { api -> api.supportedTypes.any { it != TvType.NSFW && it != TvType.Live && it != TvType.Torrent } }
            .distinctBy { it.name }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("\\(.*?\\)|\\[.*?]"), " ").replace(Regex("[^a-z0-9]+"), " ").trim()

    /** 0..1: how well a search result's name matches one of the show's titles. */
    private fun match(name: String, titles: List<String>): Double = titles.maxOfOrNull { t ->
        val a = norm(name); val b = norm(t)
        when {
            a.isEmpty() || b.isEmpty() -> 0.0
            a == b -> 1.0
            a.removeSuffix(" dub").removeSuffix(" sub") == b -> 0.95
            else -> {
                val wa = a.split(" ").toSet(); val wb = b.split(" ").toSet()
                val common = (wa intersect wb).size.toDouble()
                // Penalise extra words: "Naruto Shippuden" is not "Naruto".
                common / maxOf(wa.size, wb.size)
            }
        }
    } ?: 0.0

    private fun wantsMovie(r: SearchResponse) = r.type == TvType.Movie || r.type == TvType.AnimeMovie

    private suspend fun find(api: MainAPI, titles: List<String>, movie: Boolean): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        for (q in titles.distinct().take(2)) {
            val list = runCatching { api.search(q, 1)?.items }.getOrNull().orEmpty()
            out.addAll(list)
            if (list.any { match(it.name, titles) >= 0.95 }) break
        }
        // A provider often lists sub and dub as separate entries with the same title.
        return out.distinctBy { it.url }
            .map { it to match(it.name, titles) + if (it.type != null && wantsMovie(it) == movie) 0.05 else 0.0 }
            .filter { it.second >= 0.7 }
            .sortedByDescending { it.second }
            .take(2)
            .map { it.first }
    }

    private class Pick(val data: String, val audio: Audio)

    private suspend fun episodes(api: MainAPI, hit: SearchResponse, ep: Int, movie: Boolean): List<Pick> {
        val loaded = api.load(hit.url) ?: return emptyList()
        return when (loaded) {
            is AnimeLoadResponse -> loaded.episodes.mapNotNull { (status, list) ->
                val e = (if (movie) list.firstOrNull() else list.firstOrNull { it.episode == ep } ?: list.getOrNull(ep - 1))
                    ?: return@mapNotNull null
                val audio = when (status) { DubStatus.Dubbed -> Audio.DUB; DubStatus.Subbed -> Audio.SUB; else -> null }
                    ?: if (Regex("\\bdub", RegexOption.IGNORE_CASE).containsMatchIn(hit.name)) Audio.DUB else Audio.SUB
                Pick(e.data, audio)
            }
            is TvSeriesLoadResponse -> {
                val list = loaded.episodes
                val e = list.firstOrNull { it.episode == ep && (it.season ?: 1) <= 1 } ?: list.firstOrNull { it.episode == ep } ?: list.getOrNull(ep - 1)
                listOfNotNull(e?.let { Pick(it.data, guessAudio(hit.name)) })
            }
            is MovieLoadResponse -> if (movie || ep == 1) listOf(Pick(loaded.dataUrl, guessAudio(hit.name))) else emptyList()
            else -> emptyList()
        }
    }

    private fun guessAudio(name: String) = if (Regex("\\bdub", RegexOption.IGNORE_CASE).containsMatchIn(name)) Audio.DUB else Audio.OTHER

    private fun quality(q: Int) = when {
        q >= 2000 -> "4K"
        q in 100..1999 && q != 400 -> "${q}p" // 400 is CloudStream's "unknown"
        else -> null
    }

    /** Sources from every enabled CloudStream plugin, sent as each one answers. */
    fun streams(m: Media, ep: Int): Flow<Pair<Addon, List<Stream>>> = channelFlow {
        if (installed.none { it.enabled }) return@channelFlow
        withContext(Dispatchers.IO) { ensureLoaded() }
        val titles = listOfNotNull(m.title, m.romaji).filter { it.isNotBlank() }
        providers().forEach { api ->
            launch(Dispatchers.IO) {
                val addon = Addon("cs3:${api.name}", JSONObject().put("name", api.name).put("description", "CloudStream"))
                val result = withTimeoutOrNull(40_000) {
                    val streams = ArrayList<Stream>()
                    val seen = ConcurrentHashMap.newKeySet<String>()
                    try {
                        for (hit in find(api, titles, m.isMovie)) {
                            for (p in episodes(api, hit, ep, m.isMovie)) {
                                val subs = ArrayList<Subtitle>()
                                val links = ArrayList<com.lagradost.cloudstream3.utils.ExtractorLink>()
                                runCatching {
                                    api.loadLinks(p.data, false, { s -> synchronized(subs) { subs.add(Subtitle(s.url, s.lang)) } }, { l -> synchronized(links) { links.add(l) } })
                                }.onFailure { Log.w(TAG, "${api.name} links: $it") }
                                synchronized(links) { links.toList() }.forEach { l ->
                                    if (l.type == ExtractorLinkType.TORRENT || l.type == ExtractorLinkType.MAGNET) return@forEach
                                    if (!seen.add(l.url)) return@forEach
                                    val headers = HashMap(l.headers)
                                    if (l.referer.isNotBlank() && headers.keys.none { it.equals("referer", true) }) headers["Referer"] = l.referer
                                    streams.add(
                                        Stream(
                                            name = "${api.name}\n${l.name}",
                                            title = listOfNotNull(quality(l.quality), if (p.audio == Audio.DUB) "Dub" else if (p.audio == Audio.SUB) "Sub" else null, hit.name).joinToString(" · "),
                                            description = null,
                                            url = l.url,
                                            filename = null,
                                            subtitles = synchronized(subs) { subs.toList() },
                                            headers = headers,
                                            audioHint = p.audio,
                                            hls = l.type == ExtractorLinkType.M3U8,
                                            dash = l.type == ExtractorLinkType.DASH,
                                        )
                                    )
                                }
                            }
                        }
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        Log.w(TAG, "${api.name} failed: $t")
                    }
                    streams.sortedByDescending { it.title?.let { t -> Regex("(\\d{3,4})p").find(t)?.groupValues?.get(1)?.toIntOrNull() } ?: 0 }
                }
                Log.d(TAG, "${api.name}: ${result?.size ?: "timed out"}")
                if (!result.isNullOrEmpty()) send(addon to result)
            }
        }
    }
}
