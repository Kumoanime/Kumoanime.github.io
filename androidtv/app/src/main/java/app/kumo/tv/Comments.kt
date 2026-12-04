package app.kumo.tv

import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
fun AvatarImage(url: String?, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(Raise), contentAlignment = Alignment.Center) {
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.Person, null, Modifier.size(size * 0.6f), tint = Color.White)
    }
}

/** A longer text box than askText, for posts. */
fun askLong(context: Context, title: String, initial: String, max: Int, onDone: (String) -> Unit) {
    val field = EditText(context).apply {
        setText(initial)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minLines = 3; maxLines = 8
        filters = arrayOf(InputFilter.LengthFilter(max))
        setTextColor(android.graphics.Color.WHITE)
        setSelection(initial.length)
    }
    val box = FrameLayout(context).apply { setPadding(48, 16, 48, 0); addView(field) }
    android.app.AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title).setView(box)
        .setPositiveButton("OK") { _, _ -> onDone(field.text.toString()) }
        .setNegativeButton("Cancel", null)
        .show()
    field.requestFocus()
}

private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

/** Commenting needs a username first. */
fun needUsername(context: Context, then: () -> Unit) {
    if (Profiles.me != null) { then(); return }
    askUsername(context, then)
}

/** Asks for a new username and saves it. */
fun askUsername(context: Context, then: () -> Unit = {}) {
    askText(context, "Choose a username (3–20 letters, numbers or _)", Profiles.me?.username ?: "") { name ->
        if (name.isBlank()) return@askText
        profileScope.launch {
            runCatching { Profiles.saveUsername(name) }
                .onSuccess { toast(context, "You're @${Profiles.me?.username}"); then() }
                .onFailure { toast(context, it.message ?: "Couldn't save") }
        }
    }
}

private val profileScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

/** Everyone's comments on one anime, newest first. Anyone can read; logged-in users with a username post. */
@Composable
fun CommentsScreen(animeId: Int) {
    val context = LocalContext.current
    val m = AniList.cached(animeId)
    val list = remember(animeId) { mutableStateListOf<Profiles.Comment>() }
    var loading by remember(animeId) { mutableStateOf(false) }
    var end by remember(animeId) { mutableStateOf(false) }
    var error by remember(animeId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState()
    val more: () -> Unit = {
        if (!loading && !end) {
            loading = true
            scope.launch {
                runCatching { Profiles.comments(animeId, list.lastOrNull()?.at) }
                    .onSuccess { page -> list.addAll(page.filter { c -> list.none { it.id == c.id } }); if (page.size < 40) end = true; error = null }
                    .onFailure { error = it.message; end = true }
                loading = false
            }
        }
    }
    LaunchedEffect(animeId, Profiles.version) { list.clear(); end = false; loading = false; more() }
    LaunchedEffect(Store.accountEmail) { if (Store.accountEmail != null) runCatching { Profiles.load() } }
    LaunchedEffect(state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { if (it >= state.layoutInfo.totalItemsCount - 4) more() }
    }
    val write: () -> Unit = {
        when {
            Store.accountEmail == null -> toast(context, "Log in first: the account button at the top right of Home.")
            else -> needUsername(context) {
                askLong(context, "Your comment on ${m?.title ?: "this anime"}", "", 500) { body ->
                    if (body.isBlank()) return@askLong
                    pick(context, "Does it spoil anything?", listOf("No spoilers", "Yes, hide it as a spoiler")) { i ->
                        profileScope.launch {
                            runCatching { Profiles.addComment(animeId, body, i == 1) }.onFailure { toast(context, it.message ?: "Couldn't post") }
                        }
                    }
                }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().background(Color.Black), state = state, contentPadding = PaddingValues(horizontal = 40.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                m?.cover?.let { AsyncImage(it, null, Modifier.size(60.dp, 86.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop) }
                Column(Modifier.weight(1f)) {
                    KText("Comments", 26, bold = true)
                    KText(m?.title ?: "", 14, Muted, lines = 1)
                }
                KButton("Add a comment", focusKey = "comments:add", solid = true) { write() }
            }
        }
        items(list, key = { it.id }) { CommentRow(it) }
        item(key = "foot") {
            KText(when {
                error != null -> error!!
                loading -> "Loading…"
                list.isEmpty() -> "No comments yet. Be the first."
                else -> ""
            }, 14, Muted, modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun CommentRow(c: Profiles.Comment) {
    val context = LocalContext.current
    var reveal by remember(c.id) { mutableStateOf(false) }
    Tile(Modifier.fillMaxWidth().widthIn(max = 1000.dp), radius = 16.dp, grow = 1f, outline = false, background = Color(0xFF17171C), focusedBackground = Color(0xFF2A2A33), onClick = {
        if (c.spoiler && !reveal) reveal = true else commentMenu(context, c)
    }) { _ ->
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AvatarImage(c.user.avatar, 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    KText("@${c.user.username}", 14, bold = true, lines = 1)
                    KText(Profiles.ago(c.at), 12, Muted, lines = 1)
                }
                if (c.spoiler && !reveal) KText("⚠  Spoiler. Press to show.", 15, Orange, bold = true)
                else KText(c.body, 15, Color(0xFFEDEDF2))
            }
        }
    }
}

private fun commentMenu(context: Context, c: Profiles.Comment) {
    if (c.user.id == Profiles.myId) {
        pick(context, "Your comment", listOf("Delete it", "Cancel")) { if (it == 0) profileScope.launch { Profiles.deleteComment(c); toast(context, "Deleted") } }
    } else if (Store.accountEmail != null) {
        pick(context, "@${c.user.username}", listOf("Report this comment", "Cancel")) { i ->
            if (i == 0) pick(context, "Why?", listOf("Spam", "Abuse or harassment", "Unmarked spoilers", "Something else")) { r ->
                profileScope.launch { Profiles.report(c, listOf("spam", "abuse", "spoilers", "other")[r]); toast(context, "Thanks, reported.") }
            }
        }
    }
}

/** Pick an anime character as your avatar. */
@Composable
fun AvatarsScreen() {
    val context = LocalContext.current
    val list = remember { mutableStateListOf<Avatars.Character>() }
    var page by remember { mutableStateOf(0) }
    var more by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val next: () -> Unit = {
        if (!loading && more) {
            loading = true
            scope.launch {
                runCatching { Avatars.page(page + 1, search) }
                    .onSuccess { (l, m) -> list.addAll(l.filter { c -> list.none { it.image == c.image } }); more = m; page += 1 }
                    .onFailure { more = false; toast(context, it.message ?: "") }
                loading = false
            }
        }
    }
    LaunchedEffect(search) { list.clear(); page = 0; more = true; loading = false; next() }
    LaunchedEffect(grid) { snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { if (it >= list.size - 12) next() } }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(start = 40.dp, end = 40.dp, top = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AvatarImage(Store.avatar, 56.dp)
            Column(Modifier.weight(1f)) {
                KText("Choose your avatar", 24, bold = true)
                KText(search?.let { "Characters matching “$it”" } ?: "The most popular anime characters", 13, Muted)
            }
            KButton("Search characters", focusKey = "avatars:search") { askText(context, "Character name", search ?: "") { search = it.ifBlank { null } } }
            if (Store.avatar != null) KButton("Remove") { Store.chooseAvatar(null); toast(context, "Avatar removed") }
        }
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(GridCells.Adaptive(118.dp), state = grid, contentPadding = PaddingValues(bottom = 60.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(list, key = { _, c -> c.image }) { _, c ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Tile(Modifier.size(104.dp), radius = 52.dp, grow = 1.08f, background = Surface, onClick = {
                        Store.chooseAvatar(c.image); toast(context, "Avatar set to ${c.name}"); Nav.pop()
                    }) { _ ->
                        AsyncImage(c.image, c.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (c.image == Store.avatar) Box(Modifier.fillMaxSize().background(Color(0x66FF8A1F)))
                    }
                    KText(c.name, 12, bold = true, lines = 1, modifier = Modifier.padding(top = 6.dp))
                    c.show?.let { KText(it, 10, Muted, lines = 1) }
                }
            }
        }
    }
}
