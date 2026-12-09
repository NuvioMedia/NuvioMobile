package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

@Composable
internal actual fun WebsiteClientsScreen(onBack: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Website clients")
        Text("Embedded website browsing is currently available on Android. Open either service in your browser on this device.")
        Button(onClick = { uriHandler.openUri("https://mydramalist.com/") }) {
            Text("Open MyDramaList")
        }
        Button(onClick = { uriHandler.openUri("https://simkl.com/") }) {
            Text("Open Simkl")
        }
        Button(onClick = onBack) { Text("Back to settings") }
    }
}
