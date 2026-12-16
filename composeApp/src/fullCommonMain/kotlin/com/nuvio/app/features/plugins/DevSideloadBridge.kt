package com.nuvio.app.features.plugins

import androidx.compose.runtime.Composable
import kotlin.concurrent.Volatile

internal object DevSideloadUiRegistry {
    @Volatile
    var renderer: (@Composable (devScrapers: List<PluginScraper>, onToggleScraper: (String, Boolean) -> Unit) -> Unit)? = null
}
