package app.kumo.tv

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/** Everything saved on this device, with progress, Play and Delete. Works without internet. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    Downloads.version
    LaunchedEffect(Unit) {
        Downloads.manager()
        while (true) { Downloads.refresh(); delay(1500) }
    }
    val items = Downloads.items
    val pending = Downloads.pending.toList()
    val (used, free) = Downloads.space()
    LazyColumn(Modifier.fillMaxSize().background(Color.Black), contentPadding = PaddingValues(horizontal = 40.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                Column(Modifier.weight(1f)) {
                    KText("Downloads", 26, bold = true)
                    KText("${Downloads.size(used)} used  ·  ${Downloads.size(free)} free  ·  Plays without internet", 14, Muted, lines = 1)
                }
                val options = listOf(0 to "Best available", 1080 to "1080p", 720 to "720p", 480 to "480p")
                KButton("Quality: " + (options.firstOrNull { it.first == Downloads.maxHeight }?.second ?: "1080p"), focusKey = "dl:quality") {
                    pick(context, "Download quality (smaller saves space)", options.map { it.second }) { Downloads.maxHeight = options[it].first }
                }
                if (items.any { it.done }) KButton("Delete all", focusKey = "dl:clear") {
                    pick(context, "Delete every download?", listOf("Delete all", "Cancel")) { if (it == 0) Downloads.items.forEach { d -> Downloads.remove(d.key) } }
                }
            }
        }
        if (items.isEmpty() && pending.isEmpty()) item(key = "empty") {
            KText("Nothing saved yet. Open a show and tap Download, or ⬇ beside an episode.", 15, Muted, modifier = Modifier.padding(top = 20.dp))
        }
        items(pending, key = { "p:" + it.key }) { p ->
            Row(rowModifier(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Cover(p.media.cover)
                Column(Modifier.weight(1f)) {
                    KText(p.media.title, 15, bold = true, lines = 1)
                    KText(if (p.media.isMovie) "Movie" else "Episode ${p.ep}", 13, Muted, lines = 1)
                    KText(p.status, 13, if (p.failed) Orange else Color.White, lines = 2)
                }
                if (p.failed) KButton("Try again") { Downloads.cancelPending(p); Downloads.add(context, p.media, p.ep) }
                KButton(if (p.failed) "Dismiss" else "Cancel") { Downloads.cancelPending(p) }
            }
        }
        items(items, key = { it.key }) { d ->
            Row(rowModifier(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Cover(d.image ?: d.media.cover)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    KText(d.media.title, 15, bold = true, lines = 1)
                    KText(listOfNotNull(if (d.media.isMovie) "Movie" else "Episode ${d.ep}", d.epTitle).joinToString("  ·  "), 13, Muted, lines = 1)
                    val bytes = d.download.bytesDownloaded
                    KText(when {
                        d.done -> listOfNotNull("Saved", d.quality, Downloads.size(bytes)).joinToString("  ·  ")
                        d.failed -> "Download failed"
                        d.download.state == androidx.media3.exoplayer.offline.Download.STATE_QUEUED -> "Waiting…"
                        d.download.state == androidx.media3.exoplayer.offline.Download.STATE_REMOVING -> "Deleting…"
                        else -> "Downloading ${d.percent.toInt()}%  ·  ${Downloads.size(bytes)}"
                    }, 13, if (d.done) Orange else Color.White, lines = 1)
                    if (!d.done && !d.failed) Bar(d.percent / 100f, Modifier.padding(top = 4.dp))
                }
                if (d.done) KButton("Play", solid = true) { LastFailure.message = null; Nav.push(Route.Watch(d.media.id, d.ep, true)) }
                if (d.failed) KButton("Try again") { Downloads.retry(d) }
                KButton(if (d.done) "Delete" else "Cancel") {
                    Downloads.remove(d.key)
                    Toast.makeText(context, if (d.done) "Deleted" else "Cancelled", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

private fun rowModifier() = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF17171C)).padding(10.dp)

@Composable
private fun Cover(url: String?) {
    Box(Modifier.size(112.dp, 63.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF26262C))) {
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
