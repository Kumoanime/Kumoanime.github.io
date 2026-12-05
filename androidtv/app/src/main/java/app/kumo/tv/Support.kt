package app.kumo.tv

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Ko-fi's tip page inside Kumo, so a tip doesn't mean leaving the app. Links
 * that leave Ko-fi and its payment pages open in the browser instead.
 */
/** A coffee cup with steam, for the tip button. */
val TipIcon: ImageVector by lazy {
    ImageVector.Builder("Tip", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(4f, 9f); lineTo(17f, 9f); lineTo(17f, 15f)
            curveTo(17f, 18f, 15f, 20f, 12f, 20f); lineTo(9f, 20f)
            curveTo(6f, 20f, 4f, 18f, 4f, 15f); close()
        }
        path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
            moveTo(17f, 10.5f); lineTo(18.5f, 10.5f)
            curveTo(20.5f, 10.5f, 20.5f, 14.5f, 18.5f, 14.5f); lineTo(17f, 14.5f)
        }
        path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
            moveTo(8f, 3.5f); lineTo(8f, 6.5f); moveTo(12f, 3.5f); lineTo(12f, 6.5f)
        }
    }.build()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SupportScreen() {
    if (!Device.touch) { TvSupport(); return }
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val openOutside = { url: String ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(context, "Open ko-fi.com/kumo07 in your browser", Toast.LENGTH_LONG).show() }
        Unit
    }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else Nav.pop() }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KButton("Back", focusKey = "kofi:back") { Nav.pop() }
            Column(Modifier.weight(1f)) {
                KText("Support Kumo", 20, bold = true)
                KText("Thank you. Paying is handled by Ko-fi; Kumo never sees your card or PayPal details.", 12, Muted, lines = 2)
            }
            KButton("Open in browser", focusKey = "kofi:browser") { openOutside(web?.url ?: KOFI) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.setSupportMultipleWindows(false)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        setBackgroundColor(android.graphics.Color.BLACK)
                        webChromeClient = WebChromeClient()
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val u = request.url
                                val host = u.host ?: return false
                                // Ko-fi and the card and PayPal checkouts it uses stay inside; anything else opens outside.
                                val inside = u.scheme == "https" && listOf("ko-fi.com", "stripe.com", "stripe.network", "paypal.com", "paypalobjects.com", "hcaptcha.com", "google.com", "gstatic.com")
                                    .any { host == it || host.endsWith(".$it") }
                                if (!inside) openOutside(u.toString())
                                return !inside
                            }
                            override fun onPageFinished(view: WebView, url: String) { loading = false }
                        }
                        loadUrl(KOFI)
                        web = this
                    }
                },
                onRelease = { it.stopLoading(); it.destroy() },
                modifier = Modifier.fillMaxSize(),
            )
            if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(40.dp), color = Color.White, strokeWidth = 3.dp)
        }
    }
}

/** On a TV the tip page goes to the phone: a big QR code. */
@Composable
private fun TvSupport() {
    BackHandler { Nav.pop() }
    Row(Modifier.fillMaxSize().background(Color.Black).padding(60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        QrImage(KOFI, 300.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            KText("Support Kumo", 32, bold = true)
            KText("Kumo is free and made by one person. If you enjoy it, you can leave a tip on Ko-fi. Nothing is locked behind it.", 17, Muted)
            KText("Scan with your phone, or visit ko-fi.com/kumo07", 17, Orange, bold = true)
            KButton("Back", focusKey = "kofi:tvback", solid = true, modifier = Modifier.padding(top = 10.dp)) { Nav.pop() }
        }
    }
}
