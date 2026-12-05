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

/** Runs [then] once the account has a username, asking for one first if needed. */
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
