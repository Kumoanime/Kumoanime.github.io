package app.kumo.tv

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.ChildFirstPathClassLoader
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONArray
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File

/**
 * Aniyomi extensions (APKs) from repos the user adds. Each APK is kept in Kumo's own
 * storage and loaded from there, as Aniyomi does for "private" installs, so nothing is
 * installed on the TV as a separate app. Kumo ships no repo and picks none.
 */
object Aniyomi {
    private const val TAG = "KumoAni"
    private const val FEATURE = "tachiyomi.animeextension"
    private const val META_CLASS = "tachiyomi.animeextension.class"
    private const val META_NSFW = "tachiyomi.animeextension.nsfw"
    private const val META_LIB = "aniyomix.extensionLib"
    private const val META_WARNING = "aniyomix.contentWarning"

    class Repo(val url: String, val name: String)

    class Ext(
        val pkg: String,
        val name: String,
        val repo: String,
        val apk: String,
        val lang: String,
        val code: Long,
        val version: String,
        val nsfw: Boolean,
    ) {
        private val base get() = repo.substringBeforeLast('/')
        val apkUrl get() = "$base/apk/$apk"
        val iconUrl get() = "$base/icon/$pkg.png"

        fun toJson(): JSONObject = JSONObject().put("pkg", pkg).put("name", name).put("repo", repo).put("apk", apk)
            .put("lang", lang).put("code", code).put("version", version).put("nsfw", if (nsfw) 1 else 0)

        companion object {
            fun parse(o: JSONObject, repo: String) = Ext(
                pkg = o.str("pkg") ?: "",
                name = (o.str("name") ?: o.str("pkg") ?: "Extension").removePrefix("Aniyomi: ").removePrefix("Tachiyomi: "),
                repo = repo,
                apk = o.str("apk") ?: "",
                lang = o.str("lang") ?: "",
                code = o.optLong("code", 0),
                version = o.str("version") ?: "",
                nsfw = o.optInt("nsfw", 0) == 1,
            )
        }
    }

    class Installed(val ext: Ext, var enabled: Boolean, var failed: String? = null)

    private lateinit var app: Application
    private lateinit var sp: android.content.SharedPreferences
    val repos = ArrayList<Repo>()
    val installed = ArrayList<Installed>()
    var version by mutableIntStateOf(0)

    private val loadLock = Mutex()
    private val sources = HashMap<String, List<AnimeSource>>()

    fun init(context: Context) {
        app = context.applicationContext as Application
        sp = app.getSharedPreferences("kumo_ani", Context.MODE_PRIVATE)
        // What extensions take from Aniyomi's dependency injection.
        // Never allowed to stop Kumo from starting: at worst extensions can't load.
        runCatching {
            dev.mihon.injekt.patchInjekt()
            Injekt.addSingleton(app)
            Injekt.addSingletonFactory { Json { ignoreUnknownKeys = true; explicitNulls = false } }
            Injekt.addSingletonFactory<ProtoBuf> { ProtoBuf }
            Injekt.addSingletonFactory { NetworkHelper(app) }
            Injekt.addSingletonFactory { JavaScriptEngine(app) }
        }.onFailure { Log.e(TAG, "Injekt setup failed", it) }
        runCatching { JSONArray(sp.getString("repos", "[]")).objects().forEach { repos.add(Repo(it.getString("url"), it.optString("name"))) } }
        runCatching {
            JSONArray(sp.getString("installed", "[]")).objects().forEach {
                installed.add(Installed(Ext.parse(it.getJSONObject("ext"), it.getJSONObject("ext").optString("repo")), it.optBoolean("enabled", true)))
            }
        }
    }

    private fun save() {
        val r = JSONArray().also { a -> repos.forEach { a.put(JSONObject().put("url", it.url).put("name", it.name)) } }
        val i = JSONArray().also { a -> installed.forEach { a.put(JSONObject().put("ext", it.ext.toJson()).put("enabled", it.enabled)) } }
        sp.edit().putString("repos", r.toString()).putString("installed", i.toString()).apply()
        version++
    }

    // ---- repos ----

    private fun repoName(url: String): String {
        Regex("github(?:usercontent)?\\.com/([^/]+)/([^/@]+)").find(url)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
        Regex("cdn\\.jsdelivr\\.net/gh/([^/]+)/([^/@]+)").find(url)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
        return runCatching { java.net.URI(url).host }.getOrNull() ?: "Aniyomi repo"
    }

    /** The extension list behind a repo link: the link itself, or index.min.json beside it. */
    suspend fun findIndex(raw: String): Pair<String, JSONArray>? {
        var u = raw.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) u = "https://$u"
        val tries = if (u.substringBefore('?').endsWith(".json")) listOf(u) else listOf(u.trimEnd('/') + "/index.min.json", u)
        for (t in tries) {
            val r = runCatching { Net.get(t) }.getOrNull() ?: continue
            if (!r.ok) continue
            val arr = runCatching { JSONArray(r.body) }.getOrNull() ?: continue
            if (arr.length() > 0 && arr.optJSONObject(0)?.has("pkg") == true) return t to arr
        }
        return null
    }

    suspend fun addRepo(raw: String): Repo {
        val (url, _) = findIndex(raw) ?: throw Exception("That link isn't an Aniyomi repo")
        val repo = Repo(url, repoName(url))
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

    suspend fun plugins(r: Repo): List<Ext> {
        val res = Net.get(r.url)
        if (!res.ok) throw Exception("The repo answered with error ${res.code}")
        return JSONArray(res.body).objects().map { Ext.parse(it, r.url) }.filter { it.pkg.isNotEmpty() && it.apk.isNotEmpty() }
    }

    suspend fun allPlugins(): List<Ext> = coroutineScope {
        repos.toList().map { r -> async { runCatching { plugins(r) }.getOrDefault(emptyList()) } }
            .flatMap { it.await() }
            .groupBy { it.pkg }.values.map { list -> list.maxBy { it.code } }
    }

    // ---- install and load ----

    private fun fileFor(pkg: String) = File(app.filesDir, "exts/${pkg.replace(Regex("[^A-Za-z0-9._-]"), "_")}.ext")

    suspend fun install(e: Ext) {
        val file = fileFor(e.pkg)
        withContext(Dispatchers.IO) {
            val bytes = Net.client.newCall(okhttp3.Request.Builder().url(e.apkUrl).build()).execute().use { r ->
                if (!r.isSuccessful) throw Exception("Download failed (${r.code})")
                r.body!!.bytes()
            }
            file.parentFile?.mkdirs()
            if (file.exists()) { file.setWritable(true); file.delete() }
            val tmp = File(file.parentFile, file.name + ".part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) throw Exception("Couldn't save the extension")
            file.setReadOnly()
        }
        withContext(Dispatchers.Main) {
            installed.removeAll { it.ext.pkg == e.pkg }
            installed.add(Installed(e, true))
            save()
        }
        loadLock.withLock {
            sources.remove(e.pkg)
            load(installed.first { it.ext.pkg == e.pkg })
        }
    }

    fun remove(i: Installed) {
        sources.remove(i.ext.pkg)
        installed.remove(i)
        save()
        runCatching { fileFor(i.ext.pkg).apply { setWritable(true) }.delete() }
    }

    fun toggle(i: Installed) {
        i.enabled = !i.enabled
        save()
    }

    /** Must hold loadLock. */
    @Suppress("DEPRECATION")
    private suspend fun load(i: Installed) = withContext(Dispatchers.IO) {
        if (sources.containsKey(i.ext.pkg)) return@withContext
        val file = fileFor(i.ext.pkg)
        if (!file.exists()) return@withContext
        i.failed = null
        try {
            file.setReadOnly()
            val path = file.absolutePath
            val info = app.packageManager.getPackageArchiveInfo(path, PackageManager.GET_META_DATA or PackageManager.GET_CONFIGURATIONS)
                ?: throw Exception("Not an APK")
            if (info.reqFeatures.orEmpty().none { it.name == FEATURE }) throw Exception("Not an Aniyomi extension")
            val appInfo = info.applicationInfo!!
            if (appInfo.sourceDir == null) appInfo.sourceDir = path
            val meta = appInfo.metaData ?: throw Exception("No extension data")
            val lib = meta.getInt(META_LIB).takeUnless { it == 0 }?.toDouble() ?: info.versionName?.substringBeforeLast('.')?.toDoubleOrNull()
            if (lib == null || lib < 12 || lib > 17) throw Exception("Extension library $lib isn't supported")
            val nsfw = meta.getInt(META_WARNING) > 0 || meta.getInt(META_NSFW) == 1
            Log.i(TAG, "loading ${info.packageName} lib $lib nsfw $nsfw")
            val loader = ChildFirstPathClassLoader(path, null, app.classLoader)
            val list = meta.getString(META_CLASS)!!.split(";").map { it.trim() }.filter { it.isNotEmpty() }
                .map { if (it.startsWith(".")) info.packageName + it else it }
                .flatMap { cls ->
                    when (val obj = Class.forName(cls, false, loader).getDeclaredConstructor().newInstance()) {
                        is AnimeSource -> listOf(obj)
                        is AnimeSourceFactory -> obj.createSources()
                        else -> throw Exception("Unknown source type ${obj.javaClass.simpleName}")
                    }
                }
            sources[i.ext.pkg] = list
            Log.i(TAG, "loaded ${i.ext.pkg}: ${list.joinToString { "${it.name} (${it.lang})" }}")
        } catch (t: Throwable) {
            i.failed = t.javaClass.simpleName
            Log.w(TAG, "load failed ${i.ext.pkg}: $t")
        }
        withContext(Dispatchers.Main) { version++ }
    }

    suspend fun ensureLoaded() = loadLock.withLock { installed.toList().forEach { load(it) } }

    // ---- sources ----

    private fun enabledSources(): List<AnimeCatalogueSource> {
        val on = installed.filter { it.enabled }.map { it.ext.pkg }.toSet()
        // One extension often holds a source per language: English and multi-language ones first.
        return sources.filterKeys { it in on }.values.flatten().filterIsInstance<AnimeCatalogueSource>()
            .sortedBy { if (it.lang == "en") 0 else if (it.lang == "all") 1 else 2 }
            .let { list -> list.filter { it.lang == "en" || it.lang == "all" }.ifEmpty { list } }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("\\(.*?\\)|\\[.*?]"), " ").replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun match(name: String, titles: List<String>): Double = titles.maxOfOrNull { t ->
        val a = norm(name); val b = norm(t)
        when {
            a.isEmpty() || b.isEmpty() -> 0.0
            a == b -> 1.0
            a.removeSuffix(" dub").removeSuffix(" sub").removeSuffix(" uncensored") == b -> 0.95
            else -> {
                val wa = a.split(" ").toSet(); val wb = b.split(" ").toSet()
                (wa intersect wb).size.toDouble() / maxOf(wa.size, wb.size)
            }
        }
    } ?: 0.0

    private suspend fun find(src: AnimeCatalogueSource, titles: List<String>): List<SAnime> {
        val out = ArrayList<SAnime>()
        for (q in titles.distinct().take(2)) {
            val list = runCatching { src.getSearchAnime(1, q, src.getFilterList()).animes }
                .onFailure { Log.w(TAG, "${src.name} search: $it") }.getOrNull().orEmpty()
            out.addAll(list)
            if (list.any { match(it.title, titles) >= 0.95 }) break
        }
        return out.distinctBy { it.url }
            .map { it to match(it.title, titles) }
            .filter { it.second >= 0.7 }
            .sortedByDescending { it.second }
            .take(2)
            .map { it.first }
    }

    private fun pickEpisode(list: List<SEpisode>, ep: Int, movie: Boolean): SEpisode? {
        if (list.isEmpty()) return null
        if (movie) return list.minByOrNull { it.episode_number }
        list.firstOrNull { it.episode_number == ep.toFloat() }?.let { return it }
        val named = Regex("(?i)(?:episode|ep\\.?|e)\\s*0*$ep(?!\\d)")
        list.firstOrNull { named.containsMatchIn(it.name) }?.let { return it }
        // Sites usually list newest first.
        val ordered = if (list.first().episode_number > list.last().episode_number) list.reversed() else list
        return ordered.getOrNull(ep - 1)
    }

    /** True when the extension uses the newer hoster API (extension library 16 and up). */
    private fun hasHosters(source: AnimeHttpSource): Boolean {
        var c: Class<*> = source.javaClass
        while (true) {
            if (c == ParsedAnimeHttpSource::class.java || c == AnimeHttpSource::class.java) return false
            if (c.declaredMethods.any { it.name in listOf("getHosterList", "hosterListRequest", "hosterListParse") }) return true
            c = c.superclass ?: return false
        }
    }

    private suspend fun videos(src: AnimeCatalogueSource, e: SEpisode): List<Pair<String, Video>> {
        val http = src as? AnimeHttpSource
        // Older extensions return videos straight away; newer ones group them by hoster.
        val groups: List<Pair<String, suspend () -> List<Video>>> = if (http != null && hasHosters(http)) {
            http.run { http.getHosterList(e).sortHosters() }.map { h -> h.hosterName to suspend { h.videoList ?: src.getVideoList(h) } }
        } else {
            val list = src.getVideoList(e).let { v -> http?.run { v.sortVideos() } ?: v }
            listOf("" to suspend { list })
        }
        return coroutineScope {
            groups.take(8).map { (name, get) ->
                async {
                    runCatching {
                        get().take(6).mapNotNull { v ->
                            val fixed = if (http != null && (v.videoUrl.isEmpty() || v.videoUrl == "null")) v.copy(videoUrl = http.getVideoUrl(v)) else v
                            val resolved = http?.let { runCatching { it.resolveVideo(fixed) }.getOrNull() } ?: fixed
                            if (resolved.videoUrl.isBlank() || resolved.videoUrl == "null") null else name to resolved
                        }
                    }.onFailure { Log.w(TAG, "${src.name} hoster $name: $it") }.getOrDefault(emptyList())
                }
            }.flatMap { it.await() }
        }
    }

    private fun guessAudio(vararg text: String): Audio? {
        val t = text.joinToString(" ").lowercase()
        return when {
            Regex("(?<![a-z])(dub|dubbed|english audio)(?![a-z])").containsMatchIn(t) -> Audio.DUB
            Regex("(?<![a-z])(sub|subbed|softsub|hardsub)(?![a-z])").containsMatchIn(t) -> Audio.SUB
            else -> null
        }
    }

    /** Sources from every enabled Aniyomi extension, sent as each one answers. */
    fun streams(m: Media, ep: Int): Flow<Pair<Addon, List<Stream>>> = channelFlow {
        if (installed.none { it.enabled }) return@channelFlow
        withContext(Dispatchers.IO) { ensureLoaded() }
        val titles = listOfNotNull(m.title, m.romaji).filter { it.isNotBlank() }
        enabledSources().forEach { src ->
            launch(Dispatchers.IO) {
                val addon = Addon("ani:${src.id}", JSONObject().put("name", src.name).put("description", "Aniyomi"))
                val result = withTimeoutOrNull(45_000) {
                    val streams = ArrayList<Stream>()
                    val seen = HashSet<String>()
                    try {
                        for (hit in find(src, titles)) {
                            val eps = runCatching { src.getEpisodeList(hit) }.onFailure { Log.w(TAG, "${src.name} episodes: $it") }.getOrDefault(emptyList())
                            val e = pickEpisode(eps, ep, m.isMovie) ?: continue
                            for ((hoster, v) in videos(src, e)) {
                                if (!seen.add(v.videoUrl)) continue
                                val headers = v.headers?.toMultimap()?.mapValues { it.value.joinToString(", ") } ?: emptyMap()
                                val label = listOf(hoster, v.videoTitle).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                                streams.add(
                                    Stream(
                                        name = "${src.name}\n$label",
                                        title = listOf(label, hit.title).filter { it.isNotBlank() }.joinToString(" · "),
                                        description = null,
                                        url = v.videoUrl,
                                        filename = null,
                                        subtitles = v.subtitleTracks.map { Subtitle(it.url, it.lang) },
                                        audioTracks = v.audioTracks.map { Subtitle(it.url, it.lang) },
                                        headers = headers,
                                        audioHint = guessAudio(hit.title, hoster, v.videoTitle),
                                        hls = v.videoUrl.substringBefore('?').endsWith(".m3u8", true),
                                        dash = v.videoUrl.substringBefore('?').endsWith(".mpd", true),
                                    )
                                )
                            }
                        }
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        Log.w(TAG, "${src.name} failed: $t")
                    }
                    streams
                }
                Log.d(TAG, "${src.name}: ${result?.size ?: "timed out"}")
                if (!result.isNullOrEmpty()) send(addon to result)
            }
        }
    }
}
