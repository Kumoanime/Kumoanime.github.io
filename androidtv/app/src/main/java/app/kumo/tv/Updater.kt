package app.kumo.tv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Checks the Kumo TV release on GitHub, downloads a newer build in the background,
 * then offers it. The system's own installer still asks before anything changes.
 */
object Updater {
    private const val BASE = "https://github.com/Kumoanime/Kumoanime.github.io/releases/download/tv"
    private const val ACTION = "app.kumo.tv.INSTALL_STATUS"

    class Ready(val name: String, val file: File, val notes: String)

    var ready by mutableStateOf<Ready?>(null)
    var later by mutableStateOf(false)
    /** Null until Update is pressed, then 0..1 while the file is handed to Android, then 1 while it installs. */
    var progress by mutableStateOf<Float?>(null)
    var stage by mutableStateOf("")
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    private fun current(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private var checkedAt = 0L

    /** Runs while the app is open: at start-up, then every six hours. */
    suspend fun watch(context: Context) {
        delay(8_000)
        while (true) {
            checkIfDue(context, 0)
            delay(6 * 3600_000L)
        }
    }

    /** Also called whenever Kumo comes back on screen: pressing Home doesn't restart it. */
    suspend fun checkIfDue(context: Context, minGap: Long = 15 * 60_000L) {
        if (ready != null || progress != null || System.currentTimeMillis() - checkedAt < minGap) return
        checkedAt = System.currentTimeMillis()
        runCatching { check(context) }.onFailure { Log.d("KumoUpdate", "check failed: ${it.message}") }
    }

    private suspend fun check(context: Context) = withContext(Dispatchers.IO) {
        val r = Net.get("$BASE/version.json")
        if (!r.ok) return@withContext
        val v = JSONObject(r.body)
        val code = v.getLong("code")
        val name = v.optString("name", code.toString())
        val sha = v.getString("sha256").lowercase()
        Log.d("KumoUpdate", "latest $name ($code), here ${current(context)}")
        if (code <= current(context)) return@withContext
        val file = File(context.cacheDir, "update-$code.apk")
        if (!file.exists() || digest(file) != sha) {
            context.cacheDir.listFiles { f -> f.name.startsWith("update-") }?.forEach { it.delete() }
            val part = File(context.cacheDir, "update-$code.part")
            Net.client.newCall(Request.Builder().url("$BASE/kumo-tv.apk").build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext
                part.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
            }
            if (digest(part) != sha) { part.delete(); Log.d("KumoUpdate", "download didn't match"); return@withContext }
            part.renameTo(file)
        }
        withContext(Dispatchers.Main) { ready = Ready(name, file, v.optString("notes")) }
    }

    private fun digest(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val buf = ByteArray(64 * 1024); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun install(context: Context) {
        val r = ready ?: return
        if (progress != null) return
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Allow Kumo to install updates, then go back and press Update again.", Toast.LENGTH_LONG).show()
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        val app = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        stage = "Confirm the update to finish"
                        @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { c.startActivity(it) } }
                    }
                    PackageInstaller.STATUS_SUCCESS -> stage = "Done"
                    else -> {
                        progress = null; stage = ""
                        Toast.makeText(c, "Update didn't install: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") app.registerReceiver(receiver, IntentFilter(ACTION))
        progress = 0f; stage = "Preparing the update…"
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val installer = app.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName) }
                    val id = installer.createSession(params)
                    installer.openSession(id).use { session ->
                        val total = r.file.length().coerceAtLeast(1)
                        session.openWrite("kumo.apk", 0, total).use { out ->
                            r.file.inputStream().use { input ->
                                val buf = ByteArray(256 * 1024); var done = 0L
                                while (true) {
                                    val n = input.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); done += n
                                    val p = done.toFloat() / total
                                    withContext(Dispatchers.Main) { progress = p * 0.9f }
                                }
                            }
                            session.fsync(out)
                        }
                        withContext(Dispatchers.Main) { progress = 1f; stage = "Installing… Kumo will close for a moment" }
                        // Long enough to see it finish before Android closes Kumo.
                        delay(1200)
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val pi = PendingIntent.getBroadcast(app, id, Intent(ACTION).setPackage(app.packageName), flags)
                        session.commit(pi.intentSender)
                    }
                }
            }.onFailure {
                progress = null; stage = ""
                Toast.makeText(context, "Couldn't start the update: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** "Update ready" card, then the install's progress. Waits until nothing is playing. */
@Composable
fun UpdatePrompt() {
    val r = Updater.ready ?: return
    val busy = Updater.progress != null
    if (!busy && (Updater.later || !Splash.done || Nav.stack.last() is Route.Player || Nav.stack.last() is Route.Watch)) return
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    LaunchedEffect(busy) { if (!busy) { withFrameNanos { }; runCatching { first.requestFocus() } } }
    BackHandler { if (!busy) Updater.later = true }
    Box(Modifier.fillMaxSize().background(Color(0xB3000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(460.dp).clip(RoundedCornerShape(28.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF26201A), Color(0xFF131317))))
                .border(1.dp, Color(0x33FF8A1F), RoundedCornerShape(28.dp))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Orange), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Refresh, null, Modifier.size(28.dp), tint = Color.Black)
                }
                Column {
                    KText(if (busy) "Updating Kumo" else "Update ready", 22, bold = true)
                    KText("Version ${r.name}", 13, Orange, bold = true)
                }
            }
            if (busy) {
                val p = Updater.progress ?: 0f
                KText(Updater.stage, 14, Color(0xFFD5D5DB), modifier = Modifier.padding(top = 6.dp))
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Orange))
                }
                KText("${(p * 100).toInt()}%", 12, Muted)
            } else {
                KText(r.notes.ifBlank { "A new version of Kumo has downloaded and is ready to install." }, 14, Color(0xFFD5D5DB), modifier = Modifier.padding(top = 4.dp))
                KText("Kumo closes for a moment while it installs. Open it again afterwards.", 12, Muted)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KButton("Update now", focusKey = "update:now", solid = true, requester = first) { Updater.install(context) }
                    KButton("Later", focusKey = "update:later") { Updater.later = true }
                }
            }
        }
    }
}
