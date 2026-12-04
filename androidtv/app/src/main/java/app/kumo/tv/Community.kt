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

/** Kumo's own Community icon: two speech bubbles. */
val CommunityIcon: ImageVector by lazy {
    ImageVector.Builder("Community", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(addPathNodes("M4,3h11a2,2 0 0 1 2,2v7a2,2 0 0 1 -2,2h-6l-4.5,3.8v-3.8h-0.5a2,2 0 0 1 -2,-2v-7a2,2 0 0 1 2,-2z"), fill = SolidColor(Color.Black))
        addPath(addPathNodes("M19,7.5h1a2,2 0 0 1 2,2v6.5a2,2 0 0 1 -2,2h-0.5v3.5l-4.2,-3.5h-4.3a2,2 0 0 1 -2,-2v-0.5h6a4,4 0 0 0 4,-4z"), fill = SolidColor(Color.Black))
    }.build()
}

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

/** Posting, liking and following need a username first. */
private fun needProfile(context: Context, then: () -> Unit) {
    if (Social.me != null) { then(); return }
    askText(context, "Pick a username (3–20 letters, numbers or _)") { name ->
        if (name.isBlank()) return@askText
        Social.scopeLaunch {
            runCatching { Social.saveProfile(name.trim(), null) }
                .onSuccess { toast(context, "You're @${name.trim()}"); then() }
                .onFailure { toast(context, it.message ?: "Couldn't save") }
        }
    }
}

private val socialScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
fun Social.scopeLaunch(block: suspend () -> Unit) { socialScope.launch { block() } }

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Tile(radius = 18.dp, grow = 1.04f, outline = false, background = if (selected) Raise else Surface, focusedBackground = Color.White, onClick = onClick) { f ->
        KText(label, 14, if (f) Color.Black else if (selected) Orange else Color.White, bold = true, lines = 1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp))
    }
}

/** Shown instead of Community when it can't be used yet. */
@Composable
private fun CommunityGate(): Boolean {
    LaunchedEffect(Store.accountEmail) { if (Store.accountEmail != null) runCatching { Social.load() } }
    val msg = when {
        Store.accountEmail == null -> "Log in to your Kumo account (the button at the top right) to see posts, reviews and people."
        Social.available == false -> "Community needs a one-time setup in Kumo's database before anyone can post."
        Social.available == null -> "Loading…"
        else -> return true
    }
    Column(Modifier.fillMaxSize().padding(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KText("Community", 26, bold = true)
        KText(msg, 15, Muted)
    }
    return false
}

@Composable
fun CommunityScreen() {
    if (!CommunityGate()) return
    val context = LocalContext.current
    var feed by remember { mutableStateOf<Social.Feed>(Social.Feed.Latest) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Social.version) { tags = runCatching { Social.trendingTags() }.getOrDefault(emptyList()) }
    FeedList(feed, Modifier.fillMaxSize(), PaddingValues(start = 28.dp, end = 40.dp, top = 24.dp, bottom = 80.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    AvatarImage(Store.avatar, 48.dp)
                    Column(Modifier.weight(1f)) {
                        KText("Community", 26, bold = true)
                        KText(Social.me?.let { "@${it.username}" } ?: "Pick a username to post", 13, Muted)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KButton("New post", focusKey = "comm:new", solid = true) { needProfile(context) { Nav.push(Route.Compose()) } }
                    KButton("My profile") { needProfile(context) { Social.myId?.let { Nav.push(Route.Profile(it)) } } }
                    KButton("Change avatar") { Nav.push(Route.Avatars) }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip("Latest", feed == Social.Feed.Latest) { feed = Social.Feed.Latest } }
                    item { Chip("Following", feed == Social.Feed.Following) { feed = Social.Feed.Following } }
                    item { Chip("Reviews", feed == Social.Feed.Reviews) { feed = Social.Feed.Reviews } }
                    items(tags) { t -> Chip("#$t", feed == Social.Feed.Tag(t)) { feed = if (feed == Social.Feed.Tag(t)) Social.Feed.Latest else Social.Feed.Tag(t) } }
                }
                if (feed == Social.Feed.Following && Social.following.isEmpty()) KText("Follow people from their profile to see their posts here.", 14, Muted)
            }
        }
    }
}

/** A feed with pages loaded as you scroll; [header] goes above the posts. */
@Composable
fun FeedList(feed: Social.Feed, modifier: Modifier, padding: PaddingValues, header: LazyListScope.() -> Unit) {
    val posts = remember(feed) { mutableStateListOf<Social.Post>() }
    var loading by remember(feed) { mutableStateOf(false) }
    var end by remember(feed) { mutableStateOf(false) }
    var error by remember(feed) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState()
    val more: () -> Unit = {
        if (!loading && !end) {
            loading = true
            scope.launch {
                runCatching { Social.feed(feed, posts.lastOrNull()?.at) }
                    .onSuccess { page -> posts.addAll(page.filter { p -> posts.none { it.id == p.id } }); if (page.size < 30) end = true; error = null }
                    .onFailure { error = it.message; end = true }
                loading = false
            }
        }
    }
    LaunchedEffect(feed, Social.version, Social.following.size) { posts.clear(); end = false; loading = false; more() }
    LaunchedEffect(state, feed) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last -> if (last >= state.layoutInfo.totalItemsCount - 4) more() }
    }
    LazyColumn(modifier, state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        header()
        items(posts, key = { it.id }) { PostCard(it) }
        item(key = "foot") {
            KText(when {
                error != null -> error!!
                loading -> "Loading…"
                posts.isEmpty() -> "No posts yet. Be the first."
                else -> ""
            }, 14, Muted, modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
fun PostCard(p: Social.Post, open: Boolean = false) {
    val context = LocalContext.current
    var reveal by remember(p.id) { mutableStateOf(open) }
    val liked = Social.liked[p.id] == true
    val likes = Social.likeCounts[p.id] ?: p.likes
    Column(Modifier.fillMaxWidth().widthIn(max = 900.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF17171C))) {
        Tile(Modifier.fillMaxWidth(), radius = 18.dp, grow = 1f, outline = false, focusedBackground = Color(0xFF26262E), onClick = {
            if (p.spoiler && !reveal) reveal = true else if (!open) Nav.push(Route.Thread(p.parentId ?: p.id))
        }) { _ ->
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AvatarImage(p.user.avatar, 40.dp)
                    Column(Modifier.weight(1f)) {
                        KText("@${p.user.username}", 15, bold = true, lines = 1)
                        KText(listOfNotNull(Social.ago(p.at), if (p.rating != null) "Review" else null, if (p.parentId != null) "Reply" else null).joinToString("  ·  "), 12, Muted, lines = 1)
                    }
                }
                if (p.animeTitle != null) Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(Surface).padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AsyncImage(p.animeCover, null, Modifier.size(34.dp, 48.dp).clip(RoundedCornerShape(5.dp)), contentScale = ContentScale.Crop)
                    Column {
                        KText(p.animeTitle, 14, bold = true, lines = 1)
                        p.rating?.let { KText("★ $it / 10", 13, Orange, bold = true) }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                if (p.spoiler && !reveal) KText("⚠  Spoiler. Press to show.", 15, Orange, bold = true)
                else KText(p.body, 15, Color(0xFFEDEDF2))
                if (p.tags.isNotEmpty()) KText(p.tags.joinToString("  ") { "#$it" }, 13, Orange)
            }
        }
        Row(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "$likes", if (liked) Pink else null) {
                needProfile(context) { Social.scopeLaunch { Social.toggleLike(p) } }
            }
            if (p.parentId == null) Action(CommunityIcon, "${p.replies}") { Nav.push(Route.Thread(p.id)) }
            Action(Icons.Filled.MoreVert, null) { postMenu(context, p) }
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String?, tint: Color? = null, onClick: () -> Unit) {
    Tile(radius = 16.dp, grow = 1.05f, outline = false, background = Color.Transparent, focusedBackground = Color.White, onClick = onClick) { f ->
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (f) Color.Black else tint ?: Muted)
            label?.let { KText(it, 13, if (f) Color.Black else Muted, bold = true) }
        }
    }
}

private fun postMenu(context: Context, p: Social.Post) {
    val mine = p.user.id == Social.myId
    val options = buildList {
        add("View @${p.user.username}" to { Nav.push(Route.Profile(p.user.id)) })
        if (p.animeId != null) add("Open ${p.animeTitle ?: "the anime"}" to { Nav.push(Route.Show(p.animeId)) })
        if (p.animeId != null) add("Reviews of ${p.animeTitle ?: "this anime"}" to { Nav.push(Route.Reviews(p.animeId)) })
        if (mine) add("Delete this post" to { Social.scopeLaunch { Social.delete(p); toast(context, "Deleted") } })
        else add("Report this post" to {
            pick(context, "Why are you reporting it?", listOf("Spam", "Abuse or harassment", "Unmarked spoilers", "Something else")) { i ->
                Social.scopeLaunch { Social.report(p, listOf("spam", "abuse", "spoilers", "other")[i]); toast(context, "Thanks, reported.") }
            }
        })
    }
    pick(context, "@${p.user.username}", options.map { it.first }) { options[it].second() }
}

/** A post and its replies. */
@Composable
fun ThreadScreen(id: Long) {
    val context = LocalContext.current
    var post by remember(id) { mutableStateOf<Social.Post?>(null) }
    val replies = remember(id) { mutableStateListOf<Social.Post>() }
    var error by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, Social.version) {
        runCatching { Social.post(id) to Social.replies(id) }
            .onSuccess { (p, r) -> post = p; replies.clear(); replies.addAll(r); if (p == null) error = "This post was deleted." }
            .onFailure { error = it.message }
    }
    LazyColumn(Modifier.fillMaxSize().background(Color.Black), contentPadding = PaddingValues(horizontal = 40.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { KText("Post", 22, bold = true) }
        post?.let { p ->
            item(key = "main") { PostCard(p, open = true) }
            item(key = "reply") {
                KButton("Reply", focusKey = "thread:reply", solid = true) { needProfile(context) { Nav.push(Route.Compose(parent = p.id)) } }
            }
            item { KText(if (replies.isEmpty()) "No replies yet." else "${replies.size} repl${if (replies.size == 1) "y" else "ies"}", 14, Muted) }
            items(replies, key = { it.id }) { Box(Modifier.padding(start = 36.dp)) { PostCard(it, open = true) } }
        } ?: item { KText(error ?: "Loading…", 15, Muted) }
    }
}

/** Someone's profile: avatar, bio, follow, and their posts. */
@Composable
fun ProfileScreen(id: String) {
    val context = LocalContext.current
    var profile by remember(id) { mutableStateOf<Social.Profile?>(null) }
    var counts by remember(id) { mutableStateOf(0 to 0) }
    LaunchedEffect(id, Social.version, Social.following.size) {
        profile = if (id == Social.myId) Social.me ?: Social.profileOf(id) else Social.profileOf(id)
        counts = Social.counts(id)
    }
    val mine = id == Social.myId
    FeedList(Social.Feed.User(id), Modifier.fillMaxSize().background(Color.Black), PaddingValues(horizontal = 40.dp, vertical = 28.dp)) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                AvatarImage(if (mine) Store.avatar ?: profile?.avatar else profile?.avatar, 96.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    KText("@${profile?.username ?: "…"}", 24, bold = true)
                    profile?.bio?.let { KText(it, 14, Color(0xFFD5D5DB)) }
                    KText("${counts.first} followers  ·  ${counts.second} following", 13, Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (mine) {
                            KButton("Edit bio", focusKey = "profile:main", solid = true) {
                                askLong(context, "Bio", profile?.bio ?: "", 160) { bio ->
                                    Social.scopeLaunch { runCatching { Social.saveProfile(profile?.username ?: return@scopeLaunch, bio.ifBlank { null }) }.onFailure { toast(context, it.message ?: "") } }
                                }
                            }
                            KButton("Change avatar") { Nav.push(Route.Avatars) }
                            KButton("Change username") {
                                askText(context, "New username", profile?.username ?: "") { name ->
                                    if (name.isBlank()) return@askText
                                    Social.scopeLaunch { runCatching { Social.saveProfile(name.trim(), profile?.bio) }.onFailure { toast(context, it.message ?: "") } }
                                }
                            }
                        } else {
                            val on = id in Social.following
                            KButton(if (on) "Following ✓" else "Follow", focusKey = "profile:main", solid = !on) { needProfile(context) { Social.scopeLaunch { Social.toggleFollow(id) } } }
                        }
                    }
                }
            }
        }
    }
}

/** Kumo reviews and posts about one anime. */
@Composable
fun ReviewsScreen(animeId: Int) {
    if (!CommunityGate()) return
    val context = LocalContext.current
    val m = AniList.cached(animeId)
    var score by remember(animeId) { mutableStateOf<Pair<Double, Int>?>(null) }
    LaunchedEffect(animeId, Social.version) { score = Social.reviewScore(animeId) }
    FeedList(Social.Feed.Anime(animeId), Modifier.fillMaxSize().background(Color.Black), PaddingValues(horizontal = 40.dp, vertical = 28.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                KText(m?.title ?: "Reviews", 24, bold = true, lines = 1)
                KText(score?.let { (avg, n) -> "★ ${String.format(java.util.Locale.US, "%.1f", avg)} / 10 from $n Kumo review${if (n == 1) "" else "s"}" } ?: "No Kumo reviews yet", 14, Orange, bold = true)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KButton("Write a review", focusKey = "reviews:write", solid = true) { needProfile(context) { Nav.push(Route.Compose(animeId = animeId, review = true)) } }
                    KButton("Post about it") { needProfile(context) { Nav.push(Route.Compose(animeId = animeId)) } }
                }
            }
        }
    }
}

/** Writing a post, review or reply. */
@Composable
fun ComposeScreen(r: Route.Compose) {
    val context = LocalContext.current
    var body by remember { mutableStateOf("") }
    var anime by remember { mutableStateOf<Media?>(r.animeId?.let { AniList.cached(it) }) }
    var rating by remember { mutableStateOf<Int?>(null) }
    var spoiler by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(r.animeId) { if (r.animeId != null && anime == null) anime = runCatching { AniList.media(r.animeId) }.getOrNull() }
    val write = { askLong(context, if (r.parent != null) "Your reply" else if (r.review) "Your review" else "What's on your mind? Use #tags", body, 500) { body = it } }
    val rate = { pick(context, "Your rating", (10 downTo 1).map { "★ $it / 10" }) { rating = 10 - it } }
    LaunchedEffect(Unit) { if (r.review) rate() else write() }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 40.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        KText(when { r.parent != null -> "Reply"; r.review -> "Review"; else -> "New post" }, 24, bold = true)
        Column(
            Modifier.fillMaxWidth().widthIn(max = 900.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF17171C)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AvatarImage(Store.avatar, 36.dp)
                KText("@${Social.me?.username ?: ""}", 15, bold = true)
            }
            anime?.let { a -> KText("${a.title}${rating?.let { "  ·  ★ $it / 10" } ?: ""}", 14, Orange, bold = true) }
            KText(body.ifBlank { "Nothing written yet." }, 16, if (body.isBlank()) Muted else Color.White)
            KText("${body.length} / 500", 12, Muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KButton("Write", focusKey = "compose:write", requester = null) { write() }
            if (r.parent == null) KButton(anime?.let { "Anime: ${it.title.take(18)}" } ?: "Add anime") {
                askText(context, "Search for the anime") { q ->
                    if (q.isBlank()) return@askText
                    scope.launch {
                        val found = runCatching { AniList.list("SEARCH_MATCH", search = q) }.getOrDefault(emptyList()).take(15)
                        if (found.isEmpty()) toast(context, "Nothing found for “$q”")
                        else pick(context, "Which one?", found.map { it.title } + "Remove anime") { i -> anime = found.getOrNull(i); if (anime == null) rating = null }
                    }
                }
            }
            if (r.parent == null && anime != null) KButton(rating?.let { "★ $it / 10" } ?: "Rate it") { rate() }
            KButton(if (spoiler) "Spoiler: on" else "Spoiler: off") { spoiler = !spoiler }
        }
        KButton(if (sending) "Posting…" else "Post", solid = true) {
            if (sending) return@KButton
            if (body.isBlank()) { toast(context, "Write something first"); return@KButton }
            sending = true
            scope.launch {
                runCatching { Social.create(body, if (r.parent == null) anime else null, if (r.parent == null && anime != null) rating else null, spoiler, r.parent) }
                    .onSuccess { Nav.pop() }
                    .onFailure { toast(context, it.message ?: "Couldn't post"); sending = false }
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
