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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import java.util.Locale

// The Extensions page's own look: deep blue to violet, lavender for what's selected.
private val PageTop = Color(0xFF0E0C24)
private val PageBottom = Color(0xFF2A2170)
private val Lavender = Color(0xFFBDB3F7)
private val Ink = Color(0xFF1B1840)
private val Panel = Color(0x26FFFFFF)
private val RowBg = Color(0x1AFFFFFF)
private val RowFocus = Color(0x33FFFFFF)
private val LangBg = Color(0xFFE2E0EE)
private val LangInk = Color(0xFF55536A)
private val VerBg = Color(0xFFF6C9D3)
private val VerInk = Color(0xFFB2405C)
private val AdultBg = Color(0xFFFFC9A6)
private val AdultInk = Color(0xFFC0501C)
private val DeleteBg = Color(0xFFE9A39C)
private val SettingsBg = Color(0xFFBCB8DB)

/** Kept outside the screen so the tab, filter and search survive leaving and coming back. */
object ExtUi {
    var tab by mutableIntStateOf(0) // 0 installed, 1 available
    var filter by mutableStateOf("All")
    var query by mutableStateOf("")
    var available by mutableStateOf<List<CloudStream.Ext>?>(null)
    var loading by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)

    suspend fun loadAvailable(force: Boolean = false) {
        if (loading || (available != null && !force)) return
        loading = true
        try {
            available = CloudStream.allPlugins()
        } finally { loading = false }
    }
}

/** Extension kinds shown as filter chips. Aniyomi joins this list when it's supported. */
private val Kinds = listOf("All", "CloudStream")

fun languageName(code: String): String {
    if (code.isBlank()) return ""
    val name = runCatching { Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH) }.getOrNull()
    return (name?.takeIf { it.isNotBlank() && !it.equals(code, true) } ?: code).uppercase()
}

private fun isAnime(e: CloudStream.Ext) = e.types.any { it == "Anime" || it == "AnimeMovie" || it == "OVA" }
private fun isAdult(e: CloudStream.Ext) = e.types.any { it == "NSFW" }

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
        background = if (selected) Lavender else Color.Transparent, focusedBackground = Color.White, onClick = onClick) { f ->
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            KText(label, 16, if (f || selected) Ink else Color.White, bold = selected || f)
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, focusKey: String, onClick: () -> Unit) {
    Tile(focusKey = focusKey, radius = 18.dp, grow = 1.05f, outline = false,
        background = if (selected) Lavender else Color(0x33000000), focusedBackground = Color.White, onClick = onClick) { f ->
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (label == "CloudStream") Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF3D8BFF)))
            KText(label, 14, if (f || selected) Ink else Color.White, bold = true)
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
    Tile(Modifier.onFocusChanged { onFocus(it.hasFocus) }, focusKey = focusKey, radius = 14.dp, grow = 1.08f, background = bg, focusedBackground = Color.White, onClick = onClick) { _ ->
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(24.dp), tint = Color(0xFF6B4A52)) }
    }
}

@Composable
private fun ExtRow(e: CloudStream.Ext, installed: CloudStream.Installed?, available: CloudStream.Ext?, first: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val update = installed != null && available != null && available.version > installed.ext.version
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (focused) RowFocus else RowBg).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(64.dp)) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)).background(if (e.iconUrl != null) Color.White else Color(0x33000000)), contentAlignment = Alignment.Center) {
                if (e.iconUrl != null) AsyncImage(e.iconUrl, null, Modifier.fillMaxSize().padding(6.dp), contentScale = ContentScale.Fit)
                else Icon(Icons.Filled.Build, null, Modifier.size(28.dp), tint = Color.White)
            }
            // Which kind of extension this is, like the corner mark in AnyMex.
            Box(Modifier.align(Alignment.BottomEnd).size(18.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF3D8BFF)).border(2.dp, Ink, RoundedCornerShape(9.dp)))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val state = when {
                ExtUi.busy == e.internalName -> "  ·  installing…"
                installed?.failed != null -> "  ·  didn't load"
                installed != null && !installed.enabled -> "  ·  off"
                else -> ""
            }
            KText(e.name + state, 18, bold = true, lines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                languageName(e.language).takeIf { it.isNotEmpty() }?.let { Badge(it, LangBg, LangInk) }
                Badge("V${e.version}", VerBg, VerInk)
                if (isAdult(e)) Badge("18+", AdultBg, AdultInk)
                if (update) Badge("UPDATE", Lavender, Ink)
            }
        }
        val key = if (first) "ext:first" else null
        if (installed == null) {
            RoundButton(Icons.Filled.Add, "Install", SettingsBg, key, { focused = it }) {
                if (ExtUi.busy != null) return@RoundButton
                ExtUi.busy = e.internalName
                scope.launch {
                    runCatching { CloudStream.install(e) }
                        .onSuccess { ExtUi.note = CloudStream.installed.firstOrNull { it.ext.internalName == e.internalName }?.failed?.let { f -> "${e.name} was installed but didn't load ($f)." } ?: "Installed ${e.name}." }
                        .onFailure { ExtUi.note = "Couldn't install ${e.name}: ${it.message}" }
                    ExtUi.busy = null
                }
            }
        } else {
            if (update) RoundButton(Icons.Filled.Refresh, "Update", Lavender, key, { focused = it }) {
                if (ExtUi.busy != null) return@RoundButton
                ExtUi.busy = e.internalName
                scope.launch {
                    runCatching { CloudStream.install(available!!) }.onFailure { ExtUi.note = "Couldn't update ${e.name}: ${it.message}" }
                    ExtUi.busy = null
                }
            }
            RoundButton(Icons.Filled.Delete, "Remove", DeleteBg, if (update) null else key, { focused = it }) {
                pick(context, "Remove ${e.name}?", listOf("Remove", "Cancel")) { if (it == 0) CloudStream.remove(installed) }
            }
            RoundButton(Icons.Filled.Settings, "Settings", SettingsBg, null, { focused = it }) {
                pick(context, e.name, listOf(if (installed.enabled) "Turn off" else "Turn on")) { CloudStream.toggle(installed) }
            }
        }
    }
}

@Composable
fun ExtensionsScreen() {
    val context = LocalContext.current
    val v = CloudStream.version
    val installed = remember(v) { CloudStream.installed.toList() }
    LaunchedEffect(Unit) { if (Nav.restore == null) Nav.restore = if (installed.isEmpty()) "ext:tab0" else "ext:first" }
    LaunchedEffect(ExtUi.tab, v) {
        // The Available list also tells Installed which plugins have updates.
        if (CloudStream.repos.isNotEmpty()) runCatching { ExtUi.loadAvailable() }.onFailure { ExtUi.note = "Couldn't read your repos: ${it.message}" }
    }
    val avail = ExtUi.available.orEmpty()
    val q = ExtUi.query.lowercase()
    fun keep(e: CloudStream.Ext) = (ExtUi.filter == "All" || ExtUi.filter == "CloudStream") && (q.isEmpty() || e.name.lowercase().contains(q))
    Column(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(PageTop, PageBottom))).padding(start = 40.dp, end = 40.dp, top = 28.dp)) {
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
            Kinds.forEach { k -> Chip(k, ExtUi.filter == k, "ext:kind:$k") { ExtUi.filter = k } }
            Spacer(Modifier.weight(1f))
            Tile(focusKey = "ext:repos", radius = 26.dp, grow = 1.06f, background = Panel, focusedBackground = Color.White, onClick = { Nav.push(Route.Repos) }) { f ->
                Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp), tint = if (f) Ink else Color.White)
                    KText(if (CloudStream.repos.size == 1) "1 repo" else "${CloudStream.repos.size} repos", 14, if (f) Ink else Color.White, bold = true)
                }
            }
        }
        ExtUi.note?.let { KText(it, 13, Lavender, lines = 2, modifier = Modifier.padding(top = 10.dp)) }
        val rows: List<Triple<CloudStream.Ext, CloudStream.Installed?, CloudStream.Ext?>> = if (ExtUi.tab == 0) {
            installed.filter { keep(it.ext) }.map { i -> Triple(i.ext, i, avail.firstOrNull { it.internalName == i.ext.internalName }) }
        } else {
            avail.filter { a -> keep(a) && installed.none { it.ext.internalName == a.internalName } }
                .sortedWith(compareBy<CloudStream.Ext>({ !isAnime(it) }, { isAdult(it) }, { it.status == 0 }, { it.name.lowercase() }))
                .map { Triple(it, null, it) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 14.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (rows.isEmpty()) item {
                KText(
                    when {
                        CloudStream.repos.isEmpty() -> "No repos yet. Choose “0 repos” on the right, then scan the code with your phone to add a CloudStream repo link."
                        ExtUi.tab == 1 && ExtUi.loading -> "Loading extensions…"
                        ExtUi.tab == 1 -> if (q.isEmpty()) "Everything in your repos is installed." else "Nothing matches “${ExtUi.query}”."
                        else -> if (q.isEmpty()) "Nothing installed yet. Open Available to install extensions." else "Nothing matches “${ExtUi.query}”."
                    },
                    15, Muted, modifier = Modifier.padding(top = 10.dp),
                )
            }
            items(rows, key = { "${ExtUi.tab}:${it.first.internalName}" }) { (e, i, a) ->
                ExtRow(e, i, a, first = e.internalName == rows.first().first.internalName)
            }
        }
    }
}

/** Repo links: add from the phone, remove with the remote. */
@Composable
fun ReposScreen() {
    val context = LocalContext.current
    val v = CloudStream.version
    val repos = remember(v) { CloudStream.repos.toList() }
    LaunchedEffect(Unit) { if (Nav.restore == null) Nav.restore = "repos:qr" }
    Row(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(PageTop, PageBottom)))) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                KText("Repos", 26, bold = true)
                KText("Extensions come from the repos you add. Only add repos you trust: an extension runs inside Kumo.", 13, Muted, modifier = Modifier.padding(bottom = 8.dp))
            }
            if (repos.isEmpty()) item { KText("No repos yet.", 15, Muted) }
            items(repos, key = { it.url }) { r ->
                Tile(Modifier.fillMaxWidth(), radius = 16.dp, grow = 1.01f, background = RowBg, focusedBackground = RowFocus, onClick = {
                    pick(context, r.name, listOf("Remove this repo", "Cancel")) {
                        if (it == 0) { Nav.restore = "repos:qr"; CloudStream.removeRepo(r); ExtUi.available = null }
                    }
                }) { _ ->
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF3D8BFF)))
                        Column(Modifier.weight(1f)) {
                            KText(r.name + "  ·  CloudStream", 17, bold = true, lines = 1)
                            KText(r.description.ifEmpty { r.url }, 13, Muted, lines = 2)
                        }
                    }
                }
            }
        }
        Column(Modifier.width(290.dp).padding(top = 40.dp, end = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KText("Add from your phone", 16, bold = true)
            Tile(focusKey = "repos:qr", grow = 1f, outline = false, onClick = {}) { _ ->
                PhoneQr(PairMode.ADDONS, 220.dp, "Scan, then paste your CloudStream repo links. Your phone needs to be on the same WiFi as this TV.")
            }
        }
    }
}
