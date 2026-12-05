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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Ko-fi's tip page inside Kumo, so a tip doesn't mean leaving the app. Links
 * that leave Ko-fi and its payment pages open in the browser instead.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SupportScreen() {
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
