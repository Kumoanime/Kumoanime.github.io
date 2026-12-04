package app.kumo.tv

import kotlinx.coroutines.withTimeoutOrNull
import android.app.Application
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.launch

class KumoApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Device.init(this)
        RepoSync.init(this)
        CloudStream.init(this)
        Aniyomi.init(this)
    }

    // This TV has little memory, so artwork stays small and uncrossfaded.
    override fun newImageLoader() = ImageLoader.Builder(this)
        .allowRgb565(true)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(40L * 1024 * 1024).build() }
        .build()
}

sealed class Route {
    data object Tabs : Route()
    data object Calendar : Route()
    data class Show(val id: Int, val ep: Int? = null, val choose: Boolean = false) : Route()
    data class Watch(val id: Int, val ep: Int, val auto: Boolean) : Route()
    data class Player(val session: PlaySession) : Route()
    data object Repos : Route()
    data object Stats : Route()
    data object LinkAniList : Route()
    data class Related(val id: Int) : Route()
    data class More(val key: String) : Route()
    data object Avatars : Route()
    data class Compose(val animeId: Int? = null, val parent: Long? = null, val review: Boolean = false) : Route()
    data class Thread(val id: Long) : Route()
    data class Profile(val id: String) : Route()
    data class Reviews(val id: Int) : Route()
}

object Nav {
    val stack = mutableStateListOf<Route>(Route.Tabs)
    private val saved = ArrayList<String?>()
    var lastFocus: String? = null
    var restore by mutableStateOf<String?>("home:first")
    var lastKey = 0
    var moveAt = 0L

    fun push(r: Route) { saved.add(lastFocus); stack.add(r) }
    fun pop() {
        if (stack.size <= 1) return
        stack.removeAt(stack.lastIndex)
        restore = saved.removeLastOrNull()
    }
    fun replace(r: Route) { stack[stack.lastIndex] = r }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        addFromIntent(intent)
        Sounds.load(this)
        lifecycleScope.launch { Updater.watch(applicationContext) }
        window.decorView.setBackgroundColor(android.graphics.Color.BLACK)
        if (Device.touch) fullScreen()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange, background = Color.Black)) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    BackHandler(Nav.stack.size > 1) { Nav.pop() }
                    if (Splash.showApp) when (val r = Nav.stack.last()) {
                        Route.Tabs -> TabsScreen()
                        is Route.Show -> androidx.compose.runtime.key(r.id) { ShowScreen(r.id, r.ep, r.choose) }
                        is Route.Watch -> WatchScreen(r)
                        is Route.Player -> PlayerScreen(r.session)
                        Route.Repos -> ReposScreen()
                        Route.Calendar -> CalendarScreen()
                        Route.Stats -> StatsScreen()
                        Route.LinkAniList -> LinkAniListScreen()
                        is Route.Related -> RelatedScreen(r.id)
                        is Route.More -> MoreScreen(r.key)
                        Route.Avatars -> AvatarsScreen()
                        is Route.Compose -> ComposeScreen(r)
                        is Route.Thread -> androidx.compose.runtime.key(r.id) { ThreadScreen(r.id) }
                        is Route.Profile -> androidx.compose.runtime.key(r.id) { ProfileScreen(r.id) }
                        is Route.Reviews -> androidx.compose.runtime.key(r.id) { ReviewsScreen(r.id) }
                    }
                    if (Splash.done) UpdatePrompt()
                    if (!Splash.done) SplashScreen()
                }
            }
        }
    }

    /**
     * A press always beats a pending focus restore. Otherwise a restore waiting on
     * an item that isn't on screen fires later and pulls focus away.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (!Splash.done) return true
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) android.util.Log.d("KumoKeys", "press ${android.view.KeyEvent.keyCodeToString(event.keyCode)} device ${event.deviceId} on ${Nav.stack.last()::class.simpleName} at ${Nav.lastFocus} tab ${HomeData.tab}")
            Nav.restore = null
            Nav.lastKey = event.keyCode
            if (event.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_RIGHT) Nav.moveAt = System.currentTimeMillis()
        }
        return super.dispatchKeyEvent(event)
    }

    private var leaving = false

    /** Saves to the account, then ends the app for real so nothing keeps running. */
    fun shutDown() {
        if (leaving) return
        leaving = true
        lifecycleScope.launch {
            withTimeoutOrNull(1500) { runCatching { Store.sync() } }
            finishAndRemoveTask()
            // Not in this coroutine: closing the activity cancels it.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 300)
        }
    }

    /** Tablets: no status or navigation bar; a swipe from the edge brings them back for a moment. */
    private fun fullScreen() {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && Device.touch) fullScreen()
    }

    override fun onStop() {
        super.onStop()
        poll?.cancel()
        Store.syncNow()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        addFromIntent(intent)
    }

    private var poll: kotlinx.coroutines.Job? = null

    override fun onStart() {
        super.onStart()
        // While Kumo is on screen, pick up what was watched on other devices every two minutes.
        poll?.cancel()
        poll = lifecycleScope.launch { while (true) { runCatching { Store.sync() }; kotlinx.coroutines.delay(120_000) } }
        // Coming back to Kumo: offer an update that was skipped with Later, and look for a new one.
        Updater.later = false
        lifecycleScope.launch { kotlinx.coroutines.delay(3_000); Updater.checkIfDue(applicationContext) }
        AniListSync.flush()
    }

    /** Lets a long repo link be sent over ADB instead of typed with the remote. */
    private fun addFromIntent(intent: android.content.Intent?) {
        val url = intent?.getStringExtra("repo") ?: return
        lifecycleScope.launch {
            runCatching { Exts.addRepo(url) }
                .onSuccess { r -> ExtUi.available = null; Toast.makeText(this@MainActivity, "Added ${r.name}", Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(this@MainActivity, it.message ?: "Couldn't add that repo", Toast.LENGTH_LONG).show() }
        }
    }
}
