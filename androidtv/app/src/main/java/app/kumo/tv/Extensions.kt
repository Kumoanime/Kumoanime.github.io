package app.kumo.tv

import android.content.Context
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.Locale

// Kumo's own look: black page, orange for what's selected, white for focus.
private val Lavender = Orange
private val Ink = Color.Black
private val Panel = Surface
private val RowBg = Surface
private val RowFocus = Raise
private val LangBg = Raise
private val LangInk = Muted
private val VerBg = Color(0x33FF8A1F)
private val VerInk = Orange
private val AdultBg = Color(0x33FF4F8B)
private val AdultInk = Pink
private val DeleteBg = Raise
private val SettingsBg = Raise

enum class ExtKind(val label: String, val color: Color) {
    CLOUDSTREAM("CloudStream", Color(0xFF3D8BFF)),
    ANIYOMI("Aniyomi", Color(0xFF8C6CFF)),
}

/** One extension of either kind, as the Extensions page shows it. */
class ExtEntry(
    val kind: ExtKind,
    val id: String,
    val name: String,
    val lang: String,
    val version: String,
    val code: Long,
    val adult: Boolean,
    val anime: Boolean,
    val down: Boolean,
    val icon: String?,
    val source: Any,
)

class ExtInstalled(val entry: ExtEntry, val enabled: Boolean, val failed: String?, val source: Any)

class RepoEntry(val kind: ExtKind, val url: String, val name: String, val description: String, val source: Any)

/** CloudStream and Aniyomi behind one face, for the page and for episode sources. */
object Exts {
    val version get() = CloudStream.version + Aniyomi.version

    private fun entry(e: CloudStream.Ext) = ExtEntry(
        ExtKind.CLOUDSTREAM, "cs:" + e.internalName, e.name, e.language, e.version.toString(), e.version.toLong(),
        adult = e.types.any { it == "NSFW" }, anime = e.types.any { it == "Anime" || it == "AnimeMovie" || it == "OVA" },
        down = e.status == 0, icon = e.iconUrl, source = e,
    )

    private fun entry(e: Aniyomi.Ext) = ExtEntry(
        ExtKind.ANIYOMI, "ani:" + e.pkg, e.name, e.lang, e.version, e.code,
        adult = e.nsfw, anime = true, down = false, icon = e.iconUrl, source = e,
    )

    fun installed(): List<ExtInstalled> =
        CloudStream.installed.map { ExtInstalled(entry(it.ext), it.enabled, it.failed, it) } +
            Aniyomi.installed.map { ExtInstalled(entry(it.ext), it.enabled, it.failed, it) }

    fun repos(): List<RepoEntry> =
        CloudStream.repos.map { RepoEntry(ExtKind.CLOUDSTREAM, it.url, it.name, it.description, it) } +
            Aniyomi.repos.map { RepoEntry(ExtKind.ANIYOMI, it.url, it.name, "", it) }

    suspend fun available(): List<ExtEntry> = kotlinx.coroutines.coroutineScope {
        val cs = async { runCatching { CloudStream.allPlugins() }.getOrDefault(emptyList()).map { entry(it) } }
        val ani = async { runCatching { Aniyomi.allPlugins() }.getOrDefault(emptyList()).map { entry(it) } }
        cs.await() + ani.await()
    }

    /** Works out which kind of repo a pasted link is. */
    private suspend fun addRepoOnly(raw: String): RepoEntry {
        if (!CloudStream.looksLikeRepo(raw)) {
            runCatching { Aniyomi.addRepo(raw) }.getOrNull()?.let { return RepoEntry(ExtKind.ANIYOMI, it.url, it.name, "", it) }
        }
        val r = runCatching { CloudStream.addRepo(raw) }.getOrElse { throw Exception("That link isn't a CloudStream or Aniyomi repo") }
        return RepoEntry(ExtKind.CLOUDSTREAM, r.url, r.name, r.description, r)
    }

    /** Adds a repo and remembers it for the account, so other devices get it too. */
    suspend fun addRepo(raw: String): RepoEntry = addRepoOnly(raw).also { RepoSync.mark(it.url, true) }

    fun removeRepo(r: RepoEntry) {
        RepoSync.mark(r.url, false)
        when (val x = r.source) {
            is CloudStream.Repo -> CloudStream.removeRepo(x)
            is Aniyomi.Repo -> Aniyomi.removeRepo(x)
        }
    }

    /** Installs and remembers it for the account, so other devices install it too. */
    suspend fun install(e: ExtEntry) { installOnly(e); ExtSync.mark(e.id, true) }

    suspend fun installOnly(e: ExtEntry) = when (val x = e.source) {
        is CloudStream.Ext -> CloudStream.install(x)
        is Aniyomi.Ext -> Aniyomi.install(x)
        else -> Unit
    }

    fun failedAfterInstall(e: ExtEntry): String? = installed().firstOrNull { it.entry.id == e.id }?.failed

    fun remove(i: ExtInstalled) { ExtSync.mark(i.entry.id, false); removeOnly(i) }

    fun removeOnly(i: ExtInstalled) = when (val x = i.source) {
        is CloudStream.Installed -> CloudStream.remove(x)
        is Aniyomi.Installed -> Aniyomi.remove(x)
        else -> Unit
    }

    fun toggle(i: ExtInstalled) = when (val x = i.source) {
        is CloudStream.Installed -> CloudStream.toggle(x)
        is Aniyomi.Installed -> Aniyomi.toggle(x)
        else -> Unit
    }

    fun anyEnabled() = CloudStream.installed.any { it.enabled } || Aniyomi.installed.any { it.enabled }

    /** Every enabled extension's sources for one episode, sent as each answers. */
    fun streams(m: Media, ep: Int): kotlinx.coroutines.flow.Flow<Pair<Addon, List<Stream>>> =
        kotlinx.coroutines.flow.merge(CloudStream.streams(m, ep), Aniyomi.streams(m, ep))
}

/** Kept outside the screen so the tab, filter and search survive leaving and coming back. */
object ExtUi {
    var tab by mutableIntStateOf(0) // 0 installed, 1 available
    var filter by mutableStateOf<ExtKind?>(null)
    var query by mutableStateOf("")
    var available by mutableStateOf<List<ExtEntry>?>(null)
    var loading by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)

    /** Installs outlive the row that started them: an installed row leaves the Available list. */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    suspend fun loadAvailable(force: Boolean = false) {
        if (loading || (available != null && !force)) return
        loading = true
        try {
            available = Exts.available()
        } finally { loading = false }
    }
}

fun languageName(code: String): String {
    if (code.isBlank()) return ""
    if (code == "all") return "MULTI"
    val name = runCatching { Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH) }.getOrNull()
    return (name?.takeIf { it.isNotBlank() && !it.equals(code, true) } ?: code).uppercase()
}

/** A text prompt with the TV's own keyboard: Compose text fields fight the remote. */
fun askText(context: Context, title: String, initial: String, onDone: (String) -> Unit) {
    val input = EditText(context).apply { setText(initial); setSingleLine(); setSelection(initial.length) }
    android.app.AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setView(input)
        .setPositiveButton("Search") { _, _ -> onDone(input.text.toString().trim()) }
        .setNeutralButton("Clear") { _, _ -> onDone("") }
        .show()
}

@Composable
private fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, focusKey: String? = null, onClick: () -> Unit) {
    Tile(modifier, focusKey = focusKey, radius = 14.dp, grow = 1.02f, outline = false,
        background = if (selected) Raise else Color.Transparent, focusedBackground = Color.White, onClick = onClick) { f ->
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            KText(label, 16, if (f) Ink else if (selected) Orange else Muted, bold = selected || f)
        }
    }
}

@Composable
private fun Chip(label: String, dot: Color?, selected: Boolean, focusKey: String, onClick: () -> Unit) {
    Tile(focusKey = focusKey, radius = 18.dp, grow = 1.05f, outline = false,
        background = if (selected) Raise else Surface, focusedBackground = Color.White, onClick = onClick) { f ->
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (dot != null) Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(dot))
            KText(label, 14, if (f) Ink else if (selected) Orange else Color.White, bold = true)
        }
    }
}

@Composable
private fun Badge(text: String, bg: Color, ink: Color) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 8.dp, vertical = 2.dp)) {
        KText(text, 11, ink, bold = true, lines = 1)
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, bg: Color, focusKey: String? = null, onFocus: (Boolean) -> Unit = {}, onClick: () -> Unit) {
    Tile(Modifier.onFocusChanged { onFocus(it.hasFocus) }, focusKey = focusKey, radius = 14.dp, grow = 1.08f, background = bg, focusedBackground = Color.White, onClick = onClick) { f ->
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(24.dp), tint = if (f) Color.Black else Color.White) }
    }
}

@Composable
private fun ExtRow(e: ExtEntry, installed: ExtInstalled?, available: ExtEntry?, first: Boolean) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val update = installed != null && available != null && available.code > installed.entry.code
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (focused) RowFocus else RowBg).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(64.dp)) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(if (e.icon != null) Color.White else Color(0x33000000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Build, null, Modifier.size(28.dp), tint = if (e.icon != null) Color(0xFF9A96B8) else Color.White)
                if (e.icon != null) AsyncImage(e.icon, null, Modifier.fillMaxSize().padding(6.dp), contentScale = ContentScale.Fit)
            }
            // Which kind of extension this is, like the corner mark in AnyMex.
            Box(Modifier.align(Alignment.BottomEnd).size(18.dp).clip(RoundedCornerShape(9.dp)).background(e.kind.color).border(2.dp, Ink, RoundedCornerShape(9.dp)))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val state = when {
                ExtUi.busy == e.id -> "  ·  installing…"
                installed?.failed != null -> "  ·  didn't load (${installed.failed})"
                installed != null && !installed.enabled -> "  ·  off"
                installed == null && e.down -> "  ·  down"
                else -> ""
            }
            KText(e.name + state, 18, bold = true, lines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                languageName(e.lang).takeIf { it.isNotEmpty() }?.let { Badge(it, LangBg, LangInk) }
                Badge("V${e.version}", VerBg, VerInk)
                if (e.adult) Badge("18+", AdultBg, AdultInk)
                if (update) Badge("UPDATE", Lavender, Ink)
            }
        }
        val key = if (first) "ext:first" else null
        fun installNow(target: ExtEntry, verb: String) {
            if (ExtUi.busy != null) return
            ExtUi.busy = e.id
            ExtUi.scope.launch {
                runCatching { Exts.install(target) }
                    .onSuccess { ExtUi.note = Exts.failedAfterInstall(target)?.let { f -> "${e.name} was ${verb}ed but didn't load ($f)." } ?: "${verb.replaceFirstChar { it.uppercase() }}ed ${e.name}." }
                    .onFailure { ExtUi.note = "Couldn't $verb ${e.name}: ${it.message}" }
                ExtUi.busy = null
            }
        }
        if (installed == null) {
            RoundButton(Icons.Filled.Add, "Install", SettingsBg, key, { focused = it }) { installNow(e, "install") }
        } else {
            if (update) RoundButton(Icons.Filled.Refresh, "Update", Lavender, key, { focused = it }) { installNow(available!!, "updat") }
            RoundButton(Icons.Filled.Delete, "Remove", DeleteBg, if (update) null else key, { focused = it }) {
                pick(context, "Remove ${e.name}?", listOf("Remove", "Cancel")) { if (it == 0) Exts.remove(installed) }
            }
            RoundButton(Icons.Filled.Settings, "Settings", SettingsBg, null, { focused = it }) {
                pick(context, e.name, listOf(if (installed.enabled) "Turn off" else "Turn on")) { Exts.toggle(installed) }
            }
        }
    }
}

@Composable
fun ExtensionsScreen() {
    val context = LocalContext.current
    val v = Exts.version
    val installed = remember(v) { Exts.installed() }
    val repoCount = remember(v) { Exts.repos().size }
    LaunchedEffect(Unit) {
        if (Nav.restore == null) Nav.restore = "ext:tab0"
        // Load what's installed now, so one that can't load says so here rather than at play time.
        ExtUi.scope.launch { runCatching { CloudStream.ensureLoaded(); Aniyomi.ensureLoaded() } }
    }
    LaunchedEffect(ExtUi.tab, v) {
        // The Available list also tells Installed which plugins have updates.
        if (repoCount > 0) runCatching { ExtUi.loadAvailable() }.onFailure { ExtUi.note = "Couldn't read your repos: ${it.message}" }
    }
    val avail = ExtUi.available.orEmpty()
    val q = ExtUi.query.lowercase()
    fun keep(e: ExtEntry) = (ExtUi.filter == null || ExtUi.filter == e.kind) && (q.isEmpty() || e.name.lowercase().contains(q))
    Column(Modifier.fillMaxSize().background(Color.Black).padding(start = 40.dp, end = 40.dp, top = 28.dp)) {
        KText("Extensions", 26, bold = true)
        KText("Manage plugins & sources", 13, Muted)
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(4.dp)) {
            Pill("Installed", ExtUi.tab == 0, Modifier.weight(1f), "ext:tab0") { ExtUi.tab = 0 }
            Pill("Available", ExtUi.tab == 1, Modifier.weight(1f), "ext:tab1") { ExtUi.tab = 1 }
        }
        Spacer(Modifier.height(12.dp))
        Tile(Modifier.fillMaxWidth(), focusKey = "ext:search", radius = 16.dp, grow = 1.01f, background = Panel, focusedBackground = RowFocus,
            onClick = { askText(context, "Search extensions", ExtUi.query) { ExtUi.query = it } }) { _ ->
            Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = Muted)
                KText(ExtUi.query.ifEmpty { "Search extensions…" }, 15, if (ExtUi.query.isEmpty()) Muted else Color.White, lines = 1)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("All", null, ExtUi.filter == null, "ext:kind:all") { ExtUi.filter = null }
            ExtKind.entries.forEach { k -> Chip(k.label, k.color, ExtUi.filter == k, "ext:kind:${k.name}") { ExtUi.filter = k } }
            Spacer(Modifier.weight(1f))
            Tile(focusKey = "ext:repos", radius = 26.dp, grow = 1.06f, background = Panel, focusedBackground = Color.White, onClick = { Nav.push(Route.Repos) }) { f ->
                Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp), tint = if (f) Ink else Color.White)
                    KText(if (repoCount == 0) "Add repo" else "Add repo  ·  $repoCount", 14, if (f) Ink else Color.White, bold = true)
                }
            }
        }
        ExtUi.note?.let { KText(it, 13, Lavender, lines = 2, modifier = Modifier.padding(top = 10.dp)) }
        val rows: List<Triple<ExtEntry, ExtInstalled?, ExtEntry?>> = if (ExtUi.tab == 0) {
            installed.filter { keep(it.entry) }.map { i -> Triple(i.entry, i, avail.firstOrNull { it.id == i.entry.id }) }
        } else {
            avail.filter { a -> keep(a) && installed.none { it.entry.id == a.id } }
                .sortedWith(compareBy<ExtEntry>({ !it.anime }, { it.adult }, { it.down }, { it.name.lowercase() }))
                .map { Triple(it, null, it) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 14.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (repoCount == 0) item {
                // With no repos the page is empty, so the phone code goes right here.
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    PhoneQr(PairMode.ADDONS, 200.dp, "")
                    Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        KText("Add a repo from your phone", 20, bold = true)
                        KText("Scan this code with your phone, then paste your CloudStream or Aniyomi repo links. Your phone needs to be on the same WiFi.", 15, Muted)
                        KText("Later you can add more with “Add repo” above.", 13, Muted)
                    }
                }
            } else if (rows.isEmpty()) item {
                KText(
                    when {
                        ExtUi.tab == 1 && ExtUi.loading -> "Loading extensions…"
                        ExtUi.tab == 1 -> if (q.isEmpty()) "Everything in your repos is installed." else "Nothing matches “${ExtUi.query}”."
                        else -> if (q.isEmpty()) "Nothing installed yet. Open Available to install extensions." else "Nothing matches “${ExtUi.query}”."
                    },
                    15, Muted, modifier = Modifier.padding(top = 10.dp),
                )
            }
            items(rows, key = { "${ExtUi.tab}:${it.first.id}" }) { (e, i, a) ->
                ExtRow(e, i, a, first = e.id == rows.first().first.id)
            }
        }
    }
}

/** Repo links: add from the phone, remove with the remote. */
@Composable
fun ReposScreen() {
    val context = LocalContext.current
    val v = Exts.version
    val repos = remember(v) { Exts.repos() }
    LaunchedEffect(Unit) { if (Nav.restore == null) Nav.restore = "repos:qr" }
    Row(Modifier.fillMaxSize().background(Color.Black)) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                KText("Repos", 26, bold = true)
                KText("Extensions come from the repos you add. Only add repos you trust: an extension runs inside Kumo.", 13, Muted, modifier = Modifier.padding(bottom = 8.dp))
            }
            if (repos.isEmpty()) item { KText("No repos yet.", 15, Muted) }
            items(repos, key = { it.url }) { r ->
                Tile(Modifier.fillMaxWidth(), radius = 16.dp, grow = 1.01f, background = RowBg, focusedBackground = RowFocus, onClick = {
                    pick(context, r.name, listOf("Remove this repo", "Cancel")) {
                        if (it == 0) { Nav.restore = "repos:qr"; Exts.removeRepo(r); ExtUi.available = null }
                    }
                }) { _ ->
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(r.kind.color))
                        Column(Modifier.weight(1f)) {
                            KText(r.name + "  ·  " + r.kind.label, 17, bold = true, lines = 1)
                            KText(r.description.ifEmpty { r.url }, 13, Muted, lines = 2)
                        }
                    }
                }
            }
        }
        Column(Modifier.width(290.dp).padding(top = 40.dp, end = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (Device.touch) {
                KText("Add a repo", 16, bold = true)
                KButton("Paste a repo link", focusKey = "repos:paste", solid = true) {
                    askText(context, "CloudStream or Aniyomi repo link") { url ->
                        if (url.isBlank()) return@askText
                        ExtUi.scope.launch {
                            runCatching { Exts.addRepo(url).also { ExtUi.available = null } }
                                .onSuccess { android.widget.Toast.makeText(context, "Added the ${it.kind.label} repo ${it.name}", android.widget.Toast.LENGTH_LONG).show() }
                                .onFailure { android.widget.Toast.makeText(context, it.message ?: "Couldn't add that repo", android.widget.Toast.LENGTH_LONG).show() }
                        }
                    }
                }
                KText("Or from your phone", 14, Muted, modifier = Modifier.padding(top = 14.dp))
            } else KText("Add from your phone", 16, bold = true)
            Tile(focusKey = "repos:qr", grow = 1f, outline = false, onClick = {}) { _ ->
                PhoneQr(PairMode.ADDONS, 220.dp, "Scan, then paste your CloudStream or Aniyomi repo links. Your phone needs to be on the same WiFi.")
            }
        }
    }
}

/**
 * Repos travel with the Kumo account. Each device keeps a log of when every repo
 * link was added or removed; syncing merges the logs, newest change winning, and
 * applies the result here.
 */
object RepoSync {
    private lateinit var sp: android.content.SharedPreferences

    fun init(context: Context) { sp = context.getSharedPreferences("kumo_reposync", Context.MODE_PRIVATE) }

    fun log(): org.json.JSONObject = runCatching { org.json.JSONObject(sp.getString("log", "{}")!!) }.getOrDefault(org.json.JSONObject())

    fun mark(url: String, on: Boolean) {
        val l = log().put(url, org.json.JSONObject().put("on", on).put("t", System.currentTimeMillis()))
        sp.edit().putString("log", l.toString()).apply()
    }

    suspend fun merge(remote: org.json.JSONObject?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        val l = log()
        // Repos added before syncing existed: kept, but any removal elsewhere wins.
        Exts.repos().forEach { if (!l.has(it.url)) l.put(it.url, org.json.JSONObject().put("on", true).put("t", 1L)) }
        remote?.keys()?.forEach { u ->
            val r = remote.optJSONObject(u) ?: return@forEach
            if (r.optLong("t") > (l.optJSONObject(u)?.optLong("t") ?: 0L)) l.put(u, r)
        }
        sp.edit().putString("log", l.toString()).apply()
        var changed = false
        l.keys().forEach { u ->
            val on = l.getJSONObject(u).optBoolean("on")
            val here = Exts.repos().firstOrNull { it.url == u }
            if (on && here == null) runCatching { Exts.addRepo(u) }.onSuccess { changed = true }
            else if (!on && here != null) { Exts.removeRepo(here); changed = true }
        }
        if (changed) ExtUi.available = null
    }
}

/**
 * Which extensions the account has installed (cs:name or ani:package), newest
 * change winning, so installing or removing one on any device or on the
 * website does the same on the others.
 */
object ExtSync {
    private lateinit var sp: android.content.SharedPreferences
    /** Installs already tried this session, so one that fails here isn't retried every sync. */
    private val tried = HashSet<String>()

    fun init(context: Context) { sp = context.getSharedPreferences("kumo_extsync", Context.MODE_PRIVATE) }

    fun log(): org.json.JSONObject = runCatching { org.json.JSONObject(sp.getString("log", "{}")!!) }.getOrDefault(org.json.JSONObject())

    fun mark(id: String, on: Boolean) {
        val l = log().put(id, org.json.JSONObject().put("on", on).put("t", System.currentTimeMillis()))
        sp.edit().putString("log", l.toString()).apply()
    }

    suspend fun merge(remote: org.json.JSONObject?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        val l = log()
        // Installed before syncing existed: kept, but a removal elsewhere wins.
        Exts.installed().forEach { if (!l.has(it.entry.id)) l.put(it.entry.id, org.json.JSONObject().put("on", true).put("t", 1L)) }
        remote?.keys()?.forEach { id ->
            val r = remote.optJSONObject(id) ?: return@forEach
            if (r.optLong("t") > (l.optJSONObject(id)?.optLong("t") ?: 0L)) l.put(id, r)
        }
        sp.edit().putString("log", l.toString()).apply()
        var changed = false
        val here = Exts.installed().associateBy { it.entry.id }
        val want = ArrayList<String>()
        l.keys().forEach { id ->
            val on = l.getJSONObject(id).optBoolean("on")
            if (!on && here[id] != null) { Exts.removeOnly(here[id]!!); changed = true }
            if (on && here[id] == null && id !in tried) want.add(id)
        }
        if (want.isNotEmpty()) {
            val available = runCatching { Exts.available() }.getOrDefault(emptyList())
            want.forEach { id ->
                val e = available.firstOrNull { it.id == id } ?: return@forEach
                tried.add(id)
                runCatching { Exts.installOnly(e) }.onSuccess { changed = true }.onFailure { android.util.Log.w("KumoExtSync", "install $id: ${it.message}") }
            }
        }
        if (changed) ExtUi.available = null
    }
}
