package com.nuvio.app.features.settings

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private data class WebsiteClient(val title: String, val url: String)

private val websiteClients = listOf(
    WebsiteClient("MyDramaList", "https://mydramalist.com/"),
    WebsiteClient("Simkl", "https://simkl.com/"),
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun WebsiteClientsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var selectedIndex by rememberSaveable { mutableStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val selectedClient = websiteClients[selectedIndex]

    BackHandler(enabled = webView?.canGoBack() == true) {
        webView?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            CookieManager.getInstance().flush()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onBack) { Text("Close") }
            websiteClients.forEachIndexed { index, client ->
                if (index == selectedIndex) {
                    Button(onClick = { selectedIndex = index }) { Text(client.title) }
                } else {
                    OutlinedButton(
                        onClick = {
                            selectedIndex = index
                            webView?.loadUrl(client.url)
                        },
                    ) { Text(client.title) }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = webView?.canGoBack() == true,
                onClick = { webView?.goBack() },
            ) { Text("Back") }
            OutlinedButton(
                enabled = webView?.canGoForward() == true,
                onClick = { webView?.goForward() },
            ) { Text("Forward") }
            OutlinedButton(onClick = { webView?.reload() }) { Text("Reload") }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { viewContext ->
                WebView(viewContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = WebViewClient()
                    webChromeClient = WebChromeClient()
                    webView = this
                    loadUrl(selectedClient.url)
                }
            },
            update = { view ->
                if (view.url != selectedClient.url && selectedIndex != 0) {
                    // Site changes are explicitly loaded by the selector above.
                }
            },
        )
    }
}
