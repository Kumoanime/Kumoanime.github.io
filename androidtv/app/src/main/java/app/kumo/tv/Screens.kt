package app.kumo.tv

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.Dp
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.ui.draw.clip
import android.view.KeyEvent as NativeKey
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key as pressedKey
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun routeId(route: String) = route.substringAfterLast('/').toIntOrNull()

class HomeRow(val key: String, val title: String, val items: List<Media>, val load: suspend (Int) -> List<Media>)

/** The full list behind a Home row. Kept here so coming back from a show keeps the place. */
class MoreList(val row: HomeRow) {
    val items = mutableStateListOf<Media>().apply { addAll(row.items) }
    val grid = LazyGridState()
    private var page = 1
    private var loading = false
    private var done = false

    suspend fun next() {
        if (loading || done) return
        loading = true
        runCatching { row.load(page + 1) }.onSuccess { found ->
            page += 1
            val known = items.mapTo(HashSet()) { it.id }
            items.addAll(AniList.onePerShow(found.filter { known.add(it.id) }, items.toList()))
            if (found.size < 30) done = true
        }
        loading = false
    }
}

object HomeData {
    val rows = mutableStateListOf<HomeRow>()
    var error by mutableStateOf(false)
    val list = LazyListState()
    val rails = HashMap<String, LazyListState>()
    var tab by mutableIntStateOf(0)
    var focusedRow by mutableIntStateOf(0)
    val contentFocus = FocusRequester()
    val accountFocus = FocusRequester()
    val dockFocus = List(4) { FocusRequester() }
    val rowKeys = HashMap<Int, List<String>>()
    val rowStates = HashMap<Int, LazyListState>()
    var moving = false
    var aired by mutableStateOf<List<AniList.Aired>>(emptyList())
    var heroTarget by mutableStateOf<Hero?>(null)
    var heroId by mutableIntStateOf(0)
    val more = HashMap<String, MoreList>()

    private suspend fun row(key: String, title: String, load: suspend (Int) -> List<Media>) {
        val items = AniList.onePerShow(load(1))
        if (rows.none { it.key == key }) rows.add(HomeRow(key, title, items, load))
    }

    private var loading = false

    suspend fun load() {
        // Rows now take a moment (seasons are folded together), so a second call mustn't add them again.
        if (rows.isNotEmpty() || loading) return
        loading = true
        try {
            error = false
            val (season, year) = AniList.currentSeason()
            val pretty = season.lowercase().replaceFirstChar { it.uppercase() }
            runCatching {
                row("trending", "Trending now") { AniList.list("TRENDING_DESC", status = "RELEASING", page = it) }
                row("season", "$pretty $year") { AniList.list("POPULARITY_DESC", season = season, year = year, page = it) }
                row("top", "All-time favourites") { AniList.list("SCORE_DESC", status = "FINISHED", page = it) }
            }.onFailure { if (rows.isEmpty()) error = true }
        } finally { loading = false }
    }
}

private val Tabs = listOf(
    "Home" to Icons.Filled.Home, "Search" to Icons.Filled.Search,
    "Watching" to Icons.Filled.Favorite, "Settings" to Icons.Filled.Settings,
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TabsScreen() {
    var open by remember { mutableStateOf(false) }
    val content = HomeData.contentFocus
    val dock = HomeData.dockFocus
    val scope = rememberCoroutineScope()
    val v = Store.version
    val watchIds = remember(v) { Store.watchingItems().mapNotNull { routeId(it.optString("route")) } }
    LaunchedEffect(watchIds) {
        while (true) {
            runCatching { HomeData.aired = AniList.recentlyAired(watchIds) }
            delay(30 * 60_000L)
        }
    }
    // The newest unwatched episode of each show in Watching.
    val fresh = remember(v, HomeData.aired, watchIds) {
        HomeData.aired.filter { it.media.id in watchIds && Store.percent(it.media.route, it.episode) <= 0.92f }.distinctBy { it.media.id }
            .filter { !Store.newsCleared(it.media.id, it.episode) }
    }
    val bell = remember { FocusRequester() }
    val firstNews = remember { FocusRequester() }
    var news by remember { mutableStateOf(false) }
    // Focus moves first, or closing the panel would leave it with nowhere to go.
    val closeNews = { runCatching { bell.requestFocus() }; news = false }
    val context = LocalContext.current
    val firstAccount = remember { FocusRequester() }
    var account by remember { mutableStateOf(false) }
    val closeAccount = { runCatching { HomeData.accountFocus.requestFocus() }; account = false }
    Box(Modifier.fillMaxSize()) {
        // The dock floats over the page, so only Left and Up leave the page,
        // always for the current tab or the account button. Right and Down stop
        // at the edge, so a short row can't send focus to the account button.
        Box(
            Modifier.fillMaxSize().focusRequester(content).focusProperties {
                exit = { d ->
                    when (d) {
                        FocusDirection.Left -> dock[HomeData.tab]
                        FocusDirection.Up -> HomeData.accountFocus
                        FocusDirection.Right, FocusDirection.Down -> FocusRequester.Cancel
                        // Anything else is the app moving focus itself, which must get through.
                        else -> FocusRequester.Default
                    }
                }
            }.focusRestorer().focusGroup(),
        ) {
            when (HomeData.tab) {
                0 -> HomeScreen()
                1 -> SearchScreen()
                2 -> WatchingScreen()
                else -> SettingsScreen()
            }
        }
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 14.dp).width(if (open) 164.dp else 48.dp)
                .graphicsLayer { alpha = if (open) 1f else 0f }
                .onFocusChanged { open = it.hasFocus }
                .onPreviewKeyEvent { e ->
                    if (e.nativeKeyEvent.keyCode != NativeKey.KEYCODE_DPAD_RIGHT) return@onPreviewKeyEvent false
                    if (e.type == KeyEventType.KeyDown) runCatching { content.requestFocus() }
                    true
                }
                .background(Color(0xF216161C), RoundedCornerShape(30.dp)).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Tabs.forEachIndexed { i, (name, icon) ->
                val selected = HomeData.tab == i
                Tile(Modifier.fillMaxWidth(), focusKey = "tab:$i", requester = dock[i], radius = 22.dp, grow = 1f, outline = false, focusedBackground = Color.White, onFocused = {
                    // OK never moves into the dock, so if the pressed item vanished
                    // focus stays on this page instead of switching tab.
                    if (Nav.lastKey == NativeKey.KEYCODE_DPAD_CENTER || Nav.lastKey == NativeKey.KEYCODE_ENTER) scope.launch { runCatching { content.requestFocus() } }
                    else HomeData.tab = i
                }, onClick = { runCatching { content.requestFocus() } }) { f ->
                    val tint = if (f) Color.Black else if (selected) Orange else Muted
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, name, Modifier.size(20.dp), tint = tint)
                        KText(name, 14, tint, bold = f, lines = 1)
                    }
                }
            }
        }
        Tile(
            Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 24.dp).size(42.dp)
                .focusProperties { down = content; left = bell },
            focusKey = "account", requester = HomeData.accountFocus, radius = 21.dp, grow = 1.08f, outline = false,
            background = Color(0x99202026), focusedBackground = Color.White, onClick = { account = true },
        ) { f ->
            Icon(Icons.Filled.Person, "Account", Modifier.align(Alignment.Center).size(22.dp), tint = if (f) Color.Black else Color.White)
        }
        Box(Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 76.dp).size(42.dp)) {
            Tile(
                Modifier.fillMaxSize().focusProperties { down = content; right = HomeData.accountFocus; left = dock[HomeData.tab] },
                focusKey = "bell", requester = bell, radius = 21.dp, grow = 1.08f, outline = false,
                background = Color(0x99202026), focusedBackground = Color.White, onClick = { news = true },
            ) { f ->
                Icon(Icons.Filled.Notifications, "New episodes", Modifier.align(Alignment.Center).size(22.dp), tint = if (f) Color.Black else Color.White)
            }
            val unread = fresh.count { !Store.newsPressed(it.media.id, it.episode) }
            if (unread > 0) Box(
                Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-3).dp).size(18.dp).clip(RoundedCornerShape(9.dp)).background(Orange),
                contentAlignment = Alignment.Center,
            ) { KText(unread.toString(), 10, Color.Black, bold = true) }
        }
        if (account) TopPanel(firstAccount, 300.dp) {
            val email = Store.accountEmail
            KText("Account", 14, Muted, bold = true, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (email != null) {
                    KText(email, 15, bold = true, lines = 1)
                    KText("Watching and progress are saved to your account. ${Store.syncState}", 12, Muted)
                } else {
                    // Holds focus only: the panel needs something focused while the QR shows.
                    Tile(requester = firstAccount, grow = 1f, outline = false, onClick = {}) {
                        PhoneQr(PairMode.LOGIN, 190.dp, "Scan to log in from your phone. It needs to be on the same WiFi as this TV.")
                    }
                }
            }
            if (email != null) Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KButton("Sync now", focusKey = "acct:first", requester = firstAccount) { scope.launch { Store.sync() } }
                KButton("Log out") { closeAccount(); Store.logout() }
            }
            // A phone login removes the QR that had focus, so hand it to Sync now.
            LaunchedEffect(email != null) { withFrameNanos { }; runCatching { firstAccount.requestFocus() } }
        }
        if (news) TopPanel(firstNews, 330.dp) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    KText("New episodes", 14, Muted, bold = true, modifier = Modifier.weight(1f))
                    if (fresh.isNotEmpty()) KButton("Clear", focusKey = "news:clear") {
                        val all = fresh.map { it.media.id to it.episode }
                        closeNews()
                        Store.clearNews(all)
                    }
                }
                if (fresh.isEmpty()) Tile(Modifier.fillMaxWidth(), focusKey = "news:none", requester = firstNews, radius = 12.dp, grow = 1f, background = Surface, onClick = { closeNews() }) {
                    KText("You're all caught up", 13, modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
                }
                LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(2.dp)) {
                    itemsIndexed(fresh, key = { _, a -> a.media.id }) { i, a ->
                        Tile(
                            Modifier.fillMaxWidth(), focusKey = "news:${a.media.id}", requester = if (i == 0) firstNews else null, radius = 12.dp, grow = 1f, background = Surface,
                            onClick = {
                                Store.pressNews(a.media.id, a.episode)
                                closeNews()
                                Nav.lastFocus = "bell"
                                Nav.push(Route.Show(a.media.id, a.episode))
                            },
                        ) {
                            // Dimmed once pressed, so it reads as already opened.
                            Row(Modifier.alpha(if (Store.newsPressed(a.media.id, a.episode)) 0.4f else 1f).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                AsyncImage(a.media.cover, null, Modifier.size(40.dp, 56.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                                Column {
                                    KText(a.media.title, 13, bold = true, lines = 1)
                                    KText("Episode ${a.episode}", 12, Orange, lines = 1)
                                }
                            }
                        }
                    }
                }
        }
    }
    // The dock is hidden, so Back brings it up. Back again goes Home, then exits.
    BackHandler(!open || HomeData.tab != 0) {
        if (!open) runCatching { dock[HomeData.tab].requestFocus() }
        else { HomeData.tab = 0; runCatching { dock[0].requestFocus() } }
    }
    BackHandler(open && HomeData.tab == 0) { (context as? MainActivity)?.shutDown() }
    BackHandler(news) { closeNews() }
    BackHandler(account) { closeAccount() }
}

/** The small panel under the bell and account buttons. Arrow keys stay inside it. */
/** Arrow keys can't leave this group, but the app can still move focus out of it. */
@OptIn(ExperimentalComposeUiApi::class)
private fun arrowsStayInside() = Modifier.focusProperties {
    exit = { d ->
        if (d == FocusDirection.Left || d == FocusDirection.Right || d == FocusDirection.Up || d == FocusDirection.Down) FocusRequester.Cancel
        else FocusRequester.Default
    }
}.focusGroup()

@Composable
private fun BoxScope.TopPanel(first: FocusRequester, width: Dp, content: @Composable ColumnScope.() -> Unit) {
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    Column(
        Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 24.dp).width(width)
            .then(arrowsStayInside())
            .background(Color(0xF716161C), RoundedCornerShape(18.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/** Lazy grids swallow Left on their first column, so it points at the dock here. */
private fun leftEdge(state: LazyGridState, index: Int) = Modifier.focusProperties {
    if (state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.column == 0) left = HomeData.dockFocus[HomeData.tab]
}

@Composable
private fun Rail(row: Int, key: String, title: String, items: List<PosterItem>, more: Boolean = false) {
    val state = HomeData.rails.getOrPut(key) { LazyListState() }
    HomeData.rowKeys[row] = items.map { it.key } + if (more) listOf("$key:more") else emptyList()
    HomeData.rowStates[row] = state
    Column(Modifier.padding(bottom = 14.dp).onFocusChanged { if (it.hasFocus) HomeData.focusedRow = row }) {
        KText(title, 15, bold = true, modifier = Modifier.padding(start = 28.dp, bottom = 6.dp))
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.key }) { Poster(it) }
            if (more) item(key = "more") {
                Tile(Modifier.size(PosterW, PosterH), focusKey = "$key:more", background = Surface, focusedBackground = Color.White, onClick = { Nav.push(Route.More(key)) }) { f ->
                    KText("More", 16, if (f) Color.Black else Color.White, bold = true, modifier = Modifier.align(Alignment.Center))
                }
            }
        }
    }
}

private suspend fun glideTo(row: Int) {
    val list = HomeData.list
    val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == row }
    if (visible != null) list.animateScrollBy(visible.offset.toFloat(), tween(240, easing = FastOutSlowInEasing))
    else list.animateScrollToItem(row)
}

/** The hero being shown, a moment after focus settles. */
@Composable
private fun rememberShownHero(): Hero? {
    val hero = HomeData.heroTarget ?: HomeData.rows.firstOrNull()?.items?.firstOrNull()?.hero()
    var shown by remember { mutableStateOf(hero) }
    // A short wait so holding an arrow key doesn't load every banner on the way.
    LaunchedEffect(hero) { delay(220); shown = hero }
    return shown
}

// These two read the hero on their own, so changing poster only redraws them.
@Composable
private fun HomeBackdrop() {
    val context = LocalContext.current
    val hero = HomeData.heroTarget ?: HomeData.rows.firstOrNull()?.items?.firstOrNull()?.hero()
    val id = HomeData.heroId.takeIf { it != 0 } ?: HomeData.rows.firstOrNull()?.items?.firstOrNull()?.id ?: 0
    var image by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, hero?.image) {
        delay(220)
        image = AniList.art(context, id) ?: hero?.image
    }
    Crossfade(image, animationSpec = tween(320), label = "backdrop") { Backdrop(it, 0.75f) }
}

@Composable
private fun HeroText() {
    val shown = rememberShownHero()
    Column(Modifier.fillMaxWidth(0.62f).height(214.dp).padding(start = 28.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Image(painterResource(R.drawable.logo), "Kumo", Modifier.height(28.dp))
        Crossfade(shown, animationSpec = tween(200), label = "hero") { hero ->
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                hero?.let {
                    KText(it.title, 28, bold = true, lines = 2)
                    KText(it.meta, 13, Color(0xFFE2E2E8), lines = 1)
                    KText(it.text ?: "", 13, Muted, lines = 3)
                }
            }
        }
    }
}

@Composable
fun HomeScreen() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { HomeData.load() }
    val v = Store.version
    val cont = remember(v) { Store.continueRows() }
    if (HomeData.rows.isEmpty()) { Centered(if (HomeData.error) "Couldn't reach AniList. Check the connection." else "Loading…"); return }
    val firstListRow = if (cont.isNotEmpty()) 1 else 0
    val rowCount = HomeData.rows.size + firstListRow
    // Every row glides under the preview, however focus arrived, so none is left cropped.
    // Read in a flow, not here, so moving rows doesn't redraw the whole page.
    LaunchedEffect(Unit) { snapshotFlow { HomeData.focusedRow }.collectLatest { glideTo(it) } }
    val scope = rememberCoroutineScope()
    // Row-to-row movement is handled here: left to itself, focus can leave the
    // list for the side menu when the next row isn't laid out yet.
    val rowKeys = Modifier.onPreviewKeyEvent { e ->
        val code = e.nativeKeyEvent.keyCode
        if (code != NativeKey.KEYCODE_DPAD_DOWN && code != NativeKey.KEYCODE_DPAD_UP) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown) {
            val target = HomeData.focusedRow + if (code == NativeKey.KEYCODE_DPAD_DOWN) 1 else -1
            if (target < 0) runCatching { HomeData.accountFocus.requestFocus() }
            else if (target < rowCount && !HomeData.moving) {
                HomeData.moving = true
                // Land on the poster directly above or below, not a remembered one.
                val from = HomeData.focusedRow
                val column = (HomeData.rowKeys[from]?.indexOf(Nav.lastFocus) ?: 0).coerceAtLeast(0) - (HomeData.rowStates[from]?.firstVisibleItemIndex ?: 0)
                scope.launch {
                    // The row above isn't built until the list starts moving towards it.
                    val moving = launch { glideTo(target) }
                    withTimeoutOrNull(500) { snapshotFlow { HomeData.list.layoutInfo.visibleItemsInfo.any { it.index == target } }.first { it } }
                    withFrameNanos { }
                    val keys = HomeData.rowKeys[target].orEmpty()
                    val first = HomeData.rowStates[target]?.firstVisibleItemIndex ?: 0
                    if (keys.isNotEmpty()) Nav.restore = keys[(first + column).coerceIn(0, keys.lastIndex)]
                    HomeData.moving = false
                    moving.join()
                }
            }
        }
        true
    }
    Box(Modifier.fillMaxSize()) {
    HomeBackdrop()
    Column(Modifier.fillMaxSize()) {
    HeroText()
    LaunchedEffect(cont.size) { AniList.loadRatings(cont.mapNotNull { routeId(it.route) }) }
    LazyColumn(rowKeys.weight(1f), state = HomeData.list, contentPadding = PaddingValues(bottom = 220.dp)) {
        if (cont.isNotEmpty()) item(key = "continue") {
            Rail(0, "continue", "Continue watching", cont.mapNotNull { c ->
                val id = routeId(c.route) ?: return@mapNotNull null
                PosterItem(if (c === cont.first()) "home:first" else "continue:${c.route}", id, c.title, c.poster, c.label, pct = c.pct, ep = c.ep ?: 1, hero = Hero(c.title, c.poster, c.label, null), onRemove = { Store.hideFromContinue(c.route); Nav.restore = "home:first" })
            })
        }
        itemsIndexed(HomeData.rows, key = { _, r -> r.key }) { i, r ->
            Rail(i + firstListRow, r.key, r.title, r.items.mapIndexed { n, m -> m.poster(if (firstListRow == 0 && i == 0 && n == 0) "home:first" else "${r.key}:${m.id}") }, more = true)
        }
    }
    }
    }
}

private class Filter(val key: String, val name: String, val options: List<Pair<String, String>>)

private val Filters = run {
    val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    listOf(
        Filter("genre", "Genre", listOf("Action", "Adventure", "Comedy", "Drama", "Fantasy", "Horror", "Mahou Shoujo", "Mecha", "Music", "Mystery", "Psychological", "Romance", "Sci-Fi", "Slice of Life", "Sports", "Supernatural", "Thriller").map { it to it }),
        // AniList tags: far more specific than its 19 genres, and they combine with a genre.
        Filter("tag", "Theme", listOf("Samurai" to "Samurai", "Swordplay" to "Sword fighting", "Martial Arts" to "Martial arts / hand-to-hand", "Food" to "Cooking & food", "Anti-Hero" to "Anti-hero", "Assassins" to "Assassins", "Band" to "Bands", "Basketball" to "Basketball", "Battle Royale" to "Battle royale", "Body Swapping" to "Body swap", "Boxing" to "Boxing", "Card Battle" to "Card battles", "Crime" to "Crime", "Cyberpunk" to "Cyberpunk", "Death Game" to "Death games", "Delinquents" to "Delinquents & gangs", "Demons" to "Demons", "Detective" to "Detectives", "Dragons" to "Dragons", "E-Sports" to "E-sports", "Football" to "Football", "Found Family" to "Found family", "Ghost" to "Ghosts", "Kaiju" to "Giant monsters", "Gods" to "Gods", "Gore" to "Gore", "Guns" to "Gunfights", "Historical" to "Historical", "Idol" to "Idols", "Isekai" to "Isekai", "Josei" to "Josei", "Love Triangle" to "Love triangle", "Mafia" to "Mafia", "Magic" to "Magic", "Military" to "Military & war", "Mythology" to "Mythology", "Ninja" to "Ninja", "Parody" to "Parody", "Pirates" to "Pirates", "Post-Apocalyptic" to "Post-apocalyptic", "Reincarnation" to "Reincarnation", "Iyashikei" to "Relaxing (iyashikei)", "Revenge" to "Revenge", "Robots" to "Robots", "Royal Affairs" to "Royalty", "School" to "School", "Seinen" to "Seinen", "Shoujo" to "Shoujo", "Shounen" to "Shounen", "Space" to "Space", "Super Power" to "Super powers", "Survival" to "Survival", "Time Loop" to "Time loop", "Time Manipulation" to "Time travel", "Tragedy" to "Tragedy", "Vampire" to "Vampires", "Video Games" to "Video games", "Villainess" to "Villainess", "Witch" to "Witches", "Work" to "Work life", "Yakuza" to "Yakuza", "Youkai" to "Youkai & spirits", "Zombie" to "Zombies")),
        Filter("season", "Season", listOf("WINTER" to "Winter", "SPRING" to "Spring", "SUMMER" to "Summer", "FALL" to "Fall")),
        Filter("year", "Year", (now + 1 downTo 1970).map { "$it" to "$it" }),
        Filter("format", "Type", listOf("TV" to "TV", "MOVIE" to "Movie", "OVA" to "OVA", "ONA" to "ONA", "SPECIAL" to "Special", "TV_SHORT" to "TV short")),
        Filter("status", "Status", listOf("RELEASING" to "Airing", "FINISHED" to "Finished", "NOT_YET_RELEASED" to "Not yet aired", "HIATUS" to "On hiatus")),
        Filter("country", "Country", listOf("JP" to "Japan", "CN" to "China", "KR" to "South Korea", "TW" to "Taiwan")),
        Filter("rating", "Rating", listOf("90" to "★ 9+", "80" to "★ 8+", "70" to "★ 7+", "60" to "★ 6+", "50" to "★ 5+")),
        Filter("source", "Source", listOf("MANGA" to "Manga", "LIGHT_NOVEL" to "Light novel", "WEB_NOVEL" to "Web novel", "NOVEL" to "Novel", "ORIGINAL" to "Original", "VIDEO_GAME" to "Video game", "VISUAL_NOVEL" to "Visual novel")),
        Filter("episodes", "Episodes", listOf("1-12" to "1–12", "13-26" to "13–26", "27-60" to "27–60", "61-" to "61+")),
        Filter("sort", "Sort: popular", listOf("TRENDING_DESC" to "Sort: trending", "SCORE_DESC" to "Sort: top rated", "START_DATE_DESC" to "Sort: newest", "TITLE_ROMAJI" to "Sort: A–Z")),
        Filter("exclude", "Show everything", listOf("watching" to "Hide my Watching")),
    )
}

object SearchData {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<Media>>(emptyList())
    var busy by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var more = false
    var searches by androidx.compose.runtime.mutableIntStateOf(0)
    /** Kept here so coming back from a show lands where you were. */
    val grid = LazyGridState()
    var shown = 0
    val filters = androidx.compose.runtime.mutableStateMapOf<String, String>()
    private var page = 1
    private var run = 0
    private var fetching = false

    private fun vars(): JSONObject {
        val v = JSONObject().put("page", page)
        val f = filters
        if (query.isNotEmpty()) v.put("search", query)
        f["genre"]?.let { v.put("genre", JSONArray().put(it)) }
        f["tag"]?.let { v.put("tag", JSONArray().put(it)) }
        f["season"]?.let { v.put("season", it) }
        f["year"]?.let { v.put("year", it.toInt()) }
        f["format"]?.let { v.put("format", JSONArray().put(it)) }
        f["status"]?.let { v.put("status", it) }
        f["country"]?.let { v.put("country", it) }
        f["rating"]?.let { v.put("score", it.toInt() - 1) }
        f["source"]?.let { v.put("source", it) }
        f["episodes"]?.let {
            v.put("epsMin", it.substringBefore("-").toInt() - 1)
            it.substringAfter("-").toIntOrNull()?.let { top -> v.put("epsMax", top + 1) }
        }
        if (f["exclude"] == "watching") {
            val ids = Store.watchingItems().mapNotNull { routeId(it.optString("route")) }
            if (ids.isNotEmpty()) v.put("notIn", JSONArray(ids))
        }
        v.put("sort", JSONArray().put(f["sort"] ?: if (query.isNotEmpty()) "SEARCH_MATCH" else "POPULARITY_DESC"))
        return v
    }

    suspend fun fresh() {
        page = 1
        val mine = ++run
        busy = true
        failed = false
        val found = runCatching { AniList.search(vars()) }.getOrNull()
        val shown = found?.first?.let { AniList.onePerShow(it) }.orEmpty()
        if (mine != run) return
        busy = false
        failed = found == null
        results = shown
        more = found?.second ?: false
        searches++
    }

    suspend fun next() {
        if (!more || busy || fetching) return
        fetching = true
        val mine = run
        page++
        val found = runCatching { AniList.search(vars()) }.getOrNull()
        val known = results.mapTo(HashSet()) { it.id }
        val added = found?.let { AniList.onePerShow(it.first.filter { m -> known.add(m.id) }, results) }
        fetching = false
        if (mine != run) return
        if (found == null || added == null) { page--; return }
        results = results + added
        more = found.second
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gridState = SearchData.grid
    LaunchedEffect(Unit) { if (SearchData.results.isEmpty()) SearchData.fresh() }
    // New results keep the old scroll position when a show is in both, so start at the top,
    // but only for a new search: coming back from a show keeps the place.
    LaunchedEffect(SearchData.searches) {
        if (SearchData.shown != SearchData.searches) { SearchData.shown = SearchData.searches; gridState.scrollToItem(0) }
    }
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (last >= SearchData.results.size - 6) SearchData.next()
        }
    }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, top = 22.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KButton(if (SearchData.query.isEmpty()) "Type a title to search" else "Searching: ${SearchData.query}", focusKey = "search:box") {
                askText(context, "Search anime", SearchData.query) { q ->
                    SearchData.query = q
                    scope.launch { SearchData.fresh() }
                }
            }
            val active = SearchData.filters.size
            if (active > 0) KButton(if (active == 1) "Clear 1 filter" else "Clear $active filters") {
                Nav.restore = "search:box"
                SearchData.filters.clear()
                scope.launch { SearchData.fresh() }
            }
        }
        FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Filters.forEach { f ->
                val set = SearchData.filters[f.key]
                KButton(f.options.firstOrNull { it.first == set }?.second ?: f.name, focusKey = "filter:${f.key}", solid = set != null) {
                    pick(context, f.name, listOf(f.name) + f.options.map { it.second }) { i ->
                        if (i == 0) SearchData.filters.remove(f.key) else SearchData.filters[f.key] = f.options[i - 1].first
                        scope.launch { SearchData.fresh() }
                    }
                }
            }
        }
        if (SearchData.busy) KText("Searching…", 14, Muted, modifier = Modifier.padding(top = 14.dp))
        else if (SearchData.failed) KText("Couldn't reach AniList. Check the connection.", 14, Muted, modifier = Modifier.padding(top = 14.dp))
        else if (SearchData.results.isEmpty()) KText("Nothing matches. Try fewer filters.", 14, Muted, modifier = Modifier.padding(top = 14.dp))
        LazyVerticalGrid(GridCells.Adaptive(PosterW + 14.dp), Modifier.padding(top = 10.dp), state = gridState, contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(SearchData.results, key = { _, m -> m.id }) { i, m -> Poster(m.poster("search:${m.id}", titleOnPoster = true), leftEdge(gridState, i)) }
        }
    }
}

@Composable
fun WatchingScreen() {
    val v = Store.version
    val list = remember(v) { Store.watchingItems() }
    val state = rememberLazyGridState()
    LaunchedEffect(list.size) { AniList.loadRatings(list.mapNotNull { routeId(it.optString("route")) }) }
    if (list.isEmpty()) { Centered("Shows you add to Watching appear here."); return }
    LazyVerticalGrid(GridCells.Adaptive(PosterW + 14.dp), state = state, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(key = "calendar", span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                KButton("Airing calendar", Modifier.focusProperties { left = HomeData.dockFocus[HomeData.tab] }, focusKey = "watch:calendar") { Nav.push(Route.Calendar) }
                KButton("Your stats", focusKey = "watch:stats") { Nav.push(Route.Stats) }
            }
        }
        itemsIndexed(list, key = { _, o -> o.optString("route") }) { i, o ->
            val id = routeId(o.optString("route")) ?: return@itemsIndexed
            Poster(PosterItem("watching:$id", id, o.str("title") ?: "", o.str("poster"), ""), leftEdge(state, i + 1))
        }
    }
}

@Composable
fun AddonsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val v = Store.addonVersion
    val list = remember(v) { Store.addons.toList() }
    LaunchedEffect(Unit) { if (Nav.restore == null) Nav.restore = if (list.isEmpty()) "addons:qr" else "addons:first" }
    Row(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { KText("Add-ons", 26, bold = true, modifier = Modifier.padding(bottom = 6.dp)) }
        if (list.isEmpty()) item { KText("Add-ons supply the episodes Kumo can play.", 14, Muted, modifier = Modifier.padding(top = 8.dp)) }
        itemsIndexed(list, key = { _, a -> a.url }) { i, a ->
            Tile(Modifier.fillMaxWidth(), focusKey = if (i == 0) "addons:first" else null, radius = 8.dp, grow = 1.01f, background = Surface, onClick = {
                pick(context, a.name, listOf(if (a.enabled) "Turn off" else "Turn on", "Remove")) { choice ->
                    if (choice == 0) { a.enabled = !a.enabled; Store.saveAddons() }
                    else {
                        // Move focus first, or it falls back to the side menu and changes tab.
                        Nav.restore = "addons:qr"
                        scope.launch { withFrameNanos { }; withFrameNanos { }; Store.addons.remove(a); Store.saveAddons() }
                    }
                }
            }) {
                Column(Modifier.padding(14.dp)) {
                    KText(a.name + if (a.enabled) "" else "  (off)", 16, bold = true, lines = 1)
                    KText(a.description, 13, Muted, lines = 2)
                }
            }
        }
        val cs = CloudStream.version
        val repos = CloudStream.repos.toList()
        val exts = CloudStream.installed.toList()
        if (repos.isNotEmpty() || exts.isNotEmpty()) item(key = "cs:head$cs") {
            KText("CloudStream", 20, bold = true, modifier = Modifier.padding(top = 18.dp))
            KText("Only add repos you trust: a plugin runs inside Kumo.", 13, Muted)
        }
        itemsIndexed(repos, key = { _, r -> "repo:" + r.url }) { i, r ->
            Tile(Modifier.fillMaxWidth(), focusKey = if (list.isEmpty() && i == 0) "addons:first" else null, radius = 8.dp, grow = 1.01f, background = Surface, onClick = { Nav.push(Route.CsRepo(r.url)) }) {
                Column(Modifier.padding(14.dp)) {
                    KText(r.name + "  ·  repo", 16, bold = true, lines = 1)
                    KText(r.description.ifEmpty { "Open to pick plugins" }, 13, Muted, lines = 2)
                }
            }
        }
        itemsIndexed(exts, key = { _, e -> "ext:" + e.ext.internalName }) { _, e ->
            Tile(Modifier.fillMaxWidth(), radius = 8.dp, grow = 1.01f, background = Surface, onClick = {
                pick(context, e.ext.name, listOf(if (e.enabled) "Turn off" else "Turn on", "Remove")) { choice ->
                    if (choice == 0) CloudStream.toggle(e)
                    else { Nav.restore = "addons:qr"; scope.launch { withFrameNanos { }; withFrameNanos { }; CloudStream.remove(e) } }
                }
            }) {
                Column(Modifier.padding(14.dp)) {
                    val state = when { e.failed != null -> "  (didn't load: ${e.failed})"; !e.enabled -> "  (off)"; else -> "" }
                    KText(e.ext.name + state, 16, bold = true, lines = 1)
                    KText(listOf(e.ext.language.uppercase(), e.ext.types.joinToString(", "), e.ext.description).filter { it.isNotBlank() }.joinToString("  ·  "), 13, Muted, lines = 2)
                }
            }
        }
    }
    Column(Modifier.width(290.dp).padding(top = 40.dp, end = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KText("Add from your phone", 16, bold = true)
        // Holds focus only: with no add-ons listed, nothing else on this page can take it.
        Tile(focusKey = "addons:qr", grow = 1f, outline = false, onClick = {}) {
            PhoneQr(PairMode.ADDONS, 220.dp, "Scan, then paste your add-on or CloudStream repo links. Your phone needs to be on the same WiFi as this TV.")
        }
    }
    }
}

private fun isAnimeExt(e: CloudStream.Ext) = e.types.any { it == "Anime" || it == "AnimeMovie" || it == "OVA" }

/** One CloudStream repo: install, update or remove its plugins. Anime plugins are listed first. */
@Composable
fun CsRepoScreen(url: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember(url) { CloudStream.repos.firstOrNull { it.url == url } }
    var list by remember { mutableStateOf<List<CloudStream.Ext>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val v = CloudStream.version
    LaunchedEffect(url) {
        if (Nav.restore == null) Nav.restore = "cs:remove"
        if (repo == null) { Nav.pop(); return@LaunchedEffect }
        runCatching { CloudStream.plugins(repo) }
            .onSuccess { l -> list = l.sortedWith(compareBy<CloudStream.Ext>({ !isAnimeExt(it) }, { it.status == 0 }, { it.name.lowercase() })) }
            .onFailure { note = "Couldn't read this repo: ${it.message}"; list = emptyList() }
    }
    if (repo == null) return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            KText(repo.name, 26, bold = true)
            if (repo.description.isNotBlank()) KText(repo.description, 14, Muted, lines = 2)
        }
        item {
            KButton("Remove this repo", focusKey = "cs:remove") { CloudStream.removeRepo(repo); Nav.pop() }
        }
        note?.let { n -> item { KText(n, 14, Orange) } }
        if (list == null) item { KText("Loading plugins…", 14, Muted) }
        itemsIndexed(list.orEmpty(), key = { _, e -> e.internalName }) { _, e ->
            val inst = remember(v, e.internalName) { CloudStream.installed.firstOrNull { it.ext.internalName == e.internalName } }
            val state = when {
                busy == e.internalName -> "Installing…"
                inst == null -> if (e.status == 0) "Down" else "Install"
                inst.ext.version < e.version -> "Update"
                inst.failed != null -> "Didn't load"
                else -> "Installed"
            }
            Tile(Modifier.fillMaxWidth(), radius = 8.dp, grow = 1.01f, background = Surface, onClick = {
                if (busy != null) return@Tile
                if (inst == null || inst.ext.version < e.version) {
                    busy = e.internalName
                    scope.launch {
                        runCatching { CloudStream.install(e) }
                            .onSuccess { note = CloudStream.installed.firstOrNull { it.ext.internalName == e.internalName }?.failed?.let { f -> "${e.name} was saved but didn't load ($f)." } }
                            .onFailure { note = "Couldn't install ${e.name}: ${it.message}" }
                        busy = null
                    }
                } else pick(context, e.name, listOf(if (inst.enabled) "Turn off" else "Turn on", "Remove")) { choice ->
                    if (choice == 0) CloudStream.toggle(inst) else CloudStream.remove(inst)
                }
            }) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        KText(e.name, 16, bold = true, lines = 1)
                        KText(listOf(e.language.uppercase(), e.types.joinToString(", "), e.description).filter { it.isNotBlank() }.joinToString("  ·  "), 13, Muted, lines = 2)
                    }
                    KText(state, 14, if (state == "Installed") Muted else Orange, bold = true)
                }
            }
        }
    }
}

private fun countdown(ms: Long): String {
    val minutes = (ms / 60_000).coerceAtLeast(0)
    return when {
        minutes >= 1440 -> "${minutes / 1440}d ${minutes % 1440 / 60}h"
        minutes >= 60 -> "${minutes / 60}h ${minutes % 60}m"
        else -> "${minutes}m"
    }
}

/** The next seven days for shows in Watching. */
@Composable
fun CalendarScreen() {
    var list by remember { mutableStateOf<List<AniList.Upcoming>?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        val ids = Store.watchingItems().mapNotNull { routeId(it.optString("route")) }
        list = runCatching { AniList.upcoming(ids) }.getOrDefault(emptyList())
        if (Nav.restore == null) Nav.restore = list?.firstOrNull()?.let { "cal:${it.media.id}:${it.episode}" }
        while (true) { delay(60_000); now = System.currentTimeMillis() }
    }
    val days = remember(list) {
        // java.util rather than java.time: this has to run below Android 8 too.
        val midnight = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        (0..6).map {
            val start = midnight.timeInMillis
            midnight.add(java.util.Calendar.DAY_OF_MONTH, 1) // Not 24 hours: clock changes make some days longer.
            val end = midnight.timeInMillis
            start to list.orEmpty().filter { u -> u.at >= start && u.at < end }
        }
    }
    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 24.dp)) {
        KText("Airing calendar", 26, bold = true)
        val soonest = list?.firstOrNull()
        KText(
            when {
                list == null -> "Loading…"
                soonest == null -> "Nothing in Watching airs in the next seven days."
                else -> "Next: ${soonest.media.title}, episode ${soonest.episode}, in ${countdown(soonest.at - now)}"
            },
            14, Orange, lines = 1, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
        )
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            days.forEachIndexed { i, (day, shows) ->
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    KText(if (i == 0) "Today" else java.text.SimpleDateFormat("EEE d", java.util.Locale.getDefault()).format(java.util.Date(day)), 13, if (i == 0) Orange else Color.White, bold = true, lines = 1)
                    shows.forEach { u ->
                        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(u.at))
                        Tile(Modifier.fillMaxWidth(), focusKey = "cal:${u.media.id}:${u.episode}", radius = 10.dp, grow = 1.03f, background = Surface, onClick = { Nav.push(Route.Show(u.media.id)) }) {
                            Column {
                                AsyncImage(u.media.banner ?: u.media.cover, null, Modifier.fillMaxWidth().height(56.dp), contentScale = ContentScale.Crop)
                                Column(Modifier.padding(7.dp)) {
                                    KText(u.media.title, 11, bold = true, lines = 2)
                                    KText("Ep ${u.episode}  ·  $time", 10, Muted, lines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen() {
    Store.version  // Redraws the toggles when a setting changes.
    val addonCount = Store.addonVersion.let { Store.addons.size }
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 80.dp, top = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        KText("Settings", 26, bold = true)
        KText("Playback", 15, Muted, bold = true, modifier = Modifier.padding(top = 14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Toggle("Auto Next", Store.autoNext, "set:next") { Store.autoNext = !Store.autoNext }
            Toggle("Auto Skip", Store.autoSkip, "set:skip") { Store.autoSkip = !Store.autoSkip }
            Toggle(if (Store.prefer == Audio.DUB) "Audio: Dub" else "Audio: Sub", true, "set:audio") { Store.prefer = if (Store.prefer == Audio.DUB) Audio.SUB else Audio.DUB }
            Toggle("Menu sound", Store.menuSound, "set:sound") { Store.menuSound = !Store.menuSound }
            Toggle("Skip filler", Store.skipFiller, "set:filler") { Store.skipFiller = !Store.skipFiller }
        }
        KText("Subtitles", 15, Muted, bold = true, modifier = Modifier.padding(top = 18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KButton("Size: ${SubSizes[Store.subSize]}", focusKey = "set:subsize") { Store.subSize = (Store.subSize + 1) % SubSizes.size }
            KButton(if (Store.subHigh) "Position: Higher" else "Position: Bottom", focusKey = "set:subpos") { Store.subHigh = !Store.subHigh }
        }
        KText("Add-ons and devices", 15, Muted, bold = true, modifier = Modifier.padding(top = 18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            KButton(if (addonCount == 1) "Add-ons  ·  1 installed" else "Add-ons  ·  $addonCount installed", focusKey = "set:addons") { Nav.push(Route.Addons) }
            if (AniListSync.CLIENT_ID != 0) KButton(Store.aniListName?.let { "AniList  ·  $it" } ?: "Link AniList", focusKey = "set:anilist") { Nav.push(Route.LinkAniList) }
        }
    }
}

@Composable
fun LinkAniListScreen() {
    val name = Store.aniListName
    Row(Modifier.fillMaxSize().padding(40.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            KText("AniList", 26, bold = true)
            KText(
                if (name != null) "Linked to $name. Episodes you finish here update your AniList. Kumo only moves entries forward and never removes anything."
                else "Link your AniList so episodes you finish here update it automatically.",
                14, Color(0xFFD5D5DB),
            )
            if (name != null) KButton("Unlink", focusKey = "anilist:unlink") { Store.clearAniList() }
            else KText("Scan the code with your phone to start.", 13, Muted)
        }
        if (name == null) PhoneQr(PairMode.ANILIST, 220.dp, "Your phone needs to be on the same WiFi as this TV.")
    }
}

@Composable
fun MoreScreen(key: String) {
    val row = HomeData.rows.firstOrNull { it.key == key } ?: run { Centered("Nothing here."); return }
    val data = HomeData.more.getOrPut(key) { MoreList(row) }
    LaunchedEffect(Unit) { if (Nav.restore == null) Nav.restore = data.items.firstOrNull()?.let { "more:${it.id}" } }
    LaunchedEffect(data) {
        snapshotFlow { data.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collectLatest { last ->
            if (last >= data.items.size - 6) data.next()
        }
    }
    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 24.dp)) {
        KText(row.title, 26, bold = true, modifier = Modifier.padding(bottom = 12.dp))
        LazyVerticalGrid(GridCells.Adaptive(PosterW + 14.dp), state = data.grid, contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(data.items, key = { it.id }) { m -> Poster(m.poster("more:${m.id}")) }
        }
    }
}

@Composable
fun RelatedScreen(id: Int) {
    var list by remember { mutableStateOf<List<AniList.Linked>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        runCatching { list = AniList.related(id) }.onFailure { failed = true }
        if (Nav.restore == null) Nav.restore = list?.firstOrNull()?.let { "related:${it.media.id}" }
    }
    val shows = list ?: run { Centered(if (failed) "Couldn't load related shows." else "Loading…"); return }
    if (shows.isEmpty()) { Centered("Nothing related to this show."); return }
    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 24.dp)) {
        KText("Related shows", 26, bold = true)
        KText("In release order", 13, Muted, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
        LazyVerticalGrid(GridCells.Adaptive(PosterW + 14.dp), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(shows, key = { it.media.id }) { l ->
                val label = listOfNotNull(l.relation, l.media.seasonYear?.toString()).joinToString("  ·  ")
                Poster(PosterItem("related:${l.media.id}", l.media.id, l.media.title, l.media.cover, label, rating = l.media.rating))
            }
        }
    }
}

@Composable
fun StatsScreen() {
    val stats = remember { Store.stats() }
    var genres by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    LaunchedEffect(Unit) {
        val found = runCatching { AniList.genres(stats.ids) }.getOrDefault(emptyMap())
        genres = found.values.flatten().groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5).map { it.key to it.value }
    }
    val hours = if (stats.hours < 10) String.format(java.util.Locale.US, "%.1f", stats.hours) else stats.hours.toInt().toString()
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, top = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        KText("Your stats", 26, bold = true)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            listOf(hours to "hours watched", "${stats.episodes}" to "episodes finished", "${stats.shows}" to "shows started", "${stats.month}" to "finished this month").forEach { (n, what) ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Surface).padding(14.dp)) {
                    KText(n, 30, Orange, bold = true, lines = 1)
                    KText(what, 12, Muted, lines = 1)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                KText("Most watched", 15, Muted, bold = true)
                val most = stats.top.firstOrNull()?.second ?: 0.0
                stats.top.forEach { (title, time) ->
                    KText(title, 13, lines = 1)
                    Bar(if (most > 0) (time / most).toFloat() else 0f)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                KText("Favourite genres", 15, Muted, bold = true)
                val most = genres.firstOrNull()?.second ?: 0
                genres.forEach { (name, n) ->
                    KText(name, 13, lines = 1)
                    Bar(if (most > 0) n.toFloat() / most else 0f)
                }
            }
        }
    }
}

/** Dimmed show art behind the whole screen. */
@Composable
private fun Backdrop(m: Media) {
    val context = LocalContext.current
    var image by remember(m.id) { mutableStateOf(m.banner ?: m.cover) }
    LaunchedEffect(m.id) { AniList.art(context, m.id)?.let { image = it } }
    Crossfade(image, animationSpec = tween(320), label = "show art") { Backdrop(it, 0.55f) }
}

@Composable
private fun Backdrop(image: String?, strength: Float) {
    if (image == null) return
    val context = LocalContext.current
    // Painted with alpha directly: a full screen layer is what slows this TV down.
    val request = remember(image) { AniList.artRequest(context, image) }
    AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = strength)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black, 0.7f to Color(0x66000000), 1f to Color.Transparent)))
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.25f to Color.Transparent, 0.85f to Color.Black)))
}

@Composable
fun ShowScreen(id: Int, ep: Int? = null, choose: Boolean = false) {
    val context = LocalContext.current
    var media by remember { mutableStateOf<Media?>(null) }
    var failed by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(id) { runCatching { media = AniList.media(id) }.onFailure { failed = true } }
    val m = media ?: run { Centered(if (failed) "Couldn't load this show." else "Loading…"); return }
    val v = Store.version
    val count = m.episodeCount
    val next = remember(v) { Store.nextEpisode(m.route).coerceIn(1, maxOf(1, count)) }
    val episodes = rememberLazyListState()
    var details by remember { mutableStateOf<Map<Int, EpisodeInfo>>(emptyMap()) }
    LaunchedEffect(m.id) { if (!m.isMovie) details = AniList.episodes(m.id) }
    var filler by remember { mutableStateOf<Set<Int>>(emptySet()) }
    LaunchedEffect(m.id) { if (!m.isMovie) filler = Filler.episodes(m.idMal) }
    var seasons by remember { mutableStateOf<List<AniList.Linked>>(emptyList()) }
    LaunchedEffect(m.id) { seasons = runCatching { AniList.seasons(m.id) }.getOrDefault(emptyList()) }
    LaunchedEffect(m.id) {
        // From the bell or back from the player: return to that episode, however far down it is.
        val back = Nav.restore?.removePrefix("ep:")?.toIntOrNull()
        val target = ep ?: back
        if (target != null && target <= count) {
            if (!m.isMovie) episodes.scrollToItem(target - 1)
            withFrameNanos { }
            Nav.restore = if (m.isMovie) "show:play" else "ep:$target"
            if (choose) {
                withFrameNanos { }; withFrameNanos { }
                choosing = target
                // Only once: coming back from the player shouldn't open it again.
                Nav.replace(Route.Show(id, target))
            }
        } else if (Nav.restore == null) Nav.restore = "show:play"
    }
    Box(Modifier.fillMaxSize()) {
        Backdrop(m)
        Row(Modifier.fillMaxSize().padding(32.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.width(280.dp).fillMaxHeight()) {
                KText(m.title, 30, bold = true, lines = 3)
                KText(listOfNotNull(m.rating?.let { "★ $it" }, m.seasonYear?.toString(), m.format?.replace("_", " "), if (count > 0) "$count eps" else null).joinToString("  ·  "), 13, Muted, modifier = Modifier.padding(top = 6.dp))
                KText(m.synopsis ?: "", 13, Color(0xFFD5D5DB), lines = 9, modifier = Modifier.padding(top = 12.dp))
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (count > 0) KButton(if (m.isMovie) "Play" else "Play episode $next", focusKey = "show:play", solid = true) { LastFailure.message = null; choosing = next }
                    KButton(if (Store.inWatchlist(m.route)) "✓ Watching" else "+ Watching", focusKey = "show:list") { Store.toggleWatch(m.route, m.title, m.cover) }
                    if (!m.isMovie && count > 0) KButton(if (marking) "Done marking" else "Mark watched") { marking = !marking }
                    if (marking) {
                        val allSeen = remember(v, count) { (1..count).all { Store.percent(m.route, it) > 0.92f } }
                        KButton(if (allSeen) "Unmark all" else "Mark all") { Store.markAll(m.route, 1..count, !allSeen, m.title, m.cover) }
                    }
                    m.trailer?.let { trailer -> KButton("▶ Trailer", focusKey = "show:trailer") { openTrailer(context, trailer) } }
                    KButton("Related", focusKey = "show:related") { Nav.push(Route.Related(m.id)) }
                }
                if (seasons.size > 1) {
                    // Every season of the show in one place. Switching replaces this page, so Back still leaves the show.
                    LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 2.dp)) {
                        itemsIndexed(seasons, key = { _, s -> s.media.id }) { i, s ->
                            val here = s.media.id == m.id
                            KButton(seasonLabel(seasons.first().media.title, s.media.title, i), focusKey = "season:${s.media.id}", solid = here) {
                                if (!here) { Nav.restore = "season:${s.media.id}"; Nav.replace(Route.Show(s.media.id)) }
                            }
                        }
                    }
                }
                LastFailure.message?.let { KText(it, 13, Orange, modifier = Modifier.padding(top = 10.dp)) }
                if (marking) KText("Press OK on an episode to mark it watched or unwatched.", 13, Orange, modifier = Modifier.padding(top = 10.dp))
                if (!m.isMovie) {
                    if (count == 0) KText("No episodes have aired yet.", 14, Muted, modifier = Modifier.padding(top = 16.dp))
                    LazyColumn(Modifier.padding(top = 12.dp), state = episodes, contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items((1..count).toList(), key = { it }) { n ->
                            // Read here, or this row only redraws when something else changes it.
                            val pct = remember(Store.version) { Store.percent(m.route, n) }
                            val seen = pct > 0.92f
                            val info = details[n]
                            Tile(Modifier.fillMaxWidth(), focusKey = "ep:$n", radius = 12.dp, grow = 1.01f, background = Surface, onClick = {
                                if (marking) Store.markWatched(m.route, n, !seen, m.title, m.cover)
                                else { LastFailure.message = null; choosing = n }
                            }) {
                                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(128.dp, 72.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF26262C)), contentAlignment = Alignment.Center) {
                                        if (info?.image != null) AsyncImage(info.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                        else KText("$n", 18, Muted, bold = true)
                                        if (pct > 0f && !seen) Bar(pct, Modifier.align(Alignment.BottomStart))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        KText((if (seen) "✓  " else "") + "$n.  ${info?.title ?: "Episode $n"}", 14, if (seen) Orange else Color.White, bold = true, lines = 1)
                                        KText(listOfNotNull(if (n in filler) "Filler" else null, info?.minutes?.let { "$it min" }, info?.aired).joinToString("  ·  "), 11, if (n in filler) Orange else Muted, lines = 1)
                                        info?.overview?.let { KText(it, 12, Color(0xFFD5D5DB), lines = 2, modifier = Modifier.padding(top = 2.dp)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        choosing?.let { n ->
            EpisodeDock(m, n) {
                Nav.restore = if (m.isMovie) "show:play" else "ep:$n"
                choosing = null
            }
        }
    }
}

/** "Season 3 Part 2" or "Swordsmith Village Arc" from the full title, else "Season N". */
private fun seasonLabel(first: String, title: String, i: Int): String {
    if (i == 0) return "Season 1"
    val common = first.commonPrefixWith(title, ignoreCase = true).length
    val rest = title.drop(common).trim(' ', ':', '-', '–', '·', ',').trim()
    if (common < 4 || rest.none { it.isLetter() }) return "Season ${i + 1}"
    return if (rest.length > 30) rest.take(29).trimEnd() + "…" else rest
}

private fun openTrailer(context: android.content.Context, id: String) {
    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$id"))) }
        .onFailure { Toast.makeText(context, "Install YouTube to watch trailers", Toast.LENGTH_LONG).show() }
}

object LastFailure { var message by mutableStateOf<String?>(null) }

/** Sources for one episode, kept out of sight. */
private class EpisodeSources {
    var media by mutableStateOf<Media?>(null)
    val rows = mutableStateListOf<StreamRow>()
    var subtitles = emptyList<Subtitle>()
    var ids: ShowIds? = null
    var done by mutableStateOf(false)
    var failed by mutableStateOf(false)

    /** Sources of this type, the best first and those naming this episode ahead of the rest. */
    fun best(kind: Audio, ep: Int): List<StreamRow> {
        val mine = rows.filter { it.audio == kind }
        val named = Regex("(?:E|[ ._-])0*$ep(?:[ ._)\\[(-]|v\\d|$)", RegexOption.IGNORE_CASE)
        return StreamLogic.autoCandidates(mine, kind).sortedByDescending { named.containsMatchIn("${it.stream.title ?: ""} ${it.stream.filename ?: ""} ${it.stream.description ?: ""}") }
    }

    fun play(ep: Int, list: List<StreamRow>) {
        val m = media ?: return
        val i = ids ?: return
        Nav.push(Route.Player(PlaySession(m, ep, list, subtitles, i)))
    }

    /** Waits for every add-on, or 4 seconds if a cached source of this type is already here. */
    suspend fun ready(kind: Audio) {
        val began = System.currentTimeMillis()
        while (!done && !(rows.any { it.audio == kind } && System.currentTimeMillis() - began > 4000)) delay(200)
    }
}

@Composable
private fun rememberSources(id: Int, ep: Int): EpisodeSources {
    val sources = remember(id, ep) { EpisodeSources() }
    LaunchedEffect(sources) {
        val m = runCatching { AniList.media(id) }.getOrNull()
        if (m == null) { sources.failed = true; sources.done = true; return@LaunchedEffect }
        sources.media = m
        val ids = AniList.showIds(m)
        sources.ids = ids
        launch { sources.subtitles = Addons.subtitles(Store.addons, ids, ep, m.isMovie) }
        val add: (Pair<Addon, List<Stream>>) -> Unit = { (addon, list) ->
            list.forEach { s ->
                val audio = StreamLogic.audio(s)
                android.util.Log.d("KumoPlay", "source ${System.currentTimeMillis() % 100000} $audio ${"${s.name} | ${s.title} | ${s.filename}".replace('\n', ' ').take(160)}")
                sources.rows.add(StreamRow(addon, s, audio, sources.rows.size))
            }
        }
        // Stremio add-ons and CloudStream plugins are asked at the same time.
        kotlinx.coroutines.coroutineScope {
            launch { Addons.streams(Store.addons, ids, ep, m.isMovie).collect(add) }
            launch { runCatching { CloudStream.streams(m, ep).collect(add) } }
        }
        sources.done = true
    }
    return sources
}

/** Pick a type, then a link of that type from the panel that opens beside it (or let Kumo pick the best). */
@Composable
private fun BoxScope.EpisodeDock(m: Media, ep: Int, onClose: () -> Unit) {
    val sources = rememberSources(m.id, ep)
    var chosen by remember { mutableStateOf<Audio?>(null) }
    var open by remember { mutableStateOf<Audio?>(null) }
    val kinds = listOf(Audio.SUB to "Sub", Audio.DUB to "Dub", Audio.OTHER to "Other")
    val preferred = Store.kindFor(m.id) ?: Store.prefer
    val first = remember { FocusRequester() }
    val kindFocus = remember { kinds.associate { it.first to FocusRequester() } }
    val linksFirst = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    LaunchedEffect(open) { if (open != null) { withFrameNanos { }; runCatching { linksFirst.requestFocus() } } }
    fun start(kind: Audio, list: List<StreamRow>) {
        if (list.isEmpty()) return
        Store.setKind(m.id, kind)
        Nav.lastFocus = if (m.isMovie) "show:play" else "ep:$ep"
        sources.play(ep, list)
    }
    LaunchedEffect(chosen) {
        val kind = chosen ?: return@LaunchedEffect
        sources.ready(kind)
        val list = sources.best(kind, ep)
        chosen = null
        start(kind, list)
    }
    fun closeLinks() { val k = open ?: return; open = null; runCatching { kindFocus[k]?.requestFocus() } }
    BackHandler { when { chosen != null -> chosen = null; open != null -> closeLinks(); else -> onClose() } }
    Row(
        Modifier.align(Alignment.Center).then(arrowsStayInside()),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top,
    ) {
        Column(
            Modifier.width(320.dp).background(Color(0xF716161C), RoundedCornerShape(18.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KText(if (m.isMovie) m.title else "Episode $ep", 16, bold = true, lines = 1, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
            KText(
                when {
                    Store.addons.none { it.enabled } -> "Add an add-on first, in Settings."
                    sources.failed -> "Couldn't load this episode."
                    sources.done && sources.rows.isEmpty() -> "No sources found."
                    else -> chosen?.let { c -> "Starting ${kinds.first { it.first == c }.second}…" } ?: "Choose how to watch"
                },
                12, Muted, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
            )
            kinds.forEach { (kind, name) ->
                val count = sources.rows.count { it.audio == kind && !StreamLogic.isStatus(it.stream) }
                val req = kindFocus.getValue(kind)
                Tile(
                    Modifier.fillMaxWidth().focusRequester(req).then(if (kind == preferred) Modifier.focusRequester(first) else Modifier),
                    focusKey = "dock:$name", radius = 12.dp, grow = 1f,
                    outline = false, background = if (open == kind) Raise else Surface, focusedBackground = Color.White,
                    onClick = { if (count > 0 || !sources.done) open = kind },
                ) { f ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        KText(name, 15, if (f) Color.Black else Color.White, bold = true, modifier = Modifier.weight(1f))
                        KText(
                            if (count > 0) "$count link${if (count == 1) "" else "s"}  ›" else if (sources.done) "None found" else "Looking…",
                            12, if (f) Color.DarkGray else Muted,
                        )
                    }
                }
            }
        }
        open?.let { kind -> LinksPanel(sources, kind, kinds.first { it.first == kind }.second, ep, linksFirst, onBack = { closeLinks() }, onAuto = { chosen = kind }, onPick = { start(kind, it) }) }
    }
}

/** Every link of one type, best first. Picking one plays it, with the next-best links as fallbacks. */
@Composable
private fun LinksPanel(
    sources: EpisodeSources, kind: Audio, name: String, ep: Int, first: FocusRequester,
    onBack: () -> Unit, onAuto: () -> Unit, onPick: (List<StreamRow>) -> Unit,
) {
    val links = StreamLogic.order(sources.rows.filter { it.audio == kind && !StreamLogic.isStatus(it.stream) }, kind)
    Column(
        Modifier.width(560.dp).heightIn(max = 470.dp).background(Color(0xF716161C), RoundedCornerShape(18.dp)).padding(12.dp)
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown && e.pressedKey == Key.DirectionLeft) { onBack(); true } else false
            },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        KText("$name links", 16, bold = true, lines = 1, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
        KText(
            if (sources.done) "${links.size} found · ⚡ = ready to play instantly" else "${links.size} so far · still looking…",
            12, Muted, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "auto") {
                Tile(
                    Modifier.fillMaxWidth().focusRequester(first), focusKey = "links:auto", radius = 12.dp, grow = 1f,
                    outline = false, background = Surface, focusedBackground = Color.White, onClick = onAuto,
                ) { f ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                        KText("Best link", 15, if (f) Color.Black else Orange, bold = true, lines = 1)
                        KText("Kumo picks, and tries the next one if it fails", 12, if (f) Color.DarkGray else Muted, lines = 1)
                    }
                }
            }
            items(links, key = { it.index }) { row ->
                val s = row.stream
                val cached = StreamLogic.isCached(s)
                Tile(
                    Modifier.fillMaxWidth(), focusKey = "links:${row.index}", radius = 12.dp, grow = 1f,
                    outline = false, background = Surface, focusedBackground = Color.White,
                    onClick = { onPick(listOf(row) + sources.best(kind, ep).filter { it != row }) },
                ) { f ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            KText((if (cached) "⚡ " else "") + s.label, 14, if (f) Color.Black else Color.White, bold = true, lines = 1, modifier = Modifier.weight(1f))
                            KText(row.addon.name, 11, if (f) Color.DarkGray else Muted, lines = 1, modifier = Modifier.padding(start = 10.dp))
                        }
                        if (s.detail.isNotBlank()) KText(s.detail, 12, if (f) Color.DarkGray else Muted, lines = 2)
                    }
                }
            }
        }
    }
}

/** Loads the next episode for Auto Next, using the type chosen last. */
@Composable
fun WatchScreen(r: Route.Watch) {
    val sources = rememberSources(r.id, r.ep)
    val kind = Store.kindFor(r.id) ?: Store.prefer
    LaunchedEffect(sources) {
        LastFailure.message = null
        sources.ready(kind)
        val list = sources.best(kind, r.ep).ifEmpty { Audio.entries.flatMap { sources.best(it, r.ep) } }
        if (list.isNotEmpty()) sources.play(r.ep, list)
    }
    val m = sources.media
    Box(Modifier.fillMaxSize()) {
        m?.let { Backdrop(it) }
        Centered(if (sources.done && sources.rows.isEmpty()) "No sources found for episode ${r.ep}." else "Loading episode ${r.ep}…")
    }
}
